package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import finances.LogCapture;
import finances.accounts.AccountService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.FixedCostService;
import finances.accounts.Kind;
import finances.accounts.ReservationService;
import finances.accounts.SavingsGoalService;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.categories.CategoryColour;
import finances.categories.CategoryService;
import finances.money.Money;
import finances.money.Rhythm;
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
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
 * The monthly review page through the real application on a temporary data folder (issue #120): the last full month by default, a month
 * that is not over yet, an unreadable month, the links back to the transactions page, the age of the figures and a month that may be
 * incomplete. Dates are built from today, so the test holds on any day. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MonthlyReviewPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-monthly-review");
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

    @Autowired
    SavingsGoalService goals;

    @Autowired
    FixedCostService fixedCosts;

    @Autowired
    ReservationService reservations;

    private long account;
    private int references;

    @BeforeEach
    void emptyDatabase() {
        jdbc.sql("update review_inbox_start set start_date = '2000-01-01' where id = 1").update(); // fixed past booking dates (issue #309)
        for (String table : new String[] {"reservation", "income_choice", "income_expected", "income_source", "budget", "advance_writeoff", "advance_settlement", "split_advance", "transaction_split_part", "transaction_split", "transaction_category", "transactions",
                "balance", "savings_goal", "fixed_cost_match", "fixed_cost_paid", "fixed_cost_unpaid", "fixed_cost_skipped", "fixed_cost_price_kept", "fixed_cost", "account", "fixed_cost_proposal", "fixed_cost_rejection"}) {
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

    private YearMonth lastFullMonth() {
        return YearMonth.from(LocalDate.now(clock)).minusMonths(1);
    }

    /** The review of the last full month: the page itself opens on the month that is running. */
    private String lastReview() {
        return "/monthly-review?month=" + lastFullMonth();
    }

    private long category(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    /** A booked row of the private account on {@code day}; {@code cents} is negative for spending; in a category when one is named. */
    private long book(LocalDate day, long cents, String counterparty, String iban, String categoryName) {
        String reference = "REV-" + (++references);
        transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(day, null, cents, "EUR", counterparty, iban,
                "Fictional payment", TransactionStatus.BOOKED, reference, "raw " + reference)));
        long id = jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
        if (categoryName != null) {
            categories.setHand(id, category(categoryName));
        }
        return id;
    }

    /** Two months of history before the reviewed month, so that the average is over two months and the month is complete. */
    private void history() {
        YearMonth last = lastFullMonth();
        book(last.minusMonths(2).atDay(1), -2000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");
        book(last.minusMonths(1).atDay(2), -4000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");
    }

    // ----- the page

    private static final DateTimeFormatter LONG_DATE = DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.ENGLISH);

    /** The date as a sentence shows it: {@code 5 January 2027}. */
    private static String longDate(LocalDate date) {
        return date.format(LONG_DATE);
    }

    @Test
    void aFullMonthIsShownWithItsNavigationAndAge() throws Exception {
        history();
        YearMonth last = lastFullMonth();
        book(last.atDay(3), -10000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");

        HttpResponse<String> response = get(lastReview());
        String page = response.body();

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(page).contains("Monthly review").contains("Review of " + finances.testing.ShownDates.month(last)).contains("href=\"/monthly-review\"")
                .contains("aria-current=\"page\"").contains("href=\"/monthly-review?month=" + last.minusMonths(1) + "\"");
        assertThat(page).as("the running month is the next one, and there is none after it").contains("href=\"/monthly-review?month=" + last.plusMonths(1) + "\"")
                .doesNotContain("month=" + last.plusMonths(2));
        assertThat(page).as("the age line is there").contains("only as current as the latest delivery").contains("Read from transactions");
        assertThat(page).contains("id=\"income\"").contains("id=\"spending\"").contains("id=\"budgets\"").contains("id=\"savings\"")
                .contains("id=\"changes\"").contains("id=\"todo\"");
        assertThat(page).as("no script").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
    }

    @Test
    void aSplitWithAdvancedPartsCountsOnlyItsCategoryPartInTheSpendingOfTheMonth() throws Exception {
        history();
        long dinner = book(lastFullMonth().atDay(3), -9000, "Corner Grocery", "NL10SHOP0000000101", null);
        categories.setSplit(dinner, List.of(new finances.categories.SplitParts.Row(String.valueOf(category("Eating out")), "", "30.00", ""),
                new finances.categories.SplitParts.Row("", "Robin Example", "30.00", ""), new finances.categories.SplitParts.Row("", "Alex Sample", "", "")));

        String page = get(lastReview()).body();

        assertThat(page).contains("Spending €30.00").doesNotContain("Spending €90.00");
    }

    /** The markup of the one list item that starts with {@code opening}, up to its closing tag (the spending lines have no list inside unless something was left out). */
    private static String item(String page, String opening) {
        Matcher matcher = Pattern.compile(Pattern.quote(opening) + "(.*?)</li>", Pattern.DOTALL).matcher(page);
        assertThat(matcher.find()).as("a list item " + opening).isTrue();
        return matcher.group(1);
    }

    @Test
    void theSpendingComesFirstThenWhereItWentThenWhatChangedAndTheRestIsOneFold() throws Exception {
        history();
        book(lastFullMonth().atDay(3), -10000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");

        String page = get(lastReview()).body();

        assertThat(page).contains("<section id=\"summary\"").contains("Income €").contains("Spending €100.00").contains("Savings rate");
        assertThat(page.indexOf("id=\"summary\"")).isLessThan(page.indexOf("id=\"spending\""));
        assertThat(page.indexOf("id=\"spending\"")).isLessThan(page.indexOf("id=\"changes\""));
        assertThat(page.indexOf("id=\"changes\"")).isLessThan(page.indexOf("id=\"income\""));
        assertThat(page.indexOf("id=\"todo\"")).isLessThan(page.indexOf("id=\"budgets\""));
        int fold = page.indexOf("<details class=\"details review-more\">");
        assertThat(fold).as("what changed is in view, the rest folded").isGreaterThan(page.indexOf("id=\"changes\"")).isLessThan(page.indexOf("id=\"savings\""))
                .isLessThan(page.indexOf("id=\"todo\""));
        assertThat(page.substring(page.indexOf("id=\"summary\""), page.indexOf("id=\"spending\""))).as("only the spending is above the categories")
                .contains("Spending €100.00").contains("€70.00 more than usual").contains("Usual is €30.00: your average over the 2 months before.")
                .doesNotContain("Income €").doesNotContain("Saved");
        assertThat(page).as("the changes and the to-do are cards").contains("<div class=\"cards review-cards\">")
                .contains("<section id=\"changes\" class=\"card\">").contains("<section id=\"todo\" class=\"card\">");
        assertThat(page).as("no ? help and no paragraph above the figures: the intros are behind Details and keep their text")
                .doesNotContain("class=\"page-help\"").doesNotContain("<details class=\"help\">")
                .contains("<details class=\"details review-intro\">").contains("A refund lowers its category").contains("What was spent against the limit that applied in this month.")
                .contains("The thin line marks the average of the months before");
        assertThat(page).doesNotContain("style=").doesNotContain("http://").doesNotContain("https://").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
    }

    @Test
    void aMonthWithMoreSpendingThanIncomeShowsTheNegativeSavingsWithItsSign() throws Exception {
        history();
        book(lastFullMonth().atDay(6), -7500, "Example Landlord", null, "Housing");

        String page = get(lastReview()).body();

        assertThat(page).contains("<div id=\"savings\" class=\"card review-figure negative\"").contains("Saved -€75.00")
                .contains("There was no income this month, so there is no share to show.");
        assertThat(page).as("no share, so the label stands alone").contains(">Savings rate</span>");
    }

    @Test
    void anIncompleteMonthSaysSoOnceUnderTheTotalAndFoldsTheReasons() throws Exception {
        history();
        jdbc.sql("delete from balance").update();
        accounts.addBalance(account, Money.eur(1000), LocalDate.now(clock).minusDays(90));

        String page = get(lastReview()).body();

        assertThat(page.indexOf("id=\"summary\"")).as("the figures come first, the notice with the causes after them").isLessThan(page.indexOf("id=\"incomplete\""));
        assertThat(page.indexOf("id=\"incomplete\"")).isLessThan(page.indexOf("id=\"spending\""));
        assertThat(page).contains("class=\"notice warning\"");
        assertThat(page).as("said once, not beside every figure").containsOnlyOnce("Part of this month may be missing").doesNotContain(">incomplete<");
    }

    @Test
    void eachCategoryIsABarInItsColourWithAMarkAtItsAverageAndNoCategoryIsGrey() throws Exception {
        history();
        YearMonth last = lastFullMonth();
        book(last.atDay(3), -10000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");
        book(last.atDay(4), -2000, "Example Energy", null, "Housing");
        book(last.atDay(5), -500, "Example Telecom", null, null);

        String page = get(lastReview()).body();
        String groceries = item(page, "<li class=\"" + CategoryColour.cssClass(category("Groceries")) + "\">");
        String housing = item(page, "<li class=\"" + CategoryColour.cssClass(category("Housing")) + "\">");
        String none = item(page, "<li id=\"spending-no-category\" class=\"no-category\">");

        assertThat(groceries).contains("Spent €100.00").contains("<svg class=\"review-bar\"").contains("aria-hidden=\"true\"")
                .containsPattern("<rect class=\"fill\"[^>]*width=\"100%\"").containsPattern("<line class=\"average-mark\"[^>]*x1=\"30\"");
        assertThat(housing).containsPattern("<rect class=\"fill\"[^>]*width=\"20%\"").doesNotContain("average-mark");
        assertThat(none).as("grey, no category colour").doesNotContain("cat-").contains("Spent €5.00").containsPattern("<rect class=\"fill\"[^>]*width=\"5%\"")
                .doesNotContain("average-mark");
        assertThat(page).as("the page's own title is still the head's, not a bar's (issue #445)").containsPattern("<head>(?s:.*?)<title>[^<]*Monthly review[^<]*</title>(?s:.*?)</head>");
        assertThat(page.substring(0, page.indexOf("</head>"))).as("no bar title in the head").doesNotContain("Spent €");
        assertThat(groceries).as("values on hover (issue #445)").contains("<title>Spent €100.00. Average of 2 months: €30.00</title>");
        assertThat(housing).contains("<title>Spent €20.00. Average of 2 months: ").contains("</title>");
        assertThat(none).contains("<title>Spent €5.00");
        assertThat(none).as("the word the product uses (issue #444)").contains("Not categorised").doesNotContain("No category");
        assertThat(page).contains("Average of 2 months: €30.00").contains("€70.00 more than usual");
    }

    @Test
    void withNoEarlierMonthsThereIsNoMarkAtAnAverage() throws Exception {
        book(lastFullMonth().atDay(1), -12000, "Example Gym", null, "Eating out");

        String page = get(lastReview()).body();

        assertThat(page).contains("class=\"fill\"").doesNotContain("average-mark");
    }

    @Test
    void aCategoryWhoseRefundIsLargerThanItsSpendingDrawsNoFillButKeepsItsWords() throws Exception {
        history();
        YearMonth last = lastFullMonth();
        book(last.atDay(3), -1000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");
        book(last.atDay(9), 3000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");

        String page = get(lastReview()).body();
        String groceries = item(page, "<li class=\"" + CategoryColour.cssClass(category("Groceries")) + "\">");

        assertThat(groceries).contains("Spent -€20.00").contains("class=\"track\"").doesNotContain("class=\"fill\"").contains("average-mark");
    }

    @Test
    void theNavigationOfEveryPageLinksToTheMonthlyReview() throws Exception {
        for (String path : new String[] {"/", "/budgets", "/income", "/transactions", "/review"}) {
            assertThat(get(path).body()).as(path).contains("href=\"/monthly-review\"").contains("Monthly review");
        }
    }

    @Test
    void anEarlierMonthCanBePickedAndShowsItsFigures() throws Exception {
        history();
        YearMonth earlier = lastFullMonth().minusMonths(1);

        String page = get("/monthly-review?month=" + earlier).body();

        assertThat(page).contains("Review of " + finances.testing.ShownDates.month(earlier)).contains("Spent €40.00").contains("href=\"/monthly-review?month=" + lastFullMonth() + "\"")
                .contains("href=\"/monthly-review\">This month</a>");
    }

    @Test
    void thePageOpensOnTheRunningMonthSoFarWithoutWhatCanOnlyBeToldWhenItIsOver() throws Exception {
        history();
        LocalDate today = LocalDate.now(clock);
        book(today, -10000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");

        String page = get("/monthly-review").body();

        assertThat(page).contains(finances.testing.ShownDates.month(YearMonth.from(today)) + " so far").contains("Spending so far €100.00")
                .contains("href=\"/monthly-review?month=" + lastFullMonth() + "\"").doesNotContain("month=" + YearMonth.from(today).plusMonths(1));
        assertThat(page).contains("id=\"spending\"").contains("id=\"changes\"").contains("id=\"todo\"").contains("id=\"budgets\"");
        assertThat(page).as("what was saved, the fixed costs and the reservations wait for the end of the month").doesNotContain("id=\"savings\"")
                .doesNotContain("id=\"fixed-costs\"").doesNotContain("id=\"reservations\"");
        assertThat(page).as("a running month is not incomplete for being unfinished").doesNotContain("id=\"incomplete\"");
    }

    @Test
    void aMonthThatHasNotBegunShowsNoFiguresButALinkToTheLastFullMonth() throws Exception {
        history();
        YearMonth current = YearMonth.from(LocalDate.now(clock));

        HttpResponse<String> response = get("/monthly-review?month=" + current.plusMonths(3));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("not over yet").contains("href=\"/monthly-review?month=" + lastFullMonth() + "\"")
                .doesNotContain("id=\"spending\"").doesNotContain("id=\"income\"");
    }

    @Test
    void aChangeNamesTheShopsBehindItAndLeadsToThem() throws Exception {
        history();
        YearMonth last = lastFullMonth();
        book(last.atDay(3), -12000, "Example Gym", null, "Eating out");
        book(last.atDay(4), -3000, "Alex Sample", null, "Eating out");
        book(last.atDay(5), -100, "Robin Example", null, "Eating out");

        String page = get(lastReview()).body();
        String changes = page.substring(page.indexOf("<section id=\"changes\""), page.indexOf("</section>", page.indexOf("<section id=\"changes\"")));

        assertThat(changes).contains("href=\"/spending?month=" + last + "&amp;category=" + category("Eating out") + "\"").contains("Eating out: €151.00 more than usual")
                .contains("Example Gym: €120.00 more").contains("Alex Sample: €30.00 more").as("too small to explain it").doesNotContain("Robin Example");
        assertThat(changes).as("a shop that was not visited explains a fall").contains("Groceries: €30.00 less than usual").contains("Corner Grocery: €30.00 less");
    }

    @Test
    void anUnreadableMonthShowsItsErrorWithStatus400AndNoFigures() throws Exception {
        for (String bad : new String[] {"abc", "2026-13", "0000-05", "2026-5x"}) {
            HttpResponse<String> response = get("/monthly-review?month=" + bad);

            assertThat(response.statusCode()).as(bad).isEqualTo(400);
            assertThat(response.body()).contains("This is not a month").doesNotContain("id=\"spending\"").doesNotContain("id=\"income\"");
        }
    }

    @Test
    void eachCategoryLineLinksToItsShopsAndPayments() throws Exception {
        history();
        YearMonth last = lastFullMonth();
        book(last.atDay(3), -10000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");
        book(last.atDay(4), -500, "Example Telecom", null, null);

        String page = get(lastReview()).body();

        assertThat(page).contains("href=\"/spending?month=" + last + "&amp;category=" + category("Groceries") + "\"")
                .contains("href=\"/spending?month=" + last + "&amp;category=none\"");
        assertThat(page).contains("Spent €100.00").contains("Spent €5.00").contains("Average of 2 months: €30.00").contains("€70.00 more than usual");
        assertThat(page).contains("Total spending");
    }

    @Test
    void theBiggestChangesAreSaidInPlainWords() throws Exception {
        history();
        YearMonth last = lastFullMonth();
        book(last.atDay(3), -12000, "Example Gym", null, "Eating out");

        String page = get(lastReview()).body();

        assertThat(page).contains("Eating out: €120.00 more than usual").contains("Groceries: €30.00 less than usual");
    }

    @Test
    void withNoEarlierMonthsThePageSaysThereIsNothingToCompareWith() throws Exception {
        YearMonth last = lastFullMonth();
        book(last.atDay(1), -12000, "Example Gym", null, "Eating out");

        String page = get(lastReview()).body();

        assertThat(page).contains("Spent €120.00").contains("No earlier months to compare with").contains("nothing to say about changes yet")
                .doesNotContain("more than usual");
    }

    @Test
    void theSavingsRateIsShownAsAnAmountAndAShareOfIncome() throws Exception {
        history();
        YearMonth last = lastFullMonth();
        jdbc.sql("insert into income_source (name, kind, counterparty_iban, created_at) values ('Odd jobs', 'irregular', 'NL53SHOP0000000103', '2026-01-01T00:00:00Z')").update();
        book(last.atDay(5), 100000, "Example Client BV", "NL53SHOP0000000103", null);
        book(last.atDay(6), -75000, "Example Landlord", null, "Housing");

        String page = get(lastReview()).body();

        assertThat(page).contains("Income €1,000.00").contains("Spending €750.00").contains("Saved €250.00").contains("That is 25% of your income");
    }

    @Test
    void aMonthWithoutIncomeSaysSoInsteadOfAShare() throws Exception {
        history();
        book(lastFullMonth().atDay(6), -7500, "Example Landlord", null, "Housing");

        assertThat(get(lastReview()).body()).contains("Saved -€75.00").contains("There was no income this month");
    }

    @Test
    void aRefundLowersItsCategoryAndIncomeCountedUnderACategoryIsListedAsNotSpending() throws Exception {
        history();
        YearMonth last = lastFullMonth();
        book(last.atDay(3), -5000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");
        book(last.atDay(9), 1234, "Corner Grocery", "NL10SHOP0000000101", "Groceries");
        jdbc.sql("insert into income_source (name, kind, counterparty_iban, created_at) values ('Pay', 'irregular', 'NL53SHOP0000000103', '2026-01-01T00:00:00Z')")
                .update();
        book(last.atDay(10), 123456, "Example Client BV", "NL53SHOP0000000103", "Groceries");

        String page = get(lastReview()).body();

        assertThat(page).contains("Spent €37.66").contains("Counted as income, not as spending: €1,234.56")
                .as("the left-out row shows money in with its sign").contains("+ €1,234.56");
    }

    @Test
    void theIncomeTotalsComeFirstAndTheListsOfSourcesAndOtherIncomeAreBehindDetails() throws Exception {
        history();
        YearMonth last = lastFullMonth();
        jdbc.sql("insert into income_source (name, kind, counterparty_iban, created_at) values ('Pay', 'irregular', 'NL53SHOP0000000103', '2026-01-01T00:00:00Z')")
                .update();
        book(last.atDay(10), 123456, "Example Client BV", "NL53SHOP0000000103", null);
        book(last.atDay(12), 2500, "Example Landlord", "NL80SHOP0000000102", null);

        jdbc.sql("insert into income_expected (source_id, month, amount_cents, set_at) select id, ?, 133456, '2026-01-01T00:00:00Z' from income_source where name = 'Pay'")
                .param(last.toString()).update();

        String page = get(lastReview()).body();
        assertThat(page).as("less is said once, by the word").contains("↓ €100.00 below what was expected");
        String income = page.substring(page.indexOf("<section id=\"income\""), page.indexOf("<section id=\"budgets\""));

        int totals = income.indexOf("<dl class=\"fields\">");
        int fold = income.indexOf("<details class=\"details\">");
        assertThat(totals).isPositive();
        assertThat(fold).as("the fold comes after the totals").isGreaterThan(totals);
        assertThat(income.indexOf("<summary>Details</summary>")).isGreaterThan(totals);
        assertThat(income.indexOf("class=\"row-name\">Pay")).as("the source rows are inside the fold").isGreaterThan(fold);
        assertThat(income.indexOf("Example Client BV")).isGreaterThan(fold);
        assertThat(income).as("the received rows show money in with a plus").contains("+ €25.00");
        assertThat(income).as("nothing in the income section is open by itself").doesNotContainPattern("<details[^>]*\\sopen");
    }

    @Test
    void otherIncomeOfTheMonthLinksToItsPaymentsOnTheTransactionsPageAndOnlyWhenThereIsSome() throws Exception {
        history();
        YearMonth last = lastFullMonth();
        assertThat(get(lastReview()).body()).doesNotContain("income=other");
        book(last.atDay(12), 2500, "Example Landlord", "NL80SHOP0000000102", null);

        String page = get(lastReview()).body();
        String income = page.substring(page.indexOf("<section id=\"income\""), page.indexOf("<section id=\"budgets\""));

        assertThat(income).contains("from=" + last.atDay(1) + "&amp;to=" + last.atEndOfMonth() + "&amp;income=other").contains("Show the payments");
        String list = get("/transactions?from=" + last.atDay(1) + "&to=" + last.atEndOfMonth() + "&income=other").body();
        assertThat(list).contains("Example Landlord").contains("1 transaction");
    }

    @Test
    void theFixedCostsOfTheMonthAreSummedUpWithWhatWasPaidMissingAndPaidAtAnotherPriceAndTheMissingOnesAreStillToDo() throws Exception {
        history();
        YearMonth last = lastFullMonth();
        var energy = fixedCosts.create("Example Energy", Scope.PRIVATE, Money.parse("100.00"), Rhythm.MONTHLY, last.minusMonths(2).atDay(15), "Example Energy",
                "NL10SHOP0000000101", null);
        var gym = fixedCosts.create("Example Gym", Scope.PRIVATE, Money.parse("20.00"), Rhythm.MONTHLY, last.minusMonths(2).atDay(5), "Example Gym",
                "NL80SHOP0000000102", null);
        jdbc.sql("update fixed_cost set created_at = '2020-01-01T00:00:00Z'").update();
        book(last.atDay(14), -13000, "Example Energy", "NL10SHOP0000000101", null);
        fixedCosts.matchPayments();

        String page = get(lastReview()).body();
        String section = page.substring(page.indexOf("<section id=\"fixed-costs\""), page.indexOf("<section id=\"goals\"") > 0
                ? page.indexOf("<section id=\"goals\"") : page.length());
        String todo = page.substring(page.indexOf("<section id=\"todo\""), page.indexOf("<section id=\"income\""));

        assertThat(page.indexOf("<section id=\"fixed-costs\"")).as("after the budgets").isGreaterThan(page.indexOf("<section id=\"budgets\""));
        assertThat(section).contains("1 paid, 1 missing or not matched yet, 1 paid at another price.").contains("<summary>Details</summary>")
                .contains("href=\"/fixed-costs/" + energy.id() + "\"").contains("href=\"/fixed-costs/" + gym.id() + "\"")
                .contains("€130.00").contains("the fixed cost is set at €100.00").contains("Missing: no payment was found");
        assertThat(section).as("no amount invented for a tick").doesNotContain("no amount kept");
        assertThat(section.indexOf("1 paid, 1 missing")).as("the figures come before the fold").isLessThan(section.indexOf("<summary>Details</summary>"));
        assertThat(todo).contains("id=\"todo-fixed-costs\"").contains("1 fixed cost has no payment matched in this month.")
                .doesNotContain("Nothing is waiting for this month.");
    }

    @Test
    void aMonthWithNoFixedCostAndAMonthBeyondTheHistorySayTheirOwnLine() throws Exception {
        history();

        String page = get(lastReview()).body();
        String old = get("/monthly-review?month=" + lastFullMonth().minusMonths(14)).body();

        assertThat(page).contains("No fixed cost had a charge in this month.").doesNotContain("id=\"todo-fixed-costs\"");
        assertThat(old).contains("the history reaches back twelve full months").doesNotContain("No fixed cost had a charge in this month.");
    }

    @Test
    void theReservationsShowWhatTheyBuiltUpWhatCannotBeToldAndWhatWasClosedAgainstAPayment() throws Exception {
        history();
        YearMonth last = lastFullMonth();
        LocalDate today = LocalDate.now(clock);
        var untouched = reservations.create("Example Insurance premium", Scope.PRIVATE, Money.parse("1200.00"), today.plusMonths(6), false, null);
        var edited = reservations.create("Example Holiday", Scope.PRIVATE, Money.parse("600.00"), today.plusMonths(6), false, null);
        var closed = reservations.create("Example Roof", Scope.PRIVATE, Money.parse("100.00"), today.plusDays(1), false, null);
        long payment = book(last.atDay(16), -12000, "Example Landlord", "NL80SHOP0000000102", null);
        reservations.close(closed.id(), payment);
        // created long ago and untouched since; the second one was edited after the month; the third was closed on the 20th of the month
        jdbc.sql("update reservation set created_at = '2020-01-01T00:00:00Z', anchor_date = '2020-01-01'").update();
        jdbc.sql("update reservation set anchor_date = ? where id = ?").params(today.toString(), edited.id()).update();
        jdbc.sql("update reservation set due_date = ? where id = ?").params(last.atDay(15).toString(), closed.id()).update();
        jdbc.sql("update reservation set closed_at = ? where id = ?").params(last.atDay(20) + "T10:00:00Z", closed.id()).update();

        String page = get(lastReview()).body();
        String section = page.substring(page.indexOf("<section id=\"reservations\""), page.indexOf("<section id=\"goals\"") > 0
                ? page.indexOf("<section id=\"goals\"") : page.length());

        assertThat(page.indexOf("<section id=\"reservations\"")).as("after the fixed costs").isGreaterThan(page.indexOf("<section id=\"fixed-costs\""));
        String built = section.substring(section.indexOf("id=\"review-reservation-" + untouched.id() + "\""));
        assertThat(built.substring(0, built.indexOf("</li>"))).contains("Example Insurance premium").containsPattern("€[0-9,.]+ built up").contains("reserved at the end of the month");
        String unknown = section.substring(section.indexOf("id=\"review-reservation-" + edited.id() + "\""));
        assertThat(unknown.substring(0, unknown.indexOf("</li>"))).contains("Example Holiday").contains("Not known").contains("You changed it after this month")
                .doesNotContainPattern("[0-9] built up");
        String done = section.substring(section.indexOf("id=\"review-reservation-closed-" + closed.id() + "\""));
        assertThat(done.substring(0, done.indexOf("</li>"))).contains("Example Roof").contains("€100.00 reserved").contains("Closed " + longDate(last.atDay(20)))
                .contains("Paid €120.00").contains("€20.00 more than reserved");
        assertThat(section).contains("Built up").contains("Closed in this month").contains("href=\"/reservations\"").doesNotContain("No reservation was open");
    }

    @Test
    void withNoReservationTheSectionSaysSo() throws Exception {
        history();

        assertThat(get(lastReview()).body()).contains("No reservation was open or closed in this month.");
    }

    @Test
    void theSavingsGoalsAreShownAsTheyStandNowWithTheAgeOfTheirBalanceAndOnlyWhenThereAreOpenOnes() throws Exception {
        history();
        assertThat(get(lastReview()).body()).as("no goal, no section").doesNotContain("id=\"goals\"");

        long savings = accounts.addManual("Rainy day", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002").id();
        accounts.addBalance(savings, Money.eur(130_000), LocalDate.now(clock));
        goals.add(savings, "New bike", Money.eur(100_000), LocalDate.now(clock).plusMonths(7), Money.eur(50_000));
        goals.add(savings, "Holiday fund", Money.eur(120_000), null, Money.eur(70_000));

        String page = get(lastReview()).body();
        String section = page.substring(page.indexOf("<section id=\"goals\""));

        assertThat(page.indexOf("<section id=\"goals\"")).as("after the budgets").isGreaterThan(page.indexOf("<section id=\"budgets\""));
        assertThat(section).contains("Savings goals").contains("href=\"/accounts/" + savings + "\"").contains("New bike").contains("Holiday fund")
                .contains("Progress: €500.00 of €1,000.00").contains("as of " + longDate(LocalDate.now(clock))).contains("href=\"/goals\"")
                .contains("Goals are shown only").doesNotContain("Not assigned");
        assertThat(section).as("no goal is under water, so there is no shortfall note").doesNotContain("role=\"status\"").doesNotContain("Under water");
    }

    @Test
    void aGoalUnderWaterIsMarkedWithWordsOnTheReview() throws Exception {
        history();
        long savings = accounts.addManual("Rainy day", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002").id();
        accounts.addBalance(savings, Money.eur(100_000), LocalDate.now(clock).minusDays(10));
        goals.add(savings, "New bike", Money.eur(100_000), null, Money.eur(30_000));
        goals.add(savings, "Holiday fund", Money.eur(120_000), null, Money.eur(40_000));
        accounts.addBalance(savings, Money.eur(50_000), LocalDate.now(clock));

        String section = get(lastReview()).body();
        section = section.substring(section.indexOf("<section id=\"goals\""));

        assertThat(section).contains("Under water").contains("role=\"status\"");
    }

    @Test
    void theExplanationFoldsAreDetailsFoldsAndOnlyTheAgeBadgesUseTheAgeClass() throws Exception {
        history();
        YearMonth last = lastFullMonth();
        book(last.atDay(3), -5000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");
        jdbc.sql("insert into income_source (name, kind, counterparty_iban, created_at) values ('Pay', 'irregular', 'NL53SHOP0000000103', '2026-01-01T00:00:00Z')")
                .update();
        book(last.atDay(10), 123456, "Example Client BV", "NL53SHOP0000000103", "Groceries");

        String page = get(lastReview()).body();

        assertThat(page).containsPattern("<details class=\"details\">\\s*<summary>Counted as income, not as spending");
        assertThat(page).as("the age class is for age badges only").doesNotContain("<details class=\"age").doesNotContainPattern("<details[^>]*class=\"age muted\"[^>]*open");
    }

    @Test
    void aStaleAccountMarksTheMonthIncompleteAndAFreshOneDoesNot() throws Exception {
        history();
        assertThat(get(lastReview()).body()).doesNotContain("may be missing").doesNotContain("id=\"incomplete\"");

        jdbc.sql("delete from balance").update();
        accounts.addBalance(account, Money.eur(1000), LocalDate.now(clock).minusDays(90));

        String page = get(lastReview()).body();

        assertThat(page).contains("id=\"incomplete\"").contains("Part of this month may be missing").contains("Everyday: its figures are out of date")
                .contains("not updated for 90 days");
    }

    @Test
    void aMonthBeforeTheFirstTransactionOfAnAccountIsMarkedIncomplete() throws Exception {
        book(lastFullMonth().atDay(15), -1000, "Corner Grocery", "NL10SHOP0000000101", "Groceries");

        assertThat(get(lastReview()).body()).contains("id=\"incomplete\"")
                .contains("Everyday: its first transaction is dated " + longDate(lastFullMonth().atDay(15)) + ", after the start of the month");
    }

    @Test
    void theIncomePageSaysThatCategorisedIncomingMoneyIsARefundNotIncome() throws Exception {
        assertThat(get("/income").body()).contains("is a refund in that category, not income");
    }

    @Test
    void theTodoListCountsTheReviewInboxAndLinksToIt() throws Exception {
        history();
        book(lastFullMonth().atDay(4), -500, "Example Telecom", null, null);
        book(lastFullMonth().atDay(5), 700, "Alex Sample", null, null);

        String page = get(lastReview()).body();

        assertThat(page).contains("2 transactions of this month wait in the review inbox").contains("href=\"/review\"")
                .contains("1 payment of other income can be linked to a source").contains("href=\"/income?month=" + lastFullMonth() + "\"");
    }

    @Test
    void readingThePageWritesNothingAndLogsNoNameIbanOrAmount() throws Exception {
        history();
        YearMonth last = lastFullMonth();
        jdbc.sql("insert into income_source (name, kind, counterparty_iban, created_at) values ('SecretSource', 'irregular', 'NL53SHOP0000000103', '2026-01-01T00:00:00Z')")
                .update();
        book(last.atDay(3), -123456, "SecretCounterparty", "NL10SHOP0000000101", "Groceries");
        book(last.atDay(4), 98765, "Example Client BV", "NL53SHOP0000000103", null);
        long before = jdbc.sql("select (select count(*) from transactions) + (select count(*) from transaction_category)"
                + " + (select count(*) from income_choice) + (select count(*) from budget) + (select sum(amount_cents) from transactions)")
                .query(Long.class).single();
        LogCapture log = LogCapture.open(context);
        try (log) {
            assertThat(get(lastReview()).body()).contains("1,234.56").contains("SecretSource");
            assertThat(get("/monthly-review?month=" + last.minusMonths(1)).statusCode()).isEqualTo(200);
            assertThat(get("/monthly-review?month=abc").statusCode()).isEqualTo(400);
            assertThat(get("/accounts/abc").statusCode()).isEqualTo(400);
        }

        assertThat(jdbc.sql("select (select count(*) from transactions) + (select count(*) from transaction_category)"
                + " + (select count(*) from income_choice) + (select count(*) from budget) + (select sum(amount_cents) from transactions)")
                .query(Long.class).single()).as("a GET writes nothing").isEqualTo(before);
        String everything = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(everything).as("the capture sees Spring\'s own line on a request thread").contains("MethodArgumentTypeMismatchException");
        assertThat(everything).doesNotContain("SecretCounterparty", "SecretSource", "1234.56", "1,234.56", "123456", "987.65", "98765", "NL10SHOP0000000101",
                "NL53SHOP0000000103", "NL51XMPL0000000001");
    }

    // ----- one category, down to its payments (docs/decisions/spending-this-month.md)

    @Test
    void aCategoryLeadsToItsShopsAndEachShopToItsPayments() throws Exception {
        history();
        YearMonth last = lastFullMonth();
        book(last.atDay(8), -1500, "Example Gym", null, "Eating out");

        HttpResponse<String> response = get("/spending?month=" + last + "&category=" + category("Eating out"));

        String page = response.body();
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(page).contains("<h1>Eating out</h1>").contains("more than usual").contains("<details class=\"payee\">").contains("Example Gym")
                .contains("€15.00").contains("1 payment").containsPattern("href=\"/transactions/\\d+\"")
                .contains("href=\"/spending?month=" + last.minusMonths(1) + "&amp;category=" + category("Eating out") + "\"")
                .contains("href=\"/monthly-review?month=" + last + "\"")
                .contains("href=\"/transactions?scope=private&amp;from=" + last.atDay(1) + "&amp;to=" + last.atEndOfMonth() + "&amp;category=" + category("Eating out") + "\"");
        assertThat(page).satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
    }

    @Test
    void aCategoryPageOpensOnTheRunningMonthAndRefusesWhatItCannotShow() throws Exception {
        history();

        assertThat(get("/spending?category=none").body()).contains("<h1>Not categorised</h1>").contains(" so far");
        assertThat(get("/spending?category=" + category("Groceries")).body()).contains("Nothing was spent here in this month.");
        assertThat(get("/spending?month=2026-13&category=none").statusCode()).isEqualTo(400);
        HttpResponse<String> later = get("/spending?month=" + lastFullMonth().plusMonths(2) + "&category=none");
        assertThat(later.statusCode()).isEqualTo(400);
        assertThat(later.body()).contains("This month has not started yet.");
        for (String unknown : new String[] {"999999", "abc", ""}) {
            assertThat(get("/spending?category=" + unknown).statusCode()).as(unknown).isEqualTo(404);
        }
    }

    @Test
    void aCategoryPageWritesNothingAndLogsNoAmountOrName() throws Exception {
        history();
        long groceries = category("Groceries");
        String counts = "select (select count(*) from transactions) || '/' || (select count(*) from transaction_category) || '/' || (select count(*) from budget)";
        String before = jdbc.sql(counts).query(String.class).single();
        LogCapture log = LogCapture.open(context);
        try (log) {
            assertThat(get("/spending?month=" + lastFullMonth().minusMonths(1) + "&category=" + groceries).body()).contains("€40.00").contains("Corner Grocery");
        }
        assertThat(log.list).extracting(ILoggingEvent::getFormattedMessage).noneMatch(line -> line.contains("40.00") || line.contains("Corner Grocery"));
        assertThat(jdbc.sql(counts).query(String.class).single()).isEqualTo(before);
    }

    // ----- month by month, and counterparties over all categories (docs/decisions/everyday-spending.md)

    @Test
    void aCategoryAndACounterpartyShowTheirMonthsWithTheUsual() throws Exception {
        YearMonth last = lastFullMonth();
        book(last.minusMonths(2).atDay(8), -3000, "Example Gym", null, "Eating out");
        book(last.atDay(8), -1500, "Example Gym", null, "Eating out");
        book(last.atDay(9), -2500, "Example Gym", null, "Shopping");

        String category = get("/spending?month=" + last + "&category=" + category("Eating out")).body();
        assertThat(category).contains(">Month by month</h2>").contains("The line is your usual month: €15.00.")
                .contains("Highest: " + DateText.monthAndYear(last.minusMonths(2)) + ", €30.00.").contains("No data").doesNotContain("is not over yet")
                .contains("href=\"/spending?month=" + last.minusMonths(2) + "&amp;category=" + category("Eating out") + "\"");
        String href = "/spending/payee?month=" + last + "&amp;of=";
        assertThat(category).contains(href).contains("Example Gym, month by month");

        long of = jdbc.sql("select max(id) from transactions").query(Long.class).single();
        String payee = get("/spending/payee?month=" + last + "&of=" + of).body();
        assertThat(payee).contains("<h1>Example Gym</h1>").contains("Spent €40.00").contains("Paid here 2 times, €20.00 each on average.")
                .contains("Usually less than once a month, €30.00 each.").contains("The line is your usual month: €15.00.").contains("Eating out").contains("Shopping")
                .contains("href=\"/spending/payee?month=" + last.minusMonths(1) + "&amp;of=" + of + "\"").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
        assertThat(get("/spending/payee?month=" + last.minusMonths(1) + "&of=" + of).body()).as("a month without a payment keeps its name and its months")
                .contains("<h1>Example Gym</h1>").contains("Nothing was spent here in this month.").contains(">Month by month</h2>");
        assertThat(get("/spending/payees?month=" + last).body()).contains(">Example Gym</a>").contains("2 times, €20.00 each on average")
                .satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
    }

    @Test
    void aCounterpartyPageRefusesWhatItCannotShow() throws Exception {
        history();
        long business = accounts.addManual("Example Bank business", Scope.BUSINESS, Kind.CURRENT, "").id();
        transactions.deliver(business, Source.CSV, List.of(new DeliveredTransaction(lastFullMonth().atDay(3), null, -9900, "EUR", "Example Telecom", null, "Fictional",
                TransactionStatus.BOOKED, "business-1", "raw business-1")));
        long ofBusiness = jdbc.sql("select id from transactions where reference = 'business-1'").query(Long.class).single();

        for (String unknown : new String[] {"999999", "abc", "", String.valueOf(ofBusiness)}) {
            assertThat(get("/spending/payee?of=" + unknown).statusCode()).as(unknown).isEqualTo(404);
        }
        assertThat(get("/spending/payees?month=2026-13").statusCode()).isEqualTo(400);
        assertThat(get("/spending/payees?month=" + lastFullMonth().plusMonths(2)).body()).contains("This month has not started yet.");
    }
}
