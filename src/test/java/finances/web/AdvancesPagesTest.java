package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import finances.LogCapture;
import finances.accounts.AccountService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.categories.CategoryService;
import finances.categories.SplitParts;
import finances.money.Money;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The Advances page and the form that links the money that came back, through the real application on a temporary data folder (issue #156): the
 * list with its total and age, a partly repaid advance, the repaid ones folded away, linking and unlinking, and what each refusal says. Fictional
 * data only; dates are built from today, so the test holds on any day.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdvancesPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-advances");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void removeDataFolder() throws IOException {
        try (Stream<Path> paths = Files.walk(DATA)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    AccountService accounts;

    @Autowired
    Clock clock;

    @Autowired
    TransactionService transactions;

    @Autowired
    CategoryService categories;

    private long account;
    private int references;

    @BeforeEach
    void emptyDatabase() {
        jdbc.sql("update review_inbox_start set start_date = '2000-01-01' where id = 1").update(); // fixed booking dates (issue #309)
        for (String table : new String[] {"advance_settlement", "advance_write_off", "split_advance", "income_choice", "income_expected", "income_source", "budget",
                "transaction_split_part", "transaction_split", "transaction_category", "transactions", "balance", "account"}) {
            jdbc.sql("delete from " + table).update();
        }
        account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001").id();
        // A fresh balance, so the account is not stale unless a test says so.
        accounts.addBalance(account, Money.eur(100000), LocalDate.now(clock));
    }

    // ----- helpers

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String... pairs) throws Exception {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < pairs.length; i += 2) {
            body.append(body.isEmpty() ? "" : "&").append(URLEncoder.encode(pairs[i], StandardCharsets.UTF_8)).append('=')
                    .append(URLEncoder.encode(pairs[i + 1], StandardCharsets.UTF_8));
        }
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    private long category(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    private long book(long inAccount, LocalDate day, long cents, String counterparty, String iban) {
        String reference = "ADV-" + (++references);
        transactions.deliver(inAccount, Source.CSV, List.of(new DeliveredTransaction(day, null, cents, "EUR", counterparty, iban, "Fictional payment",
                TransactionStatus.BOOKED, reference, "raw " + reference)));
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    /** The -90.00 dinner of two days ago: Eating out 30.00, Robin Example 30.00 ("cake") and Alex Sample 30.00. Returns the dinner's id. */
    private long dinner() {
        long id = book(account, today().minusDays(2), -9000, "Corner Grocery", "NL10SHOP0000000101");
        categories.setSplit(id, List.of(new SplitParts.Row(String.valueOf(category("Eating out")), "", "30.00", ""),
                new SplitParts.Row("", "Robin Example", "30.00", "the cake"), new SplitParts.Row("", "Alex Sample", "", "")));
        return id;
    }

    private long advanceOf(long dinner, int position) {
        return categories.split(dinner).orElseThrow().advances().get(position - 1).id();
    }

    private long paidBack(long cents) {
        return book(account, today(), cents, "Robin Example", "NL80SHOP0000000102");
    }

    private HttpResponse<String> link(long back, long advance, String amount) throws Exception {
        return post("/transactions/" + back + "/payback", "advance", String.valueOf(advance), "amount", amount);
    }

    // ----- the page

    @Test
    void withNoAdvancesThePageSaysSoAndShowsZeroOwedWithItsAge() throws Exception {
        HttpResponse<String> response = get("/advances");
        String page = response.body();

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(page).contains("<h1>Advances</h1>").contains("Owed to you").contains("€0.00").contains("Nobody owes you anything")
                .doesNotContain("advances-table").doesNotContain("id=\"repaid\"");
        assertThat(page).contains("href=\"/advances\" aria-current=\"page\"").containsPattern("aria-current=\"true\"[^>]*>Plan</span>");
    }

    @Test
    void theOpenAdvancesAreListedWithWhoWhatForSinceAndTheRestAndTheTotalLeadsWithItsAge() throws Exception {
        long dinner = dinner();

        String page = get("/advances").body();

        assertThat(page).contains("Owed to you").contains(">€60.00<").contains("class=\"advances-table\"")
                .contains("Robin Example").contains("Alex Sample").contains(today().minusDays(2).toString());
        assertThat(page).as("what for is the part's note, else the counterparty, and links to the transaction")
                .contains(">the cake</a>").contains(">Corner Grocery</a>").contains("href=\"/transactions/" + dinner + "\"");
        assertThat(page).as("the age of what it rests on").contains("Read from transactions").contains("only as current as the latest delivery");
        assertThat(page.indexOf("Owed to you")).as("the total comes first").isLessThan(page.indexOf("advances-table"));
        assertThat(page).doesNotContain(" of €30.00").doesNotContain("id=\"repaid\"").doesNotContain("Nobody owes you anything");
        assertThat(page.indexOf("Robin Example")).as("oldest first, in the order of the split").isLessThan(page.indexOf("Alex Sample"));
        assertThat(page).as("a help mark holds the intro").contains("<details class=\"help\">").contains("This pays back an advance");
    }

    @Test
    void aPartlyRepaidAdvanceStaysWithTheRestAndOfTheWholeAndAFullyRepaidOneMovesToTheFoldedList() throws Exception {
        long dinner = dinner();
        long robin = advanceOf(dinner, 1);

        assertThat(link(paidBack(2000), robin, "20.00").statusCode()).isEqualTo(302);
        String partly = get("/advances").body();

        assertThat(partly).contains(">€40.00<").contains("of €30.00").contains(">€10.00<").contains("Robin Example").doesNotContain("id=\"repaid\"");

        assertThat(link(paidBack(1000), robin, "10.00").statusCode()).isEqualTo(302);
        String repaid = get("/advances").body();

        assertThat(repaid).contains(">€30.00<").contains("<details id=\"repaid\"").contains("Paid back in full (1)");
        String open = repaid.substring(repaid.indexOf("id=\"open\""), repaid.indexOf("<details id=\"repaid\""));
        assertThat(open).contains("Alex Sample").doesNotContain("Robin Example");
        assertThat(repaid.substring(repaid.indexOf("<details id=\"repaid\""))).contains("Robin Example");
    }

    @Test
    void anAdvanceWhoseTransactionIsATransferIsNotListed() throws Exception {
        long dinner = dinner();
        jdbc.sql("update transactions set is_transfer = 1 where id = ?").param(dinner).update();

        String page = get("/advances").body();

        assertThat(page).contains("Nobody owes you anything").doesNotContain("Robin Example").contains("€0.00");
    }

    // ----- linking

    @Test
    void theRepaymentFormListsTheOpenAdvancesAndSavingLinksUnlinkingRestoresAndTheRowIsNoIncome() throws Exception {
        long dinner = dinner();
        long robin = advanceOf(dinner, 1);
        long back = paidBack(3000);
        assertThat(get("/income").body()).as("an unlinked payment is other income").contains("Robin Example");

        String form = get("/transactions/" + back + "/payback").body();
        assertThat(form).contains("This pays back an advance").contains("action=\"/transactions/" + back + "/payback\"")
                .contains("name=\"advance\" value=\"" + robin + "\"").contains("name=\"advance\" value=\"" + advanceOf(dinner, 2) + "\"")
                .contains("Paid back for Robin Example").contains("still owed €30.00").contains("can be at most €30.00")
                .satisfies(PageAssertions.ONLY_THE_APP_SCRIPT).doesNotContain("style=\"");
        assertThat(get("/transactions/" + back).body()).contains("This pays back an advance").contains("/transactions/" + back + "/payback");

        HttpResponse<String> saved = link(back, robin, "30.00");

        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(saved.headers().firstValue("Location").orElse("")).endsWith("/transactions/" + back + "#payback");
        String row = get("/transactions/" + back).body();
        assertThat(row).contains("Pays back").contains("Robin Example").contains("€30.00").contains("Edit").contains("Unlink")
                .contains("action=\"/transactions/" + back + "/payback/remove\"").contains("not income and not a refund");
        assertThat(row).as("a repayment cannot be split").doesNotContain("Split this transaction");
        String afterLink = get("/advances").body();
        assertThat(afterLink).contains(">€30.00<").contains("Paid back in full (1)");
        assertThat(afterLink.substring(afterLink.indexOf("id=\"open\""), afterLink.indexOf("<details id=\"repaid\""))).doesNotContain("Robin Example");
        assertThat(get("/income").body()).as("no income, not even other income").doesNotContain("Robin Example");
        assertThat(get("/transactions/" + dinner).body()).contains("Paid back").contains("Advanced for Alex Sample");

        HttpResponse<String> edit = get("/transactions/" + back + "/payback");
        assertThat(edit.body()).contains("value=\"30.00\"");

        HttpResponse<String> unlinked = post("/transactions/" + back + "/payback/remove");

        assertThat(unlinked.statusCode()).isEqualTo(302);
        assertThat(get("/advances").body()).contains(">€60.00<").contains("Robin Example");
        assertThat(get("/income").body()).contains("Robin Example");
        assertThat(get("/transactions/" + back).body()).doesNotContain("Unlink").contains("This pays back an advance");
        assertThat(post("/transactions/999999/payback/remove").statusCode()).isEqualTo(404);
    }

    @Test
    void oneRepaymentCanBeSharedOverSeveralAdvances() throws Exception {
        long dinner = dinner();
        long back = paidBack(6000);

        HttpResponse<String> saved = post("/transactions/" + back + "/payback", "advance", String.valueOf(advanceOf(dinner, 1)), "amount", "30.00",
                "advance", String.valueOf(advanceOf(dinner, 2)), "amount", "30.00");

        assertThat(saved.statusCode()).isEqualTo(302);
        String page = get("/advances").body();
        assertThat(page).contains("Nobody owes you anything").contains("Paid back in full (2)");
    }

    @Test
    void aSumOverTheMoneyShowsTheDifferenceKeepsWhatWasTypedAndStoresNothing() throws Exception {
        long dinner = dinner();
        long back = paidBack(5000);

        HttpResponse<String> over = post("/transactions/" + back + "/payback", "advance", String.valueOf(advanceOf(dinner, 1)), "amount", "30.00",
                "advance", String.valueOf(advanceOf(dinner, 2)), "amount", "30.00");
        assertThat(over.statusCode()).isEqualTo(200);
        assertThat(over.body()).contains("role=\"alert\"").contains("€10.00 more than this money").contains("value=\"30.00\"").contains("Nothing was saved");
        assertThat(jdbc.sql("select count(*) from advance_settlement").query(Long.class).single()).isZero();
        assertThat(link(paidBack(3100), advanceOf(dinner, 1), "31.00").body()).contains("more than what is still owed");
        assertThat(link(back, advanceOf(dinner, 1), "").body()).contains("Fill in an amount");
        assertThat(link(back, advanceOf(dinner, 1), "-5.00").body()).contains("no minus sign");
        assertThat(link(back, 987654, "50.00").body()).contains("not open any more");
    }

    @Test
    void aRowThatCannotBeARepaymentShowsWhyAndNoFormAndSavingIsRefused() throws Exception {
        long dinner = dinner();
        long robin = advanceOf(dinner, 1);
        accounts.addManual("Rainy day", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        long ownAccount = book(account, today(), 3000, "Sam Voorbeeld", "NL24XMPL0000000002");
        long outgoing = book(account, today(), -3000, "Corner Grocery", "NL10SHOP0000000101");

        String own = get("/transactions/" + ownAccount + "/payback").body();
        assertThat(own).contains("came from one of your own accounts").doesNotContain("name=\"amount\"");
        assertThat(link(ownAccount, robin, "30.00").body()).contains("came from one of your own accounts");
        assertThat(get("/transactions/" + outgoing + "/payback").body()).contains("Only booked incoming money");
        assertThat(link(outgoing, robin, "30.00").body()).contains("Only booked incoming money");
        assertThat(get("/transactions/" + ownAccount).body()).as("no offer to link a transfer-like row").doesNotContain("This pays back an advance");
        assertThat(get("/transactions/" + outgoing).body()).doesNotContain("This pays back an advance");
        assertThat(get("/transactions/999999/payback").statusCode()).isEqualTo(404);
        assertThat(post("/transactions/999999/payback", "advance", "1", "amount", "1.00").statusCode()).isEqualTo(404);
        assertThat(jdbc.sql("select count(*) from advance_settlement").query(Long.class).single()).isZero();
    }

    @Test
    void aRowWithAnIncomeLinkOrASplitIsRefusedAndTheOfferIsNotShown() throws Exception {
        long dinner = dinner();
        long robin = advanceOf(dinner, 1);
        long linkedIncome = paidBack(3000);
        jdbc.sql("insert into income_choice (transaction_id, source_id, month, chosen_at) values (?, null, null, '2026-11-01T10:00:00Z')")
                .param(linkedIncome).update();
        long split = paidBack(3000);
        categories.setSplit(split, List.of(new SplitParts.Row(String.valueOf(category("Eating out")), "10.00", ""),
                new SplitParts.Row(String.valueOf(category("Shopping")), "", "")));

        assertThat(link(linkedIncome, robin, "30.00").body()).contains("linked on the Income page");
        assertThat(link(split, robin, "30.00").body()).contains("This transaction is split");
        assertThat(get("/transactions/" + linkedIncome).body()).doesNotContain("This pays back an advance");
        assertThat(get("/transactions/" + split).body()).doesNotContain("This pays back an advance");
    }

    // ----- a repayment larger than what it pays back (issue #518)

    @Test
    void aLargerRepaymentLinksShowsWhatIsLeftOverAndThatRestIsOtherIncome() throws Exception {
        long dinner = dinner();
        long robin = advanceOf(dinner, 1);
        long back = paidBack(5000);

        HttpResponse<String> saved = link(back, robin, "30.00");

        assertThat(saved.statusCode()).isEqualTo(302);
        String row = get("/transactions/" + back).body();
        assertThat(row).contains("Pays back").contains("not income and not a refund").contains("id=\"payback-leftover\"").contains("Left over: €20.00")
                .contains("counts as it would without the link");
        assertThat(get("/income").body()).as("the rest is other income").contains("Robin Example").contains("€20.00");
        assertThat(get("/income").body()).doesNotContain("€50.00");
        assertThat(get("/advances").body()).contains("Alex Sample").contains("Paid back in full (1)");
        assertThat(get("/transactions/" + back + "/payback").body()).contains("value=\"30.00\"").contains("can be at most €50.00");

        assertThat(post("/transactions/" + back + "/payback/remove").statusCode()).isEqualTo(302);
        assertThat(get("/transactions/" + back).body()).doesNotContain("payback-leftover");
    }

    @Test
    void aFullyLinkedRepaymentShowsNoLeftOver() throws Exception {
        long dinner = dinner();
        long back = paidBack(3000);

        link(back, advanceOf(dinner, 1), "30.00");

        assertThat(get("/transactions/" + back).body()).contains("Pays back").doesNotContain("payback-leftover");
    }

    // ----- writing off (issue #517)

    @Test
    void anOpenAdvanceOffersAWriteOffFormThatCountsItAsSpendingAndTheWrittenOffListHasAnUndo() throws Exception {
        long dinner = dinner();
        long robin = advanceOf(dinner, 1);
        long shopping = category("Shopping");
        assertThat(get("/advances").body()).contains("href=\"/advances/" + robin + "/write-off\"");

        String form = get("/advances/" + robin + "/write-off").body();
        assertThat(form).contains("Write off an advance").contains("action=\"/advances/" + robin + "/write-off\"").contains("Robin Example")
                .contains("value=\"" + shopping + "\"").contains("Shopping").contains("counts as your spending in " + today().minusDays(2).toString().substring(0, 7))
                .satisfies(PageAssertions.ONLY_THE_APP_SCRIPT).doesNotContain("style=\"");

        HttpResponse<String> saved = post("/advances/" + robin + "/write-off", "category", String.valueOf(shopping));

        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(saved.headers().firstValue("Location").orElse("")).endsWith("/advances#written-off");
        String page = get("/advances").body();
        assertThat(page).contains(">€30.00<").contains("<details id=\"written-off\"").contains("Written off (1)").contains("in Shopping")
                .contains("action=\"/advances/" + robin + "/write-off/remove\"").contains("Take back");
        String open = page.substring(page.indexOf("id=\"open\""), page.indexOf("<details id=\"written-off\""));
        assertThat(open).contains("Alex Sample").doesNotContain("Robin Example");
        assertThat(page).as("not in the paid back list").doesNotContain("id=\"repaid\"");
        assertThat(get("/transactions/" + dinner).body()).contains("Written off: not owed any more, counted as your spending");

        assertThat(get("/advances/" + robin + "/write-off").statusCode()).as("not open any more").isEqualTo(404);
        assertThat(post("/advances/" + robin + "/write-off", "category", String.valueOf(shopping)).statusCode()).isEqualTo(404);
        assertThat(link(paidBack(3000), robin, "30.00").body()).contains("is written off").contains("Nothing was saved");

        assertThat(post("/advances/" + robin + "/write-off/remove").statusCode()).isEqualTo(302);
        assertThat(get("/advances").body()).contains(">€60.00<").doesNotContain("id=\"written-off\"");
        assertThat(post("/advances/987654/write-off/remove").statusCode()).as("nothing to take back is not an error").isEqualTo(302);
    }

    @Test
    void aWriteOffWithoutAUsableCategoryShowsTheFormAgainAndSavesNothing() throws Exception {
        long dinner = dinner();
        long robin = advanceOf(dinner, 1);
        long archived = categories.add("Old things", null).id();
        categories.archive(archived);

        HttpResponse<String> none = post("/advances/" + robin + "/write-off");
        HttpResponse<String> old = post("/advances/" + robin + "/write-off", "category", String.valueOf(archived));

        assertThat(none.statusCode()).isEqualTo(200);
        assertThat(none.body()).contains("role=\"alert\"").contains("Choose a category that is not archived").contains("Nothing was saved");
        assertThat(old.body()).contains("Choose a category that is not archived").doesNotContain("Old things");
        assertThat(jdbc.sql("select count(*) from advance_write_off").query(Long.class).single()).isZero();
    }

    @Test
    void theSplitOfAWrittenOffAdvanceCannotBeRemovedAndSaysWhy() throws Exception {
        long dinner = dinner();
        long robin = advanceOf(dinner, 1);
        post("/advances/" + robin + "/write-off", "category", String.valueOf(category("Shopping")));

        String page = post("/transactions/" + dinner + "/split/remove").body();

        assertThat(page).contains("An advance of this transaction is written off").contains("Nothing was saved");
        assertThat(categories.split(dinner)).isPresent();
    }

    // ----- totals per person (issue #520)

    @Test
    void thePageShowsWhatEachPersonStillOwesLargestFirstAndLeavesOutSomeoneWhoPaidBackInFull() throws Exception {
        long dinner = dinner(); // Robin Example 30.00 and Alex Sample 30.00
        long second = book(account, today().minusDays(1), -4000, "Corner Grocery", "NL10SHOP0000000101");
        categories.setSplit(second, List.of(new SplitParts.Row("", "robin example", "25.00", ""), new SplitParts.Row("", "Alex Sample", "", "")));
        assertThat(link(paidBack(3000), advanceOf(dinner, 2), "30.00").statusCode()).isEqualTo(302);

        String page = get("/advances").body();

        assertThat(page).contains("id=\"persons\"").contains("Per person");
        String persons = page.substring(page.indexOf("id=\"persons\""), page.indexOf("id=\"open\""));
        assertThat(persons).contains("Robin Example").contains("2 advances").contains("€55.00").contains("Alex Sample").contains("1 advance")
                .contains("€15.00").doesNotContain("robin example");
        assertThat(persons.indexOf("Robin Example")).as("the largest first").isLessThan(persons.indexOf("Alex Sample"));
        assertThat(page).as("the total is the sum of the persons").contains(">€70.00<");
        assertThat(get("/advances").body().indexOf("id=\"owed\"")).as("the total still comes first").isLessThan(page.indexOf("id=\"persons\""));
    }

    @Test
    void withNothingOwedThereIsNoPerPersonSection() throws Exception {
        assertThat(get("/advances").body()).doesNotContain("id=\"persons\"").doesNotContain("Per person");
    }

    // ----- linking from an advance (issue #519)

    @Test
    void eachOpenAdvanceOffersALinkAndItsPageListsTheRowsThatCouldHavePaidItAndPickingOpensTheFormWithItFilledIn() throws Exception {
        long dinner = dinner();
        long robin = advanceOf(dinner, 1);
        long back = paidBack(2000);
        long other = book(account, today(), 4500, "Example Client BV", "NL53SHOP0000000103");

        assertThat(get("/advances").body()).contains("href=\"/advances/" + robin + "/payback\"").contains("Link money that came back")
                .contains("href=\"/advances/" + advanceOf(dinner, 2) + "/payback\"");

        HttpResponse<String> pick = get("/advances/" + robin + "/payback");
        String page = pick.body();
        assertThat(pick.statusCode()).isEqualTo(200);
        assertThat(page).contains("Robin Example").contains("the cake").contains("Still owed €30.00").contains("€20.00").contains("€45.00")
                .contains("href=\"/transactions/" + back + "/payback?advance=" + robin + "\"")
                .contains("href=\"/transactions/" + other + "/payback?advance=" + robin + "\"")
                .satisfies(PageAssertions.ONLY_THE_APP_SCRIPT).doesNotContain("style=\"");

        String form = get("/transactions/" + back + "/payback?advance=" + robin).body();
        assertThat(form).as("20.00 came in and 30.00 is open: the smaller is filled in").contains("value=\"20.00\"");
        assertThat(get("/transactions/" + back + "/payback").body()).as("without the advance nothing is filled in").doesNotContain("value=\"20.00\"");
        assertThat(get("/transactions/" + other + "/payback?advance=" + robin).body()).as("more came in than is open: the open rest is filled in")
                .contains("value=\"30.00\"");
        assertThat(get("/transactions/" + back + "/payback?advance=abc").statusCode()).as("not a number").isEqualTo(400);
        assertThat(get("/transactions/" + back + "/payback?advance=987654").body()).as("an unknown advance fills in nothing").doesNotContain("value=\"20.00\"");
    }

    @Test
    void theListOfAnAdvanceSaysSoWhenNothingCouldHavePaidItAndAClosedOrUnknownAdvanceIsNotFound() throws Exception {
        long dinner = dinner();
        long robin = advanceOf(dinner, 1);

        assertThat(get("/advances/" + robin + "/payback").body()).contains("id=\"no-candidates\"").contains("No incoming transaction can pay this advance back");
        assertThat(link(paidBack(3000), robin, "30.00").statusCode()).isEqualTo(302);

        assertThat(get("/advances/" + robin + "/payback").statusCode()).as("nothing is owed on it any more").isEqualTo(404);
        assertThat(get("/advances/987654/payback").statusCode()).isEqualTo(404);
    }

    // ----- layout and log

    @Test
    void theAdvancePagesAreForAPhoneWithNoStyleAttributeAndOnlyTheLocalScript() throws Exception {
        long dinner = dinner();
        long back = paidBack(3000);
        link(back, advanceOf(dinner, 1), "10.00");
        link(paidBack(2000), advanceOf(dinner, 1), "20.00");

        for (String path : new String[] {"/advances", "/advances/" + advanceOf(dinner, 2) + "/payback", "/advances/" + advanceOf(dinner, 2) + "/write-off", "/transactions/" + back + "/payback", "/transactions/" + back, "/transactions/" + dinner + "/split"}) {
            String page = get(path).body();
            assertThat(page).as(path).contains("name=\"viewport\"").doesNotContain("style=\"").doesNotContain("http://").doesNotContain("https://")
                    .satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
        }
        String css = Files.readString(Path.of("src/main/resources/static/app.css"));
        assertThat(css).contains(".advances-table { display: block; width: 100%;").contains("@media (min-width: 64rem)")
                .contains(".advances-table td a { display: inline-flex; align-items: center; min-height: var(--tap); }");
    }

    @Test
    void nothingTheseCallsLogHoldsANameAnAmountOrAnIban() throws Exception {
        long dinner = dinner();
        long back = paidBack(3000);
        LogCapture log = LogCapture.open();
        try (log) {
            get("/advances");
            link(back, advanceOf(dinner, 1), "30.00");
            link(back, advanceOf(dinner, 1), "31.00");
            get("/transactions/" + back);
            post("/transactions/" + back + "/payback/remove");
            get("/advances");
        }

        String everything = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(everything).contains("Linked money paid back to 1 advances").contains("Unlinked money paid back")
                .doesNotContain("Robin Example", "Alex Sample", "the cake", "Corner Grocery", "30.00", "3000", "9000", "NL80SHOP0000000102", "NL10SHOP0000000101");
    }
}
