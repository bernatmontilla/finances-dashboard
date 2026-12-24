package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.sync.FakePrivateExpensesSource;
import finances.testing.StaleSign;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The Private-expenses source section of the settings page and what the expenses look like on the other pages (issue #117), through the real
 * application on a temporary data folder and a fake source on this machine: every state of the section, the three buttons, the
 * expenses on the transactions page and the account page, the removed mark, the stale mark, the CSV file, and that neither the address,
 * the token nor an id reaches where it must not. The steps build on each other, so they run in order. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PrivateExpensesPagesTest {

    private static final String TOKEN = "fictional-token-0123456789";
    private static final Path DATA = createTempDataFolder();
    private static final FakePrivateExpensesSource SOURCE = startSource();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    /** Inside the daily window, so every fetch after the first sees these. */
    private static final String DAY_ONE = LocalDate.now().minusDays(10).toString();
    private static final String DAY_TWO = LocalDate.now().minusDays(9).toString();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.outbound.private-expenses.url", SOURCE::url);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            Path folder = Files.createTempDirectory("finances-test-private-expenses");
            Files.createDirectories(folder.resolve("secrets"));
            Files.writeString(folder.resolve("secrets").resolve("private-expenses-token"), TOKEN + "\n");
            return folder;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static FakePrivateExpensesSource startSource() {
        try {
            return new FakePrivateExpensesSource();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void cleanUp() throws IOException {
        SOURCE.close();
        try (Stream<Path> paths = Files.walk(DATA)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(uri(path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path) throws Exception {
        return post(path, "");
    }

    private HttpResponse<String> post(String path, String form) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String location(HttpResponse<?> response) {
        URI target = URI.create(response.headers().firstValue("Location").orElseThrow());
        return target.getRawPath() + (target.getRawQuery() == null ? "" : "?" + target.getRawQuery());
    }

    /** Presses a button of the section and reads the settings page it lands on. */
    private String press(String button) throws Exception {
        HttpResponse<String> response = post("/settings/private-expenses/" + button);
        assertThat(response.statusCode()).isEqualTo(302);
        return get(location(response)).body();
    }

    private static String expense(String id, String day, long cents, String counterparty) {
        return FakePrivateExpensesSource.expense(id, day, cents, counterparty, "Things");
    }

    private static void assertNoSecretsIn(String page) {
        assertThat(page).doesNotContain(TOKEN).doesNotContain(SOURCE.url()).doesNotContain(FakePrivateExpensesSource.PATH).doesNotContain("127.0.0.1");
    }

    private long bookkeepingAccountId() {
        return jdbc.sql("select id from account where source = 'bookkeeping'").query(Long.class).single();
    }

    private long transactionId(String reference) {
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    @BeforeEach
    void inboxStartsEarly() {
        jdbc.sql("update review_inbox_start set start_date = '2000-01-01' where id = 1").update(); // fixed past booking dates (issue #309)
    }

    @Test
    @Order(1)
    void beforeAnythingIsFetchedTheSectionSaysSoAndNoPageShowsTheSource() throws Exception {
        String empty = get("/settings/sources").body();
        assertThat(empty).contains("Private-expenses source").contains("A source is configured (plain http).")
                .contains("A token file is in the data folder.").contains("Nothing stored yet.").contains("Not fetched yet.")
                .contains("Test the source").contains("Fetch everything").contains("cannot see a booking dated before that window")
                .doesNotContain("Confirm removal").doesNotContain(StaleSign.SIGN);
        assertNoSecretsIn(empty);
        assertThat(SOURCE.requests()).as("a page never calls the source").isEmpty();
        assertThat(get("/transactions").body()).doesNotContain("Private expenses from the bookkeeping tool");
        assertThat(get("/").body()).doesNotContain("bookkeeping").doesNotContain("Private expenses");
        assertThat(get("/accounts").body()).doesNotContain("bookkeeping");
    }

    @Test
    @Order(2)
    void aValidAnswerShowsTheExpensesOnThePagesAndChangesNoAccountList() throws Exception {
        SOURCE.answerExpenses(Instant.now().minusSeconds(3600), expense("exp-1", DAY_ONE, 1234, "Corner Grocery"),
                expense("exp-2", DAY_TWO, -500, "Corner Grocery"), expense("exp-3", DAY_TWO, 900, "Example Gym"));

        String settings = press("test");

        assertThat(settings).contains("The source answered and the list was applied.").contains("fetched")
                .contains("3 added, 0 updated, 0 marked removed, 0 restored").containsPattern("The list is as of</span>\\s*<details[^>]*>\\s*<summary>(today|yesterday)</summary>\\s*<span>\\((today|yesterday) \\d\\d:\\d\\d\\)</span>")
                .doesNotContain(StaleSign.SIGN);
        assertNoSecretsIn(settings);
        assertThat(SOURCE.requests().getFirst().header("Authorization")).isEqualTo("Bearer " + TOKEN);
        assertThat(SOURCE.requests().getFirst().query()).isEqualTo("from=" + LocalDate.now().minusYears(1).withDayOfYear(1));

        String transactions = get("/transactions").body();
        assertThat(transactions).contains("Private expenses from the bookkeeping tool:").contains("Corner Grocery").contains("Example Gym")
                .contains("Private expenses (bookkeeping)").contains("\u2212 \u20ac12.34").contains("€5.00").contains("Out: -€16.34").contains("In: €0.00")
                .doesNotContain(StaleSign.SIGN);
        assertThat(transactions).containsOnlyOnce("class=\"source-line\"");
        assertThat(transactions.indexOf("class=\"source-line\"")).as("on time: the age stands under the list").isGreaterThan(transactions.indexOf("</table>"));
        assertThat(get("/transactions?q=gym").body()).contains("Example Gym").doesNotContain("\u2212 \u20ac12.34");
        assertThat(get("/transactions?account=" + bookkeepingAccountId()).body()).contains("Corner Grocery").contains("Example Gym");
        assertThat(get("/transactions?scope=private&direction=in").body()).as("a refund is listed but is no income").contains("€5.00");
        assertThat(get("/").body()).doesNotContain("Private expenses (bookkeeping)");
        assertThat(get("/monthly-review").body()).as("a first expense halfway the running month is no late start").doesNotContain("Part of this month may be missing");
        assertThat(get("/accounts").body()).doesNotContain("bookkeeping").doesNotContain("Private expenses (bookkeeping)");
        assertThat(get("/review?view=list").body()).contains("Corner Grocery");
    }

    @Test
    @Order(3)
    void theAccountOfTheSourceIsReadOnly() throws Exception {
        long id = bookkeepingAccountId();

        String page = get("/accounts/" + id).body();
        assertThat(page).contains("Private expenses (bookkeeping)").contains("This account is read-only").contains("Corner Grocery")
                .contains("Bookkeeping tool").doesNotContain("Edit").doesNotContain("Archive").doesNotContain("Add balance");
        assertThat(page).as("no key figure, no balance history and no form (issue #315)").doesNotContain("id=\"account-balance\"")
                .doesNotContain("id=\"balance-history\"").doesNotContain("id=\"balance-new\"");

        HttpResponse<String> edit = get("/accounts/" + id + "/edit");
        assertThat(edit.statusCode()).isEqualTo(302);
        assertThat(location(edit)).isEqualTo("/accounts/" + id);
        HttpResponse<String> archive = post("/accounts/" + id + "/archive");
        assertThat(archive.statusCode()).isEqualTo(400);
        assertThat(archive.body()).contains("Nothing about it is changed by hand");
        assertThat(post("/accounts/" + id + "/restore").statusCode()).isEqualTo(400);
        assertThat(get("/accounts/" + id + "/import").statusCode()).as("no CSV import into it").isEqualTo(404);
        assertThat(post("/accounts/" + id, "name=Renamed&scope=business&kind=current&iban=").statusCode()).isEqualTo(400);
        assertThat(post("/accounts/" + id + "/balances", "amount=10.00&date=" + LocalDate.now()).statusCode()).isEqualTo(400);
        assertThat(jdbc.sql("select name || scope || archived from account where id = ?").param(id).query(String.class).single())
                .isEqualTo("Private expenses (bookkeeping)private0");
        assertThat(jdbc.sql("select count(*) from balance where account_id = ?").param(id).query(Long.class).single()).isZero();
    }

    @Test
    @Order(4)
    void anExpenseIsCategorisedAndGivenANoteLikeAnyTransactionButIsNeverATransfer() throws Exception {
        long id = transactionId("exp-1");
        long category = jdbc.sql("select id from category where scope is null or scope = 'private' order by id limit 1").query(Long.class).single();

        assertThat(post("/transactions/" + id + "/category", "category=" + category).statusCode()).isEqualTo(302);
        assertThat(post("/transactions/" + id + "/note", "note=" + URLEncoder.encode("for the party", StandardCharsets.UTF_8)).statusCode()).isEqualTo(302);

        String detail = get("/transactions/" + id).body();
        assertThat(detail).contains("for the party").contains("Bookkeeping tool").contains("exp-1").contains("hint-exp-1")
                .doesNotContain("Mark as transfer");
        HttpResponse<String> transfer = post("/transactions/" + id + "/transfer");
        assertThat(transfer.statusCode()).isEqualTo(200);
        assertThat(transfer.body()).contains("never a transfer between your own accounts");
        assertThat(get("/review?view=list").body()).as("a categorised expense leaves the inbox").doesNotContain("exp-1");
    }

    @Test
    @Order(5)
    void theCsvExportListsTheExpensesInThePrivateScope() throws Exception {
        HttpResponse<String> csv = post("/transactions/export", "account=" + bookkeepingAccountId());

        assertThat(csv.statusCode()).isEqualTo(200);
        assertThat(csv.body()).contains("Corner Grocery").contains("Example Gym").contains("private").contains("Private expenses (bookkeeping)")
                .doesNotContain(TOKEN);
    }

    @Test
    @Order(6)
    void anAnswerThatWouldRemoveEverythingIsHeldBackShownStaleAndAppliedOnlyOnceConfirmed() throws Exception {
        SOURCE.answerExpenses(Instant.now().minusSeconds(1800));

        String held = press("test");

        assertThat(held).contains("The answer could not be applied.").contains("held back: would remove 3 expenses")
                .contains("The last answer would remove 3 expenses, so it was not applied").contains("Confirm removal of 3 expenses")
                .contains(StaleSign.SIGN).contains("the last answer would remove 3 expenses");
        String transactions = get("/transactions").body();
        assertThat(transactions).contains(StaleSign.SIGN).contains("the last answer would remove 3 expenses").contains("Corner Grocery")
                .doesNotContain("removed in the bookkeeping tool");
        assertNoSecretsIn(held);
        assertThat(held).as("the guarded fetch reads the same in Last fetch and in the list").doesNotContain("confirm it in the settings")
                .contains("id=\"private-expenses\"");
        HttpResponse<String> again = post("/settings/private-expenses/test");
        assertThat(again.headers().firstValue("Location").orElseThrow()).as("the notice is shown at the section")
                .contains("privateExpenses=").endsWith("#private-expenses");

        String confirmed = press("confirm");

        assertThat(confirmed).contains("The source answered and the list was applied.").contains("0 added, 0 updated, 3 marked removed, 0 restored")
                .doesNotContain("Confirm removal of").doesNotContain(StaleSign.SIGN);
        String after = get("/transactions").body();
        assertThat(after).containsPattern("<tr [^>]*class=\"[^\"]*removed\"").contains("removed in the bookkeeping tool").contains("Out: €0.00").contains("Corner Grocery");
        assertThat(get("/transactions/" + transactionId("exp-1")).body()).contains("removed in the bookkeeping tool").contains("for the party");
        assertThat(get("/review?view=list").body()).as("a removed expense is not in the inbox").doesNotContain("Example Gym");

        SOURCE.answerExpenses(Instant.now().minusSeconds(900), expense("exp-1", DAY_ONE, 1234, "Corner Grocery"));
        String restored = press("test");
        assertThat(restored).contains("0 added, 0 updated, 0 marked removed, 1 restored");
        assertThat(get("/transactions/" + transactionId("exp-1")).body()).doesNotContain("removed in the bookkeeping tool").contains("for the party");
    }

    @Test
    @Order(7)
    void aFailingSourceKeepsWhatIsStoredMarkedStaleWithTheReasonAndTheNoticeIsOnlyOneOfThree() throws Exception {
        SOURCE.answer(500, "{\"error\": \"leaky-secret\"}");

        String failed = press("test");

        assertThat(failed).contains("The answer could not be applied.").contains("failed: the source answered with a status other than 200")
                .contains(StaleSign.SIGN).contains("the source could not be used: the source answered with a status other than 200")
                .doesNotContain("leaky-secret");
        assertNoSecretsIn(failed);
        String list = get("/transactions").body();
        assertThat(list).contains(StaleSign.SIGN).contains("Corner Grocery").containsOnlyOnce("class=\"source-line\"");
        assertThat(list.indexOf("class=\"source-line\"")).as("out of date: the age stands above the list").isLessThan(list.indexOf("<table"));
        assertThat(get("/").body()).as("the Needs you card names the stale source and links to its settings (issue #379)")
                .contains("id=\"stale-private-expenses\"").contains("The private-expenses source is out of date.").contains("href=\"/settings/sources#private-expenses\"")
                .doesNotContain("leaky-secret");

        SOURCE.answer("{\"contract_version\": 1, \"as_of\": \"" + Instant.now() + "\", \"currency\": \"EUR\", \"expenses\": ["
                + "{\"id\": \"a\", \"booking_date\": \"" + DAY_ONE + "\", \"amount_cents\": 12.5}]}");
        assertThat(press("test")).contains("failed: an amount was not a whole number of cents").contains("(field amount_cents)");

        assertThat(get("/settings/sources?privateExpenses=busy").body()).contains("A fetch is already running.");
        assertThat(get("/settings/sources?privateExpenses=%3Cscript%3E").body()).doesNotContain("<script>");
        assertThat(post("/settings/private-expenses/confirm").statusCode()).as("nothing is held back, so nothing is asked").isEqualTo(302);
    }

    @Test
    @Order(8)
    void syncNowStartsAFetchWithoutWaitingForIt() throws Exception {
        SOURCE.answerExpenses(Instant.now().minusSeconds(60), expense("exp-1", DAY_ONE, 1234, "Corner Grocery"));
        int before = SOURCE.requests().size();

        HttpResponse<String> syncNow = post("/sync");

        assertThat(syncNow.statusCode()).isEqualTo(302);
        for (int i = 0; i < 100 && SOURCE.requests().size() == before; i++) {
            Thread.sleep(50);
        }
        assertThat(SOURCE.requests()).hasSize(before + 1);
        assertThat(SOURCE.requests().getLast().query()).isEqualTo("from=" + LocalDate.now().minusDays(90));
    }

    @Test
    @Order(9)
    void theBackupHoldsTheExpensesButNeverTheToken() throws Exception {
        Path zipFile = DATA.resolveSibling(DATA.getFileName() + "-backup.zip");
        HttpResponse<Path> backup = CLIENT.send(
                HttpRequest.newBuilder(uri("/settings/backup/download")).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofFile(zipFile));
        assertThat(backup.statusCode()).isEqualTo(200);
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(zipFile.toFile())) {
            for (java.util.zip.ZipEntry entry : zip.stream().toList()) {
                String content = new String(zip.getInputStream(entry).readAllBytes(), StandardCharsets.ISO_8859_1);
                assertThat(content).doesNotContain(TOKEN);
                if (entry.getName().equals("finances.db")) {
                    assertThat(content).contains("private_expenses_fetch").contains("Corner Grocery");
                }
            }
        }
        Files.delete(zipFile);
    }

    @Test
    @Order(10)
    void theAccountOfTheSourceCanBeRenamedAndOnlyItsNameChanges() throws Exception {
        long id = bookkeepingAccountId();

        // Rename is the one thing on Settings of this account (issue #755); the overview no longer carries the button.
        assertThat(get("/accounts/" + id + "/setup").body()).contains("Rename").contains("/accounts/" + id + "/rename");
        assertThat(get("/accounts/" + id).body()).doesNotContain("/accounts/" + id + "/rename");
        String form = get("/accounts/" + id + "/rename").body();
        assertThat(form).contains("Rename account").contains("name=\"name\"").doesNotContain("name=\"scope\"").doesNotContain("name=\"iban\"");

        assertThat(form).doesNotContain("aria-invalid").doesNotContain("field-error");
        HttpResponse<String> empty = post("/accounts/" + id + "/rename", "name=+++");
        assertThat(empty.statusCode()).isEqualTo(400);
        FieldErrorsPagesTest.assertNamesField(empty, "name");
        assertThat(empty.body()).contains("aria-describedby=\"name-hint name-error\"");
        FieldErrorsPagesTest.assertNamesField(post("/accounts/" + id + "/rename", "name=" + "x".repeat(101)), "name");
        HttpResponse<String> saved = post("/accounts/" + id + "/rename", "name=Company+card+purchases&scope=business&archived=1");
        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(location(saved)).isEqualTo("/accounts/" + id);

        assertThat(jdbc.sql("select name || '/' || scope || '/' || archived || '/' || source from account where id = ?").param(id).query(String.class).single())
                .isEqualTo("Company card purchases/private/0/bookkeeping");
        assertThat(get("/accounts/" + id).body()).contains("Company card purchases").contains("Corner Grocery");
        assertThat(get("/transactions").body()).contains("Company card purchases");
        assertThat(post("/accounts/" + id, "name=Renamed&scope=business&kind=current&iban=").statusCode()).as("the edit form stays refused").isEqualTo(400);
        assertThat(get("/accounts/" + id + "/edit").statusCode()).isEqualTo(302);
        long everyday = jdbc.sql("select id from account where source <> 'bookkeeping' order by id limit 1").query(Long.class).optional().orElse(-1L);
        if (everyday > 0) {
            assertThat(location(get("/accounts/" + everyday + "/rename"))).isEqualTo("/accounts/" + everyday + "/edit");
        }
        post("/accounts/" + id + "/rename", "name=" + URLEncoder.encode(AccountService.BOOKKEEPING_ACCOUNT_NAME, StandardCharsets.UTF_8));
    }
}
