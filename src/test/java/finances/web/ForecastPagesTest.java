package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import finances.LogCapture;
import finances.accounts.AccountService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.FixedCostService;
import finances.accounts.Kind;
import finances.accounts.ReservationService;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.money.Money;
import finances.money.Rhythm;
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
 * The forecast page and the overview warning through the real application on a temporary data folder (issue #122). Dates are built from
 * today, so the test holds on any day. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ForecastPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-forecast");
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
    FixedCostService fixedCosts;

    @Autowired
    ReservationService reservations;

    @Autowired
    finances.categories.CategoryService categories;

    @Autowired
    finances.categories.BudgetService budgets;

    @Autowired
    TransactionService transactions;

    @Autowired
    Clock clock;

    @BeforeEach
    void emptyDatabase() {
        for (String table : new String[] {"fixed_cost_paid", "fixed_cost_unpaid", "fixed_cost_skipped", "fixed_cost_match", "fixed_cost_price_kept",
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

    private List<Long> rowCounts() {
        return jdbc.sql("select name from sqlite_master where type = 'table' and name not like 'sqlite_%' order by name").query(String.class).list()
                .stream().map(t -> jdbc.sql("select count(*) from \"" + t + "\"").query(Long.class).single()).toList();
    }

    // ----- the page

    @Test
    void withoutAPrivateCurrentAccountThePageSaysWhyAndTheOverviewDoesNotWarn() throws Exception {
        HttpResponse<String> page = get("/forecast");

        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("Not shown: there is no private current account yet.").contains("href=\"/forecast\"")
                .contains("aria-current=\"page\"").doesNotContain("What this estimate assumed").doesNotContain("id=\"forecast-assumed\"")
                .doesNotContain("Lowest expected balance");
        assertThat(get("/").body()).doesNotContain("id=\"forecast-warning\"");
    }

    @Test
    void aLowBalanceABigFixedCostAndAReservationShowTheLowestPointAndWarnOnTheOverview() throws Exception {
        everyday(100_000, today());
        fixedCosts.create("Example Landlord", Scope.PRIVATE, Money.eur(120_000), Rhythm.MONTHLY, today().plusDays(3), null, null, null);
        reservations.create("Holiday", Scope.PRIVATE, Money.eur(60_000), today().plusMonths(1).plusDays(5), false, Money.zero());

        String page = get("/forecast").body();

        assertThat(page).contains("An estimate of what the balance").contains("Starting from the balances of today (" + DateText.longDate(today()) + "): €1,000.00")
                .contains("id=\"forecast-lowest\"").contains("Lowest expected balance<").contains("summary-number amount negative").contains("The balance is expected to go below zero.")
                .contains("Example Landlord").contains("Fixed cost").contains("Holiday").contains("Reservation")
                .contains("A budget stands in for everyday spending");
        assertThat(page).as("each period opens on its own, without a script").contains("<details id=\"period-").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
        assertThat(page).as("the age of what the figure rests on").contains("class=\"age muted headline-age\"");

        String overview = get("/").body();
        assertThat(overview).contains("id=\"forecast-warning\"").contains("href=\"/forecast\"").contains("Expected lowest balance: -")
                .contains("The balance is expected to go below zero.").contains("class=\"age muted headline-age\"");
        assertThat(overview.indexOf("id=\"forecast-warning\"")).as("outside the headlines").isGreaterThan(overview.indexOf("</section>"));
    }

    @Test
    void aBalanceThatStaysAboveZeroGivesNoWarning() throws Exception {
        everyday(100_000, today());

        assertThat(get("/forecast").body()).contains("Lowest expected balance<").contains(">€1,000.00<").doesNotContain("card summary-card warning")
                .contains("id=\"forecast-lowest-free\"").contains("Lowest expected free to spend: €1,000.00")
                .contains("Free to spend at the end of the period: €1,000.00");
        assertThat(get("/").body()).doesNotContain("id=\"forecast-warning\"");
    }

    @Test
    void aStaleBalanceMarksTheForecastAndTheWarningStaleWithItsAge() throws Exception {
        everyday(10_000, today().minusDays(400));
        reservations.create("Holiday", Scope.PRIVATE, Money.eur(60_000), today().plusDays(10), false, Money.zero());

        String page = get("/forecast").body();
        String overview = get("/").body();

        assertThat(page).contains(StaleSign.SIGN).contains("This forecast starts from a figure that may be out of date").contains("400 days ago");
        assertThat(overview).contains("id=\"forecast-warning\"").contains(StaleSign.SIGN).contains("400 days ago");
    }

    @Test
    void aStaleTransactionBasisAloneMarksTheForecastStaleWhileTheStartIsFresh() throws Exception {
        everyday(10_000, today());
        long savings = accounts.addManual("Rainy day", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002").id();
        accounts.addBalance(savings, Money.eur(500_000), today().minusDays(400));
        // Issue #703: only an account that holds a transaction decides the age of the spending.
        transactions.deliver(savings, Source.CSV, List.of(new DeliveredTransaction(today().minusDays(400), null, -1_000, "EUR", "Corner Grocery",
                "NL10SHOP0000000101", "Fictional payment", TransactionStatus.BOOKED, "ref-rainy", "raw rainy")));
        reservations.create("Holiday", Scope.PRIVATE, Money.eur(60_000), today().plusDays(10), false, Money.zero());

        String page = get("/forecast").body();
        String overview = get("/").body();

        assertThat(page).as("the start is fresh, so no start reason").doesNotContain("This forecast starts from a figure that may be out of date");
        assertThat(page).contains("Spending is read from transactions").contains(StaleSign.SIGN);
        assertThat(overview).contains("id=\"forecast-warning\"").contains("Spending is read from transactions").contains(StaleSign.SIGN);
    }

    @Test
    void loadingThePagesStoresNothingAndLogsNoNameOrAmount() throws Exception {
        everyday(123_456, today());
        fixedCosts.create("SecretFixedCost", Scope.PRIVATE, Money.eur(98_765), Rhythm.MONTHLY, today().plusDays(2), null, null, null);
        List<Long> before = rowCounts();
        LogCapture log = LogCapture.open(context);
        try (log) {
            assertThat(get("/forecast").body()).contains("SecretFixedCost");
            assertThat(get("/").statusCode()).isEqualTo(200);
            assertThat(get("/accounts/abc").statusCode()).isEqualTo(400);
        }

        assertThat(rowCounts()).as("no table changed").isEqualTo(before);
        String everything = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(everything).as("the capture sees Spring\'s own line on a request thread").contains("MethodArgumentTypeMismatchException");
        assertThat(everything).doesNotContain("SecretFixedCost", "1234.56", "123456", "987.65", "98765", "NL51XMPL0000000001");
    }

    @Test
    void aSumThatDoesNotFitGivesTheReasonAndStatus200() throws Exception {
        everyday(Long.MAX_VALUE - 5, today());
        fixedCosts.create("Example Gym", Scope.PRIVATE, Money.eur(100), Rhythm.MONTHLY, today().plusDays(1), null, null, null);
        long other = accounts.addManual("Second", Scope.PRIVATE, Kind.CURRENT, "NL24XMPL0000000002").id();
        accounts.addBalance(other, Money.eur(10_000), today());

        HttpResponse<String> page = get("/forecast");

        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("Not shown: an amount is too large to add up exactly.").doesNotContain("Lowest expected balance")
                .doesNotContain("What this estimate assumed");
        assertThat(get("/").statusCode()).isEqualTo(200);
    }

    // ----- the chart and the order of the page (issue #312)

    @Test
    void theLowestFigureComesFirstThenTheChartMarkedOnThatDayThenThePeriodsAndTheAssumptionsFolded() throws Exception {
        everyday(100_000, today());
        fixedCosts.create("Example Landlord", Scope.PRIVATE, Money.eur(120_000), Rhythm.MONTHLY, today().plusDays(3), null, null, null);

        String page = get("/forecast").body();

        assertThat(page.indexOf("id=\"forecast-lowest\"")).isLessThan(page.indexOf("id=\"forecast-chart\""));
        assertThat(page.indexOf("id=\"forecast-chart\"")).isLessThan(page.indexOf("id=\"forecast-periods\""));
        assertThat(page.split("class=\"chart-mark", -1).length - 1).as("one marked day").isEqualTo(1);
        assertThat(page).as("the same shape as every chart: no inline style, no script but the app's").doesNotContain("style=\"")
                .satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
        java.util.regex.Matcher lowest = java.util.regex.Pattern.compile("summary-number amount[^>]*>([^<]+)</p>\\s*<p class=\"summary-rhythm\">\\s*<span>on (\\d{1,2} [A-Z][a-z]+ \\d{4})</span>").matcher(page);
        assertThat(lowest.find()).isTrue();
        assertThat(page).as("the caption names the same amount and day").contains("lowest " + Money.inText(lowest.group(1)) + " on " + lowest.group(2))
                .contains("An estimate, not a recorded balance.").doesNotContain("A break in the line means");
        int assumed = page.indexOf("id=\"forecast-assumed\"");
        assertThat(page.indexOf("<details", assumed)).as("the assumptions sit behind Details").isLessThan(page.indexOf("A budget stands in for everyday spending"));
        assertThat(page.indexOf("Every open reservation is paid in full")).isGreaterThan(page.indexOf("<details", assumed));
    }

    // ----- categories without a budget (issue #207)

    @Test
    void withoutAFullMonthOfHistoryThePageSaysSpendingWithoutABudgetIsNotIncluded() throws Exception {
        everyday(100_000, today());

        String page = get("/forecast").body();

        assertThat(page).contains("There is no full month of history yet, so spending in categories without a budget is not included.")
                .doesNotContain("Spending in a category without a budget is not included.").doesNotContain("Average spending");
    }

    @Test
    void anAverageOfSpendingWithoutACategoryIsOneLabelledLineAndTheAssumptionNamesTheMonths() throws Exception {
        long account = everyday(100_000, today());
        java.time.YearMonth thisMonth = java.time.YearMonth.from(today());
        for (int back = 1; back <= 3; back++) {
            String reference = "ref-" + back;
            transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(thisMonth.minusMonths(back).atDay(5), null, -6_000, "EUR",
                    "Corner Grocery", "NL10SHOP0000000101", "Fictional payment", TransactionStatus.BOOKED, reference, "raw " + reference)));
        }

        String page = get("/forecast").body();

        assertThat(page).contains("No category").contains("Average spending").contains("spread over the days of the period")
                .contains("is expected to spend its average of the last 3 full months")
                .doesNotContain("There is no full month of history yet");
    }

    private void threeMonthsOfSpendingWithoutACategory(long account) {
        java.time.YearMonth thisMonth = java.time.YearMonth.from(today());
        for (int back = 1; back <= 3; back++) {
            String reference = "ref-" + back;
            transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(thisMonth.minusMonths(back).atDay(5), null, -6_000, "EUR",
                    "Corner Grocery", "NL10SHOP0000000101", "Fictional payment", TransactionStatus.BOOKED, reference, "raw " + reference)));
        }
    }

    @Test
    void theAveragePerMonthIsListedFolded() throws Exception {
        threeMonthsOfSpendingWithoutACategory(everyday(100_000, today()));

        String page = get("/forecast").body();

        assertThat(page).contains("id=\"forecast-average\"").contains("Spending without a budget").contains("No category: €60.00 a month")
                .doesNotContain("id=\"forecast-average-gaps\"");
    }

    @Test
    void aWarningSaysWhenTheMonthsBehindTheAverageMayBeIncomplete() throws Exception {
        threeMonthsOfSpendingWithoutACategory(everyday(100_000, today()));
        long second = accounts.addManual("Second", Scope.PRIVATE, Kind.CURRENT, null).id();
        accounts.addBalance(second, Money.eur(10_000), today());
        java.time.YearMonth thisMonth = java.time.YearMonth.from(today());
        transactions.deliver(second, Source.CSV, List.of(new DeliveredTransaction(thisMonth.minusMonths(1).atDay(7), null, -1_000, "EUR",
                "Corner Grocery", "NL10SHOP0000000101", "Fictional payment", TransactionStatus.BOOKED, "ref-second", "raw second")));

        String page = get("/forecast").body();

        assertThat(page).contains("id=\"forecast-average-gaps\"").contains("These averages may be too low")
                .contains("Second: its first transaction is dated");
    }

    @Test
    void aFixedCostBetweenTwoCountedAccountsIsNamedAsLeftOutOnThePage() throws Exception {
        long a = everyday(100_000, today());
        long b = accounts.addManual("Second current", Scope.PRIVATE, Kind.CURRENT, "NL12XMPL0000000005").id();
        accounts.addBalance(b, Money.eur(30_000), today());
        fixedCosts.create("Monthly move", Scope.PRIVATE, Money.eur(2_500), Rhythm.MONTHLY, today().plusDays(1), "Own account", "NL12XMPL0000000005", a);

        assertThat(get("/forecast").body()).contains("id=\"forecast-left-out\"")
                .contains("Left out of the forecast, because they only move money between accounts of this balance: Monthly move.");
    }

    @Test
    void withoutALeftOutTransferOrAnAveragePageHasNoSuchNote() throws Exception {
        everyday(100_000, today());

        assertThat(get("/forecast").body()).doesNotContain("id=\"forecast-left-out\"").doesNotContain("id=\"forecast-average\"");
    }

    @Test
    void aBudgetSaysWhatItLeavesAfterTheFixedCostsOfItsCategory() throws Exception {
        everyday(100_000, today());
        long sport = categories.add("Sport", Scope.PRIVATE).id();
        budgets.set(sport, 10_000, "EUR");
        assertThat(get("/forecast").body()).as("no fixed cost in the category yet").doesNotContain("id=\"forecast-budgets\"");

        fixedCosts.create("Example Gym", Scope.PRIVATE, Money.eur(5_000), Rhythm.MONTHLY, today().plusDays(1), null, null, null, sport);
        String page = get("/forecast").body();

        assertThat(page).contains("id=\"forecast-budgets\"").contains("Budgets and their fixed costs")
                .contains("Sport, ").contains("€50.00 for everyday spending after €50.00 of fixed costs");
    }

    @Test
    void thereIsNoChartWithoutAForecastAndNoMarkOnTheOtherCharts() throws Exception {
        assertThat(get("/forecast").body()).doesNotContain("forecast-chart").doesNotContain("chart-mark");

        everyday(Long.MAX_VALUE - 5, today());
        fixedCosts.create("Example Gym", Scope.PRIVATE, Money.eur(100), Rhythm.MONTHLY, today().plusDays(1), null, null, null);
        long other = accounts.addManual("Second", Scope.PRIVATE, Kind.CURRENT, "NL24XMPL0000000002").id();
        accounts.addBalance(other, Money.eur(10_000), today());
        assertThat(get("/forecast").body()).doesNotContain("forecast-chart").doesNotContain("chart-mark");
    }
}
