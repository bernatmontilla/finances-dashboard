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
import finances.categories.CategoryColour;
import finances.categories.CategoryService;
import finances.money.Money;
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
import org.junit.jupiter.api.Assumptions;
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
 * The yearly review page through the real application on a temporary data folder (issue #121): the current year so far by default, a
 * year with no month over yet, an unreadable year, the links to the monthly reviews and the transactions page, the bars as inline SVG,
 * the age of the figures and a period that may be incomplete. Dates are built from today, so the test holds on any day; the tests about
 * the current year do not run in January, when no month of it is over. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class YearlyReviewPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-yearly-review");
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
    Clock clock;

    @Autowired
    TransactionService transactions;

    @Autowired
    CategoryService categories;

    private long account;
    private int references;

    @BeforeEach
    void emptyDatabase() {
        for (String table : new String[] {"income_choice", "income_expected", "income_source", "budget", "transaction_split_part", "transaction_split", "transaction_category", "transactions",
                "balance", "account", "fixed_cost_proposal", "fixed_cost_rejection"}) {
            jdbc.sql("delete from " + table).update();
        }
        jdbc.sql("update category set archived = 0").update();
        account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001").id();
        // A fresh balance, so the account is not stale unless a test says so.
        accounts.addBalance(account, Money.eur(100000), LocalDate.now(clock));
    }

    // ----- helpers

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private YearMonth thisMonth() {
        return YearMonth.from(LocalDate.now(clock));
    }

    private int thisYear() {
        return thisMonth().getYear();
    }

    private long category(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    private void notInJanuary() {
        Assumptions.assumeTrue(thisMonth().getMonthValue() > 1, "no month of the current year is over in January");
    }

    private long book(LocalDate day, long cents, String counterparty, String iban, String categoryName) {
        String reference = "YR-" + (++references);
        transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(day, null, cents, "EUR", counterparty, iban,
                "Fictional payment", TransactionStatus.BOOKED, reference, "raw " + reference)));
        long id = jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
        if (categoryName != null) {
            categories.setHand(id, category(categoryName));
        }
        return id;
    }

    /** History from January of the current year, and spending in January and in the last full month. */
    private void yearSoFar() {
        book(LocalDate.of(thisYear(), 1, 1), -20000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");
        book(thisMonth().minusMonths(1).atDay(3), -40000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");
    }

    // ----- the page

    @Test
    void theCurrentYearSoFarIsShownByDefaultWithItsMonthsBarsAndAge() throws Exception {
        notInJanuary();
        yearSoFar();
        YearMonth last = thisMonth().minusMonths(1);

        HttpResponse<String> response = get("/yearly-review");
        String page = response.body();

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(page).contains("Yearly review").contains("Review of " + thisYear()).contains("is not over").contains("href=\"/yearly-review\"")
                .contains("aria-current=\"page\"").contains("href=\"/yearly-review?year=" + (thisYear() - 1) + "\"");
        assertThat(page).as("no next year").doesNotContain("year=" + (thisYear() + 1));
        assertThat(page).contains("href=\"/monthly-review?month=" + last + "\"").contains("href=\"/monthly-review?month=" + thisYear() + "-01\"");
        assertThat(page).as("the current month is not counted").doesNotContain("month=" + thisMonth() + "\"");
        assertThat(page).as("the age line is there").contains("only as current as the latest delivery").contains("Read from transactions");
        assertThat(page).contains("id=\"months\"").contains("id=\"savings\"").contains("id=\"furthest\"").contains("id=\"categories\"")
                .contains("id=\"income\"");
        assertThat(page).as("bars are inline SVG, drawn on the server").contains("<svg").contains("class=\"bar-spent\"");
        assertThat(page).as("what the script shows on hover and focus: the month's figures, one hidden readout").containsPattern("class=\"bars\" data-label=\"[A-Z][a-z]+ \\d{4}: in €[^\"]*, out €[^\"]*\"")
                .contains("<p class=\"chart-readout\" aria-hidden=\"true\" hidden></p>");
        assertThat(page).as("the Month column reads in words, with the short month and the year").contains(">Jan " + thisYear() + "<");
        assertThat(page).as("no style attribute, no script, nothing from another host").doesNotContain("style=").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT)
                .doesNotContain("http://").doesNotContain("https://");
    }

    @Test
    void theNavigationOfOtherPagesAndTheMonthlyReviewLinkToTheYearlyReview() throws Exception {
        notInJanuary();
        yearSoFar();
        for (String path : new String[] {"/", "/budgets", "/income", "/transactions", "/monthly-review"}) {
            assertThat(get(path).body()).as(path).contains("href=\"/yearly-review\"").contains("Yearly review");
        }
        assertThat(get("/monthly-review?month=" + thisMonth().minusMonths(1)).body()).contains("href=\"/yearly-review?year=" + thisMonth().minusMonths(1).getYear() + "\"");
    }

    @Test
    void aPastYearWithHistoryStartingInsideItSaysSoAndThatThereIsNoYearBefore() throws Exception {
        int year = thisYear() - 1;
        book(LocalDate.of(year, 7, 5), -10000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");
        book(LocalDate.of(year, 9, 5), -30000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");

        HttpResponse<String> response = get("/yearly-review?year=" + year);
        String page = response.body();

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(page).contains("Review of " + year).contains("Your history starts in July " + year).contains("No full year before to compare with")
                .doesNotContain("is not over");
        assertThat(page).as("the months before the history have no data").contains("No data: before your history starts");
        assertThat(page).contains("href=\"/monthly-review?month=" + year + "-12\"").doesNotContain("month=" + year + "-06\"");
        assertThat(page).contains("Average spending per month: €66.67, over 6 months counted");
        assertThat(page).as("the furthest months are named").contains("spent €233.33 above the average").contains("spent €66.67 below the average");
    }

    @Test
    void theCurrentYearSaysWhenTheYearBeforeIsOnlyPartlyThere() throws Exception {
        notInJanuary();
        int year = thisYear() - 1;
        book(LocalDate.of(year, 7, 5), -10000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");

        assertThat(get("/yearly-review").body()).contains("the year before has data from July " + year + " only").doesNotContain("Year before: ");
    }

    @Test
    void withAFullYearBeforeEveryCategoryIsComparedWithTheSameMonths() throws Exception {
        notInJanuary();
        int before = thisYear() - 1;
        book(LocalDate.of(before, 1, 1), -10000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");
        book(LocalDate.of(before, 12, 5), -90000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");
        book(LocalDate.of(thisYear(), 1, 5), -25000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");

        String page = get("/yearly-review").body();

        assertThat(page).contains("Year before: €100.00").contains("€150.00 more than the year before").doesNotContain("No full year before")
                .doesNotContain("The year before may be incomplete");
        String previousFilters = "scope=private&amp;from=" + before + "-01-01&amp;to=" + YearMonth.of(before, thisMonth().minusMonths(1).getMonth())
                .atEndOfMonth();
        assertThat(page).contains("href=\"/transactions?" + previousFilters + "&amp;category=" + category("Groceries") + "\"");
    }

    @Test
    void anAccountThatStartsAfterTheStartOfTheYearBeforeMakesTheComparisonIncomplete() throws Exception {
        notInJanuary();
        int before = thisYear() - 1;
        book(LocalDate.of(before, 1, 5), -10000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");
        book(LocalDate.of(thisYear(), 1, 5), -25000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");

        assertThat(get("/yearly-review").body()).contains("The year before may be incomplete")
                .contains("Everyday: its first transaction is dated 5 January " + before + ", after the start of the year before");
    }

    @Test
    void aYearWithNoMonthOverYetGivesOneLineAndALinkAndNoFigures() throws Exception {
        notInJanuary();
        yearSoFar();

        for (int year : new int[] {thisYear() + 1, thisYear() + 30}) {
            HttpResponse<String> response = get("/yearly-review?year=" + year);

            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).contains("no month that is over yet").contains("href=\"/yearly-review?year=" + thisYear() + "\"")
                    .doesNotContain("id=\"months\"").doesNotContain("id=\"categories\"");
        }
    }

    @Test
    void theYearOpensWithItsThreeFiguresThenTheMonthsAsColumnsInsteadOfBarsPerRow() throws Exception {
        notInJanuary();
        yearSoFar();
        YearMonth last = thisMonth().minusMonths(1);

        String page = get("/yearly-review").body();

        assertThat(page).contains("<section id=\"summary\"").contains("Spending €600.00").contains("Savings rate");
        assertThat(page.indexOf("id=\"summary\"")).isLessThan(page.indexOf("id=\"months\""));
        assertThat(page).contains("<ol class=\"month-chart\">");
        String chart = page.substring(page.indexOf("<ol class=\"month-chart\">"), page.indexOf("</ol>", page.indexOf("<ol class=\"month-chart\">")));
        assertThat(chart.split("<li>", -1)).as("one item per listed month").hasSize(last.getMonthValue() + 1);
        assertThat(chart).contains("<svg class=\"bars\" data-label=\"January " + thisYear() + ": in €").contains("href=\"/monthly-review?month=" + last + "\"")
                .contains("class=\"bar-spent\"").contains(">Jan<");
        assertThat(page).as("the figures per month and the total are in a folded table").contains("<table class=\"chart-details month-figures\">")
                .contains("id=\"months-total\"").contains("Total of the year");
        assertThat(page).as("the legend says which column is which").contains("Left column: income").contains("Right column: spending");
        assertThat(page).as("the intros are behind Details, no ? help").doesNotContain("class=\"page-help\"").doesNotContain("<details class=\"help\">")
                .contains("<details class=\"details review-intro\">").contains("A payment counts for the month it was meant for.");
    }

    @Test
    void aMonthBeforeTheHistoryHasNoColumnsAndNoLinkInTheChart() throws Exception {
        notInJanuary();
        Assumptions.assumeTrue(thisMonth().getMonthValue() > 2, "needs a month before the history");
        book(thisMonth().minusMonths(1).atDay(3), -40000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");

        String page = get("/yearly-review").body();
        String chart = page.substring(page.indexOf("<ol class=\"month-chart\">"), page.indexOf("</ol>", page.indexOf("<ol class=\"month-chart\">")));

        assertThat(chart).contains("No data: before your history starts").doesNotContain("month=" + thisYear() + "-01\"");
        assertThat(chart.split("<svg", -1)).as("one column pair, for the one counted month").hasSize(2);
    }

    @Test
    void theCategoriesAreATableWithASmallColumnPerMonthInTheCategoryColourAndGreyWithoutOne() throws Exception {
        notInJanuary();
        yearSoFar();
        book(thisMonth().minusMonths(1).atDay(4), -500, "Example Telecom", null, null);

        String page = get("/yearly-review").body();
        String groceries = page.substring(page.indexOf("<tr role=\"row\" class=\"" + CategoryColour.cssClass(category("Groceries")) + "\">"));
        groceries = groceries.substring(0, groceries.indexOf("</tr>"));
        String none = page.substring(page.indexOf("<tr role=\"row\" id=\"categories-no-category\""));
        none = none.substring(0, none.indexOf("</tr>"));

        assertThat(page).contains("<table class=\"table year-categories\" role=\"table\"").contains("id=\"categories-total\"").contains("Total spending");
        assertThat(groceries).contains("Spent €600.00").contains("<svg class=\"month-bars\"").contains("aria-hidden=\"true\"");
        assertThat(groceries.split("<rect", -1)).as("January and the last full month have spending").hasSize(3);
        assertThat(groceries).as("each small column says its month and amount on hover (issue #445)").containsPattern("<rect[^>]*><title>Jan: €[0-9,.]+</title></rect>");
        assertThat(groceries.split("<title>", -1)).as("one title per column").hasSize(3);
        assertThat(groceries).as("and the same for a reader without a pointer").containsPattern("<ul class=\"visually-hidden\">\\s*<li>Jan: €[0-9,.]+</li>");
        assertThat(groceries).as("the tallest month is 100 high").containsPattern("y=\"0\" height=\"100\"").containsPattern("height=\"50\"");
        assertThat(none).contains("class=\"no-category\"").doesNotContain("cat-").contains("Spent €5.00").contains("<rect")
                .contains("Not categorised").doesNotContain("No category");
    }

    @Test
    void anUnreadableYearShowsItsErrorWithStatus400AndNoFigures() throws Exception {
        for (String bad : new String[] {"abc", "26", "20266", "0000", "0001", "9999", "2026-05", "20x6"}) {
            HttpResponse<String> response = get("/yearly-review?year=" + bad);

            assertThat(response.statusCode()).as(bad).isEqualTo(400);
            assertThat(response.body()).contains("This is not a year").doesNotContain("id=\"months\"").doesNotContain("id=\"income\"");
        }
    }

    @Test
    void eachMonthAndEachCategoryLinksToItsMonthlyReviewAndTheTransactionsOfThePeriod() throws Exception {
        notInJanuary();
        yearSoFar();
        book(thisMonth().minusMonths(1).atDay(4), -500, "Example Telecom", null, null);
        YearMonth last = thisMonth().minusMonths(1);

        String page = get("/yearly-review").body();
        String filters = "scope=private&amp;from=" + thisYear() + "-01-01&amp;to=" + last.atEndOfMonth();

        assertThat(page).contains("href=\"/transactions?" + filters + "&amp;category=" + category("Groceries") + "\"")
                .contains("href=\"/transactions?" + filters + "&amp;category=none\"");
        assertThat(page).contains("Spent €600.00").contains("Spent €5.00").contains("Total spending");
    }

    @Test
    void aStaleAccountMarksThePeriodIncompleteAndAFreshOneDoesNot() throws Exception {
        notInJanuary();
        yearSoFar();
        assertThat(get("/yearly-review").body()).doesNotContain("may be incomplete").doesNotContain("id=\"incomplete\"");

        jdbc.sql("delete from balance").update();
        accounts.addBalance(account, Money.eur(1000), LocalDate.now(clock).minusDays(90));

        String page = get("/yearly-review").body();

        assertThat(page).contains("id=\"incomplete\"").contains("The data of this period may be incomplete").contains("Everyday: its figures are out of date")
                .contains("not updated for 90 days").contains("incomplete");
    }

    @Test
    void theCategoriesCarryTheIncompleteMarkWithABalanceGapAndNotWithout() throws Exception {
        notInJanuary();
        yearSoFar();
        assertThat(categoriesSection(get("/yearly-review").body())).doesNotContain(">incomplete</span>");

        jdbc.sql("delete from balance").update();
        accounts.addBalance(account, Money.eur(1000), LocalDate.now(clock).minusDays(90));

        assertThat(categoriesSection(get("/yearly-review").body()))
                .contains("<span aria-hidden=\"true\">\u26A0</span><span class=\"visually-hidden\">incomplete</span>");
    }

    private static String categoriesSection(String page) {
        int from = page.indexOf("<section id=\"categories\"");
        return page.substring(from, page.indexOf("</section>", from));
    }

    @Test
    void theSavingsRateAndTheIncomeOfTheYearAreShown() throws Exception {
        notInJanuary();
        yearSoFar();
        jdbc.sql("insert into income_source (name, kind, counterparty_iban, created_at) values ('Odd jobs', 'irregular', 'NL53SHOP0000000103', '2026-01-01T00:00:00Z')").update();
        book(LocalDate.of(thisYear(), 1, 5), 100000, "Example Client BV", "NL53SHOP0000000103", null);

        String page = get("/yearly-review").body();

        assertThat(page).contains("Income €1,000.00").contains("Spending €600.00").contains("Saved €400.00").contains("That is 40% of your income of the year")
                .contains("Odd jobs").contains("Received €1,000.00");
    }

    @Test
    void aSourceOfTheYearLinksToItsPaymentsByBookingDateAndThePageSaysAPaymentMayBeMissing() throws Exception {
        notInJanuary();
        yearSoFar();
        jdbc.sql("insert into income_source (name, kind, counterparty_iban, created_at) values ('Odd jobs', 'irregular', 'NL53SHOP0000000103', '2026-01-01T00:00:00Z')").update();
        long source = jdbc.sql("select id from income_source where name = 'Odd jobs'").query(Long.class).single();
        book(LocalDate.of(thisYear(), 1, 5), 100000, "Example Client BV", "NL53SHOP0000000103", null);

        String page = get("/yearly-review").body();
        String income = page.substring(page.indexOf("<section id=\"income\""));

        assertThat(income).containsPattern("href=\"/transactions\\?from=" + thisYear() + "-\\d\\d-01&amp;to=" + thisYear() + "-\\d\\d-\\d\\d&amp;income=" + source + "\"")
                .contains("Show the payments").contains("A payment booked in another year may be missing from the list");
        // The link leads to a page that lists the payment of the source.
        String list = get("/transactions?from=" + thisYear() + "-01-01&to=" + thisYear() + "-12-31&income=" + source).body();
        assertThat(list).contains("Example Client BV").contains("income source Odd jobs");
    }

    @Test
    void otherIncomeOfTheYearLinksToItsPaymentsLikeASourceDoesAndOnlyWhenThereIsSome() throws Exception {
        notInJanuary();
        yearSoFar();
        assertThat(get("/yearly-review").body()).doesNotContain("income=other");
        book(LocalDate.of(thisYear(), 1, 5), 2500, "Example Landlord", "NL80SHOP0000000102", null);

        String page = get("/yearly-review").body();
        String income = page.substring(page.indexOf("<section id=\"income\""));

        assertThat(income).containsPattern("href=\"/transactions\\?from=" + thisYear() + "-\\d\\d-01&amp;to=" + thisYear() + "-\\d\\d-\\d\\d&amp;income=other\"")
                .contains("Show the payments").contains("A payment booked in another year may be missing from the list");
        String list = get("/transactions?from=" + thisYear() + "-01-01&to=" + thisYear() + "-12-31&income=other").body();
        assertThat(list).contains("Example Landlord").contains("other income");
    }

    @Test
    void readingThePageWritesNothingAndLogsNoNameIbanOrAmount() throws Exception {
        notInJanuary();
        yearSoFar();
        jdbc.sql("insert into income_source (name, kind, counterparty_iban, created_at) values ('SecretSource', 'irregular', 'NL53SHOP0000000103', '2026-01-01T00:00:00Z')")
                .update();
        book(thisMonth().minusMonths(1).atDay(3), -123456, "SecretCounterparty", "NL10SHOP0000000101", "Groceries");
        book(thisMonth().minusMonths(1).atDay(4), 98765, "Example Client BV", "NL53SHOP0000000103", null);
        String sql = "select (select count(*) from transactions) + (select count(*) from transaction_category)"
                + " + (select count(*) from income_choice) + (select count(*) from budget) + (select sum(amount_cents) from transactions)";
        long before = jdbc.sql(sql).query(Long.class).single();
        LogCapture log = LogCapture.open(context);
        try (log) {
            assertThat(get("/yearly-review").body()).contains("SecretSource");
            assertThat(get("/yearly-review?year=" + (thisYear() - 1)).statusCode()).isEqualTo(200);
            assertThat(get("/yearly-review?year=abc").statusCode()).isEqualTo(400);
            assertThat(get("/accounts/abc").statusCode()).isEqualTo(400);
        }

        assertThat(jdbc.sql(sql).query(Long.class).single()).as("a GET writes nothing").isEqualTo(before);
        String everything = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(everything).as("the capture sees Spring\'s own line on a request thread").contains("MethodArgumentTypeMismatchException");
        assertThat(everything).doesNotContain("SecretCounterparty", "SecretSource", "1234.56", "1,234.56", "123456", "987.65", "98765", "NL10SHOP0000000101",
                "NL53SHOP0000000103", "NL51XMPL0000000001");
    }
}
