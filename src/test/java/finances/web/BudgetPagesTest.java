package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.FixedCostService;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.categories.CategoryService;
import finances.money.Money;
import finances.money.Rhythm;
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
import java.time.YearMonth;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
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
 * The budgets page and the overview notice through the real application on a temporary data folder (issue #119): the owner's journey
 * from no budgets to a limit that is near, changed and removed, the refusals, the months, and the age of what the figures rest on. Dates are
 * built from today, so the test holds on any day. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BudgetPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-budgets");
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

    @Autowired
    FixedCostService fixedCosts;

    private long account;
    private int references;

    @BeforeEach
    void emptyDatabase() {
        for (String table : new String[] {"fixed_cost_paid", "fixed_cost_unpaid", "fixed_cost_skipped", "fixed_cost_match", "fixed_cost_price_kept",
                "fixed_cost", "budget", "advance_writeoff", "advance_settlement", "split_advance", "transaction_split_part", "transaction_split", "transaction_category", "transactions",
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

    private YearMonth thisMonth() {
        return YearMonth.from(today());
    }

    private long category(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    /** A booked payment of the private account this month (the first day, so it is never in the future), in a category. */
    private void spend(long cents, String categoryName) {
        String reference = "BUD-" + (++references);
        transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(thisMonth().atDay(1), null, -cents, "EUR", "Corner Grocery",
                "NL10SHOP0000000101", "Fictional payment", TransactionStatus.BOOKED, reference, "raw " + reference)));
        long id = jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
        categories.setHand(id, category(categoryName));
    }

    private long budgetRows() {
        return jdbc.sql("select count(*) from budget").query(Long.class).single();
    }

    @Test
    void aSplitWithAdvancedPartsCountsOnlyItsCategoryPartAgainstTheBudget() throws Exception {
        String reference = "BUD-ADV";
        transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(thisMonth().atDay(1), null, -9000, "EUR", "Corner Grocery",
                "NL10SHOP0000000101", "Fictional dinner", TransactionStatus.BOOKED, reference, "raw")));
        long id = jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
        categories.setSplit(id, List.of(new finances.categories.SplitParts.Row(String.valueOf(category("Eating out")), "", "30.00", ""),
                new finances.categories.SplitParts.Row("", "Robin Example", "30.00", ""), new finances.categories.SplitParts.Row("", "Alex Sample", "", "")));
        post("/budgets", Map.of("category", Long.toString(category("Eating out")), "amount", "100.00"));

        String page = get("/budgets").body();

        assertThat(page).contains("€30.00 of €100.00").contains("€70.00 left").doesNotContain("€90.00");
    }

    // ----- the journey

    @Test
    void theOwnerSetsChangesAndRemovesABudgetAndSeesWhatIsLeft() throws Exception {
        HttpResponse<String> empty = get("/budgets");
        assertThat(empty.statusCode()).isEqualTo(200);
        assertThat(empty.body()).contains("No budgets in this month.").contains("class=\"button filled\" href=\"/budgets/new\"").doesNotContain("id=\"budget-add\"")
                .doesNotContain("action=\"/budgets\"").contains("href=\"/budgets\"").contains("aria-current=\"page\"");

        spend(10000, "Groceries");
        assertThat(post("/budgets", Map.of("category", Long.toString(category("Groceries")), "amount", "400,00")).statusCode()).isEqualTo(302);
        String page = get("/budgets").body();
        assertThat(page).contains("Groceries").contains("€100.00 of €400.00").contains("25%").contains("€300.00 left")
                .contains("id=\"budget-" + category("Groceries") + "\"").contains("value=\"400.00\"");
        assertThat(page).as("the page says how old the spending is").contains("only as current as the latest delivery");

        assertThat(post("/budgets/" + category("Groceries") + "/limit", Map.of("amount", "300.00")).statusCode()).isEqualTo(302);
        assertThat(get("/budgets").body()).contains("€100.00 of €300.00").contains("€200.00 left").contains("value=\"300.00\"");
        assertThat(budgetRows()).as("changed twice in the month: one row holding the last value").isEqualTo(1);

        assertThat(post("/budgets/" + category("Groceries") + "/remove", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/budgets").body()).contains("No budgets in this month.").doesNotContain("€200.00 left");
    }

    @Test
    void aBudgetOverItsLimitSaysSoInWordsAndALimitNearSaysNear() throws Exception {
        spend(32000, "Groceries");
        spend(41000, "Shopping");
        post("/budgets", Map.of("category", Long.toString(category("Groceries")), "amount", "400.00"));
        post("/budgets", Map.of("category", Long.toString(category("Shopping")), "amount", "400.00"));

        String page = get("/budgets").body();

        assertThat(page).contains("Near the limit").contains("Over the limit").contains("€10.00 over").contains("€80.00 left");
        assertThat(page).as("each state is a word with a class").contains("pending budget-state near\">Near the limit")
                .contains("pending budget-state over\">Over the limit");
        assertThat(page.split("A change applies from this month on", -1).length - 1).as("the hint is shown once, under the list").isEqualTo(1);
    }

    @Test
    void aRefusedLimitShowsItsReasonWithStatus400AndStoresNothing() throws Exception {
        long groceries = category("Groceries");
        long archived = categories.add("Old habits", Scope.PRIVATE).id();
        categories.archive(archived);

        HttpResponse<String> zero = post("/budgets", Map.of("category", Long.toString(groceries), "amount", "0.00"));
        assertThat(zero.statusCode()).isEqualTo(400);
        assertThat(zero.body()).contains("A limit of zero is no limit").contains("value=\"0.00\"");
        assertThat(post("/budgets", Map.of("category", Long.toString(groceries), "amount", "-5.00")).body()).contains("A limit cannot be negative");
        assertThat(post("/budgets", Map.of("category", Long.toString(groceries), "amount", "twelve")).body()).contains("This is not an amount");
        assertThat(post("/budgets", Map.of("category", Long.toString(groceries), "amount", "")).statusCode()).isEqualTo(400);
        assertThat(post("/budgets", Map.of("category", Long.toString(category("Business costs")), "amount", "10.00")).body())
                .contains("for the business scope only");
        assertThat(post("/budgets", Map.of("category", Long.toString(archived), "amount", "10.00")).body()).contains("This category is archived");
        assertThat(post("/budgets", Map.of("category", "99999", "amount", "10.00")).statusCode()).isEqualTo(400);
        assertThat(post("/budgets", Map.of("category", "abc", "amount", "10.00")).statusCode()).isEqualTo(400);
        assertThat(post("/budgets/" + groceries + "/remove", Map.of()).body()).contains("has no budget this month");
        assertThat(budgetRows()).isZero();
    }

    @Test
    void theOwnerPlansALimitForALaterMonthSeesItListedAndTakesItBack() throws Exception {
        long groceries = category("Groceries");
        String later = thisMonth().plusMonths(2).toString();
        post("/budgets", Map.of("category", Long.toString(groceries), "amount", "400.00"));
        String page = get("/budgets").body();
        assertThat(page).contains("name=\"from\"").contains("value=\"" + later + "\"").doesNotContain("id=\"planned\"");

        HttpResponse<String> planned = post("/budgets/" + groceries + "/limit", Map.of("amount", "300.00", "from", later));

        assertThat(planned.statusCode()).isEqualTo(302);
        assertThat(planned.headers().firstValue("Location").orElseThrow()).endsWith("/budgets#planned");
        String after = get("/budgets").body();
        assertThat(after).contains("id=\"planned\"").contains("Planned limits").contains("€300.00").contains("from " + finances.testing.ShownDates.month(java.time.YearMonth.parse(later)))
                .contains("€400.00").as("this month keeps its limit").contains("value=\"400.00\"");
        assertThat(budgetRows()).isEqualTo(2);

        assertThat(post("/budgets/" + groceries + "/planned/remove", Map.of("from", later)).statusCode()).isEqualTo(302);
        assertThat(get("/budgets").body()).doesNotContain("id=\"planned\"");
        assertThat(budgetRows()).isEqualTo(1);
    }

    @Test
    void aCategoryWithoutABudgetCanGetAPlannedLimitFromTheAddForm() throws Exception {
        long groceries = category("Groceries");
        String later = thisMonth().plusMonths(1).toString();

        assertThat(post("/budgets", Map.of("category", Long.toString(groceries), "amount", "250.00", "from", later)).statusCode()).isEqualTo(302);

        String page = get("/budgets").body();
        assertThat(page).contains("No budgets in this month.").contains("id=\"planned\"").contains("Groceries").contains("€250.00");
        assertThat(page).contains("href=\"/budgets/new\"");
    }

    @Test
    void aMonthBeforeThisOneOrTooFarAheadOrNotAMonthIsRefusedWithItsReasonAndStoresNothing() throws Exception {
        long groceries = category("Groceries");
        Map<String, String> past = Map.of("category", Long.toString(groceries), "amount", "10.00", "from", thisMonth().minusMonths(1).toString());
        Map<String, String> far = Map.of("category", Long.toString(groceries), "amount", "10.00", "from", thisMonth().plusMonths(25).toString());
        Map<String, String> invalid = Map.of("category", Long.toString(groceries), "amount", "10.00", "from", "next spring");

        HttpResponse<String> refusedPast = post("/budgets", past);
        assertThat(refusedPast.statusCode()).isEqualTo(400);
        assertThat(refusedPast.body()).contains("A limit cannot be set for a month before the current one");
        assertThat(post("/budgets", far).body()).contains("at most two years ahead");
        HttpResponse<String> refusedInvalid = post("/budgets", invalid);
        assertThat(refusedInvalid.statusCode()).isEqualTo(400);
        assertThat(refusedInvalid.body()).contains("This is not a month");
        assertThat(post("/budgets/" + groceries + "/planned/remove", Map.of("from", thisMonth().toString())).body())
                .as("this month's row is never deleted that way").contains("A limit cannot be set for a month before the current one");
        assertThat(budgetRows()).isZero();
    }

    @Test
    void onlyPrivateAndBothScopeCategoriesAreOfferedAndABudgetedOneNoLonger() throws Exception {
        String before = get("/budgets/new").body();
        assertThat(before).contains(">Groceries</option>").contains(">Eating out</option>").doesNotContain(">Business costs</option>");

        post("/budgets", Map.of("category", Long.toString(category("Groceries")), "amount", "400.00"));

        assertThat(get("/budgets/new").body()).doesNotContain(">Groceries</option>").contains(">Eating out</option>");
    }

    // ----- the months

    @Test
    void anUnreadableMonthShowsItsErrorAndNoTable() throws Exception {
        for (String bad : new String[] {"banana", "2026-13", "0000-01", "2026-1"}) {
            HttpResponse<String> response = get("/budgets?month=" + bad);
            assertThat(response.statusCode()).as(bad).isEqualTo(400);
            assertThat(response.body()).contains("This is not a month").doesNotContain("id=\"budget-list\"").doesNotContain("href=\"/budgets/new\"");
        }
    }

    @Test
    void aFutureMonthShowsNothingAndOffersNoForm() throws Exception {
        post("/budgets", Map.of("category", Long.toString(category("Groceries")), "amount", "400.00"));

        HttpResponse<String> response = get("/budgets?month=" + thisMonth().plusMonths(1));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("has not begun").doesNotContain("id=\"budget-list\"").doesNotContain("href=\"/budgets/new\"")
                .doesNotContain("<form method=\"post\" action=\"/budgets");
        assertThat(get("/budgets").body()).as("the current month has no link to a month that has not begun").doesNotContain("rel=\"next\"");
    }

    @Test
    void aPastMonthShowsSpentAgainstTheLimitThatAppliedThenWithoutFormsOrPace() throws Exception {
        long groceries = category("Groceries");
        YearMonth last = thisMonth().minusMonths(1);
        jdbc.sql("insert into budget (category_id, from_month, limit_cents, currency, set_at) values (?, ?, 40000, 'EUR', '2026-01-01T10:00:00Z')")
                .params(groceries, last.toString()).update();
        transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(last.atEndOfMonth(), null, -38000, "EUR", "Corner Grocery",
                "NL10SHOP0000000101", "Fictional payment", TransactionStatus.BOOKED, "BUD-PAST", "raw")));
        categories.setHand(jdbc.sql("select id from transactions where reference = 'BUD-PAST'").query(Long.class).single(), groceries);

        String page = get("/budgets?month=" + last).body();

        assertThat(page).contains("€380.00 of €400.00").contains("95%").contains("€20.00 left").contains("Within the limit")
                .doesNotContain("On track").doesNotContain("faster than the month").doesNotContain("action=\"/budgets/" + groceries + "/limit\"")
                .doesNotContain("href=\"/budgets/new\"").contains("rel=\"next\"");
        assertThat(get("/budgets?month=" + last.minusMonths(1)).body()).contains("No budgets in this month.");
        assertThat(get("/budgets").body()).as("the current month carries the limit on").contains("€0.00 of €400.00");
    }

    @Test
    void anArchivedCategoryKeepsItsPastMonthsMarkedArchived() throws Exception {
        long groceries = category("Groceries");
        YearMonth last = thisMonth().minusMonths(1);
        jdbc.sql("insert into budget (category_id, from_month, limit_cents, currency, set_at) values (?, ?, 40000, 'EUR', '2026-01-01T10:00:00Z')")
                .params(groceries, last.toString()).update();
        jdbc.sql("insert into budget (category_id, from_month, limit_cents, currency, set_at) values (?, ?, null, 'EUR', '2026-01-01T10:00:00Z')")
                .params(groceries, thisMonth().toString()).update();
        categories.archive(groceries);

        assertThat(get("/budgets?month=" + last).body()).contains("Groceries").contains("archived").contains("€0.00 of €400.00");
    }

    // ----- the overview

    @Test
    void theOverviewListsBudgetsThatAreNearOrOverAndNothingElse() throws Exception {
        assertThat(get("/").body()).as("no budgets, no notice").doesNotContain("id=\"budget-attention\"");

        post("/budgets", Map.of("category", Long.toString(category("Groceries")), "amount", "400.00"));
        spend(10000, "Groceries");
        assertThat(get("/").body()).as("a budget far from its limit is not listed").doesNotContain("id=\"budget-attention\"");

        spend(22000, "Groceries");
        String near = get("/").body();
        assertThat(near).contains("id=\"budget-attention\"").contains("1 budget is near or over the limit").contains("Groceries").contains("€320.00 of €400.00")
                .contains("href=\"/budgets\"").contains("Spending is read from transactions");
        assertThat(near).containsPattern("<li class=\"cat-\\d+ near\"").contains("Near the limit").doesNotContain("Over the limit");

        spend(10000, "Groceries");
        assertThat(get("/").body()).contains("€420.00 of €400.00").containsPattern("<li class=\"cat-\\d+ over\"").contains("Over the limit");

        post("/budgets/" + category("Groceries") + "/remove", Map.of());
        assertThat(get("/").body()).doesNotContain("id=\"budget-attention\"");
    }

    // ----- the age

    @Test
    void theAgeShowsAndTheFiguresAreMarkedStaleWhenAPrivateAccountIsStale() throws Exception {
        jdbc.sql("delete from balance").update();
        accounts.addBalance(account, Money.eur(1000), today().minusDays(90));

        String page = get("/budgets").body();
        assertThat(page).contains("Spending is read from transactions").contains("No transactions delivered yet").doesNotContain(StaleSign.SIGN)
                .doesNotContain("not updated for 90 days"); // issue #703: an account that holds no transaction does not decide the age

        spend(1000, "Groceries");
        String withDelivery = get("/budgets").body();
        assertThat(withDelivery).containsPattern("Read from transactions</span>\\s*<details[^>]*>\\s*<summary>today</summary>").contains("only as current as the latest delivery")
                .contains(StaleSign.SIGN);

        post("/budgets", Map.of("category", Long.toString(category("Groceries")), "amount", "10.00"));
        assertThat(get("/").body()).contains("id=\"budget-attention\"").contains("Read from transactions").contains(StaleSign.SIGN);
    }

    @Test
    void aManualDebtAccountWithOnlyTypedBalancesDoesNotHideTheAgeOfTheOnesThatDeliver() throws Exception {
        long debt = accounts.addManual("Loan", Scope.PRIVATE, Kind.CURRENT, "NL67XMPL0000000004").id();
        accounts.addBalance(debt, Money.eur(-500000), today().minusDays(90));
        spend(1000, "Groceries");

        String page = get("/budgets").body();

        assertThat(page).containsPattern("Read from transactions</span>\\s*<details[^>]*>\\s*<summary>today</summary>")
                .doesNotContain("No transactions delivered yet").doesNotContain(StaleSign.SIGN);
    }

    @Test
    void aFreshAccountIsNotMarkedStale() throws Exception {
        spend(1000, "Groceries");
        assertThat(get("/budgets").body()).containsPattern("Read from transactions</span>\\s*<details[^>]*>\\s*<summary>today</summary>").doesNotContain(StaleSign.SIGN);
    }

    @Test
    void theNavigationLinksToTheBudgetsPageOnEveryPageOnceThereIsABudget() throws Exception {
        post("/budgets", Map.of("category", Long.toString(category("Groceries")), "amount", "400.00"));
        for (String path : new String[] {"/", "/accounts", "/categories", "/income", "/budgets"}) {
            assertThat(get(path).body()).as(path).contains("href=\"/budgets\"");
        }
    }

    @Test
    void theMergePageMentionsTheBudgetRowsThatMoveAndDeleteIsNotOfferedForABudgetedCategory() throws Exception {
        long pets = categories.add("Pets", Scope.PRIVATE).id();
        post("/budgets", Map.of("category", Long.toString(pets), "amount", "50.00"));

        assertThat(get("/categories/" + pets + "/merge").body()).contains("Budget rows that move: 1");
        String categoriesPage = get("/categories").body();
        assertThat(categoriesPage).doesNotContain("action=\"/categories/" + pets + "/delete\"");

        HttpResponse<String> archive = post("/categories/" + pets + "/archive", Map.of());
        assertThat(archive.statusCode()).isEqualTo(200);
        assertThat(archive.body()).contains("has a budget limit this month");
        assertThat(post("/categories/" + pets + "/delete", Map.of()).body()).contains("it cannot be deleted");
    }

    // ----- issue #194: fixed costs still to come are committed in the budget's left

    /** A fixed cost of 25.00 whose charge day was the first of this month (so it counts on any day), in a category. */
    private void committedCost(String name, String amount, String categoryName) {
        fixedCosts.create(name, Scope.PRIVATE, Money.parse(amount), Rhythm.MONTHLY, thisMonth().atDay(1), null, null, null, category(categoryName));
    }

    @Test
    void theCurrentMonthShowsWhatIsCommittedTheReducedLeftAndTheFoldedFixedCosts() throws Exception {
        spend(10000, "Groceries");
        post("/budgets", Map.of("category", Long.toString(category("Groceries")), "amount", "400.00"));
        committedCost("Example Telecom", "25.00", "Groceries");

        String page = get("/budgets").body();

        assertThat(page).contains("€100.00 of €400.00").contains("€25.00 committed to fixed costs").contains("€275.00 left");
        assertThat(page).as("the fixed costs are folded in a details element").contains("<details class=\"budget-committed-list\">")
                .contains("Fixed costs counted").contains("Example Telecom");
        assertThat(page).doesNotContain("€300.00 left");
    }

    @Test
    void theCommittedLineSaysHowMuchOfItIsOverdueAndHowMuchIsDueLaterOnlyWhenSomethingIsOverdue() throws Exception {
        post("/budgets", Map.of("category", Long.toString(category("Groceries")), "amount", "400.00"));
        // Charged today: due later, never overdue.
        fixedCosts.create("Example Gym", Scope.PRIVATE, Money.parse("10.00"), Rhythm.MONTHLY, today(), null, null, null, category("Groceries"));

        String later = get("/budgets").body();
        assertThat(later).contains("€10.00 committed to fixed costs").doesNotContain("is overdue");

        // Charged on the first of the month: overdue on every day but the first.
        org.junit.jupiter.api.Assumptions.assumeTrue(today().getDayOfMonth() > 1);
        committedCost("Example Telecom", "25.00", "Groceries");
        String both = get("/budgets").body();
        assertThat(both).contains("€35.00 committed to fixed costs").contains("€25.00 of it is overdue, €10.00 is due later this month");
    }

    @Test
    void aBudgetWithNothingCommittedLooksAsBefore() throws Exception {
        spend(10000, "Groceries");
        post("/budgets", Map.of("category", Long.toString(category("Groceries")), "amount", "400.00"));
        committedCost("Example Gym", "12.00", "Shopping");

        String page = get("/budgets").body();

        assertThat(page).contains("€300.00 left").doesNotContain("committed to fixed costs").doesNotContain("budget-committed-list");
    }

    @Test
    void aPastMonthShowsNoCommittedLine() throws Exception {
        long groceries = category("Groceries");
        jdbc.sql("insert into budget (category_id, from_month, limit_cents, currency, set_at) values (?, ?, 40000, 'EUR', 'x')")
                .params(groceries, thisMonth().minusMonths(1).toString()).update();
        committedCost("Example Telecom", "25.00", "Groceries");

        String past = get("/budgets?month=" + thisMonth().minusMonths(1)).body();

        assertThat(past).contains("Groceries").doesNotContain("committed to fixed costs");
        assertThat(get("/budgets").body()).contains("€25.00 committed to fixed costs");
    }

    @Test
    void whatIsCommittedCanPushABudgetOverItsLimitAndTheAmountSaysByHowMuch() throws Exception {
        spend(10000, "Groceries");
        post("/budgets", Map.of("category", Long.toString(category("Groceries")), "amount", "120.00"));
        committedCost("Example Telecom", "25.00", "Groceries");

        String page = get("/budgets").body();

        assertThat(page).contains("€5.00 over").contains("Over the limit").doesNotContain("left</span>");
    }

    // ----- issue #416: committed fixed costs as a second segment of the bar

    private static final String COMMITTED_RECT = "<rect class=\"committed\"";

    @Test
    void theBarDrawsWhatIsCommittedAsASecondThinSegmentAfterWhatWasSpent() throws Exception {
        spend(10000, "Groceries");
        post("/budgets", Map.of("category", Long.toString(category("Groceries")), "amount", "400.00"));
        committedCost("Example Telecom", "25.00", "Groceries");

        String page = get("/budgets").body();

        assertThat(page).contains("class=\"fill on-track\"").contains("width=\"25%\"").contains(COMMITTED_RECT).contains("x=\"25%\"")
                .contains("width=\"6%\"").contains("class=\"committed-swatch\" aria-hidden=\"true\"")
                .contains("€25.00 committed to fixed costs").doesNotContain("style=\"").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
        assertThat(page.indexOf("committed-swatch")).as("the swatch comes before the words").isLessThan(page.indexOf("€25.00 committed to fixed costs"));
    }

    @Test
    void committedThatPushesPastTheLimitFillsTheBarAndTheWordsSayOver() throws Exception {
        spend(10000, "Groceries");
        post("/budgets", Map.of("category", Long.toString(category("Groceries")), "amount", "120.00"));
        committedCost("Example Telecom", "25.00", "Groceries");

        String page = get("/budgets").body();

        assertThat(page).contains("width=\"83%\"").contains(COMMITTED_RECT).contains("x=\"83%\"").contains("width=\"17%\"")
                .contains("Over the limit").contains("€5.00 over");
    }

    @Test
    void spentAtOrOverTheLimitByItselfDrawsNoCommittedSegment() throws Exception {
        spend(45000, "Groceries");
        post("/budgets", Map.of("category", Long.toString(category("Groceries")), "amount", "400.00"));
        committedCost("Example Telecom", "25.00", "Groceries");

        String page = get("/budgets").body();

        assertThat(page).contains("width=\"100%\"").doesNotContain(COMMITTED_RECT).doesNotContain("committed-swatch")
                .contains("€25.00 committed to fixed costs");
    }

    @Test
    void nothingCommittedOrACommittedAmountThatRoundsToNothingDrawsNoSegmentAndNoSwatch() throws Exception {
        spend(10000, "Groceries");
        post("/budgets", Map.of("category", Long.toString(category("Groceries")), "amount", "400.00"));
        assertThat(get("/budgets").body()).doesNotContain(COMMITTED_RECT).doesNotContain("committed-swatch");

        committedCost("Example Telecom", "1.00", "Groceries");
        String page = get("/budgets").body();
        assertThat(page).as("0.25 percent of the limit rounds to nothing").doesNotContain(COMMITTED_RECT).doesNotContain("committed-swatch")
                .contains("€1.00 committed to fixed costs");
    }

    @Test
    void aPastMonthDrawsNoCommittedSegment() throws Exception {
        long groceries = category("Groceries");
        jdbc.sql("insert into budget (category_id, from_month, limit_cents, currency, set_at) values (?, ?, 40000, 'EUR', 'x')")
                .params(groceries, thisMonth().minusMonths(1).toString()).update();
        committedCost("Example Telecom", "25.00", "Groceries");

        assertThat(get("/budgets?month=" + thisMonth().minusMonths(1)).body()).doesNotContain(COMMITTED_RECT).doesNotContain("committed-swatch");
    }

    // ----- the new style (issue #312)

    @Test
    void aBudgetIsABarInTheColourOfItsStateWithTheMonthMarkAndOneWord() throws Exception {
        spend(100, "Groceries");
        post("/budgets", Map.of("category", Long.toString(category("Groceries")), "amount", "400.00"));

        String page = get("/budgets").body();

        assertThat(page).contains("class=\"budget-bar\"").contains("width=\"0%\"").contains("class=\"month-mark\"")
                .contains("class=\"" + finances.categories.CategoryColour.cssClass(category("Groceries")) + "\"")
                .contains("<rect class=\"fill on-track\"").contains("<span class=\"dot\" aria-hidden=\"true\"></span>")
                .contains("pending budget-state on-track\">On track").doesNotContain("On track for this day of the month")
                .doesNotContain("style=\"").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);

        spend(45000, "Groceries");
        String over = get("/budgets").body();
        assertThat(over).contains("width=\"100%\"").contains("<rect class=\"fill over\"").contains("pending budget-state over\">Over the limit").doesNotContain("On track");
    }

    @Test
    void aPastMonthHasNoMonthMarkAndNeverSaysOnTrack() throws Exception {
        long groceries = category("Groceries");
        YearMonth last = thisMonth().minusMonths(1);
        jdbc.sql("insert into budget (category_id, from_month, limit_cents, currency, set_at) values (?, ?, 40000, 'EUR', '2026-01-01T10:00:00Z')")
                .params(groceries, last.toString()).update();

        String page = get("/budgets?month=" + last).body();

        assertThat(page).contains("class=\"budget-bar\"").doesNotContain("month-mark").contains("Within the limit").doesNotContain("On track");
    }

    @Test
    void theRowFormsAreFoldedAndTheAddFormIsItsOwnPageThatComesBackOnAnErrorWithWhatWasTyped() throws Exception {
        post("/budgets", Map.of("category", Long.toString(category("Groceries")), "amount", "400.00"));

        String page = get("/budgets").body();
        int change = page.indexOf("class=\"details budget-change\"");
        assertThat(change).isPositive();
        assertThat(page.indexOf("action=\"/budgets/" + category("Groceries") + "/limit\"")).isGreaterThan(change);
        assertThat(page.indexOf("Remove budget")).isGreaterThan(change);
        assertThat(page).as("the add form is not on the list").doesNotContain("id=\"budget-add\"").doesNotContain("action=\"/budgets\"")
                .doesNotContain("<details class=\"help\"");
        assertThat(page.split("A change applies from this month on", -1).length - 1).as("said once, in the Details fold").isEqualTo(1);

        HttpResponse<String> form = get("/budgets/new");
        assertThat(form.statusCode()).isEqualTo(200);
        assertThat(form.body()).contains("action=\"/budgets\"").contains("id=\"budget-category\"").contains("id=\"budget-amount\"")
                .contains("id=\"budget-from\"").contains("class=\"back-link\"").contains("class=\"button\" href=\"/budgets\"")
                .contains("class=\"filled\"").doesNotContain("<details class=\"details\" open");

        HttpResponse<String> refused = post("/budgets", Map.of("category", Long.toString(category("Shopping")), "amount", "0.00"));
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("A limit of zero is no limit").contains("value=\"0.00\"").contains("id=\"budget-amount\"")
                .contains("<option value=\"" + category("Shopping") + "\" selected");
        HttpResponse<String> past = post("/budgets", Map.of("category", Long.toString(category("Shopping")), "amount", "10.00", "from", "2001-01"));
        assertThat(past.statusCode()).isEqualTo(400);
        assertThat(past.body()).contains("<details class=\"details\" open").contains("id=\"budget-from-error\"");
        assertThat(budgetRows()).isEqualTo(1);
    }

    @Test
    void whenEveryCategoryHasABudgetTheListOffersNoButtonAndTheAddPageSaysSo() throws Exception {
        String form = get("/budgets/new").body();
        java.util.regex.Matcher option = java.util.regex.Pattern.compile("<option value=\"(\\d+)\"").matcher(form);
        while (option.find()) {
            assertThat(post("/budgets", Map.of("category", option.group(1), "amount", "10.00")).statusCode()).isEqualTo(302);
        }

        assertThat(get("/budgets").body()).doesNotContain("href=\"/budgets/new\"");
        HttpResponse<String> none = get("/budgets/new");
        assertThat(none.statusCode()).isEqualTo(200);
        assertThat(none.body()).contains("Every category that can have a budget has one.").doesNotContain("id=\"budget-amount\"");
    }

    // ----- limits from what is usually spent

    /** The same payment in each of the three months before this one. */
    private void usually(long cents, String categoryName) {
        for (int back = 1; back <= 3; back++) {
            String reference = "USUAL-" + (++references);
            transactions.deliver(account, Source.CSV, List.of(new DeliveredTransaction(thisMonth().minusMonths(back).atDay(3), null, -cents, "EUR", "Example Client BV",
                    "NL10SHOP0000000101", "Fictional payment", TransactionStatus.BOOKED, reference, "raw " + reference)));
            categories.setHand(jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single(), category(categoryName));
        }
    }

    @Test
    void theOwnerStartsSeveralBudgetsFromWhatIsUsuallySpent() throws Exception {
        assertThat(get("/budgets/suggested").body()).contains("There is no whole month of spending to go by yet").doesNotContain("name=\"pick\"");
        usually(31_240, "Groceries");
        usually(6_000, "Eating out");
        String groceries = Long.toString(category("Groceries"));
        String eatingOut = Long.toString(category("Eating out"));

        assertThat(get("/budgets").body()).contains("href=\"/budgets/suggested\"").contains("Start from what you usually spend");
        String page = get("/budgets/suggested").body();
        assertThat(page).contains("Your average over the last 3 months").contains("Usually €312.40 a month").contains("name=\"limit-" + groceries + "\"")
                .contains("value=\"320.00\"").contains("value=\"60.00\"").contains("value=\"" + groceries + "\" checked=\"checked\"")
                .contains("only as current as the latest delivery");
        assertThat(page).as("the account was delivered this month and starts in the first of the three").doesNotContain("suggested-gaps");
        assertThat(get("/budgets/suggested?less=10").body()).contains("value=\"290.00\"");
        assertThat(get("/budgets/suggested?less=99").body()).as("only the aims of the page").contains("value=\"320.00\"");
        assertThat(budgetRows()).as("looking stores nothing").isZero();

        assertThat(post("/budgets/suggested", Map.of("pick", groceries, "limit-" + groceries, "300,00", "limit-" + eatingOut, "60.00")).statusCode()).isEqualTo(302);
        assertThat(budgetRows()).as("only the ticked one").isEqualTo(1);
        assertThat(get("/budgets").body()).contains("of €300.00").contains("Suggest limits for other categories");
        assertThat(get("/budgets/suggested").body()).doesNotContain("name=\"limit-" + groceries + "\"").contains("name=\"limit-" + eatingOut + "\"");

        // A page that was opened before does not overwrite the limit.
        post("/budgets/suggested", Map.of("pick", groceries, "limit-" + groceries, "10.00"));
        assertThat(get("/budgets").body()).contains("of €300.00");
    }

    @Test
    void anAccountThatStartsLateIsNamedBecauseTheUsualMonthMayBeTooLow() throws Exception {
        usually(6_000, "Eating out");
        long late = accounts.addManual("Second card", Scope.PRIVATE, Kind.CURRENT, "NL24XMPL0000000002").id();
        transactions.deliver(late, Source.CSV, List.of(new DeliveredTransaction(thisMonth().minusMonths(1).atDay(5), null, -100L, "EUR", "Corner Grocery",
                "NL10SHOP0000000101", "Fictional payment", TransactionStatus.BOOKED, "LATE-1", "raw LATE-1")));

        assertThat(get("/budgets/suggested").body()).contains("id=\"suggested-gaps\"").contains("These may be too low").contains("Second card: its first transaction is dated");
    }

    @Test
    void aSuggestedLimitThatCannotBeSavedIsShownAgainAsTypedAndNothingIsStored() throws Exception {
        usually(6_000, "Eating out");
        String id = Long.toString(category("Eating out"));

        HttpResponse<String> nothing = post("/budgets/suggested", Map.of("limit-" + id, "45.00"));
        assertThat(nothing.statusCode()).isEqualTo(400);
        assertThat(nothing.body()).contains("No category is ticked").contains("value=\"45.00\"").doesNotContain("checked=\"checked\"");
        HttpResponse<String> unreadable = post("/budgets/suggested", Map.of("pick", id, "limit-" + id, "abc"));
        assertThat(unreadable.statusCode()).isEqualTo(400);
        assertThat(unreadable.body()).contains("This is not an amount.").contains("value=\"abc\"").contains("href=\"#limit-" + id + "\"").contains("aria-invalid=\"true\"");
        assertThat(post("/budgets/suggested", Map.of("pick", id, "limit-" + id, "0")).body()).contains("A limit of zero is no limit");
        HttpResponse<String> unknown = post("/budgets/suggested", Map.of("pick", "999999", "limit-999999", "5.00"));
        assertThat(unknown.statusCode()).isEqualTo(400);
        assertThat(unknown.body()).contains("This category does not exist").doesNotContain("href=\"#limit-999999\"");
        assertThat(budgetRows()).isZero();
    }

    @Test
    void thePageOfACategoryShowsItsBudgetOrOffersOne() throws Exception {
        spend(10_000, "Groceries");
        String path = "/spending?category=" + category("Groceries");

        assertThat(get(path).body()).contains("href=\"/budgets/new?category=" + category("Groceries") + "\"").doesNotContain("id=\"category-budget\"");
        assertThat(get("/budgets/new?category=" + category("Groceries")).body()).contains("value=\"" + category("Groceries") + "\" selected=\"selected\"");
        post("/budgets", Map.of("category", Long.toString(category("Groceries")), "amount", "80.00"));

        assertThat(get(path).body()).contains("Budget of €80.00").contains("€20.00 over").contains("Over the limit").doesNotContain("category-budget-add");
        assertThat(get(path + "&month=" + thisMonth().minusMonths(1)).body()).as("no limit then, and none can be set for it").doesNotContain("category-budget");
        assertThat(get("/spending?category=none").body()).doesNotContain("category-budget");
        assertThat(get("/spending?category=x").statusCode()).isEqualTo(404);
    }
}
