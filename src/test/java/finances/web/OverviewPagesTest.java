package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.FixedCostService;
import finances.accounts.Kind;
import finances.accounts.ReservationService;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.categories.CategoryService;
import finances.data.VisitMemory;
import finances.money.Money;
import finances.money.Rhythm;
import finances.sync.FakeAfterTaxSource;
import finances.testing.StaleSign;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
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
import org.springframework.ui.ExtendedModelMap;

/**
 * The overview as a card grid (issue #307) through the real application on a temporary data folder: every card, what is in it and what is
 * left out of it when it is empty. The older page tests keep the ids and texts of the single items. Dates are built from the clock.
 * Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OverviewPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final FakeAfterTaxSource SOURCE = startSource();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.outbound.after-tax.url", SOURCE::url);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-overview");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static FakeAfterTaxSource startSource() {
        try {
            return new FakeAfterTaxSource();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void removeDataFolder() throws IOException {
        SOURCE.close();
        try (Stream<Path> paths = Files.walk(DATA)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    OverviewController controller;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    AccountService accounts;

    @Autowired
    TransactionService transactions;

    @Autowired
    FixedCostService fixedCosts;

    @Autowired
    ReservationService reservations;

    @Autowired
    CategoryService categories;

    @Autowired
    Clock clock;

    @Autowired
    finances.accounts.IncomeProposalService incomeProposals;

    @BeforeEach
    void emptyDatabase() {
        jdbc.sql("update appearance set menu_pages = 'all'").update(); // every page has its link and its line on Today (issue #846)
        // Net worth counts the balances of the business accounts here; the other choices are in BusinessInNetWorthPagesTest.
        jdbc.sql("update appearance set net_worth_business = 'accounts'").update();
        jdbc.sql("update review_inbox_start set start_date = '2000-01-01' where id = 1").update(); // fixed past booking dates (issue #309)
        for (String table : new String[] {"after_tax_reserved", "after_tax_value", "after_tax_fetch", "transfer_choice", "fixed_cost_proposal", "fixed_cost_rejection", "savings_goal", "fixed_cost_paid",
                "fixed_cost_unpaid", "fixed_cost_skipped", "fixed_cost_match", "fixed_cost_price_kept", "fixed_cost", "reservation", "budget",
                "income_choice", "income_expected", "income_source", "transaction_split_part", "transaction_split", "transaction_category",
                "income_proposal_charge", "income_proposal", "income_rejection", "sync_run", "bank_account", "bank_consent", "transactions", "balance", "account"}) {
            jdbc.sql("delete from " + table).update();
        }
    }

    // ----- helpers

    private String overview() throws Exception {
        HttpResponse<String> response = CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        return response.body();
    }

    /** The headline block of Today up to the small figures beside it: the number, its sentence, its age and the build-up link. */
    private static String headlineMain(String page) {
        int from = page.indexOf("id=\"headlines\"");
        assertThat(from).as("the headline block").isPositive();
        return page.substring(from, page.indexOf("</section>", from));
    }

    /** The small figures beside the number: still to come, net worth and runway, each with its own age line. */
    private static String headlineSide(String page) {
        int from = page.indexOf("class=\"headline-side\"");
        assertThat(from).as("the small figures").isPositive();
        return page.substring(from, page.indexOf("class=\"today-grid\"", from));
    }

    private String page(String path) throws Exception {
        HttpResponse<String> response = CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(path).isEqualTo(200);
        return response.body();
    }

    private static int count(String page, String part) {
        return page.split(java.util.regex.Pattern.quote(part), -1).length - 1;
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    /** What shows before a fold is opened: the page without the folds that hold rows. */
    private static String inView(String html) {
        return html.replaceAll("(?s)<details class=\"details\">.*?</details>", "");
    }

    /** The html of one card: from its id to the start of the next card (or the end of the grid). */
    private static String card(String page, String id) {
        int from = page.indexOf("id=\"" + id + "\"");
        assertThat(from).as("card " + id).isGreaterThanOrEqualTo(0);
        int next = page.indexOf("<section class=\"card\"", from);
        return page.substring(from, next < 0 ? page.indexOf("</main>", from) : next);
    }

    private long account(String name, Scope scope, Kind kind, long cents, LocalDate balanceDate) {
        long id = accounts.addManual(name, scope, kind, "").id();
        accounts.addBalance(id, Money.eur(cents), balanceDate);
        return id;
    }

    private void deliver(long to, long cents, String reference, LocalDate date) {
        transactions.deliver(to, Source.CSV, List.of(new DeliveredTransaction(date, null, cents, "EUR", "Sam Voorbeeld", null, "Move " + reference,
                TransactionStatus.BOOKED, reference, "raw " + reference)));
    }

    // ----- spent this month (docs/decisions/spending-this-month.md)

    private void spend(long account, LocalDate day, long cents, String shop, String category) {
        String reference = "s" + jdbc.sql("select count(*) from transactions").query(Long.class).single();
        transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(day, null, -cents, "EUR", shop, null, "Fictional", TransactionStatus.BOOKED,
                reference, "raw " + reference)));
        if (category != null) {
            categories.setHand(jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single(), categoryId(category));
        }
    }

    private long categoryId(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    @Test
    void todayOpensWithWhatWasSpentThisMonthByCategoryAgainstTheUsual() throws Exception {
        assertThat(overview()).as("nothing to add up yet").doesNotContain("id=\"spent-card\"");
        long everyday = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 123_456, today());
        java.time.YearMonth month = java.time.YearMonth.from(today());
        spend(everyday, month.minusMonths(1).atDay(1), 4000, "Corner Grocery", "Groceries");
        spend(everyday, today(), 10000, "Corner Grocery", "Groceries");
        spend(everyday, today(), 1234, "Example Gym", null);

        String page = overview();
        assertThat(page.indexOf("id=\"spent-card\"")).as("before the free to spend number").isPositive().isLessThan(page.indexOf("id=\"headlines\""));
        String card = page.substring(page.indexOf("id=\"spent-card\""), page.indexOf("id=\"headlines\""));
        assertThat(card).contains("Spent this month").contains("€112.34").contains("€72.34 more than usual").contains("Groceries").contains("€60.00 more than usual")
                .contains("href=\"/spending?month=" + month + "&amp;category=" + categoryId("Groceries") + "\"")
                .contains("href=\"/spending?month=" + month + "&amp;category=none\"").contains("href=\"/monthly-review?month=" + month + "\"");
        assertThat(card.indexOf("Groceries")).isLessThan(card.indexOf("Not categorised"));
    }

    @Test
    void theLastSevenDaysAreOneLineAgainstAUsualWeek() throws Exception {
        long everyday = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 123_456, today());
        spend(everyday, today().minusDays(1), 2500, "Corner Grocery", "Groceries");
        spend(everyday, today(), 7700, "Corner Grocery", "Groceries");
        assertThat(overview()).as("no usual week yet").contains("<span>Last seven days, up to yesterday: €25.00</span>\n          \n");

        for (int back = 1; back <= 5; back++) {
            spend(everyday, today().minusDays(1).minusWeeks(back), 1000, "Corner Grocery", "Groceries");
        }

        assertThat(overview()).contains("<span>Last seven days, up to yesterday: €25.00</span>").contains("<span class=\"muted\">€15.00 more than usual</span>");
    }

    @Test
    void aCategoryThatRunsWellAboveItsUsualSaysSoAndIsListedWhateverItsSize() throws Exception {
        long everyday = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 123_456, today());
        YearMonth month = YearMonth.from(today());
        String[] larger = {"Groceries", "Housing", "Shopping", "Transport", "Health"};
        for (int back = 1; back <= 3; back++) {
            spend(everyday, month.minusMonths(back).atDay(1), 1000, "Example Gym", "Eating out");
            for (String category : larger) {
                spend(everyday, month.minusMonths(back).atDay(1), 50_000, "Corner Grocery", category);
            }
        }
        for (String category : larger) {
            spend(everyday, today(), 50_000, "Corner Grocery", category);
        }
        for (int i = 0; i < 3; i++) {
            spend(everyday, today(), 2000, "Example Gym", "Eating out");
        }
        spend(everyday, today(), 100, "Example Telecom", "Telecom");
        spend(everyday, today(), 100, "Example Energy", "Energy");

        String page = overview();
        String card = page.substring(page.indexOf("id=\"spent-card\""), page.indexOf("id=\"headlines\""));
        assertThat(card).contains(">Eating out</a>").contains("<span class=\"row-detail high\">Well above usual: €50.00 more</span>").containsOnlyOnce("Well above usual");
    }

    @Test
    void howSoonACategoryIsWellAboveUsualIsForTheOwnerToSay() throws Exception {
        long everyday = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 123_456, today());
        for (int back = 1; back <= 3; back++) {
            spend(everyday, YearMonth.from(today()).minusMonths(back).atDay(1), 4000, "Example Gym", "Eating out");
        }
        spend(everyday, today(), 3000, "Example Gym", "Eating out");
        spend(everyday, today(), 3000, "Example Gym", "Eating out");
        try {
            assertThat(overview()).as("two payments are too few").doesNotContain("Well above usual");
            jdbc.sql("update automation_settings set spending_warning = 'more' where id = 1").update();
            assertThat(overview()).contains("Well above usual: €20.00 more");
            jdbc.sql("update automation_settings set spending_warning = 'fewer' where id = 1").update();
            assertThat(overview()).doesNotContain("Well above usual");
        } finally {
            jdbc.sql("update automation_settings set spending_warning = 'normal' where id = 1").update();
        }
    }

    @Test
    void billsAreApartFromEverydaySpendingOnToday() throws Exception {
        long everyday = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 123_456, today());
        YearMonth month = YearMonth.from(today());
        spend(everyday, today(), 95_000, "Example Landlord", "Housing");
        spend(everyday, today(), 1234, "Corner Grocery", "Groceries");
        fixedCosts.create("Rent", Scope.PRIVATE, Money.parse("950.00"), Rhythm.MONTHLY, today(), "Example Landlord", null, null);

        String page = overview();
        String card = page.substring(page.indexOf("id=\"spent-card\""), page.indexOf("id=\"headlines\""));
        assertThat(card).contains("Everyday spending this month").contains("<p class=\"spent-number amount\">€12.34</p>").contains(">Bills</a>").contains("€950.00")
                .contains(">All spending</a>").contains("€962.34").contains("href=\"/spending/payees?month=" + month + "\"")
                .as("only the rent was in it").doesNotContain(">Housing</a>");
        assertThat(page("/spending?category=" + categoryId("Housing"))).contains("€950.00 of it is bills").contains(">Bill</span>");
        assertThat(page("/spending/payees")).contains("<h2>Everyday spending</h2>").contains(">€12.34</strong>").contains("Without €950.00 of bills").contains(">Corner Grocery</a>")
                .doesNotContain("Example Landlord");
    }

    @Test
    void theUsualSaysThatItHoldsBillsWhenNoneIsPaidYetThisMonth() throws Exception {
        long everyday = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 123_456, today());
        spend(everyday, today().minusMonths(1).withDayOfMonth(1), 95_000, "Example Landlord", "Housing");
        spend(everyday, today(), 1234, "Corner Grocery", "Housing");
        fixedCosts.create("Rent", Scope.PRIVATE, Money.parse("950.00"), Rhythm.MONTHLY, today().minusMonths(1).withDayOfMonth(1), "Example Landlord", null, null);

        assertThat(page("/spending/payees")).contains("<h2>Everyday spending</h2>").contains("usually they are €950.00");
        assertThat(page("/spending?category=" + categoryId("Housing"))).contains("Your usual includes €950.00 of bills.");
    }

    @Test
    void anAccountThatWasNotDeliveredForDaysIsNamedOnceUnderTheTotal() throws Exception {
        long everyday = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 123_456, today());
        spend(everyday, today().minusMonths(1).withDayOfMonth(1), 1000, "Corner Grocery", "Groceries");
        assertThat(overview()).as("delivered today").doesNotContain("Part of this month may be missing");

        jdbc.sql("update account set transactions_delivered_at = ?").param(clock.instant().minus(java.time.Duration.ofDays(5)).toString()).update();

        for (String path : new String[] {"/", "/monthly-review", "/spending?category=none", "/spending/payees"}) {
            assertThat(page(path)).as(path).containsOnlyOnce("Part of this month may be missing").contains("Example Bank current: its latest delivery was on");
        }
    }

    @Test
    void businessSpendingAndAnotherMonthAreNotInTheSpendingOfToday() throws Exception {
        long everyday = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 123_456, today());
        long business = account("Example Bank business", Scope.BUSINESS, Kind.CURRENT, 123_456, today());
        spend(everyday, today().withDayOfMonth(1), 1000, "Corner Grocery", "Groceries");
        spend(business, today(), 9900, "Example Telecom", null);

        String page = overview();
        String card = page.substring(page.indexOf("id=\"spent-card\""), page.indexOf("id=\"headlines\""));
        assertThat(card).contains("€10.00").doesNotContain("€99.00").doesNotContain("€109.00").contains("No earlier months to compare with.");
    }

    // ----- the grid

    @Test
    void theSectionsComeInOrderAfterTheHeadlineBlockAndAnEmptyInstallationSaysSoInEach() throws Exception {
        String page = overview();

        int headlines = page.indexOf("id=\"headlines\"");
        int needs = page.indexOf("id=\"setup\"");
        int still = page.indexOf("id=\"still-to-come\"");
        int budgets = page.indexOf("id=\"budgets-card\"");
        int accountsCard = page.indexOf("id=\"accounts-card\"");
        assertThat(headlines).isPositive();
        assertThat(needs).isGreaterThan(headlines);
        assertThat(still).isGreaterThan(needs);
        assertThat(budgets).isGreaterThan(still);
        assertThat(accountsCard).isGreaterThan(budgets);
        assertThat(page).contains("<h1>Today</h1>").contains("<title>Today").contains(">Set up your dashboard</h2>").contains(">Still to come this month</h2>")
                .contains(">Budgets</h2>").contains(">Accounts</h2>").doesNotContain("id=\"reserved-card\"").doesNotContain("id=\"wealth-card\"");
        assertThat(count(page, "<h1")).isEqualTo(1);
        assertThat(headlineMain(page)).contains("Not shown: there is no private current account yet.").doesNotContain("headline-number");
        assertThat(page).as("the setup list takes the place of Needs you while there is nothing yet").doesNotContain("Nothing needs you").doesNotContain("id=\"needs-you\"");
        assertThat(card(page, "setup")).contains("Link your banks").contains("0 of 5 done").doesNotContain("id=\"review-inbox\"")
                .doesNotContain("id=\"forecast-warning\"").doesNotContain("id=\"transfer-proposals\"").doesNotContain("id=\"fixed-cost-flags\"")
                .doesNotContain("need-card");
        assertThat(card(page, "still-to-come")).contains("No fixed costs are left for this month.").contains("href=\"/fixed-costs\"");
        assertThat(card(page, "budgets-card")).doesNotContain("All budgets are on track.").doesNotContain("Read from transactions")
                .contains("href=\"/budgets\"");
        assertThat(page).as("no figure, so no empty dark panel under the headline (issue #845)").doesNotContain("headline-side").doesNotContain("Net worth today")
                .doesNotContain("id=\"runway-line\"");
        assertThat(card(page, "budgets-card")).as("the Budgets card says so, as its neighbours do (issue #845)").contains("id=\"budgets-none\"").contains("No budgets in this month.");
        assertThat(card(page, "accounts-card")).contains("No accounts yet").contains("class=\"button outlined\" href=\"/accounts/new\"").doesNotContain("Sync now");
        assertThat(page).doesNotContain("style=").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
    }

    @Test
    void theSidePanelShowsWhenOnlyOneFigureIsThereAndTheBudgetsSentenceGoesWhenABudgetIs() throws Exception {
        account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 123_456, today());
        String page = overview();
        assertThat(page).as("net worth alone").contains("class=\"headline-side\"").contains("id=\"headline-wealth\"");
        assertThat(card(page, "budgets-card")).contains("id=\"budgets-none\"");

        budget(privateCategory());
        assertThat(card(overview(), "budgets-card")).as("a budget in this month").doesNotContain("id=\"budgets-none\"");
    }

    @Test
    void theNumberLinksToItsBuildUpAndTheOtherScopesAreOneLinkAwayWithoutAnyScript() throws Exception {
        account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 123_456, today());
        account("Example Bank business", Scope.BUSINESS, Kind.CURRENT, 10_000, today());

        String page = overview();

        String main = headlineMain(page);
        assertThat(main).contains("Private free to spend").contains("href=\"/build-up/private\"").contains("€1,234.56").contains("data-badge=\"age\"")
                .contains("Your private current accounts, minus what is reserved for private costs.").contains("class=\"headline-number amount\"");
        assertThat(main).as("the two numbers are never added up").doesNotContain("1,334.56");
        assertThat(main).contains("role=\"group\"").contains("href=\"/?scope=business\"").contains("href=\"/?scope=total\"").doesNotContain("<button");
        assertThat(count(main, "aria-current=")).as("exactly one current scope").isEqualTo(1);
        assertThat(main).containsPattern("aria-current=\"true\"[^>]*>Private</a>");
        assertThat(headlineSide(page)).as("net worth is its own figure, with its own link and age").contains("Net worth today").contains("€1,334.56")
                .contains("href=\"/wealth\"").contains("data-badge=\"age\"");
        assertThat(page).satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
    }

    @Test
    void anUnknownOrMissingScopeIsPrivateAndNeverAnError() throws Exception {
        account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 123_456, today());

        for (String path : new String[] {"/?scope=nonsense", "/?scope=", "/?scope=PRIVATE", "/?scope=business&scope=total"}) {
            String main = headlineMain(page(path));
            assertThat(main).as(path).contains("Private free to spend").contains("€1,234.56").containsPattern("aria-current=\"true\"[^>]*>Private</a>");
        }
        assertThat(headlineMain(page("/?scope=business"))).contains("Business available").containsPattern("aria-current=\"true\"[^>]*>Business</a>");
        assertThat(headlineMain(page("/?scope=total"))).contains("Yours in total").containsPattern("aria-current=\"true\"[^>]*>Yours in total</a>");
    }

    @Test
    void theSyncNoticeKeepsWorkingOnTheNewPage() throws Exception {
        assertThat(page("/?sync=done&ok=2&failed=0")).contains("class=\"notice\"").contains("Accounts synced: 2");
    }

    @Test
    void whatNeedsYouIsAtMostThreeCardsInTheOrderOfUrgencyAndTheRestAreLinksWithTheirIds() throws Exception {
        long current = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 100_000, today());
        long savings = account("Sample Savings Bank savings", Scope.PRIVATE, Kind.SAVINGS, 50_000, today());
        long old = account("Old Manual Account", Scope.PRIVATE, Kind.CURRENT, 1_000, today().minusDays(400));
        deliver(current, -10_000, "N-OUT", today().minusDays(3));
        deliver(savings, 10_000, "N-IN", today().minusDays(3));
        fixedCosts.create("Example Landlord", Scope.PRIVATE, Money.eur(120_000), Rhythm.MONTHLY, today().plusDays(3), null, null, null);
        for (int back = 2; back >= 0; back--) {
            transactions.deliver(current, Source.CSV, List.of(new DeliveredTransaction(today().minusMonths(back), null, 100_000, "EUR", "Example Client BV",
                    "NL53SHOP0000000103", "Fictional payment", TransactionStatus.BOOKED, "N-CLI-" + back, "raw N-CLI-" + back)));
        }
        incomeProposals.detect();

        String page = overview();
        String needs = card(page, "needs-you");
        String causes = card(page, "out-of-date");

        assertThat(needs).doesNotContain("Nothing needs you").contains("4 things need you").doesNotContain("id=\"attention\"");
        assertThat(count(needs, "<article class=\"need-card")).as("at most three cards").isEqualTo(3);
        assertThat(page.indexOf("id=\"out-of-date\"")).as("why figures are out of date comes before what else waits").isLessThan(page.indexOf("id=\"needs-you\""));
        assertThat(needs.indexOf("id=\"forecast-warning\"")).isLessThan(needs.indexOf("id=\"review-inbox\""));
        assertThat(causes).containsOnlyOnce("id=\"attention\"").contains("not updated for").contains("href=\"/accounts/" + old + "\"").contains(">Old Manual Account</a>");
        assertThat(needs).containsOnlyOnce("id=\"forecast-warning\"").contains("href=\"/forecast\"");
        String forecastCard = needs.substring(needs.indexOf("id=\"forecast-warning\""));
        forecastCard = forecastCard.substring(0, forecastCard.indexOf("</article>"));
        String largeText = forecastCard.substring(forecastCard.indexOf("class=\"need-count\""));
        largeText = largeText.substring(0, largeText.indexOf("</p>"));
        assertThat(largeText).as("the card's large text is the amount (hard rule 9: its age is beside it)").contains("€");
        assertThat(forecastCard).contains("forecast-age");
        assertThat(needs).containsOnlyOnce("id=\"review-inbox\"").contains("href=\"/review\"").contains("to categorise");
        String also = needs.substring(needs.indexOf("class=\"also-list\""));
        assertThat(needs.substring(0, needs.indexOf("class=\"also-list\""))).as("the third is a card").contains("id=\"transfer-proposals\"");
        assertThat(needs).as("the fourth is a link in the line of links").containsOnlyOnce("id=\"income-proposals\"");
        assertThat(also).contains("<a id=\"income-proposals\" href=\"/review/income\">").contains("1 possible income source to look at");
        assertThat(count(needs.substring(0, needs.indexOf("class=\"also-list\"")), "<article class=\"need-card")).isEqualTo(3);
        assertThat(count(also, "<a id=")).as("one link").isEqualTo(1);
        assertThat(needs).as("a sign beside the cards that warn, hidden from a screen reader").contains("<span class=\"need-sign\" aria-hidden=\"true\">!</span>");
        assertThat(causes).as("the first fix is the filled button of the page").containsPattern("class=\"button cause-action filled\" href=\"/accounts/" + old + "\"");
        assertThat(needs).as("so the cards have outlined ones").doesNotContain("need-action filled")
                .containsPattern("class=\"button need-action outlined\" href=\"/forecast\"");
    }

    @Test
    void aFailedNotificationAttemptShowsNothingWhenNoChannelIsConfigured() throws Exception {
        account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 100_000, today()); // without an account the setup list takes the place of the card
        jdbc.sql("insert into notification_attempts (at, kind, outcome, reason, status) values (:at, 'test', 'failed', 'status', 500)")
                .param("at", Instant.now().toString()).update();
        try {
            String needs = card(overview(), "needs-you");

            assertThat(needs).doesNotContain("notification-channel").doesNotContain("could not be sent");
        } finally {
            jdbc.sql("delete from notification_attempts").update();
        }
    }

    /** A day that is still to come this month: in this many days, or the last day of the month when that is sooner, so the tests also hold at the end of a month. */
    private LocalDate thisMonth(int days) {
        LocalDate last = java.time.YearMonth.from(today()).atEndOfMonth();
        LocalDate day = today().plusDays(days);
        return day.isAfter(last) ? last : day;
    }

    @Test
    void fixedCostsStillToComeHaveADateTileAndReservationsHaveTheirOwnCardAndTheNoteIsOneSentence() throws Exception {
        account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 900_000, today());
        fixedCosts.create("Example Landlord", Scope.PRIVATE, Money.eur(120_000), Rhythm.MONTHLY, thisMonth(3), null, null, null);
        reservations.create("Holiday", Scope.PRIVATE, Money.eur(60_000), today().plusMonths(1).plusDays(5), false, Money.zero());
        LocalDate due = thisMonth(3);

        String page = overview();
        String still = card(page, "still-to-come");

        assertThat(still).contains("Fixed costs still to come this month, Private: €1,200.00").contains("Example Landlord").contains("href=\"/fixed-costs\"")
                .doesNotContain("No fixed costs are left for this month.").doesNotContain("Reservations, Private");
        assertThat(still).as("a date tile with the day and the month").contains("class=\"date-tile\"")
                .contains("<span aria-hidden=\"true\" class=\"tile-day\">" + DateText.tileDay(due) + "</span>")
                .contains("<span aria-hidden=\"true\" class=\"tile-month\">" + DateText.tileMonth(due) + "</span>");
        int note = still.indexOf("Shown beside the numbers above and not subtracted from them.");
        assertThat(note).isPositive();
        assertThat(still.lastIndexOf("<details class=\"help\"", note)).as("the note is a muted sentence, no longer behind a ?").isNegative();
        String reserved = card(page, "reserved-card");
        assertThat(reserved).contains("Reservations, Private").contains("Reserved: ").contains("Holiday").contains("href=\"/reservations\"");
    }

    @Test
    void theCostsStillToComeAreFoldedUnderTheirTotalAndTheTotalIsNotInTheHeadlineBlockAsWell() throws Exception {
        long current = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 900_000, today());
        deliver(current, -1_000, "F-FOLD", today());
        fixedCosts.create("Example Landlord", Scope.PRIVATE, Money.eur(120_000), Rhythm.MONTHLY, thisMonth(3), null, "NL10SHOP0000000101", current);
        fixedCosts.create("Example Gym", Scope.PRIVATE, Money.eur(2_000), Rhythm.MONTHLY, thisMonth(4), null, null, null);

        String page = overview();
        String still = card(page, "still-to-come");
        int total = still.indexOf("Private: €1,220.00");
        int fold = still.indexOf("<details class=\"details\">");
        assertThat(total).as("the total is in view").isPositive().isLessThan(fold);
        assertThat(still.substring(fold)).contains("Show 2 costs</span></summary>").contains("Example Landlord").contains("Example Gym");
        assertThat(inView(still)).as("the age stays in view, the rows do not").contains("Matched against transactions").doesNotContain("Example Gym");
        assertThat(count(page, "€1,220.00")).as("said once").isEqualTo(count(still, "€1,220.00"));
    }

    @Test
    void aBudgetThatIsOnTrackIsFoldedAndOneNearItsLimitIsInView() throws Exception {
        long current = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 900_000, today());
        var names = categories.categories().stream().filter(c -> c.scope() == Scope.PRIVATE).toList();
        budget(names.get(0).id());
        budget(names.get(1).id());
        spend(current, 34_000, names.get(1).id(), "F-NEAR");

        String budgets = card(overview(), "budgets-card");
        int fold = budgets.indexOf("<details class=\"details\">");
        assertThat(budgets.substring(0, fold)).contains(names.get(1).name()).contains("Near the limit").doesNotContain(names.get(0).name());
        assertThat(budgets.substring(fold)).contains("Show 1 other budget</summary>").contains(names.get(0).name()).contains("Read from transactions");
    }

    /** One statement on the way that is not a plain read would switch the memory off, and the page would only be slower: nothing else would tell. */
    @Test
    void nothingTodayReadsEndsTheMemoryOfTheVisit() {
        account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 900_000, today());
        fixedCosts.create("Example Landlord", Scope.PRIVATE, Money.eur(120_000), Rhythm.MONTHLY, today(), "Example Landlord", null, null);
        VisitMemory.begin();
        try {
            controller.overview(null, 0, 0, null, null, new ExtendedModelMap());

            assertThat(VisitMemory.isOn()).isTrue();
        } finally {
            VisitMemory.end();
        }
    }

    @Test
    void moreThanFiveFixedCostsStillToComeGiveFiveRowsAndTheLinkToAllOfThem() throws Exception {
        account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 900_000, today());
        for (int i = 1; i <= 7; i++) {
            fixedCosts.create("Example Cost " + i, Scope.PRIVATE, Money.eur(1_000 * i), Rhythm.MONTHLY, today(), null, null, null);
        }

        String still = card(overview(), "still-to-come");

        assertThat(count(still, "<li class=\"date-row")).isEqualTo(5);
        assertThat(still).contains("And 2 more").contains("All fixed costs");
    }

    @Test
    void anOverdueFixedCostShowsTheSignAndTheWordInPlaceOfTheTile() throws Exception {
        account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 900_000, today());
        fixedCosts.create("Example Landlord", Scope.PRIVATE, Money.eur(120_000), Rhythm.MONTHLY, today().minusDays(1), null, null, null);
        // A charge date earlier this month is overdue only when the month has such a day: otherwise the cost is not due yet and the row has its tile.
        String still = card(overview(), "still-to-come");

        if (today().getDayOfMonth() > 1) {
            assertThat(still).contains("date passed, not marked as paid").contains("class=\"date-tile overdue\"").doesNotContain("class=\"tile-month\"");
        }
    }

    @Test
    void theOverviewsReservationsHaveTheTotalLargeAndABarWithTheWordsBesideIt() throws Exception {
        account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 900_000, today());
        reservations.create("Holiday", Scope.PRIVATE, Money.eur(60_000), today().plusMonths(1).plusDays(5), false, Money.eur(15_000));

        String reserved = card(overview(), "reserved-card");

        String block = reserved.substring(reserved.indexOf("class=\"reservations-glance\""));
        assertThat(block).contains("class=\"scope-total\"").contains("class=\"progress reserved\"").contains("<progress max=\"100\" value=\"25\"")
                .contains("Reserved €150.00 of €600.00").contains("Holiday");
    }

    @Test
    void onlyReservationsOfTheBusinessShowNoFixedCostsLine() throws Exception {
        account("Example Bank business", Scope.BUSINESS, Kind.CURRENT, 900_000, today());
        reservations.create("Example Insurance", Scope.BUSINESS, Money.eur(60_000), today().plusMonths(2), false, Money.zero());

        String page = overview();

        assertThat(card(page, "still-to-come")).doesNotContain("Fixed costs still to come").doesNotContain("Reservations, Business");
        assertThat(card(page, "reserved-card")).contains("Reservations, Business").contains("Example Insurance");
    }

    @Test
    void aBudgetOverItsLimitHasAFullBarAndTheWordAndOneNearItHasPartOfTheBar() throws Exception {
        long current = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 900_000, today());
        var names = categories.categories().stream().filter(c -> c.scope() == Scope.PRIVATE).toList();
        long over = names.get(0).id();
        long near = names.get(1).id();
        for (long category : new long[] {over, near}) {
            budget(category);
        }
        spend(current, 41_600, over, "B-OVER");
        spend(current, 34_000, near, "B-NEAR");

        String budgets = card(overview(), "budgets-card");

        assertThat(budgets).contains("2 budgets are near or over the limit").contains("€416.00 of €400.00").contains("Over the limit").contains("€16.00 over")
                .contains("€340.00 of €400.00").contains("Near the limit").contains("€60.00 left").doesNotContain("All budgets are on track.");
        assertThat(budgets).contains("<li class=\"" + finances.categories.CategoryColour.cssClass(over) + " over\"").contains("<progress max=\"100\" value=\"100\"")
                .contains("<li class=\"" + finances.categories.CategoryColour.cssClass(near) + " near\"").contains("<progress max=\"100\" value=\"85\"");
        assertThat(budgets.indexOf(names.get(0).name())).as("over before near").isLessThan(budgets.indexOf(names.get(1).name()));
        int basis = budgets.indexOf("Spending is read from transactions");
        assertThat(basis).isPositive();
        assertThat(budgets).as("what the figures rest on, with its age, is not behind Details (hard rule 9)").doesNotContain("<details class=\"details\"");
    }

    // ----- issue #724: at most three budget rows, the ones over their limit first

    @Test
    void withFourBudgetsNearOrOverThreeRenewOverBeforeNearAndAllBudgetsIsALink() throws Exception {
        long current = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 900_000, today());
        var names = categories.categories().stream().filter(c -> c.scope() == Scope.PRIVATE).toList();
        long[] ids = {names.get(0).id(), names.get(1).id(), names.get(2).id(), names.get(3).id()};
        for (long category : ids) {
            budget(category);
        }
        spend(current, 34_000, ids[0], "R-NEAR-1");
        spend(current, 41_600, ids[1], "R-OVER-1");
        spend(current, 34_000, ids[2], "R-NEAR-2");
        spend(current, 45_000, ids[3], "R-OVER-2");

        String budgets = card(overview(), "budgets-card");

        assertThat(count(budgets, "<progress ")).isEqualTo(3);
        assertThat(budgets).contains("4 budgets are near or over the limit").contains("href=\"/budgets\"").contains("All budgets");
        int overOne = budgets.indexOf(names.get(1).name());
        int overTwo = budgets.indexOf(names.get(3).name());
        int nearOne = budgets.indexOf(names.get(0).name());
        assertThat(overOne).isPositive();
        assertThat(overTwo).isPositive();
        assertThat(nearOne).as("the first near one follows both over ones").isGreaterThan(Math.max(overOne, overTwo));
        assertThat(budgets).doesNotContain(names.get(2).name());
    }

    @Test
    void anArchivedCategoryWithABudgetIsStillListedWithItsState() throws Exception {
        long current = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 900_000, today());
        long category = privateCategory();
        budget(category);
        spend(current, 34_000, category, "C-ARCH");
        // The service refuses to archive a category with a current budget, so the archived state is set directly: the row must not depend on it.
        jdbc.sql("update category set archived = 1 where id = ?").param(category).update();

        String budgets = card(overview(), "budgets-card");

        assertThat(budgets).contains("<li class=\"" + finances.categories.CategoryColour.cssClass(category) + " near\"").contains("Near the limit");
    }

    // ----- issue #417 holds on Today: the budget rows are in the colour of their category, the state is told by the words

    @Test
    void theProgressRowsOfTheBudgetsCardCarryTheColourClassOfTheirOwnCategory() throws Exception {
        long current = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 900_000, today());
        var names = categories.categories().stream().filter(c -> c.scope() == Scope.PRIVATE).toList();
        long over = names.get(0).id();
        long near = names.get(1).id();
        budget(over);
        budget(near);
        spend(current, 41_600, over, "C-OVER");
        spend(current, 34_000, near, "C-NEAR");

        String budgets = card(overview(), "budgets-card");

        assertThat(budgets).contains("<li class=\"" + finances.categories.CategoryColour.cssClass(over) + " over\"")
                .contains("<li class=\"" + finances.categories.CategoryColour.cssClass(near) + " near\"")
                .contains("<progress max=\"100\" value=\"100\"").contains("<progress max=\"100\" value=\"85\"").contains("Over the limit").contains("Near the limit");
        assertThat(budgets).as("the state is the word, not a bar colour: no state class on the progress part").doesNotContain("class=\"progress near\"")
                .doesNotContain("class=\"progress over\"");
    }

    /** The tidy-up of issue #846 replaces decision 417: a bar has the colour of its state, the same as the word beside it, and never of its category. */
    @Test
    void theBarOfABudgetHasTheColourOfItsStateAndTheWordSaysTheSame() throws Exception {
        String css = Files.readString(Path.of("src/main/resources/static/app.css")).replaceAll("(?s)/\\*.*?\\*/", "");
        assertThat(css).contains(".budget-rows .progress { --state: var(--in); }")
                .contains(".budget-rows > li.near .progress, .budget-rows > li.ahead .progress { --state: var(--attention); }")
                .contains(".budget-rows > li.over .progress { --state: var(--over); }")
                .contains(".budget-rows .progress progress::-webkit-progress-value { background: var(--state); }")
                .contains(".budget-rows .progress progress::-moz-progress-bar { background: var(--state); }");
        java.util.regex.Matcher rule = java.util.regex.Pattern.compile("([^{}]+)\\{([^}]*)\\}").matcher(css);
        while (rule.find()) {
            if (rule.group(1).contains("budget-rows")) {
                assertThat(rule.group(2)).as("the rule for " + rule.group(1).strip()).doesNotContain("var(--cat");
            }
        }
    }

    private void spend(long account, long cents, long category, String reference) {
        transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(YearMonth.from(today()).atDay(1), null, -cents, "EUR", "Corner Grocery",
                "NL10SHOP0000000101", "Fictional payment", TransactionStatus.BOOKED, reference, "raw " + reference)));
        long id = jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
        categories.setHand(id, category);
    }

    @Test
    void netWorthShowsADebtLargerThanTheAssetsAsANegativeFigureAndAStaleAccountMarksIt() throws Exception {
        account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 10_000, today());
        account("Example loan", Scope.PRIVATE, Kind.DEBT, 50_000, today());

        String wealth = headlineSide(overview());

        assertThat(wealth).contains("-€400.00").contains("amount mini-amount negative")
                .contains("Below zero: you owe more than you have.").contains("href=\"/wealth\"").doesNotContain(StaleSign.SIGN);

        account("Old Manual Account", Scope.PRIVATE, Kind.CURRENT, 1_000, today().minusDays(400));

        String stale = headlineSide(overview());
        assertThat(stale).contains(StaleSign.SIGN).contains("href=\"/wealth\"").doesNotContain("class=\"stale-parts\"");
    }

    @Test
    void theAccountsCardGroupsThemWithTheirBalanceAndAgeAndOffersNoSyncWithoutALinkedBank() throws Exception {
        account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 123_456, today());
        account("A very long account name that goes on and on without a break so a narrow phone must wrap it", Scope.PRIVATE, Kind.SAVINGS,
                1_000, today());

        String accountsCard = card(overview(), "accounts-card");

        assertThat(accountsCard).contains(">Example Bank current</a>").contains("€1,234.56").contains("data-badge=\"age\"").contains("A very long account name")
                .doesNotContain("Sync now").doesNotContain("No accounts yet");
    }

    // ----- issue #385: ages outside folds, the never-summed test, the names of the accounts without a balance

    private void budget(long category) {
        jdbc.sql("insert into budget (category_id, from_month, limit_cents, currency, set_at) values (?, ?, 40000, 'EUR', '2026-01-01T10:00:00Z')")
                .params(category, YearMonth.from(today()).toString()).update();
    }

    private long privateCategory() {
        return categories.categories().stream().filter(c -> c.scope() == Scope.PRIVATE).findFirst().orElseThrow().id();
    }

    @Test
    void budgetsOnTrackShowTheAgeOfWhatTheyRestOnAndNoStaleMarkWhenItIsFresh() throws Exception {
        long current = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 100_000, today());
        budget(privateCategory());
        deliver(current, -1_000, "B-FRESH", today());

        String budgets = card(overview(), "budgets-card");

        assertThat(budgets).contains("All budgets are on track.").contains("Read from transactions").contains("href=\"/budgets\"").doesNotContain(StaleSign.SIGN)
                .doesNotContain("id=\"budget-attention\"");
    }

    @Test
    void budgetsOnTrackAreMarkedStaleWhenThePrivateAccountIsOldAndTheAgeIsNotBehindDetails() throws Exception {
        long current = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 100_000, today().minusDays(90));
        deliver(current, -1_000, "B-STALE-1", today());
        budget(privateCategory());

        String budgets = card(overview(), "budgets-card");

        assertThat(inView(budgets)).contains("All budgets are on track.").contains(StaleSign.SIGN).contains("Spending is read from transactions");
    }

    @Test
    void theStaleMarkOfStaleBudgetsSitsOnTheOnTrackSentenceItselfAndAFreshOneHasNone() throws Exception {
        long current = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 100_000, today().minusDays(90));
        deliver(current, -1_000, "B-STALE-2", today());
        budget(privateCategory());

        String stale = card(overview(), "budgets-card");

        int line = stale.indexOf("id=\"budgets-on-track\"");
        assertThat(line).isPositive();
        String sentence = stale.substring(line, stale.indexOf("</div>", stale.indexOf("class=\"stale\"", line)));
        assertThat(sentence).as("the mark is inside the sentence's own line").contains("All budgets are on track.").contains("class=\"stale\"")
                .contains("<summary>" + StaleSign.SIGN + ": Budgets</span></summary>");
        assertThat(stale).as("the age line and its own mark are unchanged").contains("Spending is read from transactions");

        deliver(current, -1_000, "B-FRESH-2", today());
        accounts.addBalance(current, Money.eur(100_000), today());
        String fresh = card(overview(), "budgets-card");
        assertThat(fresh.substring(fresh.indexOf("id=\"budgets-on-track\""))).contains("All budgets are on track.");
        assertThat(fresh).doesNotContain("class=\"stale\"");
    }

    @Test
    void budgetsOnTrackWithNoPrivateAccountShowTheLineAndTheLinkAndNoBasis() throws Exception {
        budget(privateCategory());

        String budgets = card(overview(), "budgets-card");

        assertThat(budgets).contains("All budgets are on track.").contains("href=\"/budgets\"").doesNotContain("Read from transactions")
                .doesNotContain("Spending is read from transactions");
    }

    @Test
    void aBudgetNearItsLimitShowsTheAttentionListAndTheBasisExactlyOnce() throws Exception {
        long current = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 900_000, today());
        long category = privateCategory();
        budget(category);
        spend(current, 34_000, category, "B-ONCE");

        String budgets = card(overview(), "budgets-card");

        assertThat(budgets).containsOnlyOnce("id=\"budget-attention\"").containsOnlyOnce("Read from transactions").doesNotContain("All budgets are on track.");
    }

    @Test
    void theAgeAndStaleMarkOfTheFixedCostsStillToComeAreOnTheGroupNotBehindAFold() throws Exception {
        long current = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 900_000, today().minusDays(400));
        fixedCosts.create("Example Landlord", Scope.PRIVATE, Money.eur(120_000), Rhythm.MONTHLY, thisMonth(3), null, "NL10SHOP0000000101", current);
        deliver(current, -1_000, "F-STALE", today().minusDays(400));

        String still = card(overview(), "still-to-come");

        String group = still.substring(still.indexOf("id=\"fixed-costs-private\""));
        assertThat(group.indexOf("class=\"date-rows\"")).as("the rows come first, then what they rest on").isLessThan(group.indexOf("Matched against transactions"));
        assertThat(inView(group)).contains("Matched against transactions").contains(StaleSign.SIGN).contains("class=\"stale\"");
    }

    @Test
    void aFixedCostThatRestsOnAnArchivedStaleAccountKeepsTheStaleMarkWithItsReasonByTheFigure() throws Exception {
        long old = account("Example Bank old current", Scope.PRIVATE, Kind.CURRENT, 900_000, today().minusDays(400));
        account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 100_000, today());
        fixedCosts.create("Example Landlord", Scope.PRIVATE, Money.eur(120_000), Rhythm.MONTHLY, thisMonth(3), null, "NL10SHOP0000000101", old);
        deliver(old, -1_000, "F-ARCHIVED", today().minusDays(400));
        accounts.archive(old);

        String page = overview();

        assertThat(page).as("the archived account is no cause: accounts in use only").doesNotContain("id=\"attention\"");
        String group = card(page, "still-to-come");
        assertThat(group.substring(group.indexOf("id=\"fixed-costs-private\""))).contains("class=\"stale\"").contains("<summary>" + StaleSign.SIGN + ": ")
                .containsPattern("title=\"[^\"]*\\d+ days");
    }

    @Test
    void aNegativePrivateNumberHasTheMinusSignTheNegativeClassAndTheWord() throws Exception {
        account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, -12_345, today());

        String main = headlineMain(overview());

        assertThat(main).contains("class=\"headline-number amount negative\">-€123.45<").contains("class=\"headline-negative\">Below zero<");
    }

    private long expiredConsentWithAccount(String bank, int index) throws IOException {
        return expiredConsentWithAccount(bank, index, null);
    }

    /** With a balance (cents, as of today) the private number can be worked out; without one it is hidden, and so is the forecast that starts from it. */
    private long expiredConsentWithAccount(String bank, int index, Long balanceCents) throws IOException {
        Instant now = Instant.now(clock);
        jdbc.sql("""
                insert into bank_consent (bank_name, bank_country, psu_type, required_psu_headers, created_at, valid_until, status, status_changed_at)
                values (?, 'NL', 'personal', '', ?, ?, 'expired', ?)
                """).params(bank, now.minus(120, java.time.temporal.ChronoUnit.DAYS).toString(), now.minus(30, java.time.temporal.ChronoUnit.DAYS).toString(),
                now.toString()).update();
        long id = jdbc.sql("select max(id) from bank_consent").query(Long.class).single();
        Files.writeString(Files.createDirectories(DATA.resolve("secrets")).resolve("enable-banking-session-" + id), "fictional-session");
        var account = accounts.addFromBank(bank + " account", Scope.PRIVATE, Kind.CURRENT, null);
        jdbc.sql("insert into bank_account (consent_id, uid, iban, currency, account_id, linked_at) values (?, ?, ?, 'EUR', ?, ?)")
                .params(id, "uid-" + index, "NL51XMPL000000000" + index, account.id(), now.toString()).update();
        if (balanceCents != null) {
            // Written directly: a bank-linked account refuses a balance entered by hand.
            jdbc.sql("insert into balance (account_id, amount_cents, currency, balance_date, entered_at) values (?, ?, 'EUR', ?, ?)")
                    .params(account.id(), balanceCents, today().toString(), now.toString()).update();
        }
        return id;
    }

    /** Issue #846: several causes stand in one banner, each once, with its reason and its fix, however many there are. */
    @Test
    void everyCauseStandsInTheOneBannerWithItsReasonAndItsFix() throws Exception {
        account("Example Bank business", Scope.BUSINESS, Kind.CURRENT, 15_000, today());
        long one = expiredConsentWithAccount("Example Bank", 1);
        long two = expiredConsentWithAccount("Sample Savings Bank", 2);
        fetchAfterTax(Instant.now(clock).minus(java.time.Duration.ofDays(30)));

        String page = overview();

        String causes = card(page, "out-of-date");
        assertThat(causes).contains("Some figures are out of date").contains("/settings/bank/consents/" + one + "/renew").contains("/settings/bank/consents/" + two + "/renew")
                .contains("id=\"stale-after-tax\"").contains("The after-tax source is out of date.").contains("the figure from the source is 30 days old")
                .contains("href=\"/settings/sources#after-tax\"");
        assertThat(page).as("nothing else waits, and nothing says that nothing does").doesNotContain("id=\"needs-you\"").doesNotContain("Nothing needs you");
    }

    /**
     * Hard rule 9 on Today: the forecast comes before what only waits, so it is a card with its age. Only three changed sources at once (never seen) push it
     * to the line of links, which has no place for an age: the sentence of that link therefore takes no amount.
     */
    @Test
    void theForecastIsACardWithItsAgeHoweverManyFiguresAreOutOfDateAndItsLinkNeverCarriesAnAmount() throws Exception {
        account("Example Bank business", Scope.BUSINESS, Kind.CURRENT, 15_000, today());
        account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 100_000, today());
        fixedCosts.create("Example Landlord", Scope.PRIVATE, Money.eur(120_000), Rhythm.MONTHLY, today().plusDays(3), null, null, null);
        // Both bank accounts have a balance: with none, the private number and so the forecast are hidden and no forecast need exists.
        expiredConsentWithAccount("Example Bank", 1, 0L);
        expiredConsentWithAccount("Sample Savings Bank", 2, 0L);
        fetchAfterTax(Instant.now(clock).minus(java.time.Duration.ofDays(30)));

        String needs = card(overview(), "needs-you");

        String forecast = needs.substring(needs.indexOf("id=\"forecast-warning\""));
        assertThat(forecast.substring(0, forecast.indexOf("</article>"))).contains("Expected lowest balance").contains("forecast-age");
        assertThat(java.util.ResourceBundle.getBundle("messages", java.util.Locale.ROOT).getString("today.also.forecast")).contains("see the forecast").doesNotContain("{");
    }

    private void fetchAfterTax(Instant asOf) throws Exception {
        SOURCE.answer(FakeAfterTaxSource.available(asOf, 10_000));
        HttpResponse<String> fetched = CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/settings/after-tax/test"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(fetched.statusCode()).isEqualTo(302);
    }

    @Test
    void aStaleAfterTaxSourceIsACauseWithItsReasonAndAFreshOneIsNot() throws Exception {
        account("Example Bank business", Scope.BUSINESS, Kind.CURRENT, 15_000, today());
        fetchAfterTax(Instant.now(clock).minus(java.time.Duration.ofDays(30)));

        String needs = card(overview(), "out-of-date");
        assertThat(needs).contains("id=\"stale-after-tax\"").contains("The after-tax source is out of date.").contains("the figure from the source is 30 days old")
                .contains("href=\"/settings/sources#after-tax\"").doesNotContain("Nothing needs you").doesNotContain("id=\"stale-private-expenses\"");

        fetchAfterTax(Instant.now(clock).minusSeconds(600));

        assertThat(overview()).as("a fresh answer takes the banner away").doesNotContain("id=\"out-of-date\"").contains("Nothing needs you");
    }

    /** Issue #45: values of an earlier after-tax source are an item of the Needs you card while they are set apart, and "Nothing needs you" is back once none are. */
    @Test
    void valuesOfAnEarlierAfterTaxSourceAreAnItemOfTheNeedsYouCardUntilTheyAreKept() throws Exception {
        account("Example Bank business", Scope.BUSINESS, Kind.CURRENT, 15_000, today());
        assertThat(card(overview(), "needs-you")).as("nothing set apart, no item").doesNotContain("after-tax-source-changed").contains("Nothing needs you");
        String recent = Instant.now(clock).minusSeconds(600).toString();
        jdbc.sql("insert into after_tax_value (received_at, as_of, available_cents, mismatch, source_fingerprint) values (?, ?, 123456, 0, ?)")
                .params(recent, recent, "f".repeat(64)).update();

        String needs = card(overview(), "needs-you");

        assertThat(needs).contains("id=\"after-tax-source-changed\"").contains("The after-tax source changed: older values are set apart.")
                .contains("href=\"/settings/sources#after-tax\"").doesNotContain("Nothing needs you");
        long fetches = jdbc.sql("select count(*) from after_tax_fetch").query(Long.class).single();
        SOURCE.answer(FakeAfterTaxSource.available(Instant.parse(recent), 123_456)); // the same value: the fetch the answer starts (issue #685) adds none
        HttpResponse<String> kept = CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/settings/after-tax/old-history/keep"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(kept.statusCode()).isEqualTo(302);
        for (int i = 0; i < 200 && jdbc.sql("select count(*) from after_tax_fetch").query(Long.class).single() == fetches; i++) {
            Thread.sleep(50); // the answer's fetch records itself when it ends; the next test must not meet it
        }
        assertThat(card(overview(), "needs-you")).doesNotContain("after-tax-source-changed").contains("Nothing needs you");
    }

    @Test
    void thePrivateAndBusinessNumbersAreSummedOnlyInTheThirdStateOfTheSwitch() throws Exception {
        account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 123_456, today());
        account("Example Bank business", Scope.BUSINESS, Kind.CURRENT, 15_000, today());
        SOURCE.answer(FakeAfterTaxSource.available(Instant.now(clock).minusSeconds(600), 10_000));
        HttpResponse<String> fetched = CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/settings/after-tax/test"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(fetched.statusCode()).isEqualTo(302);

        String privateState = overview();
        String business = page("/?scope=business");
        String total = page("/?scope=total");

        assertThat(headlineMain(privateState)).contains("€1,234.56");
        assertThat(headlineMain(business)).contains("€100.00").contains("Business available");
        assertThat(headlineMain(total)).as("Yours in total: the sum of the two, with the age of the oldest part").contains("€1,334.56").contains("Yours in total")
                .contains("Oldest part:").contains("href=\"/build-up/private\"").contains("href=\"/build-up/business\"")
                .contains("Private free to spend plus Business available").contains("id=\"yours-in-total\"");
        assertThat(privateState).as("private plus business after tax is on no other state").doesNotContain("1,334.56");
        assertThat(business).doesNotContain("1,334.56");
        assertThat(headlineSide(privateState)).contains("€1,384.56").as("said in its own card").doesNotContain("Still to come");
        assertThat(headlineSide(total)).as("no new sum of the fixed costs for the total").doesNotContain("id=\"headline-still-to-come\"");
    }

    @Test
    void netWorthNamesTheAccountsWithoutABalanceWhenItCannotBeShown() throws Exception {
        account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, 100_000, today());
        accounts.addManual("Sample Savings Bank savings", Scope.PRIVATE, Kind.SAVINGS, "");

        String wealth = headlineSide(overview());

        assertThat(wealth).contains("There is no net worth yet, because no balance is known for:").contains("Sample Savings Bank savings")
                .contains("href=\"/wealth\"");

        accounts.addManual("Example Bank spare", Scope.PRIVATE, Kind.SAVINGS, "");

        assertThat(headlineSide(overview())).containsPattern("(Sample Savings Bank savings, Example Bank spare|Example Bank spare, Sample Savings Bank savings)");
    }
}
