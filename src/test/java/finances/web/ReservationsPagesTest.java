package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import finances.LogCapture;
import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.Kind;
import finances.accounts.ReservationService;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.money.Money;
import finances.money.Reserving;
import finances.testing.ShownDates;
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
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The reservations pages through the real application on a temporary data folder (issue #20): the owner's journey from "no
 * reservations" to a headline that is lowered by them, and back. No after-tax source is configured here, so the business side
 * is the state without a business number. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ReservationsPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-reservations");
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
    ReservationService reservations;

    @Autowired
    TransactionService transactions;

    @Autowired
    Clock clock;

    @Autowired
    ApplicationContext context;

    @BeforeEach
    void emptyDatabase() {
        jdbc.sql("update appearance set menu_pages = 'all'").update(); // every page has its link and its line on Today (issue #846)
        for (String table : new String[] {"reservation", "after_tax_reserved", "after_tax_value", "after_tax_fetch", "sync_run",
                "bank_account", "bank_consent", "transactions", "balance", "account"}) {
            jdbc.sql("delete from " + table).update();
        }
    }

    // ----- helpers

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, Map<String, String> form, String... headers) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body));
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    private static Map<String, String> form(String name, String scope, String amount, String due, String yearly, String reserved) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("name", name);
        form.put("scope", scope);
        form.put("amount", amount);
        form.put("due", due);
        if (yearly != null) {
            form.put("yearly", yearly);
        }
        if (reserved != null) {
            form.put("reserved", reserved);
        }
        return form;
    }

    private void everydayAccount(long cents) {
        long id = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        accounts.addBalance(id, Money.eur(cents), today());
    }

    private long idOf(String name) {
        return jdbc.sql("select id from reservation where name = ?").param(name).query(Long.class).single();
    }

    private static String headlineAmount(String page, String title) {
        int at = page.indexOf(">" + title + "<");
        assertThat(at).as("a headline titled " + title).isGreaterThanOrEqualTo(0);
        Matcher amount = Pattern.compile("<p class=\"headline-(?:amount|number)[^\"]*\">\\s*(?:<a[^>]*>)?(-?€[\\d,.]+)<", Pattern.DOTALL).matcher(page.substring(at));
        assertThat(amount.find()).isTrue();
        return amount.group(1);
    }

    // ----- the journey

    private static final DateTimeFormatter LONG_DATE = DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.ENGLISH);

    /** The date as a sentence shows it: {@code 5 January 2027}. */
    private static String longDate(LocalDate date) {
        return date.format(LONG_DATE);
    }

    @Test
    void theOwnerCreatesEditsSetsReservedClosesReopensAndRemovesThroughThePages() throws Exception {
        assertThat(get("/reservations").body()).contains("No reservations yet");
        assertThat(get("/reservations/new").statusCode()).isEqualTo(200);

        String due = today().plusDays(100).toString();
        HttpResponse<String> created = post("/reservations", form("Example Insurance premium", "private", "1.200,00", due, "yes", "200,00"));
        assertThat(created.statusCode()).isEqualTo(302);
        assertThat(created.headers().firstValue("Location").orElseThrow()).endsWith("/reservations");
        long id = idOf("Example Insurance premium");

        String page = get("/reservations").body();
        assertThat(page).contains("Example Insurance premium").contains("€200.00").contains("€1,200.00").contains("Repeats every year")
                .contains("per month").contains("Due " + longDate(today().plusDays(100)));
        assertThat(page).as("open and not overdue").doesNotContain("Overdue");

        // The edit form is filled in; changing the amount keeps what is reserved.
        String edit = get("/reservations/" + id + "/edit").body();
        assertThat(edit).contains("value=\"Example Insurance premium\"").contains("1200.00");
        assertThat(post("/reservations/" + id, form("Example Insurance premium", "private", "2400.00", due, "yes", null)).statusCode()).isEqualTo(302);
        assertThat(get("/reservations").body()).contains("€2,400.00").contains("Reserved €200.00 of €2,400.00");

        // Set what is reserved by hand.
        assertThat(post("/reservations/" + id + "/reserved", Map.of("reserved", "500.00")).statusCode()).isEqualTo(302);
        assertThat(get("/reservations").body()).contains("Reserved €500.00 of €2,400.00");
        HttpResponse<String> tooMuch = post("/reservations/" + id + "/reserved", Map.of("reserved", "2400.01"));
        assertThat(tooMuch.statusCode()).isEqualTo(400);
        assertThat(tooMuch.body()).contains("What is reserved must be from zero up to the amount needed.");

        // Close: a yearly one starts next year's round, and the closed one is listed under Closed.
        assertThat(post("/reservations/" + id + "/close", Map.of()).statusCode()).isEqualTo(302);
        page = get("/reservations").body();
        assertThat(page).contains("Closed").contains("Reopen");
        assertThat(page.split("Example Insurance premium", -1)).as("the closed one and the next round").hasSize(3);
        assertThat(page).contains("Due " + longDate(today().plusDays(100).plusYears(1)));

        // Reopen: the untouched next round goes again.
        assertThat(post("/reservations/" + id + "/reopen", Map.of()).statusCode()).isEqualTo(302);
        page = get("/reservations").body();
        assertThat(page.split("Example Insurance premium", -1)).hasSize(2);
        assertThat(page).doesNotContain("Reopen");

        // Remove.
        assertThat(post("/reservations/" + id + "/remove", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/reservations").body()).contains("No reservations yet");
        assertThat(get("/reservations/" + id + "/edit").statusCode()).isEqualTo(404);
        assertThat(post("/reservations/" + id + "/close", Map.of()).statusCode()).isEqualTo(404);
    }

    @Test
    void aRefusedFormIsShownAgainFilledInWithTheReason() throws Exception {
        HttpResponse<String> response = post("/reservations", form("   ", "private", "10,00", today().plusDays(5).toString(), null, null));
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("Enter a name.").contains("value=\"10,00\"");

        assertThat(post("/reservations", form("A", "private", "0", today().plusDays(5).toString(), null, null)).body())
                .contains("The amount must be more than zero.");
        assertThat(post("/reservations", form("A", "private", "abc", today().plusDays(5).toString(), null, null)).statusCode()).isEqualTo(400);
        assertThat(post("/reservations", form("A", "private", "5,00", today().minusDays(1).toString(), null, null)).body())
                .contains("The due date cannot be before today.");
        assertThat(post("/reservations", form("A", "private", "5,00", "", null, null)).body()).contains("Enter a due date.");
        assertThat(post("/reservations", form("A", "private", "5,00", "soon", null, null)).body()).contains("This is not a date.");
        assertThat(post("/reservations", form("A", "elsewhere", "5,00", today().plusDays(5).toString(), null, null)).statusCode()).isEqualTo(400);
        assertThat(get("/reservations").body()).contains("No reservations yet");
    }

    @Test
    void aPostFromAnotherOriginIsRefusedAndChangesNothing() throws Exception {
        HttpResponse<String> response = post("/reservations", form("Example Insurance premium", "private", "10,00",
                today().plusDays(5).toString(), null, null), "Origin", "https://evil.example.com");
        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(get("/reservations").body()).contains("No reservations yet");

        long id = reservations.create("Example Insurance premium", Scope.PRIVATE, Money.eur(1_000), today().plusDays(5), false, null).id();
        assertThat(post("/reservations/" + id + "/remove", Map.of(), "Origin", "https://evil.example.com").statusCode()).isEqualTo(403);
        assertThat(post("/reservations/" + id + "/close", Map.of(), "Sec-Fetch-Site", "cross-site").statusCode()).isEqualTo(403);
        assertThat(reservations.get(id).isOpen()).isTrue();
    }

    @Test
    void theBuildUpPagesListTheReservationsAndTheirSum() throws Exception {
        everydayAccount(123_456);
        assertThat(get("/build-up/private").body()).contains("No open reservations.");

        reservations.create("Example Insurance premium", Scope.PRIVATE, Money.eur(100_000), today().plusDays(30), false, Money.eur(30_000));
        reservations.create("Example Landlord deposit", Scope.PRIVATE, Money.eur(50_000), today().plusDays(60), false, Money.eur(5_000));

        String build = get("/build-up/private").body();
        assertThat(build).contains("Example Insurance premium").contains("−€300.00").contains("Example Landlord deposit").contains("−€50.00")
                .contains("Reserved in total: €350.00").contains("href=\"/reservations\"");
        assertThat(build).doesNotContain("No open reservations.");
        assertThat(headlineAmount(get("/").body(), "Private free to spend")).isEqualTo("€884.56");
        // Each reservation lowers its own scope only: the business page has no source here, so nothing to list.
        assertThat(get("/build-up/business").body()).doesNotContain("Example Insurance premium");
    }

    @Test
    void theOverviewShowsTheReservedTotalAndTheNextOnesDuePerScopeWithOverdueFlagged() throws Exception {
        everydayAccount(123_456);
        assertThat(get("/").body()).doesNotContain("Reserved:");

        long late = reservations.create("Example Insurance premium", Scope.PRIVATE, Money.eur(100_000), today().plusDays(30), false, Money.eur(10_000)).id();
        reservations.create("Example Gym year", Scope.PRIVATE, Money.eur(20_000), today().plusDays(60), false, Money.eur(2_000));
        reservations.create("Example Telecom bundle", Scope.PRIVATE, Money.eur(30_000), today().plusDays(90), false, null);
        reservations.create("Example Energy deposit", Scope.PRIVATE, Money.eur(40_000), today().plusDays(120), false, null);
        reservations.create("Example Client BV retainer", Scope.BUSINESS, Money.eur(70_000), today().plusDays(10), false, Money.eur(7_000));

        String overview = get("/").body();
        assertThat(overview).contains("Reserved: €120.00").contains("Reserved: €70.00");
        assertThat(overview).contains("Example Insurance premium").contains("Example Gym year").contains("Example Telecom bundle");
        assertThat(overview).as("only the next three per scope").doesNotContain("Example Energy deposit");
        assertThat(overview).as("nothing overdue yet").doesNotContain("Overdue");

        // The insurance is now past its due date: fully reserved, flagged, never dropped.
        jdbc.sql("update reservation set due_date = ?, anchor_date = ? where id = ?")
                .params(today().minusDays(2).toString(), today().minusDays(30).toString(), late).update();
        overview = get("/").body();
        assertThat(overview).contains("Overdue").contains("Reserved €1,000.00 of €1,000.00").contains("Reserved: €1,020.00");
        assertThat(get("/reservations").body()).contains("Overdue").contains("Reserved €1,000.00 of €1,000.00");
        assertThat(overview.indexOf("Example Insurance premium")).as("overdue ones first").isLessThan(overview.indexOf("Example Gym year"));
    }

    @Test
    void withoutAnAfterTaxSourceTheBusinessGroupSaysThereIsNoBusinessNumberToReduce() throws Exception {
        reservations.create("Example Client BV retainer", Scope.BUSINESS, Money.eur(70_000), today().plusDays(10), false, null);

        assertThat(get("/reservations").body()).contains("Example Client BV retainer")
                .contains("There is no business number to reduce");
        assertThat(get("/").body()).contains("There is no business number to reduce");
        assertThat(get("/?scope=business").body()).contains("Not shown: no after-tax source is configured");
    }

    @Test
    void everyReservationsPageHasTheNavLinkAndNoHorizontalLayoutTrap() throws Exception {
        String page = get("/reservations").body();
        assertThat(page).contains("href=\"/reservations\"").contains("name=\"viewport\"");
        // The page is a tab of Plan now (issue #723), named Reserved; the menu no longer lists it.
        assertThat(get("/budgets").body()).contains("href=\"/reservations\">Reserved<");
    }

    // ----- closing against a payment (issue #51), and the two review points of #20

    private long payment(Account account, LocalDate date, long cents, TransactionStatus status, String reference) {
        transactions.deliver(account.id(), Source.CSV, List.of(new DeliveredTransaction(date, null, cents, "EUR", "Example Insurance",
                "NL10SHOP0000000101", "Premium " + reference, status, status == TransactionStatus.BOOKED ? reference : null, "raw:" + reference)));
        return jdbc.sql("select max(id) from transactions").query(Long.class).single();
    }

    private Account everyday() {
        return accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
    }

    @Test
    void thePickerListsACardPaymentByItsCleanCounterparty() throws Exception {
        long id = reservations.create("Example Gym year", Scope.PRIVATE, Money.eur(30_000), today().plusDays(2), false, null).id();
        Account everyday = everyday();
        transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(today().minusDays(1), null, -30_000, "EUR", null, null,
                "BEA, Example Pay*Example Gym NR:XX123456, 01.01.26/12:00 Exampletown KAARTNUMMER: **1234", TransactionStatus.BOOKED, "REF-CARD", "raw")));

        String page = get("/reservations/" + id + "/close").body();

        assertThat(page).contains("Example Gym").doesNotContain("KAARTNUMMER").doesNotContain("NR:XX123456");
    }

    @Test
    void theClosePageOffersThePaidAmountForNextYearsRoundOnlyForAYearlyReservation() throws Exception {
        long yearly = reservations.create("Example Insurance premium", Scope.PRIVATE, Money.eur(120_000), today().plusDays(2), true, null).id();
        long once = reservations.create("Example Gym year", Scope.PRIVATE, Money.eur(30_000), today().plusDays(2), false, null).id();
        Account everyday = everyday();
        long shared = payment(everyday, today().minusDays(1), -123_456, TransactionStatus.BOOKED, "REF-A");
        long alone = payment(everyday, today().minusDays(2), -5_000, TransactionStatus.BOOKED, "REF-B");
        reservations.close(once, shared);

        String page = get("/reservations/" + yearly + "/close").body();

        assertThat(page).contains("Use the paid amount for next year").contains("name=\"usePaid\"").contains("name=\"usePaidShared\"")
                .contains("Already closes another reservation");
        assertThat(page).containsPattern("name=\"usePaid\"[^>]*checked");
        assertThat(page).doesNotContainPattern("name=\"usePaidShared\"[^>]*checked");
        assertThat(page).containsPattern("value=\"" + shared + "\"[^>]*data-shared|data-shared[^>]*value=\"" + shared + "\"");
        assertThat(page).doesNotContainPattern("value=\"" + alone + "\"[^>]*data-shared|data-shared[^>]*value=\"" + alone + "\"");
        long again = reservations.create("Example Gym", Scope.PRIVATE, Money.eur(30_000), today().plusDays(2), false, null).id();
        assertThat(get("/reservations/" + again + "/close").body()).doesNotContain("name=\"usePaid\"").doesNotContain("name=\"usePaidShared\"");
    }

    @Test
    void theServerChoosesWhichBoxCountsByWhetherThePaymentIsShared() throws Exception {
        Account everyday = everyday();
        long shared = payment(everyday, today().minusDays(1), -123_456, TransactionStatus.BOOKED, "REF-A");
        long alone = payment(everyday, today().minusDays(2), -234_567, TransactionStatus.BOOKED, "REF-B");
        reservations.close(reservations.create("Other", Scope.PRIVATE, Money.eur(100), today().plusDays(2), false, null).id(), shared);

        long one = yearly("Yearly one");
        assertThat(post("/reservations/" + one + "/close", Map.of("transaction", Long.toString(shared), "usePaid", "yes")).statusCode()).isEqualTo(302);
        assertThat(nextAmount(one)).as("shared: usePaid is ignored").isEqualTo(120_000);

        long two = yearly("Yearly two");
        assertThat(post("/reservations/" + two + "/close", Map.of("transaction", Long.toString(shared), "usePaidShared", "yes")).statusCode()).isEqualTo(302);
        assertThat(nextAmount(two)).isEqualTo(123_456);

        long three = yearly("Yearly three");
        post("/reservations/" + three + "/close", Map.of("transaction", Long.toString(alone)));
        assertThat(nextAmount(three)).as("no box, no change").isEqualTo(120_000);

        long four = yearly("Yearly four");
        long other = payment(everyday, today().minusDays(3), -345_678, TransactionStatus.BOOKED, "REF-C");
        post("/reservations/" + four + "/close", Map.of("transaction", Long.toString(other), "usePaid", "yes", "usePaidShared", ""));
        assertThat(nextAmount(four)).isEqualTo(345_678);
    }

    @Test
    void aRefusedCloseKeepsTheBoxesAsTheOwnerLeftThem() throws Exception {
        long huge = payment(everyday(), today().minusDays(1), -(Reserving.MAX_AMOUNT_CENTS + 1), TransactionStatus.BOOKED, "REF-HUGE");
        long id = yearly("Yearly kept");

        HttpResponse<String> overTheMaximum = post("/reservations/" + id + "/close", Map.of("transaction", Long.toString(huge), "usePaid", "yes"));
        assertThat(overTheMaximum.statusCode()).as("the paid amount is over the maximum").isEqualTo(400);
        assertThat(overTheMaximum.body()).containsPattern("name=\"usePaid\"[^>]*checked").doesNotContainPattern("name=\"usePaidShared\"[^>]*checked");

        HttpResponse<String> bothUnticked = post("/reservations/" + id + "/close", Map.of("transaction", "abc"));
        assertThat(bothUnticked.statusCode()).isEqualTo(400);
        assertThat(bothUnticked.body()).as("the owner unticked the first box: it stays unticked")
                .doesNotContainPattern("name=\"usePaid\"[^>]*checked").doesNotContainPattern("name=\"usePaidShared\"[^>]*checked");

        HttpResponse<String> sharedTicked = post("/reservations/" + id + "/close", Map.of("transaction", "abc", "usePaidShared", "yes"));
        assertThat(sharedTicked.statusCode()).isEqualTo(400);
        assertThat(sharedTicked.body()).containsPattern("name=\"usePaidShared\"[^>]*checked").doesNotContainPattern("name=\"usePaid\"[^>]*checked");

        assertThat(get("/reservations/" + id + "/close").body()).as("a fresh page starts at the default")
                .containsPattern("name=\"usePaid\"[^>]*checked").doesNotContainPattern("name=\"usePaidShared\"[^>]*checked");
        assertThat(reservations.get(id).isOpen()).isTrue();
    }

    // ----- searching the payments beyond the window of the picker (issue #54)

    private long premiumId() {
        return reservations.create("Example Insurance premium", Scope.PRIVATE, Money.eur(120_000), today().plusDays(2), false, null).id();
    }

    private static int count(String page, String text) {
        return page.split(java.util.regex.Pattern.quote(text), -1).length - 1;
    }

    @Test
    void theClosePageHasALabelledSearchFormWithoutAScriptAlsoWhenThereIsNothingToPickAndTheFormsAreAsBefore() throws Exception {
        long id = premiumId();

        String page = get("/reservations/" + id + "/close").body();

        assertThat(page).contains("<form method=\"get\" action=\"/reservations/" + id + "/close\"")
                .containsPattern("<label for=\"close-q\">[^<]+</label>\\s*(?:</div>\\s*)?<input id=\"close-q\" name=\"q\"")
                .containsPattern("<label for=\"close-from\">[^<]+</label>\\s*(?:</div>\\s*)?<input id=\"close-from\" name=\"from\" type=\"date\"")
                .containsPattern("<label for=\"close-to\">[^<]+</label>\\s*(?:</div>\\s*)?<input id=\"close-to\" name=\"to\" type=\"date\"");
        assertThat(page).as("the empty picker says so and the other forms stay")
                .contains("There is no recent booked payment of this scope to pick from.").contains("Close without a payment")
                .doesNotContain("Show the recent payments").doesNotContain("Newer transactions");
        String form = page.substring(page.indexOf("id=\"close-search\""), page.indexOf("</form>", page.indexOf("id=\"close-search\"")));
        assertThat(form).as("the search works without the local script").doesNotContain("<script").doesNotContain("onsubmit")
                .doesNotContain("onchange");
    }

    @Test
    void aSearchFindsAPaymentFarOlderThanThePickerWindowAndTheDefaultPageStaysAsItWas() throws Exception {
        long id = premiumId();
        Account everyday = everyday();
        long old = payment(everyday, today().minusDays(200), -5_001, TransactionStatus.BOOKED, "REF-OLD");
        long recent = payment(everyday, today().minusDays(3), -5_002, TransactionStatus.BOOKED, "REF-NEW");
        payment(everyday, today().minusDays(210), -5_003, TransactionStatus.PENDING, "REF-PENDING");
        payment(everyday, today().minusDays(220), 5_004, TransactionStatus.BOOKED, "REF-INCOME");

        String page = get("/reservations/" + id + "/close").body();
        assertThat(page).contains("value=\"" + recent + "\"").doesNotContain("value=\"" + old + "\"");

        HttpResponse<String> search = get("/reservations/" + id + "/close?q=insurance");
        assertThat(search.statusCode()).isEqualTo(200);
        String found = search.body();
        assertThat(found).containsSubsequence("value=\"" + recent + "\"", "value=\"" + old + "\"").contains("€50.01")
                .doesNotContain("€50.03").doesNotContain("€50.04").contains("Show the recent payments");
        assertThat(found).as("the phrase stays in its field").containsPattern("name=\"q\"[^>]*value=\"insurance\"");
        assertThat(found).as("the other forms stay").contains("Close without a payment").contains("name=\"transaction\"");
        assertThat(found).doesNotContain("Newer transactions").doesNotContain("Older transactions");
    }

    @Test
    void aSearchByDatesAloneListsTheSpendingInRangeWithBothEdgeDaysAndNeverAfterToday() throws Exception {
        long id = premiumId();
        Account everyday = everyday();
        long first = payment(everyday, today().minusDays(100), -1_101, TransactionStatus.BOOKED, "REF-1");
        long last = payment(everyday, today().minusDays(90), -1_102, TransactionStatus.BOOKED, "REF-2");
        long before = payment(everyday, today().minusDays(101), -1_103, TransactionStatus.BOOKED, "REF-3");
        long after = payment(everyday, today().minusDays(89), -1_104, TransactionStatus.BOOKED, "REF-4");
        long future = payment(everyday, today().plusDays(1), -1_105, TransactionStatus.BOOKED, "REF-5");

        String page = get("/reservations/" + id + "/close?from=" + today().minusDays(100) + "&to=" + today().minusDays(90)).body();
        assertThat(page).containsSubsequence("value=\"" + last + "\"", "value=\"" + first + "\"")
                .doesNotContain("value=\"" + before + "\"").doesNotContain("value=\"" + after + "\"");

        String open = get("/reservations/" + id + "/close?to=" + today().plusDays(30)).body();
        assertThat(open).contains("value=\"" + after + "\"").doesNotContain("value=\"" + future + "\"");
    }

    @Test
    void aSearchPagesFiftyAtATimeWithLinksThatKeepTheSearchAndDropTheBlankParts() throws Exception {
        long id = premiumId();
        Account everyday = everyday();
        for (int i = 0; i < 51; i++) {
            payment(everyday, today().minusDays(100 + i % 20), -(2_000 + i), TransactionStatus.BOOKED, "REF-" + i);
        }

        String first = get("/reservations/" + id + "/close?q=insurance&from=&to=").body();
        String second = get("/reservations/" + id + "/close?q=insurance&page=1").body();
        String filtered = get("/reservations/" + id + "/close?q=insurance&from=" + today().minusDays(200) + "&to=" + today()).body();

        assertThat(count(first, "name=\"transaction\"")).isEqualTo(50);
        assertThat(first).contains("href=\"/reservations/" + id + "/close?q=insurance&amp;page=1\"").contains("Older transactions")
                .doesNotContain("Newer transactions");
        assertThat(count(second, "name=\"transaction\"")).isEqualTo(1);
        assertThat(second).contains("href=\"/reservations/" + id + "/close?q=insurance\"").contains("Newer transactions")
                .doesNotContain("Older transactions");
        assertThat(filtered).contains("href=\"/reservations/" + id + "/close?q=insurance&amp;from=" + today().minusDays(200) + "&amp;to=" + today()
                + "&amp;page=1\"");
        assertThat(get("/reservations/" + id + "/close?q=insurance&page=-1").body()).as("page -1 is page 0").contains("Older transactions")
                .doesNotContain("Newer transactions");
        assertThat(get("/reservations/" + id + "/close?q=insurance&page=abc").body()).as("page abc is page 0").contains("Older transactions")
                .doesNotContain("Newer transactions");
        String beyond = get("/reservations/" + id + "/close?q=insurance&page=9").body();
        assertThat(beyond).contains("No booked payment of this scope matches.").contains("Newer transactions").doesNotContain("name=\"transaction\"");
    }

    @Test
    void aSearchWithoutAnyMatchSaysSoAndKeepsTheOtherForms() throws Exception {
        long id = premiumId();
        payment(everyday(), today().minusDays(100), -3_001, TransactionStatus.BOOKED, "REF-1");

        String page = get("/reservations/" + id + "/close?q=nothing-like-this").body();

        assertThat(page).contains("No booked payment of this scope matches.").contains("Close without a payment")
                .doesNotContain("There is no recent booked payment").doesNotContain("name=\"transaction\"");
    }

    @Test
    void aSearchedRowIsMarkedLikelyOrAsAlreadyClosingAnotherReservation() throws Exception {
        long id = premiumId();
        Account everyday = everyday();
        long likely = payment(everyday, today().minusDays(1), -123_456, TransactionStatus.BOOKED, "REF-A");
        long taken = payment(everyday, today().minusDays(150), -4_001, TransactionStatus.BOOKED, "REF-B");
        reservations.close(reservations.create("Other", Scope.PRIVATE, Money.eur(100), today().plusDays(2), false, null).id(), taken);

        String page = get("/reservations/" + id + "/close?q=premium").body();

        assertThat(page).contains("Likely match").contains("Already closes another reservation")
                .containsSubsequence("value=\"" + likely + "\"", "value=\"" + taken + "\"");
    }

    @Test
    void aRefusedDateIsMarkedBesideItsFieldOfTheCloseSearch() throws Exception {
        long id = premiumId();

        String badFrom = get("/reservations/" + id + "/close?from=soon").body();
        String badTo = get("/reservations/" + id + "/close?to=2026-13-45").body();

        assertThat(badFrom).contains("id=\"close-from-error\"").contains("aria-describedby=\"close-from-error\"").doesNotContain("id=\"close-to-error\"");
        assertThat(badTo).contains("id=\"close-to-error\"").doesNotContain("id=\"close-from-error\"");
    }

    @Test
    void aBadDateOrDatesTheWrongWayRoundGive400WithTheMessageNoListAndTheTypedInputKept() throws Exception {
        long id = premiumId();
        payment(everyday(), today().minusDays(1), -3_002, TransactionStatus.BOOKED, "REF-1");

        HttpResponse<String> badFrom = get("/reservations/" + id + "/close?q=my+phrase&from=soon");
        HttpResponse<String> badTo = get("/reservations/" + id + "/close?q=my+phrase&to=2026-13-45");
        HttpResponse<String> wrongWay = get("/reservations/" + id + "/close?q=my+phrase&from=2026-05-02&to=2026-05-01");

        assertThat(badFrom.statusCode()).isEqualTo(400);
        assertThat(badFrom.body()).contains("From: this is not a date.").contains("value=\"my phrase\"").contains("value=\"soon\"");
        assertThat(badTo.statusCode()).isEqualTo(400);
        assertThat(badTo.body()).contains("To: this is not a date.");
        assertThat(wrongWay.statusCode()).isEqualTo(400);
        assertThat(wrongWay.body()).contains("From is after To").contains("value=\"2026-05-02\"");
        for (HttpResponse<String> response : List.of(badFrom, badTo, wrongWay)) {
            assertThat(response.body()).contains("Close without a payment").contains("Show the recent payments")
                    .doesNotContain("name=\"transaction\"").doesNotContain("No booked payment of this scope matches.")
                    .doesNotContain("There is no recent booked payment");
        }
    }

    @Test
    void aLongPhraseIsCutAndAPercentSignMatchesOnlyRowsWithAPercentSign() throws Exception {
        long id = premiumId();
        Account everyday = everyday();
        long percent = payment(everyday, today().minusDays(100), -3_003, TransactionStatus.BOOKED, "REF-1");
        jdbc.sql("update transactions set description = '10% discount' where id = ?").param(percent).update();
        long plain = payment(everyday, today().minusDays(101), -3_004, TransactionStatus.BOOKED, "REF-2");

        HttpResponse<String> cut = get("/reservations/" + id + "/close?q=" + "y".repeat(400));
        String literal = get("/reservations/" + id + "/close?q=%25").body();

        assertThat(cut.statusCode()).isEqualTo(200);
        assertThat(literal).contains("value=\"" + percent + "\"").doesNotContain("value=\"" + plain + "\"");
    }

    @Test
    void aSearchedPaymentOlderThanTheWindowClosesTheReservationAndTheListShowsItsPaymentAndDifference() throws Exception {
        long id = premiumId();
        long old = payment(everyday(), today().minusDays(200), -130_000, TransactionStatus.BOOKED, "REF-OLD");

        assertThat(get("/reservations/" + id + "/close").body()).doesNotContain("value=\"" + old + "\"");
        assertThat(get("/reservations/" + id + "/close?q=insurance").body()).contains("value=\"" + old + "\"");
        assertThat(post("/reservations/" + id + "/close", Map.of("transaction", Long.toString(old))).statusCode()).isEqualTo(302);

        assertThat(get("/reservations").body()).contains("Paid €1,300.00 on " + longDate(today().minusDays(200)) + " from Everyday")
                .contains("€100.00 more than reserved");
    }

    @Test
    void aSearchOfAClosedOrUnknownReservationIs404() throws Exception {
        long id = premiumId();
        reservations.close(id);

        assertThat(get("/reservations/" + id + "/close?q=x").statusCode()).isEqualTo(404);
        assertThat(get("/reservations/999999/close?q=x").statusCode()).isEqualTo(404);
    }

    @Test
    void aSearchPhraseNeverReachesTheLog() throws Exception {
        long id = premiumId();
        payment(everyday(), today().minusDays(100), -3_005, TransactionStatus.BOOKED, "REF-1");

        LogCapture log = LogCapture.open(context);
        try (log) {
            assertThat(get("/reservations/" + id + "/close?q=zqxjvk-secret-phrase").statusCode()).isEqualTo(200);
            assertThat(get("/reservations/" + id + "/close?q=zqxjvk-secret-phrase&from=bad").statusCode()).isEqualTo(400);
        }

        String everything = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(everything).doesNotContain("zqxjvk");
    }

    // ----- proposing the payment that closes a reservation (issue #55)

    private List<String> tableCounts() {
        return jdbc.sql("select name from sqlite_master where type = 'table' and name not like 'sqlite_%' order by name").query(String.class).list()
                .stream().map(name -> name + "=" + jdbc.sql("select count(*) from \"" + name + "\"").query(Long.class).single()).toList();
    }

    /** The decision card of a reservation whose payment was found (issue #747). */
    private static String cardOf(String page, long id) {
        int start = page.indexOf("id=\"decision-reservation-" + id + "\"");
        assertThat(start).as("the decision card of reservation " + id).isGreaterThanOrEqualTo(0);
        return page.substring(start, page.indexOf("</form>", start));
    }

    private static String rowOf(String page, long id) {
        int start = page.indexOf("id=\"reservation-" + id + "\"");
        assertThat(start).as("the row of reservation " + id).isGreaterThanOrEqualTo(0);
        int end = page.indexOf("</li>", start);
        return page.substring(start, end);
    }

    @Test
    void anOpenReservationShowsTheLikelyPaymentAsAProposalWithItsButtonAndLinkAndTheGetWritesNothing() throws Exception {
        long id = reservations.create("Example Insurance yearly", Scope.PRIVATE, Money.eur(24_000), today().plusDays(5), false, null).id();
        long without = reservations.create("Example Gym year", Scope.PRIVATE, Money.eur(99_900), today().plusDays(5), false, null).id();
        long paid = payment(everyday(), today().minusDays(2), -24_000, TransactionStatus.BOOKED, "REF-A");
        List<String> before = tableCounts();

        HttpResponse<String> response = get("/reservations");
        String body = response.body();
        String row = rowOf(body, id);
        String card = cardOf(body, id);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(tableCounts()).as("reading the page writes nothing").isEqualTo(before);
        assertThat(body).as("the decision is above the rows, once").contains("id=\"decisions\"").contains("1 needs a decision");
        assertThat(body).contains("class=\"decision-card reservation-proposal\" id=\"decision-reservation-" + id + "\"");
        assertThat(card).contains("Looks paid")
                .contains("€240.00 on " + ShownDates.shortDate(today().minusDays(2), today()) + ", Everyday, Example Insurance");
        assertThat(card).containsPattern("<span class=\"fc-sign\" aria-hidden=\"true\">[^<]*</span> <span>Looks paid</span>");
        assertThat(row).as("the row no longer holds the proposal").doesNotContain("reservation-proposal").doesNotContain("Looks paid");
        row = card;
        assertThat(row).contains("action=\"/reservations/" + id + "/close\"").contains("name=\"transaction\" value=\"" + paid + "\"")
                .contains("Close against it").contains("href=\"/reservations/" + id + "/close\"").contains("Other payments");
        assertThat(row).as("a one-off reservation has no paid-amount box").doesNotContain("usePaid");
        assertThat(body.indexOf("id=\"decisions\"")).as("visible, above the rows").isLessThan(body.indexOf("id=\"reservation-" + id + "\""));
        assertThat(get("/reservations").body()).as("no likely payment, no decision").doesNotContain("id=\"decision-reservation-" + without + "\"");
    }

    @Test
    void postingTheProposalClosesAgainstThatPaymentAndTheClosedRowShowsPaidAndDifference() throws Exception {
        long id = reservations.create("Example Insurance yearly", Scope.PRIVATE, Money.eur(24_000), today().plusDays(5), false, null).id();
        long paid = payment(everyday(), today().minusDays(2), -24_500, TransactionStatus.BOOKED, "REF-A");

        assertThat(post("/reservations/" + id + "/close", Map.of("transaction", Long.toString(paid))).statusCode()).isEqualTo(302);

        String page = get("/reservations").body();
        assertThat(page).contains("Paid €245.00 on " + longDate(today().minusDays(2)) + " from Everyday").contains("€5.00 more than reserved");
        assertThat(page).doesNotContain("reservation-proposal");
    }

    @Test
    void aYearlyProposalCarriesTheCheckedPaidAmountBoxAndPostingItStartsNextRoundAtThePaidAmount() throws Exception {
        long id = yearlyAt("Example Insurance yearly", 24_000);
        long paid = payment(everyday(), today().minusDays(2), -24_500, TransactionStatus.BOOKED, "REF-A");

        String row = cardOf(get("/reservations").body(), id);
        assertThat(row).containsPattern("name=\"usePaid\"[^>]*checked").contains("Use the paid amount for next year");

        assertThat(post("/reservations/" + id + "/close", Map.of("transaction", Long.toString(paid), "usePaid", "yes")).statusCode()).isEqualTo(302);
        assertThat(nextAmount(id)).isEqualTo(24_500);
    }

    @Test
    void aYearlyProposalPostedWithTheBoxUntickedKeepsTheOldAmount() throws Exception {
        long id = yearlyAt("Example Insurance yearly", 24_000);
        long paid = payment(everyday(), today().minusDays(2), -24_500, TransactionStatus.BOOKED, "REF-A");

        assertThat(post("/reservations/" + id + "/close", Map.of("transaction", Long.toString(paid))).statusCode()).isEqualTo(302);
        assertThat(nextAmount(id)).isEqualTo(24_000);
    }

    private long yearlyAt(String name, long cents) {
        return reservations.create(name, Scope.PRIVATE, Money.eur(cents), today().plusDays(5), true, null).id();
    }

    @Test
    void postingTheProposalForAReservationClosedMeanwhileIsRefusedWithTheExistingMessage() throws Exception {
        long id = reservations.create("Example Insurance yearly", Scope.PRIVATE, Money.eur(24_000), today().plusDays(5), false, null).id();
        long paid = payment(everyday(), today().minusDays(2), -24_000, TransactionStatus.BOOKED, "REF-A");
        reservations.close(id);

        HttpResponse<String> late = post("/reservations/" + id + "/close", Map.of("transaction", Long.toString(paid)));

        assertThat(late.statusCode()).isEqualTo(400);
        assertThat(late.body()).contains("This reservation is already closed.").doesNotContain("reservation-proposal");
    }

    @Test
    void theOverviewTheEditPageAndThePickerShowNoProposalLine() throws Exception {
        long id = reservations.create("Example Insurance yearly", Scope.PRIVATE, Money.eur(24_000), today().plusDays(5), false, null).id();
        payment(everyday(), today().minusDays(2), -24_000, TransactionStatus.BOOKED, "REF-A");

        assertThat(get("/").body()).doesNotContain("reservation-proposal").doesNotContain("Looks paid");
        assertThat(get("/reservations/" + id + "/edit").body()).doesNotContain("reservation-proposal").doesNotContain("Looks paid");
        assertThat(get("/reservations/" + id + "/close").body()).doesNotContain("reservation-proposal").doesNotContain("Looks paid");
    }

    private long yearly(String name) {
        return reservations.create(name, Scope.PRIVATE, Money.eur(120_000), today().plusDays(2), true, null).id();
    }

    private long nextAmount(long closedId) {
        return reservations.open(Scope.PRIVATE).stream().filter(r -> Long.valueOf(closedId).equals(r.followsId())).findFirst().orElseThrow()
                .amount().cents();
    }

    @Test
    void theClosePageShowsTheStandingWithABarAndThePaymentsAsChoicesWithTheIntroBehindAHelp() throws Exception {
        long id = reservations.create("Example Insurance premium", Scope.PRIVATE, Money.eur(120_000), today().plusDays(2), true, null).id();
        Account everyday = everyday();
        long likely = payment(everyday, today().minusDays(1), -123_456, TransactionStatus.BOOKED, "REF-B");

        String page = get("/reservations/" + id + "/close").body();

        assertThat(page).contains("id=\"reservation-standing\"").contains("class=\"progress-bar reserved\"");
        assertThat(page).containsPattern("(?s)<details class=\"details\" id=\"close-details\">.*?Pick the payment that settled this reservation");
        assertThat(page).contains("class=\"list payments choices\"").contains("class=\"check choice likely\"")
                .containsPattern("<span class=\"fc-sign\" aria-hidden=\"true\">[^<]*</span><span>Likely match</span>");
        assertThat(page).containsPattern("value=\"" + likely + "\"");
        assertThat(page).as("every field and route is as before").contains("name=\"transaction\"").contains("name=\"usePaid\"")
                .contains("action=\"/reservations/" + id + "/close\"");
    }

    @Test
    void thePickerListsTheLikelyPaymentsFirstAndTheOwnerClosesAgainstOne() throws Exception {
        long id = reservations.create("Example Insurance premium", Scope.PRIVATE, Money.eur(120_000), today().plusDays(2), false, null).id();
        Account everyday = everyday();
        long other = payment(everyday, today().minusDays(30), -999, TransactionStatus.BOOKED, "REF-A");
        long likely = payment(everyday, today().minusDays(1), -123_456, TransactionStatus.BOOKED, "REF-B");
        payment(everyday, today().minusDays(1), -777, TransactionStatus.PENDING, "REF-C");
        payment(everyday, today().minusDays(1), 5_000, TransactionStatus.BOOKED, "REF-D");

        HttpResponse<String> picker = get("/reservations/" + id + "/close");
        assertThat(picker.statusCode()).isEqualTo(200);
        String page = picker.body();
        assertThat(page).contains("Close against a payment").contains("Likely match").contains("€1,234.56").contains("€9.99")
                .contains("Everyday").contains("Example Insurance");
        assertThat(page).as("the likely one first").containsSubsequence("value=\"" + likely + "\"", "value=\"" + other + "\"");
        assertThat(page).as("no pending one, no income").doesNotContain("€7.77").doesNotContain("€50.00");

        assertThat(post("/reservations/" + id + "/close", Map.of("transaction", Long.toString(likely))).statusCode()).isEqualTo(302);

        String list = get("/reservations").body();
        assertThat(list).contains("Paid €1,234.56 on " + longDate(today().minusDays(1)) + " from Everyday").contains("€34.56 more than reserved");
        assertThat(get("/reservations/" + id + "/close").statusCode()).as("closed: nothing to pick for").isEqualTo(404);

        // Reopening clears the link: the payment and the difference are gone.
        assertThat(post("/reservations/" + id + "/reopen", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/reservations").body()).doesNotContain("more than reserved").doesNotContain("Paid €");
    }

    // ----- the long list of payments is folded (issue #850)

    private static int radios(String html) {
        return count(html, "type=\"radio\" name=\"transaction\"");
    }

    private void unlikelyPayments(Account account, int howMany) {
        for (int i = 0; i < howMany; i++) {
            payment(account, today().minusDays(10 + i % 20), -(1_000 + i), TransactionStatus.BOOKED, "REF-U" + i);
        }
    }

    @Test
    void theLikelyPaymentsStayInViewAndTheOtherRecentOnesAreInOneClosedFoldWithTheirCount() throws Exception {
        long id = reservations.create("Example Insurance premium", Scope.PRIVATE, Money.eur(120_000), today().plusDays(2), false, null).id();
        Account everyday = everyday();
        for (int i = 0; i < 3; i++) {
            payment(everyday, today().minusDays(1 + i), -120_000 - i, TransactionStatus.BOOKED, "REF-L" + i);
        }
        unlikelyPayments(everyday, 37);

        String page = get("/reservations/" + id + "/close").body();

        int fold = page.indexOf("<details class=\"details payments-more\"");
        assertThat(fold).isPositive();
        assertThat(radios(page.substring(0, fold))).as("in view").isEqualTo(3);
        assertThat(radios(page.substring(fold))).as("folded").isEqualTo(37);
        assertThat(page).contains("Other recent payments (37)").doesNotContain("payments-more\" open");
        assertThat(page.indexOf("name=\"transaction\"")).as("the first radio is not inside the closed fold").isLessThan(fold);
    }

    @Test
    void moreThanSevenLikelyPaymentsKeepOnlySevenInViewAndFewerThanEightRowsAreNeverFolded() throws Exception {
        long id = reservations.create("Example Insurance premium", Scope.PRIVATE, Money.eur(120_000), today().plusDays(2), false, null).id();
        Account everyday = everyday();
        for (int i = 0; i < 10; i++) {
            payment(everyday, today().minusDays(1 + i), -120_000 - i, TransactionStatus.BOOKED, "REF-L" + i);
        }
        String page = get("/reservations/" + id + "/close").body();
        int fold = page.indexOf("<details class=\"details payments-more\"");
        assertThat(radios(page.substring(0, fold))).isEqualTo(7);
        assertThat(radios(page.substring(fold))).isEqualTo(3);

        long few = reservations.create("Example Gym year", Scope.PRIVATE, Money.eur(30_000), today().plusDays(2), false, null).id();
        reservations.get(id);
        jdbc.sql("delete from transactions").update();
        unlikelyPayments(everyday, 7);
        assertThat(get("/reservations/" + few + "/close").body()).doesNotContain("payments-more").contains("Close against a payment");
    }

    @Test
    void withNoLikelyPaymentTheSevenNewestAreInViewAndAFoldedPaymentCanStillBeChosen() throws Exception {
        long id = reservations.create("Example Insurance premium", Scope.PRIVATE, Money.eur(120_000), today().plusDays(2), false, null).id();
        unlikelyPayments(everyday(), 12);
        long folded = jdbc.sql("select max(id) from transactions").query(Long.class).single();

        String page = get("/reservations/" + id + "/close").body();
        int fold = page.indexOf("<details class=\"details payments-more\"");
        assertThat(radios(page.substring(0, fold))).isEqualTo(7);
        assertThat(page).contains("Other recent payments (5)");
        assertThat(page.substring(fold)).contains("value=\"" + folded + "\"");

        assertThat(post("/reservations/" + id + "/close", Map.of("transaction", Long.toString(folded))).statusCode()).isEqualTo(302);
        assertThat(reservations.get(id).transactionId()).isEqualTo(folded);
    }

    @Test
    void theResultsOfASearchAreNotFoldedAndTheSearchFormKeepsAVisibleSearchButtonTheScriptLeavesAlone() throws Exception {
        long id = premiumId();
        unlikelyPayments(everyday(), 12);

        String page = get("/reservations/" + id + "/close?q=insurance").body();
        assertThat(page).doesNotContain("payments-more");
        assertThat(radios(page)).isEqualTo(12);

        String form = page.substring(page.indexOf("id=\"close-search\""), page.indexOf("</form>", page.indexOf("id=\"close-search\"")));
        assertThat(form).contains("data-submit=\"button\"").doesNotContain("hidden");
        assertThat(count(form, "type=\"submit\"")).isEqualTo(1);
        assertThat(form).containsPattern("<button type=\"submit\">Search</button>");
        assertThat(get("/app.js").body()).contains("form.filter-form:not([data-submit=button])");
    }

    @Test
    void theChangePageKeepsTheLinkedPaymentCheckedAndInViewAlsoWhenItIsNotLikely() throws Exception {
        long id = reservations.create("Example Insurance premium", Scope.PRIVATE, Money.eur(120_000), today().plusDays(2), false, null).id();
        Account everyday = everyday();
        unlikelyPayments(everyday, 12);
        long linked = jdbc.sql("select max(id) from transactions").query(Long.class).single();
        assertThat(post("/reservations/" + id + "/close", Map.of("transaction", Long.toString(linked))).statusCode()).isEqualTo(302);

        String page = get("/reservations/" + id + "/link").body();
        int fold = page.indexOf("<details class=\"details payments-more\"");
        assertThat(page.substring(0, fold)).containsPattern("value=\"" + linked + "\"[^>]*checked");
        assertThat(radios(page.substring(0, fold))).isLessThanOrEqualTo(7);
    }

    @Test
    void theChangePageKeepsTheLinkedPaymentInViewWhenMoreThanSevenOthersAreLikely() throws Exception {
        long id = reservations.create("Example Insurance premium", Scope.PRIVATE, Money.eur(120_000), today().plusDays(2), false, null).id();
        Account everyday = everyday();
        unlikelyPayments(everyday, 1);
        long linked = jdbc.sql("select max(id) from transactions").query(Long.class).single();
        assertThat(post("/reservations/" + id + "/close", Map.of("transaction", Long.toString(linked))).statusCode()).isEqualTo(302);
        for (int i = 0; i < 9; i++) {
            payment(everyday, today().minusDays(1 + i), -120_000 - i, TransactionStatus.BOOKED, "REF-L" + i);
        }

        String page = get("/reservations/" + id + "/link").body();
        int fold = page.indexOf("<details class=\"details payments-more\"");
        assertThat(fold).isPositive();
        assertThat(page.substring(0, fold)).containsPattern("value=\"" + linked + "\"[^>]*checked");
        assertThat(radios(page.substring(0, fold))).isEqualTo(7);
    }

    @Test
    void theDifferenceIsShownForLessThanReservedAndForExactlyAsReserved() throws Exception {
        long less = reservations.create("Example Gym year", Scope.PRIVATE, Money.eur(20_000), today().plusDays(2), false, null).id();
        long exact = reservations.create("Example Telecom bundle", Scope.PRIVATE, Money.eur(30_000), today().plusDays(2), false, null).id();
        Account everyday = everyday();
        long cheaper = payment(everyday, today(), -15_000, TransactionStatus.BOOKED, "REF-1");
        long same = payment(everyday, today(), -30_000, TransactionStatus.BOOKED, "REF-2");

        assertThat(post("/reservations/" + less + "/close", Map.of("transaction", Long.toString(cheaper))).statusCode()).isEqualTo(302);
        assertThat(post("/reservations/" + exact + "/close", Map.of("transaction", Long.toString(same))).statusCode()).isEqualTo(302);

        assertThat(get("/reservations").body()).contains("€50.00 less than reserved").contains("Exactly as reserved");
    }

    @Test
    void closingWithABlankTransactionClosesWithoutOneAsBefore() throws Exception {
        long id = reservations.create("Example Gym year", Scope.PRIVATE, Money.eur(20_000), today().plusDays(2), false, null).id();

        assertThat(post("/reservations/" + id + "/close", Map.of("transaction", "")).statusCode()).isEqualTo(302);

        assertThat(reservations.get(id).isOpen()).isFalse();
        assertThat(reservations.get(id).transactionId()).isNull();
        assertThat(get("/reservations").body()).doesNotContain("than reserved").doesNotContain("Paid €");
    }

    @Test
    void aRefusedPaymentShowsThePickerAgainWithTheReasonAndChangesNothing() throws Exception {
        long id = reservations.create("Example Gym year", Scope.PRIVATE, Money.eur(20_000), today().plusDays(2), false, null).id();
        Account everyday = everyday();
        long pending = payment(everyday, today(), -20_000, TransactionStatus.PENDING, "REF-P");
        long income = payment(everyday, today(), 20_000, TransactionStatus.BOOKED, "REF-I");
        long business = payment(accounts.addManual("Business", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003"), today(), -20_000,
                TransactionStatus.BOOKED, "REF-B");

        HttpResponse<String> notBooked = post("/reservations/" + id + "/close", Map.of("transaction", Long.toString(pending)));
        assertThat(notBooked.statusCode()).isEqualTo(400);
        assertThat(notBooked.body()).contains("Close against a payment").contains("Only a booked payment can settle a reservation.");
        assertThat(post("/reservations/" + id + "/close", Map.of("transaction", Long.toString(income))).body())
                .contains("Only money that left an account can settle a reservation.");
        assertThat(post("/reservations/" + id + "/close", Map.of("transaction", Long.toString(business))).body())
                .contains("This payment is from an account of the other scope.");
        assertThat(post("/reservations/" + id + "/close", Map.of("transaction", "999999")).body()).contains("This payment does not exist.");
        assertThat(post("/reservations/" + id + "/close", Map.of("transaction", "abc")).statusCode()).isEqualTo(400);

        assertThat(reservations.get(id).isOpen()).isTrue();
        assertThat(post("/reservations/999999/close", Map.of("transaction", "1")).statusCode()).isEqualTo(404);
        assertThat(get("/reservations/999999/close").statusCode()).isEqualTo(404);
    }

    @Test
    void aClosedReservationCannotBeRemovedByADirectPost() throws Exception {
        long id = reservations.create("Example Gym year", Scope.PRIVATE, Money.eur(20_000), today().plusDays(2), false, null).id();
        reservations.close(id);

        HttpResponse<String> response = post("/reservations/" + id + "/remove", Map.of());

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("A closed reservation cannot be changed. Reopen it first.");
        assertThat(reservations.find(id)).isPresent();
    }

    @Test
    void aReservationThatIsDueOffersNoWayToSetWhatIsReservedAndRefusesIt() throws Exception {
        long due = reservations.create("Example Gym year", Scope.PRIVATE, Money.eur(20_000), today(), false, null).id();
        long coming = reservations.create("Example Telecom bundle", Scope.PRIVATE, Money.eur(30_000), today().plusDays(40), false, null).id();

        String dueEdit = get("/reservations/" + due + "/edit").body();
        assertThat(dueEdit).doesNotContain("name=\"reserved\"").contains("This reservation is due: its full amount counts as reserved");
        HttpResponse<String> refused = post("/reservations/" + due + "/reserved", Map.of("reserved", "10,00"));
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("This reservation is due: its full amount counts as reserved");
        assertThat(reservations.get(due).anchorAmount()).isEqualTo(Money.zero());

        assertThat(get("/reservations/" + coming + "/edit").body()).contains("name=\"reserved\"")
                .doesNotContain("its full amount counts as reserved");
    }

    // ----- the new style (issue #313)

    /** The list item of one open reservation, by its id. */
    private static String card(String page, long id) {
        Matcher matcher = Pattern.compile("<li id=\"reservation-" + id + "\".*?</li>", Pattern.DOTALL).matcher(page);
        assertThat(matcher.find()).as("a card for reservation " + id).isTrue();
        return matcher.group();
    }

    @Test
    void anOpenReservationShowsItsBarWithTheWordsBesideItAndKeepsItsActionsInAFoldedMenu() throws Exception {
        String due = today().plusDays(100).toString();
        assertThat(post("/reservations", form("Example Insurance premium", "private", "100,00", due, null, "50,00")).statusCode()).isEqualTo(302);
        long id = idOf("Example Insurance premium");

        String page = get("/reservations").body();
        String card = card(page, id);

        assertThat(card).contains("class=\"progress-bar reserved\"").contains("aria-hidden=\"true\"").contains("width=\"50%\"")
                .contains("Reserved €50.00 of €100.00").contains("Set aside").contains("per month").contains("Due " + longDate(today().plusDays(100)));
        assertThat(card).containsPattern("(?s)<details class=\"details reservation-menu\">.*href=\"/reservations/" + id + "/edit\".*href=\"/reservations/" + id
                + "/close\".*action=\"/reservations/" + id + "/close\"");
        assertThat(page).doesNotContain("style=");
    }

    @Test
    void aReservationBeyondItsAmountStillShowsAFullBarNeverALongerOne() throws Exception {
        String due = today().plusDays(100).toString();
        assertThat(post("/reservations", form("Example Insurance premium", "private", "100,00", due, null, "100,00")).statusCode()).isEqualTo(302);

        assertThat(card(get("/reservations").body(), idOf("Example Insurance premium"))).contains("width=\"100%\"").contains("Reserved €100.00 of €100.00");
    }

    @Test
    void closedReservationsSitInAFoldedListWithTheirCountAndReopenKeepsItsRoute() throws Exception {
        String due = today().plusDays(100).toString();
        assertThat(get("/reservations").body()).doesNotContain("reservations-closed");
        assertThat(post("/reservations", form("Example Insurance premium", "private", "100,00", due, null, null)).statusCode()).isEqualTo(302);
        long id = idOf("Example Insurance premium");
        assertThat(get("/reservations").body()).as("nothing closed yet").doesNotContain("reservations-closed");

        assertThat(post("/reservations/" + id + "/close", Map.of()).statusCode()).isEqualTo(302);

        String page = get("/reservations").body();
        assertThat(page).containsPattern("<details class=\"details reservations-closed\">\\s*<summary>Closed \\(1\\)</summary>");
        assertThat(page.substring(page.indexOf("reservations-closed"))).contains("class=\"list reservations closed rows\"")
                .contains("action=\"/reservations/" + id + "/reopen\"");
    }

    @Test
    void theIntroIsBehindDetailsAndTheTotalReservedIsTheSummaryCardBeforeTheRows() throws Exception {
        String due = today().plusDays(100).toString();
        assertThat(post("/reservations", form("Example Insurance premium", "private", "100,00", due, null, "50,00")).statusCode()).isEqualTo(302);

        String page = get("/reservations").body();

        assertThat(page).containsPattern("<details class=\"details reservations-help\">\\s*<summary>Details</summary>\\s*<p>Money that is already meant for something")
                .contains("href=\"/fixed-costs\"").doesNotContain("page-help").doesNotContain("<details class=\"help\">");
        assertThat(page).doesNotContain("<p class=\"muted\">Money that is already meant for something");
        assertThat(page).contains("Reserved so far").contains("class=\"summary-number amount\">€50.00<");
        assertThat(page.indexOf("summary-number")).isPositive().isLessThan(page.indexOf("class=\"list reservations rows\""));
        assertThat(page.indexOf("Money that is already meant for something")).as("the intro comes after the figure").isGreaterThan(page.indexOf("summary-number"));
        assertThat(page.split("href=\"/reservations/new\"", -1).length - 1).as("one add button").isEqualTo(1);
        assertThat(page).contains("class=\"button filled\" href=\"/reservations/new\"");
    }

    // ----- changing or removing the payment of a closed reservation (issue #53)

    private long closedPremium(long paymentId) {
        long id = premiumId();
        reservations.close(id, paymentId);
        return id;
    }

    @Test
    void theOwnerMovesThePaymentOfAClosedReservationAndTheListAndTheTransactionPagesFollow() throws Exception {
        Account everyday = everyday();
        long old = payment(everyday, today().minusDays(1), -120_000, TransactionStatus.BOOKED, "REF-OLD");
        long replacement = payment(everyday, today().minusDays(2), -123_456, TransactionStatus.BOOKED, "REF-NEW");
        long id = closedPremium(old);
        var before = reservations.get(id);

        HttpResponse<String> page = get("/reservations/" + id + "/link");
        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("Change the payment").contains("Paid €1,200.00 on " + longDate(today().minusDays(1)) + " from Everyday")
                .contains("Exactly as reserved").contains("action=\"/reservations/" + id + "/link\"").contains("name=\"transaction\"")
                .doesNotContain("name=\"usePaid\"").doesNotContain("onclick").doesNotContain("onchange");
        assertThat(page.body()).containsPattern("value=\"" + old + "\"[^>]*checked").doesNotContainPattern("value=\"" + replacement + "\"[^>]*checked");

        assertThat(post("/reservations/" + id + "/link", Map.of("transaction", Long.toString(replacement))).statusCode()).isEqualTo(302);

        assertThat(get("/reservations").body()).contains("Paid €1,234.56 on " + longDate(today().minusDays(2)) + " from Everyday")
                .contains("€34.56 more than reserved").doesNotContain("Exactly as reserved");
        var after = reservations.get(id);
        assertThat(after.transactionId()).isEqualTo(replacement);
        assertThat(after.closedAt()).isEqualTo(before.closedAt());
        assertThat(after.changedAt()).isEqualTo(before.changedAt());
        assertThat(after.amount()).isEqualTo(before.amount());
        assertThat(after.dueDate()).isEqualTo(before.dueDate());
        assertThat(reservations.closedAgainst(old)).isEmpty();
    }

    @Test
    void theLinkCanBeRemovedAndTheButtonIsOnlyThereWhileThereIsALink() throws Exception {
        long id = closedPremium(payment(everyday(), today().minusDays(1), -120_000, TransactionStatus.BOOKED, "REF-OLD"));

        String linked = get("/reservations/" + id + "/link").body();
        assertThat(linked).contains("Remove the link");

        assertThat(post("/reservations/" + id + "/link", Map.of("transaction", "")).statusCode()).isEqualTo(302);

        assertThat(reservations.get(id).transactionId()).isNull();
        assertThat(reservations.get(id).isOpen()).isFalse();
        assertThat(get("/reservations").body()).doesNotContain("Paid €").doesNotContain("than reserved");
        String unlinked = get("/reservations/" + id + "/link").body();
        assertThat(unlinked).doesNotContain("Remove the link").contains("No payment is linked.");
    }

    @Test
    void aCurrentPaymentOutsideTheWindowIsStillShownAtTheTopAndNotPreChecked() throws Exception {
        Account everyday = everyday();
        long old = payment(everyday, today().minusDays(300), -120_000, TransactionStatus.BOOKED, "REF-OLD");
        long recent = payment(everyday, today().minusDays(1), -5_000, TransactionStatus.BOOKED, "REF-NEW");
        long id = closedPremium(old);

        String page = get("/reservations/" + id + "/link").body();

        assertThat(page).contains("Paid €1,200.00 on " + longDate(today().minusDays(300)) + " from Everyday").doesNotContain("value=\"" + old + "\"");
        assertThat(page).contains("value=\"" + recent + "\"").doesNotContainPattern("value=\"" + recent + "\"[^>]*checked");
        assertThat(reservations.get(id).transactionId()).isEqualTo(old);
    }

    @Test
    void thePageSaysThatNextYearsRoundStaysAsItIsAndAYearlyOneAddsThatItsAmountCanBeEdited() throws Exception {
        Account everyday = everyday();
        long paid = payment(everyday, today().minusDays(1), -120_000, TransactionStatus.BOOKED, "REF-1");
        long oneOff = closedPremium(paid);
        long yearly = reservations.create("Example Gym year", Scope.PRIVATE, Money.eur(20_000), today().plusDays(2), true, null).id();
        reservations.close(yearly, paid);

        String oneOffPage = get("/reservations/" + oneOff + "/link").body();
        String yearlyPage = get("/reservations/" + yearly + "/link").body();

        assertThat(oneOffPage).contains("nothing else about it changes").doesNotContain("round for next year");
        assertThat(yearlyPage).contains("The round for next year stays as it is");
    }

    @Test
    void aLinkedPaymentAnotherReservationClosesIsFlaggedAndCanStillBePicked() throws Exception {
        Account everyday = everyday();
        long shared = payment(everyday, today().minusDays(1), -120_000, TransactionStatus.BOOKED, "REF-S");
        long other = payment(everyday, today().minusDays(2), -5_000, TransactionStatus.BOOKED, "REF-O");
        long first = closedPremium(shared);
        long second = reservations.create("Example Gym year", Scope.PRIVATE, Money.eur(20_000), today().plusDays(2), false, null).id();
        reservations.close(second, other);

        assertThat(get("/reservations/" + second + "/link").body()).contains("Already closes another reservation");
        assertThat(post("/reservations/" + second + "/link", Map.of("transaction", Long.toString(shared))).statusCode()).isEqualTo(302);

        assertThat(reservations.get(first).transactionId()).isEqualTo(shared);
        assertThat(reservations.get(second).transactionId()).isEqualTo(shared);
    }

    @Test
    void theChangePageOfAnOpenOrUnknownReservationIs404AndNothingChanges() throws Exception {
        long open = premiumId();
        long paid = payment(everyday(), today().minusDays(1), -120_000, TransactionStatus.BOOKED, "REF-1");

        assertThat(get("/reservations/" + open + "/link").statusCode()).isEqualTo(404);
        assertThat(get("/reservations/999999/link").statusCode()).isEqualTo(404);
        assertThat(post("/reservations/" + open + "/link", Map.of("transaction", Long.toString(paid))).statusCode()).isEqualTo(404);
        assertThat(post("/reservations/999999/link", Map.of("transaction", Long.toString(paid))).statusCode()).isEqualTo(404);

        assertThat(reservations.get(open).isOpen()).isTrue();
        assertThat(reservations.get(open).transactionId()).isNull();
    }

    @Test
    void aRefusedPaymentShowsThePageAgainWithTheReasonAndStatus400AndTheOldLinkStays() throws Exception {
        Account everyday = everyday();
        long old = payment(everyday, today().minusDays(1), -120_000, TransactionStatus.BOOKED, "REF-OLD");
        long pending = payment(everyday, today(), -20_000, TransactionStatus.PENDING, "REF-P");
        long income = payment(everyday, today(), 20_000, TransactionStatus.BOOKED, "REF-I");
        long business = payment(accounts.addManual("Business", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003"), today(), -20_000,
                TransactionStatus.BOOKED, "REF-B");
        long id = closedPremium(old);

        HttpResponse<String> notBooked = post("/reservations/" + id + "/link", Map.of("transaction", Long.toString(pending)));
        assertThat(notBooked.statusCode()).isEqualTo(400);
        assertThat(notBooked.body()).contains("Change the payment").contains("Only a booked payment can settle a reservation.")
                .contains("Remove the link");
        assertThat(post("/reservations/" + id + "/link", Map.of("transaction", Long.toString(income))).body())
                .contains("Only money that left an account can settle a reservation.");
        assertThat(post("/reservations/" + id + "/link", Map.of("transaction", Long.toString(business))).body())
                .contains("This payment is from an account of the other scope.");
        assertThat(post("/reservations/" + id + "/link", Map.of("transaction", "999999")).body()).contains("This payment does not exist.");
        assertThat(post("/reservations/" + id + "/link", Map.of("transaction", "abc")).statusCode()).isEqualTo(400);

        assertThat(reservations.get(id).transactionId()).isEqualTo(old);
    }

    @Test
    void aPostToChangeThePaymentFromAnotherOriginIsRefusedAndChangesNothing() throws Exception {
        long old = payment(everyday(), today().minusDays(1), -120_000, TransactionStatus.BOOKED, "REF-OLD");
        long id = closedPremium(old);

        assertThat(post("/reservations/" + id + "/link", Map.of("transaction", ""), "Origin", "https://evil.example.com").statusCode())
                .isEqualTo(403);
        assertThat(post("/reservations/" + id + "/link", Map.of("transaction", ""), "Sec-Fetch-Site", "cross-site").statusCode())
                .isEqualTo(403);

        assertThat(reservations.get(id).transactionId()).isEqualTo(old);
    }

    @Test
    void eachClosedRowLinksToItsChangePageAndAnOpenRowDoesNot() throws Exception {
        long closed = closedPremium(payment(everyday(), today().minusDays(1), -120_000, TransactionStatus.BOOKED, "REF-1"));
        long open = reservations.create("Example Gym year", Scope.PRIVATE, Money.eur(20_000), today().plusDays(2), false, null).id();

        String page = get("/reservations").body();

        assertThat(page).contains("href=\"/reservations/" + closed + "/link\"").contains("Change the payment")
                .doesNotContain("href=\"/reservations/" + open + "/link\"");
        assertThat(page).contains("action=\"/reservations/" + closed + "/reopen\"");
    }

    @Test
    void aClosedReservationWithoutALinkOffersTheSamePageToAddOne() throws Exception {
        long id = premiumId();
        reservations.close(id);
        long paid = payment(everyday(), today().minusDays(1), -120_000, TransactionStatus.BOOKED, "REF-1");

        assertThat(get("/reservations").body()).contains("href=\"/reservations/" + id + "/link\"");
        assertThat(post("/reservations/" + id + "/link", Map.of("transaction", Long.toString(paid))).statusCode()).isEqualTo(302);

        assertThat(reservations.get(id).transactionId()).isEqualTo(paid);
    }

    // ----- closing against a private expense of the bookkeeping tool (issue #173)

    private long expense(long cents, int daysAgo, String reference) {
        return payment(accounts.ensureBookkeepingAccount(), today().minusDays(daysAgo), cents, TransactionStatus.BOOKED, reference);
    }

    private void removedByTheTool(long expense) {
        jdbc.sql("update transactions set no_longer_reported_at = '2026-12-01T00:00:00Z' where id = ?").param(expense).update();
    }

    @Test
    void thePickerOffersAPrivateExpenseWithTheNameOfTheBookkeepingAccountAndClosingAgainstItShowsThePaymentAndTheDifference() throws Exception {
        long id = premiumId();
        long paid = expense(-123_456, 1, "REF-K1");

        String picker = get("/reservations/" + id + "/close").body();
        assertThat(picker).contains("value=\"" + paid + "\"").contains("Private expenses (bookkeeping)");

        assertThat(post("/reservations/" + id + "/close", Map.of("transaction", Long.toString(paid))).statusCode()).isEqualTo(302);

        assertThat(reservations.get(id).transactionId()).isEqualTo(paid);
        assertThat(get("/reservations").body()).contains("Paid €1,234.56 on " + longDate(today().minusDays(1)) + " from Private expenses (bookkeeping)")
                .contains("€34.56 more than reserved");
        assertThat(get("/transactions/" + paid).body()).contains("Closed reservation: Example Insurance premium");
    }

    @Test
    void aRemovedExpenseIsNotOfferedAndPostingItsIdAnswers400WithTheMessageAndNothingChanges() throws Exception {
        long id = premiumId();
        long gone = expense(-123_456, 1, "REF-K1");
        removedByTheTool(gone);

        assertThat(get("/reservations/" + id + "/close").body()).doesNotContain("value=\"" + gone + "\"");
        HttpResponse<String> refused = post("/reservations/" + id + "/close", Map.of("transaction", Long.toString(gone)));

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("The bookkeeping tool no longer reports this expense.");
        assertThat(reservations.get(id).isOpen()).isTrue();
        assertThat(reservations.get(id).transactionId()).isNull();
    }

    @Test
    void aBusinessReservationIsOfferedNoExpenseAndRefusesOne() throws Exception {
        long business = reservations.create("Example Client costs", Scope.BUSINESS, Money.eur(10_000), today().plusDays(2), false, null).id();
        long paid = expense(-10_000, 1, "REF-K1");

        assertThat(get("/reservations/" + business + "/close").body()).doesNotContain("value=\"" + paid + "\"");
        assertThat(post("/reservations/" + business + "/close", Map.of("transaction", Long.toString(paid))).statusCode()).isEqualTo(400);
        assertThat(reservations.get(business).isOpen()).isTrue();
    }

    @Test
    void theLinkOfAClosedReservationStaysWhenTheToolLaterRemovesTheExpenseAndTheChangePageTreatsExpensesLikeBankRows() throws Exception {
        long bank = payment(everyday(), today().minusDays(1), -120_000, TransactionStatus.BOOKED, "REF-1");
        long paid = expense(-123_456, 2, "REF-K1");
        long gone = expense(-5_000, 3, "REF-K2");
        removedByTheTool(gone);
        long id = closedPremium(bank);

        String change = get("/reservations/" + id + "/link").body();
        assertThat(change).contains("value=\"" + paid + "\"").doesNotContain("value=\"" + gone + "\"");
        assertThat(post("/reservations/" + id + "/link", Map.of("transaction", Long.toString(gone))).statusCode()).isEqualTo(400);
        assertThat(reservations.get(id).transactionId()).isEqualTo(bank);
        assertThat(post("/reservations/" + id + "/link", Map.of("transaction", Long.toString(paid))).statusCode()).isEqualTo(302);

        removedByTheTool(paid);

        assertThat(reservations.get(id).transactionId()).isEqualTo(paid);
        assertThat(reservations.get(id).isOpen()).isFalse();
        assertThat(get("/reservations").body()).contains("Paid €1,234.56 on " + longDate(today().minusDays(2)) + " from Private expenses (bookkeeping)")
                .contains("€34.56 more than reserved");
        assertThat(get("/transactions/" + paid).body()).contains("Closed reservation: Example Insurance premium");
    }
}
