package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import finances.LogCapture;
import finances.accounts.AccountService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.SavingsGoalService;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.money.Money;
import finances.testing.StaleSign;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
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
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The runway page and the overview line through the real application on a temporary data folder (issue #127). Dates are built from
 * today, so the test holds on any day. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RunwayPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-runway");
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

    @Autowired
    ApplicationContext context;

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    AccountService accounts;

    @Autowired
    TransactionService transactions;

    @Autowired
    SavingsGoalService goals;

    @Autowired
    Clock clock;

    @BeforeEach
    void emptyDatabase() {
        jdbc.sql("update appearance set menu_pages = 'all'").update(); // every page has its link and its line on Today (issue #846)
        for (String table : new String[] {"savings_goal", "fixed_cost_paid", "fixed_cost_unpaid", "fixed_cost_skipped", "fixed_cost_match", "fixed_cost_price_kept",
                "fixed_cost", "reservation", "budget", "income_choice", "income_expected", "income_source", "transaction_split_part",
                "transaction_split", "transaction_category", "transactions", "balance", "account"}) {
            jdbc.sql("delete from " + table).update();
        }
    }

    // ----- helpers

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    private long everyday(long cents, LocalDate balanceDate) {
        long id = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001").id();
        accounts.addBalance(id, Money.eur(cents), balanceDate);
        return id;
    }

    private long savings(long cents, LocalDate balanceDate) {
        long id = accounts.addManual("Rainy day", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002").id();
        accounts.addBalance(id, Money.eur(cents), balanceDate);
        return id;
    }

    /** The same spending on the 15th of each of the twelve full months before this one, on the account. */
    private void spendEveryMonth(long account, long cents) {
        List<DeliveredTransaction> batch = new java.util.ArrayList<>();
        for (int back = 1; back <= 12; back++) {
            String day = YearMonth.from(today()).minusMonths(back).atDay(15).toString();
            batch.add(new DeliveredTransaction(LocalDate.parse(day), null, -cents, "EUR", "Example Landlord", null, "Fictional payment",
                    TransactionStatus.BOOKED, "r" + back, "raw r" + back));
        }
        transactions.deliver(account, Source.CSV, batch);
    }

    private List<Long> rowCounts() {
        return jdbc.sql("select name from sqlite_master where type = 'table' and name not like 'sqlite_%' order by name").query(String.class).list()
                .stream().map(t -> jdbc.sql("select count(*) from \"" + t + "\"").query(Long.class).single()).toList();
    }

    private static String headlinesOf(String overview) {
        int from = overview.indexOf("id=\"headlines\"");
        return overview.substring(from, overview.indexOf("</section>", from));
    }

    // ----- the page

    @Test
    void withoutAPrivateSavingsAccountThePageSaysWhyAndTheOverviewHasNoLine() throws Exception {
        everyday(100_000, today());

        HttpResponse<String> page = get("/runway");

        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("you have no private savings account in use")
                .doesNotContain("What this estimate assumed").doesNotContain("id=\"runway-assumed\"");
        assertThat(get("/").body()).doesNotContain("id=\"runway-line\"");
    }

    @Test
    void savingsAndAYearOfSpendingGiveRunwayRoundedDownOnThePageAndTheOverview() throws Exception {
        long everyday = everyday(100_000, today());
        String headlinesBefore = headlinesOf(get("/").body());
        savings(1_000_000, today());
        spendEveryMonth(everyday, 123_456);

        String page = get("/runway").body();
        String overview = get("/").body();

        assertThat(page).contains("8.1 months").contains("(estimate, rounded down to a tenth)").contains("Savings: €10,000.00.")
                .contains("Average monthly spending €1,234.56, over 12 months.").contains("Rainy day").contains("Of which €0.00 is assigned to goals")
                .contains("Money assigned to a savings goal counts as available").contains("Reservations are not subtracted")
                .contains("How it moved").contains("class=\"age muted\"").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
        assertThat(page.split("runway-history-row", -1).length - 1).as("one row per month-end").isEqualTo(12);
        assertThat(overview).contains("id=\"runway-line\"").contains("Runway: 8.1 months (estimate)").contains("href=\"/runway\"");
        assertThat(overview.indexOf("id=\"runway-line\"")).as("issue #724: a small figure beside the number, after what needs you and before the rest")
                .isGreaterThan(overview.indexOf("id=\"needs-you\"")).isLessThan(overview.indexOf("class=\"today-grid\""));
        assertThat(headlinesOf(overview)).as("the headline numbers do not change").isEqualTo(headlinesBefore);
        assertThat(page).as("fresh figures carry no stale mark").doesNotContain("This figure may be out of date");
    }

    @Test
    void goalsAreShownAndDoNotChangeTheFigure() throws Exception {
        long everyday = everyday(100_000, today());
        long savings = savings(1_000_000, today());
        spendEveryMonth(everyday, 123_456);
        goals.add(savings, "New bike", Money.parse("1000.00"), null, Money.parse("100.00"));
        goals.add(savings, "Holiday fund", Money.parse("2000.00"), null, Money.parse("234.56"));

        String page = get("/runway").body();

        assertThat(page).contains("Of which €334.56 is assigned to goals").contains("8.1 months");
    }

    @Test
    void aStaleSavingsAccountMarksTheFigureStaleOnThePageAndTheOverviewWithItsReason() throws Exception {
        long everyday = everyday(100_000, today());
        savings(1_000_000, today().minusDays(400));
        spendEveryMonth(everyday, 123_456);

        String page = get("/runway").body();
        String overview = get("/").body();

        assertThat(page).contains("8.1 months").contains("This figure may be out of date").contains("Rainy day").contains("400 days ago");
        assertThat(overview).contains("id=\"runway-line\"").contains("Runway: 8.1 months (estimate)").contains("400 days ago");
        String line = overview.substring(overview.indexOf("id=\"runway-line\""));
        assertThat(line).contains(StaleSign.SIGN);
        assertThat(line.indexOf("400 days ago")).as("the age of the oldest balance is on the figure (hard rule 9)").isPositive();
        assertThat(line.substring(0, line.indexOf("class=\"today-grid\""))).as("the cause is a need of its own, not a list here").doesNotContain("class=\"stale-parts\"");
    }

    @Test
    void aStaleInvestmentIsMarkedOnTheInvestmentsFigureAndItsAgeAndNameStayOnThePageNotInTheSavingsCard() throws Exception {
        long everyday = everyday(100_000, today());
        savings(1_000_000, today());
        spendEveryMonth(everyday, 123_456);
        long fund = accounts.addManual("Example fund", Scope.PRIVATE, Kind.INVESTMENT, null).id();
        accounts.addBalance(fund, Money.eur(500_000), today().minusDays(400));

        String page = get("/runway").body();

        // Issue #729 review: the age and the mark belong to the figures they come from, never under the wrong one (hard rule 9).
        int savingsCard = page.indexOf("id=\"runway-savings\"");
        int investmentsCard = page.indexOf("id=\"runway-investments\"");
        int age = page.indexOf("id=\"runway-age\"");
        assertThat(savingsCard).isPositive();
        assertThat(investmentsCard).isGreaterThan(savingsCard);
        assertThat(age).as("the age block sits after both cards").isGreaterThan(investmentsCard);
        assertThat(page.substring(savingsCard, investmentsCard)).doesNotContain("may be out of date").doesNotContain("400 days ago").doesNotContain("Example fund");
        assertThat(page.substring(investmentsCard, age)).contains("may be out of date");
        assertThat(page.substring(age, page.indexOf("id=\"runway-history\""))).contains("Example fund").contains("400 days ago");
    }

    @Test
    void aStaleAccountOfTheSpendingBasisAloneMarksTheFigureStale() throws Exception {
        long everyday = everyday(100_000, today().minusDays(400));
        savings(1_000_000, today());
        spendEveryMonth(everyday, 123_456);

        String page = get("/runway").body();

        assertThat(page).contains("8.1 months").contains("Spending is read from transactions").contains("This figure may be out of date");
        // Issue #729: what the average rests on keeps its age and mark open, not in a fold of its own (hard rule 9).
        assertThat(page).contains("id=\"runway-basis\"").doesNotContain("details runway-basis");
        assertThat(get("/").body().substring(get("/").body().indexOf("id=\"runway-line\""))).contains(StaleSign.SIGN);
    }

    @Test
    void anAccountWithoutABalanceHidesTheFigureAndIsNamed() throws Exception {
        long everyday = everyday(100_000, today());
        accounts.addManual("Rainy day", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        spendEveryMonth(everyday, 123_456);

        String page = get("/runway").body();

        assertThat(page).contains("Not shown: no balance is known for").contains("Rainy day").doesNotContain("0.0 months")
                .doesNotContain("What this estimate assumed");
        assertThat(get("/").body()).contains("Runway: not known");
    }

    @Test
    void aMonthEndInsideABalanceGapIsNotKnownAndNeverZero() throws Exception {
        long everyday = everyday(100_000, today());
        long savings = savings(1_000_000, today());
        spendEveryMonth(everyday, 123_456);

        String page = get("/runway").body();

        assertThat(page).contains("not known").contains("class=\"pending\"");
        assertThat(page).doesNotContain("€0.00</span>");
    }

    @Test
    void anAmountThatDoesNotFitGivesTheReasonAndStatus200() throws Exception {
        long everyday = everyday(100_000, today());
        savings(Long.MAX_VALUE / 2, today());
        spendEveryMonth(everyday, 1);

        HttpResponse<String> page = get("/runway");

        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("Not shown: an amount is too large to work out exactly.")
                .doesNotContain("What this estimate assumed");
        assertThat(get("/").statusCode()).isEqualTo(200);
    }

    // ----- the same line on the wealth page (issue #293)

    @Test
    void theWealthPageShowsTheSameLineBetweenNetWorthAndHistory() throws Exception {
        long everyday = everyday(100_000, today());
        savings(1_000_000, today());
        spendEveryMonth(everyday, 123_456);

        String wealth = get("/wealth").body();

        assertThat(wealth).contains("id=\"wealth-runway\"").contains("Runway: 8.1 months (estimate)").contains("href=\"/runway\"")
                .satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
        assertThat(wealth.indexOf("id=\"wealth-runway\"")).isGreaterThan(wealth.indexOf("id=\"wealth-total\""));
        // Issue #729: the line is a card of the grid, after the chart.
        assertThat(wealth.indexOf("id=\"wealth-runway\"")).isGreaterThan(wealth.indexOf("id=\"wealth-history\""));
    }

    @Test
    void theWealthPageHasNoLineWithoutAPrivateSavingsAccount() throws Exception {
        everyday(100_000, today());
        assertThat(get("/wealth").body()).contains("id=\"wealth-total\"").doesNotContain("id=\"wealth-runway\"");

        long business = accounts.addManual("Business savings", Scope.BUSINESS, Kind.SAVINGS, "NL94XMPL0000000003").id();
        accounts.addBalance(business, Money.eur(500_000), today());
        assertThat(get("/wealth").body()).doesNotContain("id=\"wealth-runway\"");
    }

    @Test
    void theWealthPageWithoutAccountsShowsNoLine() throws Exception {
        String wealth = get("/wealth").body();

        assertThat(wealth).contains("id=\"wealth-none\"").doesNotContain("id=\"wealth-runway\"");
    }

    @Test
    void theWealthLineIsMarkedStaleForAStaleSavingsOrSpendingAccount() throws Exception {
        long everyday = everyday(100_000, today());
        savings(1_000_000, today().minusDays(400));
        spendEveryMonth(everyday, 123_456);

        String wealth = get("/wealth").body();

        assertThat(wealth).contains("Runway: 8.1 months (estimate)");
        assertThat(lineOf(wealth)).contains(StaleSign.SIGN).contains("400 days ago");

        emptyDatabase();
        long old = everyday(100_000, today().minusDays(400));
        savings(1_000_000, today());
        spendEveryMonth(old, 123_456);

        String other = get("/wealth").body();
        assertThat(lineOf(other)).contains(StaleSign.SIGN);
    }

    @Test
    void theWealthLineSaysWhenTheFigureIsNotKnownOrHasNoHistory() throws Exception {
        everyday(100_000, today());
        savings(1_000_000, today());
        assertThat(get("/wealth").body()).contains("Runway: no history").contains("href=\"/runway\"");

        emptyDatabase();
        long everyday = everyday(100_000, today());
        accounts.addManual("Rainy day", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        spendEveryMonth(everyday, 123_456);
        assertThat(get("/wealth").body()).contains("Runway: not known").contains("href=\"/runway\"");
    }

    @Test
    void theWealthLineChangesNoFigureAndGetStoresNothing() throws Exception {
        long everyday = everyday(100_000, today());
        savings(1_000_000, today());
        String before = totalOf(get("/wealth").body());
        spendEveryMonth(everyday, 123_456);
        List<Long> counts = rowCounts();

        String wealth = get("/wealth").body();

        assertThat(totalOf(wealth)).as("net worth section is byte-identical").isEqualTo(before);
        assertThat(rowCounts()).isEqualTo(counts);
    }

    private static String lineOf(String wealth) {
        int start = wealth.indexOf("id=\"wealth-runway\"");
        return wealth.substring(start, wealth.indexOf("</section>", start));
    }

    private static String totalOf(String wealth) {
        int start = wealth.indexOf("id=\"wealth-total\"");
        return wealth.substring(start, wealth.indexOf("</section>", start));
    }

    @Test
    void loadingThePagesStoresNothingAndLogsNoNameOrAmount() throws Exception {
        long everyday = everyday(100_000, today());
        long savings = accounts.addManual("SecretSavings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002").id();
        accounts.addBalance(savings, Money.eur(1_234_567), today());
        spendEveryMonth(everyday, 98_765);
        List<Long> before = rowCounts();
        LogCapture log = LogCapture.open(context);
        try (log) {
            assertThat(get("/runway").body()).contains("SecretSavings");
            assertThat(get("/").statusCode()).isEqualTo(200);
            assertThat(get("/accounts/abc").statusCode()).isEqualTo(400);
        }

        assertThat(rowCounts()).as("no table changed").isEqualTo(before);
        String everything = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(everything).as("the capture sees Spring\'s own line on a request thread").contains("MethodArgumentTypeMismatchException");
        assertThat(everything).doesNotContain("SecretSavings", "12345.67", "1234567", "987.65", "98765", "NL24XMPL0000000002");
    }

    @Test
    void theRunwayInMonthsIsFirstAndTheHistoryTheInputsAndTheAssumptionsAreFolded() throws Exception {
        long everyday = everyday(100_000, today());
        savings(1_000_000, today());
        spendEveryMonth(everyday, 123_456);

        String page = get("/runway").body();

        int months = page.indexOf("8.1 months");
        assertThat(months).isPositive();
        assertThat(page).contains("id=\"runway-savings\" class=\"card\"").contains("amount wealth-amount");
        assertThat(page.indexOf("class=\"details runway-inputs\"")).isGreaterThan(months);
        assertThat(page).contains("<details id=\"runway-history-details\" class=\"details\">")
                .contains("<details id=\"runway-assumed\" class=\"details\">");
        assertThat(page.indexOf("id=\"runway-history-details\"")).isGreaterThan(months);
        assertThat(page.indexOf("id=\"runway-assumed\"")).isGreaterThan(page.indexOf("id=\"runway-history-details\""));
    }

    @Test
    void theWealthPageAlsoShowsTheRunwayWithInvestmentsAndMarksItStale() throws Exception {
        long everyday = everyday(100_000, today());
        savings(1_000_000, today());
        spendEveryMonth(everyday, 123_456);
        assertThat(get("/wealth").body()).as("no investment account, no second line").doesNotContain("wealth-runway-investments");

        long fund = accounts.addManual("Example fund", Scope.PRIVATE, Kind.INVESTMENT, null).id();
        accounts.addBalance(fund, Money.eur(500_000), today());
        String wealth = get("/wealth").body();

        assertThat(wealth).contains("id=\"wealth-runway-investments\"").contains("Runway with investments: 12.1 months (estimate)");
        assertThat(wealth.indexOf("id=\"wealth-runway-investments\"")).isGreaterThan(wealth.indexOf("id=\"wealth-history\""));
        assertThat(lineOf(wealth)).doesNotContain(StaleSign.SIGN);

        accounts.addBalance(fund, Money.eur(500_000), today().minusDays(400));
        jdbc.sql("delete from balance where account_id = ? and balance_date = ?").param(fund).param(today().toString()).update();
        String stale = get("/wealth").body();
        assertThat(lineOf(stale)).contains("Runway with investments: 12.1 months (estimate)").contains(StaleSign.SIGN);
    }

    @Test
    void theHistoryIsAlsoAChartOfTheRunwayAtTheMonthEndsWithAGapForAMonthEndNotKnown() throws Exception {
        long everyday = everyday(100_000, today());
        long saving = accounts.addManual("Rainy day", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002").id();
        spendEveryMonth(everyday, 100_000);
        YearMonth now = YearMonth.from(today());
        assertThat(get("/runway").body()).as("no known month-end yet: no chart").doesNotContain("id=\"runway-history-chart\"")
                .contains("A chart needs a runway figure for two month-ends.");

        accounts.addBalance(saving, Money.eur(500_000), now.minusMonths(3).atEndOfMonth());
        accounts.addBalance(saving, Money.eur(600_000), now.minusMonths(2).atEndOfMonth());
        accounts.addBalance(saving, Money.eur(600_000), now.minusMonths(1).atEndOfMonth());
        String page = get("/runway").body();

        String chart = page.substring(page.indexOf("id=\"runway-history-chart\""), page.indexOf("id=\"runway-history-details\""));
        assertThat(chart).contains("class=\"line-chart\"").contains("The values are months of runway at each month-end").contains("5.0").contains("6.0")
                .doesNotContain("€");
    }
}
