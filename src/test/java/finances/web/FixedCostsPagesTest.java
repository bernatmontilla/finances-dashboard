package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.FixedCostProposalService;
import finances.accounts.FixedCostService;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.money.Money;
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
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Comparator;
import java.util.LinkedHashMap;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The fixed costs pages through the real application on a temporary data folder (issue #21): the owner's journey from "no fixed
 * costs" to the overview line that lists what is still to come, and back. Dates are built from today, so the test holds on any day.
 * Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class FixedCostsPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-fixed-costs");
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
    FixedCostService fixedCosts;

    @Autowired
    FixedCostProposalService proposals;

    @BeforeEach
    void emptyDatabase() {
        for (String table : new String[] {"fixed_cost_paid", "fixed_cost_match", "transaction_category", "fixed_cost", "reservation", "after_tax_reserved", "after_tax_value",
                "after_tax_fetch", "sync_run", "bank_account", "bank_consent", "fixed_cost_proposal", "fixed_cost_rejection", "transactions", "balance", "account"}) {
            jdbc.sql("delete from " + table).update();
        }
    }

    // ----- helpers

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, Map<String, String> form) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    private static Map<String, String> form(String name, String scope, String amount, String rhythm, String firstDue) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("name", name);
        form.put("scope", scope);
        form.put("amount", amount);
        form.put("rhythm", rhythm);
        form.put("firstDue", firstDue);
        return form;
    }

    private long idOf(String name) {
        return jdbc.sql("select id from fixed_cost where name = ?").param(name).query(Long.class).single();
    }

    private static String headlineAmount(String page, String title) {
        int at = page.indexOf(">" + title + "<");
        assertThat(at).as("a headline titled " + title).isGreaterThanOrEqualTo(0);
        Matcher amount = Pattern.compile("<p class=\"headline-(?:amount|number)[^\"]*\">\\s*(?:<a[^>]*>)?(-?€[\\d,.]+)<", Pattern.DOTALL).matcher(page.substring(at));
        assertThat(amount.find()).isTrue();
        return amount.group(1);
    }

    /** The overview with its headline section cut out, to look at what comes after the headline numbers. */
    private static String afterHeadlines(String overview) {
        return overview.substring(overview.indexOf("</section>", overview.indexOf("id=\"headlines\"")));
    }

    // ----- the journey

    @Test
    void theOwnerAddsEditsTicksPausesEndsAndRemovesThroughThePages() throws Exception {
        assertThat(get("/fixed-costs").body()).contains("No fixed costs yet").contains("A reservation builds up towards one payment")
                .contains("href=\"/reservations\"");
        assertThat(get("/fixed-costs/new").statusCode()).isEqualTo(200);
        assertThat(get("/").body()).as("nothing to come, no line").doesNotContain("still to come this month");

        String charged = today().toString();
        HttpResponse<String> created = post("/fixed-costs", form("Example Landlord rent", "private", "1.234,56", "monthly", charged));
        assertThat(created.statusCode()).isEqualTo(302);
        assertThat(created.headers().firstValue("Location").orElseThrow()).endsWith("/fixed-costs");
        long id = idOf("Example Landlord rent");

        String page = get("/fixed-costs").body();
        assertThat(page).contains("Example Landlord rent").contains("€1,234.56").contains("every month").contains("Per month: €1,234.56")
                .contains("Per year: €14,814.72").contains("id=\"still-to-come-private\"").contains("class=\"tile-day\">" + DateText.tileDay(today()) + "<");

        assertThat(page).as("beside the cost itself").contains("€14,814.72 a year</span>");
        assertThat(get("/fixed-costs/" + id).body()).contains("€14,814.72 a year</span>");

        String overview = get("/").body();
        assertThat(overview).contains("Fixed costs still to come this month, Private: €1,234.56").contains("Example Landlord rent")
                .contains("expected " + DateText.longDate(today())).contains("href=\"/fixed-costs\"");
        assertThat(overview.indexOf("fixed-costs-private")).as("placed after the headline numbers")
                .isGreaterThan(overview.indexOf("id=\"headlines\""));

        // Ticked by hand: paid, and gone from the overview.
        assertThat(post("/fixed-costs/" + id + "/tick", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/fixed-costs").body()).contains("id=\"paid-private\"").doesNotContain("id=\"still-to-come-private\"");
        assertThat(get("/fixed-costs/" + id).body()).contains("Paid this month").contains("Not paid after all");
        assertThat(get("/").body()).doesNotContain("still to come this month");
        assertThat(post("/fixed-costs/" + id + "/untick", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/").body()).contains("still to come this month");

        // Edit: the form is filled in and the change is kept.
        String edit = get("/fixed-costs/" + id + "/edit").body();
        assertThat(edit).contains("value=\"Example Landlord rent\"").contains("value=\"1234.56\"").contains("value=\"" + charged + "\"");
        assertThat(post("/fixed-costs/" + id, form("Example Landlord rent", "private", "1.300,00", "monthly", charged)).statusCode())
                .isEqualTo(302);
        assertThat(get("/fixed-costs").body()).contains("€1,300.00").doesNotContain("€1,234.56");

        // Pause and resume.
        assertThat(post("/fixed-costs/" + id + "/pause", Map.of()).statusCode()).isEqualTo(302);
        String paused = get("/fixed-costs").body();
        assertThat(paused).contains("Paused").contains("No fixed costs are running.");
        assertThat(get("/").body()).doesNotContain("still to come this month");
        assertThat(post("/fixed-costs/" + id + "/resume", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/").body()).contains("still to come this month");

        // End, then resume after the end.
        assertThat(post("/fixed-costs/" + id, form("Example Landlord rent", "private", "1.300,00", "monthly", today().minusMonths(1).toString()))
                .statusCode()).isEqualTo(302);
        assertThat(post("/fixed-costs/" + id + "/end", Map.of("endedOn", today().minusDays(1).toString())).statusCode()).isEqualTo(302);
        String ended = get("/fixed-costs").body();
        assertThat(ended).contains("Ended").contains("since " + DateText.longDate(today().minusDays(1))).doesNotContain("/fixed-costs/" + id + "/edit");
        assertThat(get("/fixed-costs/" + id + "/edit").statusCode()).as("an ended one is not edited").isEqualTo(404);
        assertThat(post("/fixed-costs/" + id + "/resume", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/fixed-costs").body()).contains("id=\"still-to-come-private\"");

        // Remove.
        assertThat(post("/fixed-costs/" + id + "/remove", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/fixed-costs").body()).contains("No fixed costs yet");
    }

    @Test
    void theOverviewShowsOneBlockPerScopeWithItsOwnTotalAndTheExpectedDates() throws Exception {
        post("/fixed-costs", form("Example Landlord rent", "private", "100.00", "monthly", today().toString()));
        post("/fixed-costs", form("Example Telecom", "private", "12.34", "monthly", today().toString()));
        post("/fixed-costs", form("Example Client BV software", "business", "50.00", "monthly", today().toString()));

        String after = afterHeadlines(get("/").body());

        assertThat(after).contains("Fixed costs still to come this month, Private: €112.34")
                .contains("Fixed costs still to come this month, Business: €50.00").contains("Example Telecom")
                .contains("Example Client BV software");
        assertThat(after.indexOf("Private: €112.34")).isLessThan(after.indexOf("Business: €50.00"));
    }

    @Test
    void theRunningCostsCanBeSortedByAColumnAndTheLinksKeepTheScopeInView() throws Exception {
        post("/fixed-costs", form("Zebra Sort Rent", "private", "100.00", "monthly", today().toString()));
        post("/fixed-costs", form("Alpaca Sort Phone", "private", "12.34", "monthly", today().toString()));
        post("/fixed-costs", form("Meerkat Sort Insurance", "private", "50.00", "monthly", today().toString()));

        String byName = get("/fixed-costs?sort=name&order=asc").body();
        assertThat(byName.indexOf("Alpaca Sort Phone")).isLessThan(byName.indexOf("Meerkat Sort Insurance"));
        assertThat(byName.indexOf("Meerkat Sort Insurance")).isLessThan(byName.indexOf("Zebra Sort Rent"));
        assertThat(byName).contains("A to Z").contains("aria-current=\"true\"")
                .contains("href=\"/fixed-costs?sort=name&amp;order=desc#scope-private\"")
                .contains("href=\"/fixed-costs?sort=amount&amp;order=desc#scope-private\"");

        String byAmount = get("/fixed-costs?sort=amount&order=desc").body();
        assertThat(byAmount.indexOf("Zebra Sort Rent")).isLessThan(byAmount.indexOf("Meerkat Sort Insurance"));
        assertThat(byAmount.indexOf("Meerkat Sort Insurance")).isLessThan(byAmount.indexOf("Alpaca Sort Phone"));
        assertThat(byAmount).contains("largest per year first").contains("aria-current=\"true\"");

        // An unknown column is no error and no sort.
        assertThat(get("/fixed-costs?sort=bogus&order=sideways").statusCode()).isEqualTo(200);
        assertThat(get("/fixed-costs").body()).doesNotContain("A to Z").doesNotContain("first</span>").contains("Sort by");
    }

    @Test
    void aLongerRhythmIsNotToComeThisMonthButShowsWhenItIsNextDue() throws Exception {
        LocalDate lastChargeMonth = today().minusMonths(3); // a yearly cost charged three months ago is not charged this month
        post("/fixed-costs", form("Example Gym", "private", "120.00", "yearly", lastChargeMonth.toString()));
        post("/fixed-costs", form("Example Insurance", "private", "100.00", "quarterly", lastChargeMonth.toString()));

        String page = get("/fixed-costs").body();

        assertThat(page).contains("Not charged this month").contains("next due " + DateText.longDate(lastChargeMonth.plusYears(1)))
                .contains("Per year: €520.00").contains("Per month: €43.34");
        assertThat(page).as("the quarterly one is charged this month").contains("id=\"still-to-come-private\"");
        assertThat(get("/").body()).contains("Private: €100.00").doesNotContain("Example Gym");
    }

    @Test
    void theHeadlineNumbersAreTheSameWithAndWithoutFixedCosts() throws Exception {
        long everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        accounts.addBalance(everyday, Money.eur(123456), today());
        String before = get("/").body();
        String privateBefore = headlineAmount(before, "Private free to spend");

        post("/fixed-costs", form("Example Landlord rent", "private", "1.000,00", "monthly", today().toString()));
        String after = get("/").body();

        assertThat(after).contains("Fixed costs still to come this month");
        assertThat(headlineAmount(after, "Private free to spend")).isEqualTo(privateBefore).isEqualTo("€1,234.56");
    }

    // ----- matched against transactions (issue #63)

    private void deliverEnergy(long account, LocalDate booked, long cents, String reference) {
        transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(booked, null, cents, "EUR", "Example Energy",
                "NL10SHOP0000000101", "Fictional payment", TransactionStatus.BOOKED, reference, "raw " + reference)));
    }

    private void addEnergy() throws Exception {
        Map<String, String> energy = form("Example Energy", "private", "100.00", "monthly", today().toString());
        energy.put("iban", "NL10SHOP0000000101");
        assertThat(post("/fixed-costs", energy).statusCode()).isEqualTo(302);
    }

    @Test
    void aMatchingPaymentMarksTheMonthPaidShowsItsDateAndAmountAndTheOwnerCanUntickIt() throws Exception {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        addEnergy();
        long id = idOf("Example Energy");
        assertThat(get("/fixed-costs").body()).contains("id=\"still-to-come-private\"");

        deliverEnergy(account, today(), -10000, "REF-1");
        fixedCosts.matchPayments();

        String page = get("/fixed-costs").body();
        assertThat(page).contains("id=\"paid-private\"").contains("paid " + DateText.shortDate(today(), today()));
        assertThat(get("/fixed-costs/" + id).body()).contains("Paid this month").contains("paid by a transaction booked " + DateText.longDate(today()) + ": €100.00")
                .contains("Not paid after all");
        assertThat(get("/").body()).as("paid, so no longer to come").doesNotContain("still to come this month");

        assertThat(post("/fixed-costs/" + id + "/untick", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/fixed-costs").body()).contains("id=\"still-to-come-private\"").doesNotContain("id=\"paid-private\"");
        assertThat(get("/fixed-costs/" + id).body()).doesNotContain("paid by a transaction");
        fixedCosts.matchPayments();
        assertThat(get("/fixed-costs").body()).as("the owner's untick wins over the match").contains("id=\"still-to-come-private\"");
    }

    @Test
    void aChargeAtAnotherPriceThatWasNeverMatchedShowsTheMonthPaidWhileThePriceFlagStillAsks() throws Exception {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        addEnergy();
        long id = idOf("Example Energy");

        deliverEnergy(account, today(), -13000, "REF-1");
        fixedCosts.matchPayments();

        String row = tableRow(get("/fixed-costs").body(), id);
        assertThat(get("/fixed-costs").body()).as("the decision card asks about the price; the month is not still to come").contains(">Price changed<");
        assertThat(row).as("one place per cause: the row leaves the word to the card").doesNotContain(">Price changed<")
                .doesNotContain("date passed, not marked as paid");
        assertThat(get("/fixed-costs").body()).as("the month is paid, not still to come").contains("id=\"paid-private\"").doesNotContain("id=\"still-to-come-private\"");
        String costPage = get("/fixed-costs/" + id).body();
        assertThat(costPage).as("paid by the booked charge (issue #384)").contains("paid by a transaction booked " + DateText.longDate(today()) + ": €130.00");
        assertThat(costPage).contains("Not paid after all").contains("Use €130.00");
        assertThat(jdbc.sql("select count(*) from fixed_cost_match").query(Integer.class).single()).as("a GET writes nothing").isZero();

        assertThat(post("/fixed-costs/" + id + "/untick", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/fixed-costs/" + id).body()).as("the owner's untick wins").doesNotContain("paid by a transaction booked");
    }

    @Test
    void stillToComeShowsTheAgeOfTheLatestDeliveryOnThePageAndOnTheOverview() throws Exception {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        addEnergy();

        assertThat(get("/fixed-costs").body()).contains("Matched against transactions").contains("No transactions delivered yet");
        assertThat(get("/").body()).contains("No transactions delivered yet");
        assertThat(get("/fixed-costs").body()).doesNotContain("<summary>Matched against transactions");

        deliverEnergy(account, today().minusDays(30), -999, "REF-OLD");

        assertThat(get("/fixed-costs").body()).contains("Transactions delivered " + DateText.longDate(today())).containsPattern("\\(today \\d\\d:\\d\\d\\)");
        assertThat(get("/").body()).contains("Transactions delivered " + DateText.longDate(today())).containsPattern("\\(today \\d\\d:\\d\\d\\)");
        // The label, then the age as a badge (issues #110, #304); the sentence, the long phrase and the date open on tap.
        assertThat(get("/fixed-costs").body()).containsPattern("Matched against transactions</span>\\s*<details[^>]*>\\s*<summary>today</summary>")
                .contains("only as current as the latest delivery");
        assertThat(get("/").body()).as("on Today the name of the figure follows, for a screen reader")
                .containsPattern("Matched against transactions</span>\\s*<details[^>]*>\\s*<summary>today<span class=\"visually-hidden\">: [^<]+</span></summary>");
    }

    @Test
    void theAgeIsMarkedStaleWhenAnAccountInvolvedIsStale() throws Exception {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        accounts.addBalance(account, Money.eur(1000), today().minusDays(90));
        addEnergy();

        String page = get("/fixed-costs").body();
        assertThat(page).contains("Matched against transactions").doesNotContain(StaleSign.SIGN).doesNotContain("not updated for 90 days");
        deliverEnergy(account, today().minusDays(30), -999, "REF-STALE"); // issue #703: only an account that holds a transaction decides the age
        // The stale mark stays visible beside the phrase, not inside the details of the age (issue #110).
        String withDelivery = get("/fixed-costs").body();
        java.util.regex.Matcher badge = java.util.regex.Pattern.compile("Matched against transactions</span>\\s*<details[^>]*>\\s*<summary>today</summary>")
                .matcher(withDelivery);
        assertThat(badge.find()).isTrue();
        int age = badge.start();
        assertThat(withDelivery.substring(age, withDelivery.indexOf("</details>", age))).doesNotContain(StaleSign.SIGN);
        assertThat(withDelivery).contains(StaleSign.SIGN).contains("not updated for 90 days");
        assertThat(get("/").body()).contains("not updated for 90 days");
    }

    @Test
    void aScopeWithOnlyFixedCostsKeptByHandShowsNoAge() throws Exception {
        accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        post("/fixed-costs", form("Example Gym", "private", "10.00", "monthly", today().toString()));

        assertThat(get("/fixed-costs").body()).contains("id=\"still-to-come-private\"").doesNotContain("Matched against transactions");
        assertThat(get("/").body()).doesNotContain("Matched against transactions");
    }

    @Test
    void theHeadlineNumbersAreTheSameWithAMatchedFixedCost() throws Exception {
        long everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        accounts.addBalance(everyday, Money.eur(123456), today());
        addEnergy();
        String before = headlineAmount(get("/").body(), "Private free to spend");

        deliverEnergy(everyday, today(), -10000, "REF-1");
        fixedCosts.matchPayments();

        assertThat(headlineAmount(get("/").body(), "Private free to spend")).isEqualTo(before);
    }

    @Test
    void theReservationsPageHintsAtFixedCostsAndLinksThere() throws Exception {
        assertThat(get("/reservations").body()).contains("A reservation builds up towards one payment; a fixed cost repeats.")
                .contains("href=\"/fixed-costs\"");
        assertThat(get("/").body()).contains("href=\"/fixed-costs\"");
    }

    @Test
    void editingAFixedCostLinkedToAnArchivedAccountKeepsTheLink() throws Exception {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        Map<String, String> create = form("Example Gym", "private", "10.00", "monthly", today().toString());
        create.put("account", Long.toString(account));
        assertThat(post("/fixed-costs", create).statusCode()).isEqualTo(302);
        long id = idOf("Example Gym");
        accounts.archive(account);

        String edit = get("/fixed-costs/" + id + "/edit").body();
        assertThat(edit).contains("Everyday (Private, archived)").containsPattern("value=\"" + account + "\"\\s+selected");

        Map<String, String> unchanged = form("Example Gym", "private", "12.00", "monthly", today().toString());
        unchanged.put("account", Long.toString(account));
        assertThat(post("/fixed-costs/" + id, unchanged).statusCode()).isEqualTo(302);
        assertThat(jdbc.sql("select account_id from fixed_cost where id = ?").param(id).query(Long.class).single()).isEqualTo(account);
    }

    // ----- flags (issue #22)

    private void deliverGym(long account, LocalDate booked, long cents, String reference) {
        transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(booked, null, cents, "EUR", "Example Gym", null,
                "Fictional payment", TransactionStatus.BOOKED, reference, "raw " + reference)));
    }

    private void addGym() throws Exception {
        Map<String, String> gym = form("Example Gym", "private", "10.00", "monthly", today().toString());
        gym.put("counterparty", "Example Gym");
        assertThat(post("/fixed-costs", gym).statusCode()).isEqualTo(302);
    }

    @Test
    void aPriceChangeIsFlaggedOnThePageAndTheOverviewAndTheOwnerCanTakeItOverOrKeepTheOldPrice() throws Exception {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        addEnergy();
        long id = idOf("Example Energy");
        assertThat(get("/").body()).doesNotContain("need a look").doesNotContain("needs a look");

        deliverEnergy(account, today(), -15000, "REF-1");

        String page = get("/fixed-costs").body();
        assertThat(page).contains("The latest charge, booked " + DateText.longDate(today()) + ", was €150.00, not €100.00").contains("Use €150.00").contains("Keep €100.00");
        assertThat(get("/").body()).contains("Fixed costs: 1 needs a look").contains("id=\"fixed-cost-flags\"");

        long transaction = jdbc.sql("select id from transactions where reference = 'REF-1'").query(Long.class).single();
        assertThat(post("/fixed-costs/" + id + "/keep-amount", Map.of("transaction", Long.toString(transaction))).statusCode()).isEqualTo(302);
        assertThat(get("/fixed-costs").body()).doesNotContain("The latest charge, booked");
        assertThat(get("/").body()).doesNotContain("need a look").doesNotContain("needs a look");
        assertThat(jdbc.sql("select amount_cents from fixed_cost where id = ?").param(id).query(Long.class).single()).isEqualTo(10000);

        deliverEnergy(account, today(), -15000, "REF-2");
        long second = jdbc.sql("select id from transactions where reference = 'REF-2'").query(Long.class).single();
        assertThat(get("/fixed-costs").body()).contains("Use €150.00");
        assertThat(post("/fixed-costs/" + id + "/take-over-amount", Map.of("transaction", Long.toString(second))).statusCode()).isEqualTo(302);
        assertThat(jdbc.sql("select amount_cents from fixed_cost where id = ?").param(id).query(Long.class).single()).isEqualTo(15000);
        assertThat(get("/fixed-costs").body()).doesNotContain("The latest charge, booked").contains("id=\"paid-private\"");
    }

    @Test
    void answersToAFlagThatIsNotOpenAreRefusedWithStatus400AndStoreNothing() throws Exception {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        addEnergy();
        long id = idOf("Example Energy");
        deliverEnergy(account, today(), -15000, "REF-1");

        for (String path : new String[] {"/take-over-amount", "/keep-amount"}) {
            HttpResponse<String> refused = post("/fixed-costs/" + id + path, Map.of("transaction", "4711"));
            assertThat(refused.statusCode()).isEqualTo(400);
            assertThat(refused.body()).contains("the flag is no longer open");
            assertThat(post("/fixed-costs/" + id + path, Map.of("transaction", "not a number")).statusCode()).isEqualTo(400);
        }
        assertThat(post("/fixed-costs/" + id + "/mark-paid", Map.of("month", today().toString().substring(0, 7))).statusCode()).isEqualTo(400);
        assertThat(post("/fixed-costs/" + id + "/unskip", Map.of("month", today().toString().substring(0, 7))).statusCode()).isEqualTo(400);
        assertThat(post("/fixed-costs/" + id + "/skip", Map.of("month", "garbage")).statusCode()).isEqualTo(400);
        assertThat(jdbc.sql("select amount_cents from fixed_cost where id = ?").param(id).query(Long.class).single()).isEqualTo(10000);
        assertThat(jdbc.sql("select count(*) from fixed_cost_price_kept").query(Integer.class).single()).isZero();
    }

    @Test
    void aMissingChargeIsFlaggedAndTheOwnerCanMarkItPaidSkipItOrEndTheFixedCost() throws Exception {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        Map<String, String> gym = form("Example Gym", "private", "10.00", "monthly", today().minusDays(10).toString());
        gym.put("counterparty", "Example Gym");
        assertThat(post("/fixed-costs", gym).statusCode()).isEqualTo(302);
        long id = idOf("Example Gym");
        jdbc.sql("update fixed_cost set created_at = ? where id = ?").params(today().minusDays(60) + "T10:00:00Z", id).update();
        deliverEnergy(account, today(), -999, "REF-OTHER");

        String page = get("/fixed-costs").body();
        assertThat(page).contains("No payment arrived for the charge expected").contains(">Mark as paid<").containsPattern("Skip [A-Z][a-z]+<")
                .doesNotContain("End this fixed cost");
        assertThat(get("/fixed-costs/" + id).body()).as("End is on the cost's page").contains("End this fixed cost");
        assertThat(get("/").body()).contains("Fixed costs: 1 needs a look");
        Matcher month = Pattern.compile("name=\"month\" value=\"(\\d{4}-\\d{2})\"").matcher(page);
        assertThat(month.find()).isTrue();

        assertThat(post("/fixed-costs/" + id + "/skip", Map.of("month", month.group(1))).statusCode()).isEqualTo(302);
        assertThat(get("/fixed-costs").body()).doesNotContain("No payment arrived");
        assertThat(post("/fixed-costs/" + id + "/unskip", Map.of("month", month.group(1))).statusCode()).isEqualTo(302);
        assertThat(get("/fixed-costs").body()).contains("No payment arrived");
        assertThat(post("/fixed-costs/" + id + "/mark-paid", Map.of("month", month.group(1))).statusCode()).isEqualTo(302);
        assertThat(get("/fixed-costs").body()).doesNotContain("No payment arrived");
        assertThat(jdbc.sql("select count(*) from fixed_cost_paid where month = ?").param(month.group(1)).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void thisMonthsChargeCanBeSkippedAndTheSkipTakenBack() throws Exception {
        accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        post("/fixed-costs", form("Example Gym", "private", "10.00", "monthly", today().toString()));
        long id = idOf("Example Gym");
        String month = today().toString().substring(0, 7);

        assertThat(post("/fixed-costs/" + id + "/skip", Map.of("month", month)).statusCode()).isEqualTo(302);
        String page = get("/fixed-costs").body();
        assertThat(page).contains("Skipped this month").contains("Not this month (1)").doesNotContain("id=\"still-to-come-private\"");
        assertThat(get("/fixed-costs/" + id).body()).contains("Undo skip");
        assertThat(get("/").body()).doesNotContain("still to come this month");

        assertThat(post("/fixed-costs/" + id + "/unskip", Map.of("month", month)).statusCode()).isEqualTo(302);
        assertThat(get("/fixed-costs").body()).contains("id=\"still-to-come-private\"");
        assertThat(get("/fixed-costs/" + id).body()).doesNotContain("Undo skip");
    }

    @Test
    void twoOpenFlagsShowOneLineOnTheOverviewAndTheHeadlineNumberIsTheSameWithAndWithoutThem() throws Exception {
        long everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        accounts.addBalance(everyday, Money.eur(123456), today());
        addEnergy();
        addGym();
        String before = headlineAmount(get("/").body(), "Private free to spend");

        deliverEnergy(everyday, today(), -15000, "REF-1");
        deliverGym(everyday, today(), -2000, "REF-2");

        String overview = get("/").body();
        assertThat(overview).contains("Fixed costs: 2 need a look");
        assertThat(headlineAmount(overview, "Private free to spend")).isEqualTo(before);
    }

    @Test
    void aFixedCostOfAnArchivedAccountStillShowsTheStaleMarkOnThePageAndTheOverviewButTheTopLineDoesNotListIt() throws Exception {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        accounts.addBalance(account, Money.eur(1000), today().minusDays(90));
        Map<String, String> energy = form("Example Energy", "private", "100.00", "monthly", today().toString());
        energy.put("iban", "NL10SHOP0000000101");
        energy.put("account", Long.toString(account));
        assertThat(post("/fixed-costs", energy).statusCode()).isEqualTo(302);
        deliverEnergy(account, today().minusDays(30), -999, "REF-ARCHIVED"); // issue #703: it holds a transaction, so it can decide the age
        accounts.archive(account);

        assertThat(get("/fixed-costs").body()).contains("Matched against transactions").contains(StaleSign.SIGN).contains("not updated for 90 days");
        String overview = get("/").body();
        assertThat(overview).contains("Matched against transactions").contains("not updated for 90 days");
        assertThat(overview).as("the line at the top counts accounts in use only").doesNotContain("id=\"attention\"");
    }

    // ----- the owner's mark "this is a transfer to one of my own accounts" (issue #482)

    private int storedMark(String name) {
        return jdbc.sql("select transfer_by_hand from fixed_cost where name = ?").param(name).query(Integer.class).single();
    }

    @Test
    void theTransferBoxIsStoredOnlyWhenSentAndAnEditWithoutItClearsIt() throws Exception {
        assertThat(get("/fixed-costs/new").body()).contains("name=\"transfer\"").contains("This is a transfer to one of my own accounts")
                .doesNotContainPattern("name=\"transfer\"[^>]*checked");
        Map<String, String> marked = form("Example Wallet move", "private", "10.00", "monthly", today().toString());
        marked.put("transfer", "yes");
        assertThat(post("/fixed-costs", marked).statusCode()).isEqualTo(302);
        post("/fixed-costs", form("Example Plain", "private", "10.00", "monthly", today().toString()));
        assertThat(storedMark("Example Wallet move")).isEqualTo(1);
        assertThat(storedMark("Example Plain")).isZero();
        long id = idOf("Example Wallet move");

        assertThat(get("/fixed-costs/" + id + "/edit").body()).containsPattern("name=\"transfer\"[^>]*checked").doesNotContain("transfer-by-iban");

        assertThat(post("/fixed-costs/" + id, form("Example Wallet move", "private", "10.00", "monthly", today().toString())).statusCode())
                .isEqualTo(302);
        assertThat(storedMark("Example Wallet move")).as("a save without the box clears it").isZero();
    }

    @Test
    void aRefusedFormShowsTheBoxAsItWasSent() throws Exception {
        Map<String, String> refused = form("Example Wallet move", "private", "0,00", "monthly", today().toString());
        refused.put("transfer", "yes");

        HttpResponse<String> response = post("/fixed-costs", refused);

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).containsPattern("name=\"transfer\"[^>]*checked");
    }

    @Test
    void theEditFormSaysWhyWhenTheIbanAloneMakesTheCostATransfer() throws Exception {
        accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        Map<String, String> byIban = form("Example Saving", "private", "10.00", "monthly", today().toString());
        byIban.put("iban", "NL24XMPL0000000002");
        post("/fixed-costs", byIban);

        String edit = get("/fixed-costs/" + idOf("Example Saving") + "/edit").body();

        assertThat(edit).contains("transfer-by-iban").contains("Its IBAN is already one of your own");
        assertThat(edit).doesNotContainPattern("name=\"transfer\"[^>]*checked");
    }

    // ----- the Transfer mark on the list rows (issue #662)

    private static int count(String text, String word) {
        return text.split(java.util.regex.Pattern.quote(word), -1).length - 1;
    }

    @Test
    void theListMarksTheRowsThatCountAsATransferWithAWordAndOnlyThose() throws Exception {
        accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        Map<String, String> byHand = form("Example Wallet move", "private", "10.00", "monthly", today().toString());
        byHand.put("transfer", "yes");
        post("/fixed-costs", byHand);
        Map<String, String> byIban = form("Example Saving", "private", "20.00", "monthly", today().toString());
        byIban.put("iban", "NL24XMPL0000000002");
        post("/fixed-costs", byIban);
        post("/fixed-costs", form("Example Plain", "private", "30.00", "monthly", today().toString()));

        String page = get("/fixed-costs").body();

        assertThat(count(page, "Transfer to your own account: it counts in no budget")).as("the hand mark and the own IBAN, not the plain one").isEqualTo(2);
        assertThat(rowOf(page, "Example Wallet move")).contains("Transfer to your own account");
        assertThat(rowOf(page, "Example Saving")).contains("Transfer to your own account");
        assertThat(rowOf(page, "Example Plain")).doesNotContain("Transfer to your own account");
    }

    @Test
    void aPausedMarkedCostKeepsItsTransferWordInTheFoldedList() throws Exception {
        Map<String, String> byHand = form("Example Wallet move", "private", "10.00", "monthly", today().toString());
        byHand.put("transfer", "yes");
        post("/fixed-costs", byHand);
        post("/fixed-costs/" + idOf("Example Wallet move") + "/pause", Map.of());

        assertThat(rowOf(get("/fixed-costs").body(), "Example Wallet move")).contains("Transfer to your own account");
    }

    /** The markup of the row or list item that starts at the id of the named fixed cost and stops at the next one. */
    private String rowOf(String page, String name) {
        int at = page.indexOf("id=\"fixed-cost-" + idOf(name) + "\"");
        assertThat(at).as("a row for " + name).isNotNegative();
        int next = page.indexOf("id=\"fixed-cost-", at + 10);
        return page.substring(at, next < 0 ? page.length() : next);
    }

    // ----- refusals

    @Test
    void aRefusedFormIsShownAgainFilledInWithStatus400AndNothingIsStored() throws Exception {
        HttpResponse<String> refused = post("/fixed-costs", form("Example Gym", "private", "0,00", "monthly", today().toString()));

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("The amount must be more than zero.").contains("value=\"Example Gym\"");
        assertThat(post("/fixed-costs", form("  ", "private", "1,00", "monthly", today().toString())).body()).contains("Enter a name.");
        assertThat(post("/fixed-costs", form("Example Gym", "private", "1,00", "weekly", today().toString())).body())
                .contains("Choose how often it is charged.");
        assertThat(post("/fixed-costs", form("Example Gym", "family", "1,00", "monthly", today().toString())).statusCode()).isEqualTo(400);
        assertThat(post("/fixed-costs", form("Example Gym", "private", "1,00", "monthly", "tomorrow")).body()).contains("This is not a date.");
        assertThat(post("/fixed-costs", form("Example Gym", "private", "abc", "monthly", today().toString())).statusCode()).isEqualTo(400);
        Map<String, String> otherScope = form("Example Gym", "business", "1,00", "monthly", today().toString());
        long privateAccount = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        otherScope.put("account", Long.toString(privateAccount));
        assertThat(post("/fixed-costs", otherScope).body()).contains("This account is of the other scope.");
        assertThat(jdbc.sql("select count(*) from fixed_cost").query(Integer.class).single()).isZero();
    }

    @Test
    void ticksThatAreRefusedShowTheMessageAndAnUnknownIdIs404() throws Exception {
        post("/fixed-costs", form("Example Gym", "private", "120.00", "yearly", today().minusMonths(3).toString()));
        long id = idOf("Example Gym");

        HttpResponse<String> refused = post("/fixed-costs/" + id + "/tick", Map.of());

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("This fixed cost is not charged this month.");
        assertThat(post("/fixed-costs/999999/tick", Map.of()).statusCode()).isEqualTo(404);
        assertThat(post("/fixed-costs/999999/pause", Map.of()).statusCode()).isEqualTo(404);
        assertThat(post("/fixed-costs/999999", form("A", "private", "1,00", "monthly", today().toString())).statusCode()).isEqualTo(404);
        assertThat(get("/fixed-costs/999999/edit").statusCode()).isEqualTo(404);
    }

    @Test
    void endingWithAnInvalidDateOrBeforeTheFirstChargeIsRefused() throws Exception {
        post("/fixed-costs", form("Example Gym", "private", "10.00", "monthly", today().minusMonths(1).toString()));
        long id = idOf("Example Gym");

        assertThat(post("/fixed-costs/" + id + "/end", Map.of("endedOn", "soon")).statusCode()).isEqualTo(400);
        HttpResponse<String> early = post("/fixed-costs/" + id + "/end", Map.of("endedOn", today().minusMonths(2).toString()));
        assertThat(early.statusCode()).isEqualTo(400);
        assertThat(early.body()).contains("A fixed cost cannot end before its first charge.");
        assertThat(jdbc.sql("select count(*) from fixed_cost where ended_on is not null").query(Integer.class).single()).isZero();
    }

    // ----- proposals (issue #71)

    /** Three monthly charges of Example Telecom (an IBAN) ending today: a monthly proposal after detection. */
    private void telecomCharges(long account, String reference) {
        for (int back = 2; back >= 0; back--) {
            transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(today().minusMonths(back), null, -2000, "EUR",
                    "Example Telecom", "NL80SHOP0000000102", "Fictional payment", TransactionStatus.BOOKED, reference + back,
                    "raw " + reference + back)));
        }
    }

    private long proposalId() {
        return jdbc.sql("select id from fixed_cost_proposal").query(Long.class).single();
    }

    @Test
    void aProposalIsShownWithItsAgeAndChangesNoNumberUntilTheOwnerAddsIt() throws Exception {
        long everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        accounts.addBalance(everyday, Money.eur(123456), today());
        String before = headlineAmount(get("/").body(), "Private free to spend");
        telecomCharges(everyday, "TEL-");
        proposals.detect();

        String page = get("/fixed-costs/proposals").body();
        assertThat(page).contains("Found in your transactions").contains("Example Telecom").contains("€20.00").contains("every month")
                .contains("Private · 3 charges,").contains("the latest booked " + DateText.longDate(today())).contains("Add as fixed cost").contains("Not a fixed cost")
                .contains("id=\"proposals\"");
        String overview = get("/").body();
        assertThat(overview).contains("Fixed costs: 1 needs a look");
        assertThat(headlineAmount(overview, "Private free to spend")).as("a proposal changes no number").isEqualTo(before);
        assertThat(jdbc.sql("select count(*) from fixed_cost").query(Integer.class).single()).isZero();
        assertThat(fixedCosts.summary(Scope.PRIVATE).running()).isZero();
    }

    @Test
    void aProposalListsItsChargesInACollapsedDetailsAndNoProposalMeansNoList() throws Exception {
        assertThat(get("/fixed-costs").body()).doesNotContain("proposal-charges");
        long everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        telecomCharges(everyday, "TEL-");
        proposals.detect();

        String page = get("/fixed-costs/proposals").body();
        assertThat(page).contains("<details class=\"proposal-charges\">").contains("The charges").contains(DateText.shortDate(today(), today()))
                .contains(DateText.shortDate(today().minusMonths(1), today())).contains(DateText.shortDate(today().minusMonths(2), today())).contains("Everyday");
        assertThat(page.split("class=\"proposal-charges\"")[1].split("</details>")[0].split("<li").length - 1).isEqualTo(3);
        assertThat(page).doesNotContain("<details open");
    }

    /** The part of the page that is one proposal's row, up to the end of the proposals' list. */
    private static String proposalRows(String page) {
        return page.split("id=\"proposals\"")[1].split("id=\"rejections\"|</main>")[0];
    }

    /** One proposal's row out of the list, by its name. */
    private static String proposalRow(String rows, String name) {
        return java.util.Arrays.stream(rows.split("class=\"fixed-cost-proposal\"")).filter(row -> row.contains(">" + name + "<")).findFirst()
                .orElseThrow();
    }

    @Test
    void everyChargeOfAProposalLinksToItsTransaction() throws Exception {
        long everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        telecomCharges(everyday, "TEL-");
        proposals.detect();

        String rows = proposalRows(get("/fixed-costs/proposals").body());
        List<Long> ids = jdbc.sql("select id from transactions where reference like 'TEL-%'").query(Long.class).list();
        assertThat(ids).hasSize(3);
        for (long id : ids) {
            assertThat(rows).contains("href=\"/transactions/" + id + "\"");
        }
    }

    @Test
    void aProposalRowShowsTheCounterpartyIbanAndOnlyWhenThereIsOne() throws Exception {
        long everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        telecomCharges(everyday, "TEL-");
        for (int back = 2; back >= 0; back--) {
            transactions.deliver(everyday, Source.CSV, List.of(new DeliveredTransaction(today().minusMonths(back), null, -3000, "EUR",
                    "Example Gym", null, "Fictional membership", TransactionStatus.BOOKED, "GYM-" + back, "raw GYM-" + back)));
        }
        proposals.detect();

        String rows = proposalRows(get("/fixed-costs/proposals").body());
        String telecom = proposalRow(rows, "Example Telecom");
        String gym = proposalRow(rows, "Example Gym");
        assertThat(telecom).contains("IBAN NL80SHOP0000000102");
        assertThat(gym).doesNotContain("IBAN ");
    }

    @Test
    void theAddActionOfProposalRowsIsOutlinedSoThePageHasNoFilledButton() throws Exception {
        long everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        telecomCharges(everyday, "TEL-");
        proposals.detect();
        String one = get("/fixed-costs/proposals").body();
        assertThat(one).doesNotContain("filled").contains("class=\"button outlined\" href=\"/fixed-costs/new?proposal=");
        for (int back = 2; back >= 0; back--) {
            transactions.deliver(everyday, Source.CSV, List.of(new DeliveredTransaction(today().minusMonths(back), null, -3000, "EUR",
                    "Example Gym", null, "Fictional membership", TransactionStatus.BOOKED, "GYM-" + back, "raw GYM-" + back)));
        }
        proposals.detect();

        String two = get("/fixed-costs/proposals").body();
        assertThat(two).doesNotContain("filled");
        assertThat(two.split("class=\"button outlined\" href=\"/fixed-costs/new\\?proposal=").length - 1).isEqualTo(2);
    }

    @Test
    void aProposalRowShowsTheAccountConfirmingWouldPreselectAndNoneWhenTheChargesAreOnSeveral() throws Exception {
        long everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        long other = accounts.addManual("Other", Scope.PRIVATE, Kind.CURRENT, null).id();
        telecomCharges(everyday, "TEL-");
        proposals.detect();
        String before = proposalRows(get("/fixed-costs/proposals").body()).split("proposal-charges")[0];
        assertThat(before).contains("Account: Everyday");

        transactions.deliver(other, Source.CSV, List.of(new DeliveredTransaction(today().minusMonths(3), null, -2000, "EUR",
                "Example Telecom", "NL80SHOP0000000102", "Fictional payment", TransactionStatus.BOOKED, "TEL-X", "raw TEL-X")));
        proposals.detect();
        String after = proposalRows(get("/fixed-costs/proposals").body()).split("proposal-charges")[0];
        assertThat(after).doesNotContain("Account: ");
    }

    @Test
    void confirmingAProposalFillsTheAddFormInAndPostingItMakesTheFixedCostAndHidesTheProposal() throws Exception {
        long everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        telecomCharges(everyday, "TEL-");
        proposals.detect();
        long id = proposalId();

        String filled = get("/fixed-costs/new?proposal=" + id).body();
        assertThat(filled).containsPattern("name=\"name\"[^>]*value=\"Example Telecom\"").containsPattern("name=\"amount\"[^>]*value=\"20.00\"")
                .containsPattern("name=\"firstDue\"[^>]*value=\"" + today().minusMonths(2) + "\"").containsPattern("value=\"NL80SHOP0000000102\"")
                .containsPattern("value=\"monthly\"\\s+selected").containsPattern("name=\"counterparty\"[^>]*value=\"Example Telecom\"");

        Map<String, String> create = form("Example Telecom", "private", "20.00", "monthly", today().minusMonths(2).toString());
        create.put("counterparty", "Example Telecom");
        create.put("iban", "NL80SHOP0000000102");
        assertThat(post("/fixed-costs", create).statusCode()).isEqualTo(302);

        assertThat(jdbc.sql("select count(*) from fixed_cost").query(Integer.class).single()).isEqualTo(1);
        // Issue #182: the form starts at the oldest charge, so the back-fill links the whole run, not only the newest charge.
        assertThat(jdbc.sql("select count(*) from fixed_cost_match").query(Integer.class).single()).as("every charge of the run is linked").isEqualTo(3);
        String page = get("/fixed-costs").body();
        assertThat(page).doesNotContain("Found in your transactions").contains("id=\"paid-private\"");
        assertThat(get("/").body()).doesNotContain("need a look").doesNotContain("needs a look");
    }

    @Test
    void confirmingAProposalSelectsTheAccountTheChargesWereBookedOnAndPostingItMakesTheFixedCostOnThatAccountAndAPostedOtherAccountWins() throws Exception {
        long everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001").id();
        long other = accounts.addManual("Other", Scope.PRIVATE, Kind.CURRENT, null).id();
        telecomCharges(everyday, "TEL-");
        proposals.detect();
        long id = proposalId();

        String filled = get("/fixed-costs/new?proposal=" + id).body();
        assertThat(filled).containsPattern("value=\"" + everyday + "\"\\s+selected").doesNotContainPattern("value=\"" + other + "\"\\s+selected");

        Map<String, String> create = form("Example Telecom", "private", "20.00", "monthly", today().toString());
        create.put("counterparty", "Example Telecom");
        create.put("iban", "NL80SHOP0000000102");
        create.put("account", Long.toString(everyday));
        assertThat(post("/fixed-costs", create).statusCode()).isEqualTo(302);
        assertThat(jdbc.sql("select account_id from fixed_cost").query(Long.class).single()).isEqualTo(everyday);
        assertThat(get("/fixed-costs").body()).doesNotContain("Found in your transactions");
    }

    @Test
    void theAccountTheOwnerPostsInsteadOfTheProposedOneIsTheOneStored() throws Exception {
        long everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        long other = accounts.addManual("Other", Scope.PRIVATE, Kind.CURRENT, null).id();
        telecomCharges(everyday, "TEL-");
        proposals.detect();
        assertThat(get("/fixed-costs/new?proposal=" + proposalId()).body()).containsPattern("value=\"" + everyday + "\"\\s+selected");

        Map<String, String> create = form("Example Telecom", "private", "20.00", "monthly", today().toString());
        create.put("account", Long.toString(other));
        assertThat(post("/fixed-costs", create).statusCode()).isEqualTo(302);
        assertThat(jdbc.sql("select account_id from fixed_cost").query(Long.class).single()).isEqualTo(other);
    }

    @Test
    void aProposalWhoseChargesAreOnTwoAccountsLeavesTheAccountBlank() throws Exception {
        long everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        long other = accounts.addManual("Other", Scope.PRIVATE, Kind.CURRENT, null).id();
        telecomCharges(everyday, "TEL-");
        transactions.deliver(other, Source.CSV, List.of(new DeliveredTransaction(today().minusMonths(3), null, -2000, "EUR", "Example Telecom",
                "NL80SHOP0000000102", "Fictional payment", TransactionStatus.BOOKED, "TEL-X", "raw TEL-X")));
        proposals.detect();
        long id = proposalId();
        assertThat(get("/fixed-costs/new?proposal=" + id).body()).containsPattern("value=\"\"\\s+selected")
                .doesNotContainPattern("value=\"" + everyday + "\"\\s+selected").doesNotContainPattern("value=\"" + other + "\"\\s+selected");
    }

    @Test
    void aProposalWhoseChargesAreOnAnArchivedAccountLeavesTheAccountBlankAndPostingItIsNotRefused() throws Exception {
        long everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        telecomCharges(everyday, "TEL-");
        proposals.detect();
        long id = proposalId();
        accounts.archive(everyday);

        String filled = get("/fixed-costs/new?proposal=" + id).body();
        assertThat(filled).containsPattern("value=\"\"\\s+selected").doesNotContain("value=\"" + everyday + "\"");

        Map<String, String> create = form("Example Telecom", "private", "20.00", "monthly", today().toString());
        create.put("account", "");
        assertThat(post("/fixed-costs", create).statusCode()).isEqualTo(302);
        assertThat(jdbc.sql("select account_id from fixed_cost").query(Long.class).optional()).isEmpty();
    }

    @Test
    void rejectingAProposalHidesItAndUndoBringsItBackAndAStaleIdIsRefusedWithStatus400() throws Exception {
        long everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        telecomCharges(everyday, "TEL-");
        proposals.detect();
        long id = proposalId();

        assertThat(post("/fixed-costs/proposals/" + id + "/reject", Map.of()).statusCode()).isEqualTo(302);
        String page = get("/fixed-costs/proposals").body();
        assertThat(page).doesNotContain("id=\"proposals\"").contains("id=\"rejections\"").contains("Not fixed costs (1)")
                .contains("Example Telecom").contains("Undo");
        assertThat(get("/fixed-costs").body()).contains("Hidden proposals").doesNotContain("Found in your transactions (");
        assertThat(get("/").body()).doesNotContain("need a look").doesNotContain("needs a look");
        proposals.detect();
        assertThat(get("/fixed-costs/proposals").body()).as("still rejected after a new detection").doesNotContain("id=\"proposals\"");

        HttpResponse<String> again = post("/fixed-costs/proposals/" + id + "/reject", Map.of());
        assertThat(again.statusCode()).isEqualTo(400);
        assertThat(again.body()).contains("This proposal is no longer open");
        HttpResponse<String> stale = get("/fixed-costs/new?proposal=" + id);
        assertThat(stale.statusCode()).isEqualTo(400);
        assertThat(stale.body()).contains("This proposal is no longer open").containsPattern("name=\"name\"[^>]*value=\"\"");
        assertThat(get("/fixed-costs/new?proposal=4711").statusCode()).isEqualTo(400);

        long rejection = jdbc.sql("select id from fixed_cost_rejection").query(Long.class).single();
        assertThat(post("/fixed-costs/rejections/" + rejection + "/undo", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/fixed-costs/proposals").body()).contains("id=\"proposals\"").doesNotContain("id=\"rejections\"");
        HttpResponse<String> gone = post("/fixed-costs/rejections/" + rejection + "/undo", Map.of());
        assertThat(gone.statusCode()).isEqualTo(400);
        assertThat(gone.body()).contains("This rejection does not exist any more");
    }

    @Test
    void theOverviewLineCountsFlagsAndOpenProposalsTogether() throws Exception {
        long everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        addEnergy();
        deliverEnergy(everyday, today(), -15000, "REF-1");
        telecomCharges(everyday, "TEL-");
        for (int back = 2; back >= 0; back--) {
            transactions.deliver(everyday, Source.CSV, List.of(new DeliveredTransaction(today().minusMonths(back), null, -3000, "EUR",
                    "Example Gym", "NL53SHOP0000000103", "Fictional payment", TransactionStatus.BOOKED, "GYM-" + back, "raw gym " + back)));
        }
        proposals.detect();

        assertThat(get("/").body()).contains("Fixed costs: 3 need a look");
    }

    // ----- issue #194: the category of a fixed cost

    private long category(String name) {
        return jdbc.sql("select id from category where name = ?").param(name).query(Long.class).single();
    }

    /** A private fixed cost charged today whose newest matched payment was categorised by hand as {@code paymentCategory}. */
    private long telecomWithAMatchedPayment(Long ownCategory, String paymentCategory) {
        long everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        long id = fixedCosts.create("Example Telecom", Scope.PRIVATE, Money.parse("25.00"), finances.money.Rhythm.MONTHLY, today(),
                "Example Telecom", "NL53SHOP0000000103", null, ownCategory).id();
        transactions.deliver(everyday, Source.CSV, List.of(new DeliveredTransaction(today(), null, -2500, "EUR", "Example Telecom",
                "NL53SHOP0000000103", "Fictional payment", TransactionStatus.BOOKED, "TEL-1", "raw TEL-1")));
        long payment = jdbc.sql("select id from transactions where reference = 'TEL-1'").query(Long.class).single();
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, ?, '2026-01-01T10:00:00Z')")
                .params(payment, category(paymentCategory)).update();
        fixedCosts.matchPayments();
        assertThat(fixedCosts.month(id).payment()).isPresent();
        return id;
    }

    @Test
    void theFormHasACategoryChoiceWithNoCategoryAlwaysAnOption() throws Exception {
        String page = get("/fixed-costs/new").body();

        assertThat(page).contains("id=\"category\"").contains("name=\"category\"").contains(">No category</option>").contains(">Groceries (")
                .doesNotContain("Suggested from its latest payment");
    }

    @Test
    void savingWithACategoryStoresItAndTheListShowsItsName() throws Exception {
        Map<String, String> typed = form("Example Telecom", "private", "25.00", "monthly", today().toString());
        typed.put("category", Long.toString(category("Groceries")));

        assertThat(post("/fixed-costs", typed).statusCode()).isEqualTo(302);

        assertThat(fixedCosts.get(idOf("Example Telecom")).categoryId()).isEqualTo(category("Groceries"));
        assertThat(get("/fixed-costs/" + idOf("Example Telecom")).body()).contains("Category").contains("Groceries");
    }

    @Test
    void theEditFormOfAFixedCostWithoutACategoryOffersTheCategoryOfItsLatestPaymentAndStoresNothing() throws Exception {
        long id = telecomWithAMatchedPayment(null, "Shopping");

        String page = get("/fixed-costs/" + id + "/edit").body();

        assertThat(page).contains("<option value=\"" + category("Shopping") + "\" selected=\"selected\"")
                .contains("Suggested from its latest payment");
        assertThat(fixedCosts.get(id).categoryId()).as("nothing is stored until the owner saves").isNull();
    }

    @Test
    void aFixedCostThatAlreadyHasACategoryKeepsItAndOffersNothing() throws Exception {
        long id = telecomWithAMatchedPayment(category("Groceries"), "Shopping");

        String page = get("/fixed-costs/" + id + "/edit").body();

        assertThat(page).contains("<option value=\"" + category("Groceries") + "\" selected=\"selected\"")
                .doesNotContain("<option value=\"" + category("Shopping") + "\" selected=\"selected\"").doesNotContain("Suggested from its latest payment");
    }

    @Test
    void aRefusedCategoryShowsTheFormAgainWithWhatWasTypedAndStatus400() throws Exception {
        Map<String, String> typed = form("Example Telecom", "private", "25.00", "monthly", today().toString());
        typed.put("category", Long.toString(category("Business costs")));

        HttpResponse<String> response = post("/fixed-costs", typed);

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("This category is of the other scope.").contains("value=\"Example Telecom\"").contains("value=\"25.00\"");
        assertThat(jdbc.sql("select count(*) from fixed_cost").query(Long.class).single()).isZero();
    }

    @Test
    void theFormFromAProposalOffersTheCategoryOfItsNewestChargeAndStoresNothing() throws Exception {
        long everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        telecomCharges(everyday, "TEL-");
        proposals.detect();
        long newest = jdbc.sql("select id from transactions where reference = 'TEL-0'").query(Long.class).single();
        jdbc.sql("insert into transaction_category (transaction_id, category_id, set_at) values (?, ?, '2026-01-01T10:00:00Z')")
                .params(newest, category("Shopping")).update();

        String page = get("/fixed-costs/new?proposal=" + proposalId()).body();

        assertThat(page).contains("<option value=\"" + category("Shopping") + "\" selected=\"selected\"").contains("id=\"category-offered\"");
        assertThat(jdbc.sql("select count(*) from fixed_cost").query(Long.class).single()).isZero();
    }

    // ----- issue #389: a rule from a fixed cost

    @Test
    void aFixedCostWithACategoryOffersARuleFromItAndTheRuleFormStartsFilledIn() throws Exception {
        long id = fixedCosts.create("Example Telecom", Scope.PRIVATE, Money.parse("25.00"), finances.money.Rhythm.MONTHLY, today(),
                "Example Telecom", "NL53SHOP0000000103", null, category("Telecom")).id();
        long plain = fixedCosts.create("Example Gym", Scope.PRIVATE, Money.parse("30.00"), finances.money.Rhythm.MONTHLY, today(),
                "Example Gym", null, null, null).id();

        assertThat(get("/fixed-costs/" + id).body()).contains("href=\"/rules/new?fixedCost=" + id + "\"");
        assertThat(get("/fixed-costs/" + plain).body()).doesNotContain("href=\"/rules/new?fixedCost=" + plain + "\"");

        String form = get("/rules/new?fixedCost=" + id).body();
        assertThat(form).containsPattern("name=\"counterparty\"[^>]*value=\"Example Telecom\"").containsPattern("name=\"iban\"[^>]*value=\"NL53SHOP0000000103\"")
                .containsPattern("value=\"" + category("Telecom") + "\"[^>]*selected").containsPattern("value=\"private\"[^>]*checked")
                .containsPattern("value=\"out\"[^>]*checked");
        assertThat(jdbc.sql("select count(*) from category_rule").query(Long.class).single()).as("nothing is stored until the owner saves").isZero();
    }

    @Test
    void anUnknownFixedCostGivesTheEmptyRuleForm() throws Exception {
        HttpResponse<String> response = get("/rules/new?fixedCost=4711");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).containsPattern("name=\"counterparty\"[^>]*value=\"\"");
    }

    // ----- the new style (issue #313)

    /** The row of one fixed cost in the list (issue #727: a list item that is one link, no table). */
    private static String tableRow(String page, long id) {
        Matcher matcher = Pattern.compile("<li id=\"fixed-cost-" + id + "\">.*?</li>", Pattern.DOTALL).matcher(page);
        assertThat(matcher.find()).as("a row for fixed cost " + id).isTrue();
        return matcher.group();
    }

    @Test
    void aPaidCostShowsTheCheckAndOneStillToComeShowsItsDateTile() throws Exception {
        accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        assertThat(post("/fixed-costs", form("Example Landlord rent", "private", "100,00", "monthly", today().toString())).statusCode()).isEqualTo(302);
        assertThat(post("/fixed-costs", form("Example Gym", "private", "10,00", "monthly", today().toString())).statusCode()).isEqualTo(302);
        long rent = idOf("Example Landlord rent");
        long gym = idOf("Example Gym");
        assertThat(post("/fixed-costs/" + rent + "/tick", Map.of()).statusCode()).isEqualTo(302);

        String page = get("/fixed-costs").body();

        assertThat(tableRow(page, rent)).contains("class=\"date-paid\"").contains(">✓<").contains(">paid<");
        assertThat(tableRow(page, gym)).contains("class=\"date-tile\"").contains("class=\"tile-day\">" + DateText.tileDay(today()) + "<")
                .contains("class=\"tile-month\">" + DateText.tileMonth(today()) + "<");
        assertThat(get("/fixed-costs/" + rent).body()).contains("class=\"fc-word paid\"").contains("class=\"fc-sign\" aria-hidden=\"true\">✓<");
        assertThat(get("/fixed-costs/" + gym).body()).contains("class=\"fc-word planned\"").contains("Still to come this month");
        assertThat(page).doesNotContain("style=");
    }

    @Test
    void theSummaryWithTheAgeLineComesBeforeTheRowsAndTheAgeIsNeverFolded() throws Exception {
        accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        addEnergy();

        String page = get("/fixed-costs").body();
        String scope = page.substring(page.indexOf("id=\"scope-private\""));

        int total = scope.indexOf("class=\"summary-number");
        int basis = scope.indexOf("class=\"muted fixed-basis\"");
        int rows = scope.indexOf("id=\"still-to-come-private\"");
        assertThat(total).isPositive();
        assertThat(basis).isGreaterThan(total);
        assertThat(rows).isGreaterThan(basis);
        String beforeBasis = scope.substring(0, basis);
        assertThat(beforeBasis.split("<details", -1).length).as("no fold opens before the age line").isEqualTo(beforeBasis.split("</details>", -1).length);
    }

    @Test
    void aMissingChargeShowsTheWordMissingOnItsRowAndItsPageHasMarkPaidSkipAndEnd() throws Exception {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        Map<String, String> gym = form("Example Gym", "private", "10.00", "monthly", today().minusDays(10).toString());
        gym.put("counterparty", "Example Gym");
        assertThat(post("/fixed-costs", gym).statusCode()).isEqualTo(302);
        long id = idOf("Example Gym");
        jdbc.sql("update fixed_cost set created_at = ? where id = ?").params(today().minusDays(60) + "T10:00:00Z", id).update();
        deliverEnergy(account, today(), -999, "REF-OTHER");

        String row = tableRow(get("/fixed-costs").body(), id);
        String page = get("/fixed-costs/" + id).body();

        assertThat(row).as("one place per cause: the decision card says it").doesNotContain(">Missing<").doesNotContain("date passed").doesNotContain("<form");
        assertThat(get("/fixed-costs").body()).contains("class=\"decision-card\"").contains(">Missing<");
        assertThat(page).contains("action=\"/fixed-costs/" + id + "/mark-paid\"").contains("action=\"/fixed-costs/" + id + "/skip\"")
                .contains("action=\"/fixed-costs/" + id + "/end\"").containsPattern("name=\"month\" value=\"\\d{4}-\\d{2}\"");
    }

    @Test
    void aPriceChangeShowsTheWordPriceChangedOnItsRowAndItsPageHasUseAndKeep() throws Exception {
        long account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        addEnergy();
        long id = idOf("Example Energy");
        deliverEnergy(account, today(), -15000, "REF-1");

        String row = tableRow(get("/fixed-costs").body(), id);
        String page = get("/fixed-costs/" + id).body();

        assertThat(row).doesNotContain(">Price changed<").doesNotContain("<form");
        assertThat(get("/fixed-costs").body()).contains("class=\"decision-card\"").contains(">Price changed<");
        assertThat(page).contains("action=\"/fixed-costs/" + id + "/take-over-amount\"").contains("action=\"/fixed-costs/" + id + "/keep-amount\"")
                .contains("name=\"transaction\"");
    }

    @Test
    void proposalsAreOneLineAfterTheScopesAndNoProposalMeansNoLine() throws Exception {
        long everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        assertThat(post("/fixed-costs", form("Example Gym", "private", "10,00", "monthly", today().toString())).statusCode()).isEqualTo(302);
        assertThat(get("/fixed-costs").body()).doesNotContain("id=\"proposals\"");
        telecomCharges(everyday, "TEL-");
        proposals.detect();

        String page = get("/fixed-costs").body();

        assertThat(page).containsPattern("<p id=\"proposals\" class=\"proposals-line\">\\s*<a href=\"/fixed-costs/proposals\">Found in your transactions \\(1\\)</a>");
        assertThat(page.indexOf("id=\"proposals\"")).isGreaterThan(page.lastIndexOf("id=\"scope-"));
        String section = get("/fixed-costs/proposals").body();
        assertThat(section).contains("href=\"/fixed-costs/new?proposal=" + proposalId() + "\"")
                .contains("action=\"/fixed-costs/proposals/" + proposalId() + "/reject\"");
    }

    @Test
    void pausedAndEndedCostsAreInOneFoldAndResumeIsOnTheirPage() throws Exception {
        accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        assertThat(post("/fixed-costs", form("Example Gym", "private", "10,00", "monthly", today().minusMonths(2).toString())).statusCode()).isEqualTo(302);
        assertThat(post("/fixed-costs", form("Example Telecom", "private", "20,00", "monthly", today().minusMonths(2).toString())).statusCode()).isEqualTo(302);
        long gym = idOf("Example Gym");
        long telecom = idOf("Example Telecom");
        assertThat(get("/fixed-costs").body()).doesNotContain("fixed-costs-closed");
        assertThat(post("/fixed-costs/" + gym + "/pause", Map.of()).statusCode()).isEqualTo(302);
        assertThat(post("/fixed-costs/" + telecom + "/end", Map.of("endedOn", today().minusDays(1).toString())).statusCode()).isEqualTo(302);

        String page = get("/fixed-costs").body();

        assertThat(page).containsPattern("<details class=\"details fixed-costs-closed\">\\s*<summary>Paused and ended \\(2\\)</summary>");
        assertThat(page.substring(page.indexOf("fixed-costs-closed"))).contains("href=\"/fixed-costs/" + gym + "\"").contains("href=\"/fixed-costs/" + telecom + "\"")
                .doesNotContain("/resume\"");
        assertThat(get("/fixed-costs/" + gym).body()).contains("action=\"/fixed-costs/" + gym + "/resume\"");
        assertThat(get("/fixed-costs/" + telecom).body()).contains("action=\"/fixed-costs/" + telecom + "/resume\"");
    }

    @Test
    void theIntroAndTheHintAreBehindOneDetailsFoldAndAddingStaysAVisibleFilledButton() throws Exception {
        String page = get("/fixed-costs").body();

        assertThat(page).containsPattern("<details class=\"details fixed-costs-help\">\\s*<summary>Details</summary>\\s*<p>What leaves your accounts again and again")
                .contains("href=\"/reservations\"").contains("<a class=\"button filled\" href=\"/fixed-costs/new\">");
    }
}
