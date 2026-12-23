package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.DebtKind;
import finances.accounts.DebtService;
import finances.accounts.InvestmentFlow;
import finances.accounts.InvestmentService;
import finances.accounts.Kind;
import finances.accounts.SavingsGoalService;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The wealth page through the real application on a temporary data folder (issue #265). Dates are built from today. Fictional data only. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class WealthPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-wealth");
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
    InvestmentService investments;

    @Autowired
    SavingsGoalService goals;

    @Autowired
    DebtService debts;

    @Autowired
    Clock clock;

    @BeforeEach
    void emptyDatabase() {
        jdbc.sql("update appearance set menu_pages = 'all'").update(); // every page has its link and its line on Today (issue #846)
        for (String table : new String[] {"savings_goal", "fixed_cost_paid", "fixed_cost_unpaid", "fixed_cost_skipped", "fixed_cost_match", "fixed_cost_price_kept",
                "fixed_cost", "reservation", "budget", "income_choice", "income_expected", "income_source", "transaction_split_part",
                "transaction_split", "transaction_category", "transactions", "investment_flow", "balance", "debt_terms", "debt", "account"}) {
            jdbc.sql("delete from " + table).update();
        }
    }

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    private long account(String name, Scope scope, Kind kind, String iban, long... centsFromDaysAgo) {
        long id = accounts.addManual(name, scope, kind, iban).id();
        for (int i = 0; i + 1 < centsFromDaysAgo.length; i += 2) {
            accounts.addBalance(id, Money.eur(centsFromDaysAgo[i]), today().minusDays(centsFromDaysAgo[i + 1]));
        }
        return id;
    }

    private List<Long> rowCounts() {
        return jdbc.sql("select name from sqlite_master where type = 'table' and name not like 'sqlite_%' order by name").query(String.class).list()
                .stream().map(t -> jdbc.sql("select count(*) from \"" + t + "\"").query(Long.class).single()).toList();
    }

    /** A date the way a sentence on the page writes it: {@code 5 January 2027}. */
    private static String longDate(java.time.LocalDate date) {
        return date.format(java.time.format.DateTimeFormatter.ofPattern("d MMMM uuuu", java.util.Locale.ENGLISH));
    }

    @Test
    void withoutAnAccountThePageHasAnEmptyStateWithALinkAndNoError() throws Exception {
        HttpResponse<String> page = get("/wealth");

        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("id=\"wealth-none\"").contains("href=\"/accounts\"").doesNotContain("Net worth today");
    }

    @Test
    void netWorthTodayAndOverTimeWithTheDebtSubtractedTheBusinessLineAndTheNavigation() throws Exception {
        account("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001", 123_456, 20, 123_456, 10, 123_456, 0);
        account("Rainy day", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002", 10_000, 20, 10_000, 0);
        account("Funds", Scope.PRIVATE, Kind.INVESTMENT, null, 1_234, 20, 1_234, 0);
        account("Example loan", Scope.PRIVATE, Kind.DEBT, "NL67XMPL0000000004", 10_000, 20, 10_000, 0);
        account("Company current", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003", 0, 20, 0, 0);

        String page = get("/wealth").body();

        assertThat(page).contains("Net worth today").contains("€1,246.90").contains("owes €100.00").contains("id=\"wealth-kinds\"")
                .contains("id=\"wealth-scopes\"").contains("Company current").contains("href=\"/build-up/business\"").contains("Business available")
                .contains("class=\"line-chart\"").contains("Oldest balance:").contains("href=\"/accounts/").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
        assertThat(page).as("a cursor line, hidden until the script moves it (issue #370)")
                .containsPattern("<line class=\"chart-cursor\" x1=\"0\" x2=\"0\" y1=\"0\" y2=\"100\"[^>]*></line>").doesNotContain("style=");
        assertThat(page).contains("href=\"/wealth\" aria-current=\"page\"");
        assertThat(get("/").body()).contains("href=\"/wealth\"").doesNotContain("href=\"/wealth\" aria-current=\"page\"");
        assertThat(page).as("fresh figures carry no stale mark").doesNotContain("may be out of date");
    }

    @Test
    void aHistoryOfMoreThanAYearHasAShorterTableWithItsNoteAndAShortOneHasNoNote() throws Exception {
        long[] balances = new long[120];
        for (int i = 0; i < 60; i++) {
            balances[2 * i] = 10_000 + i * 100L;
            balances[2 * i + 1] = 600 - i * 10L; // a balance every ten days, from 600 days ago to 10 days ago
        }
        account("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001", balances);

        String page = get("/wealth").body();

        assertThat(page).contains("<table class=\"chart-details\">").contains("the table has one row per month").contains("every change has its row");
        long rows = page.split("<tr data-x=", -1).length - 1;
        assertThat(rows).as("fewer rows than the 60 changes and the breaks between them").isLessThan(60 + 59);
    }

    @Test
    void aShortHistoryHasNoNoteAboutThinning() throws Exception {
        account("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001", 10_000, 40, 20_000, 20, 30_000, 0);

        assertThat(get("/wealth").body()).contains("<table class=\"chart-details\">").doesNotContain("one row per month");
    }

    @Test
    void anArchivedAccountIsNotCounted() throws Exception {
        account("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001", 10_000, 0);
        long old = account("Old savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002", 90_000, 0);
        accounts.archive(old);

        String page = get("/wealth").body();

        assertThat(page).contains("€100.00").doesNotContain("Old savings").doesNotContain("€1,000.00");
    }

    @Test
    void anAccountWithoutABalanceGivesNoNetWorthAndIsNamed() throws Exception {
        account("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001", 10_000, 0);
        account("Rainy day", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");

        String page = get("/wealth").body();

        assertThat(page).contains("There is no net worth yet, because no balance is known for:").contains("Rainy day").contains("Not enough history yet");
    }

    @Test
    void aStaleAccountKeepsItsFigureWithAStaleMarkThatNamesIt() throws Exception {
        account("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001", 10_000, 0);
        account("Rainy day", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002", 50_000, 300);

        String page = get("/wealth").body();

        assertThat(page).contains("€600.00").contains("may be out of date").contains("Rainy day").contains("300 days ago");
    }

    @Test
    void withoutADebtAccountThereIsNoDebtSection() throws Exception {
        account("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001", 10_000, 0);

        assertThat(get("/wealth").body()).doesNotContain("id=\"wealth-debts\"");
    }

    @Test
    void aDebtWithoutInterestPaysOffTenMonthsAfterItsBalanceAndThePageSaysSo() throws Exception {
        LocalDate balanceDay = YearMonth.from(today()).minusMonths(1).atEndOfMonth();
        long loan = account("Example loan", Scope.PRIVATE, Kind.DEBT, "NL67XMPL0000000004");
        accounts.addBalance(loan, Money.eur(100_000), balanceDay);
        debts.addTerms(loan, DebtKind.GENERAL, balanceDay.minusMonths(2), 0, Money.eur(10_000));

        String page = get("/wealth").body();

        String payoff = finances.testing.ShownDates.month(YearMonth.from(balanceDay).plusMonths(10));
        assertThat(page).contains("id=\"wealth-debts\"").contains("Debt-free in:").contains(">" + payoff + "</strong>").contains("paid off in " + payoff)
                .contains("Example loan").contains("not read from payments").satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
    }

    @Test
    void aDebtWithoutTermsIsNamedWithWhatIsMissingAndGivesNoDebtFreeMonth() throws Exception {
        account("Example loan", Scope.PRIVATE, Kind.DEBT, "NL67XMPL0000000004", 100_000, 5);

        String page = get("/wealth").body();

        assertThat(page).contains("id=\"wealth-debts\"").contains("no date: not every debt has a payoff month").contains("Example loan")
                .contains("no terms entered yet").contains("No figure: no debt has a month of this year with a balance and terms.");
    }

    @Test
    void aStaleDebtBalanceShowsTheStaleMarkInTheSectionAndNamesTheAccount() throws Exception {
        long loan = account("Example loan", Scope.PRIVATE, Kind.DEBT, "NL67XMPL0000000004", 100_000, 300);
        debts.addTerms(loan, DebtKind.GENERAL, today().minusYears(2), 6_000, Money.eur(10_000));

        String page = get("/wealth").body();

        String section = cardFrom(page, "id=\"wealth-debts\"");
        assertThat(section).contains("These figures rest on a debt balance that may be out of date:").contains("Example loan").contains("300 days ago");
    }

    @Test
    void theAgeOfTheDebtFiguresIsTheOldestDebtBalance() throws Exception {
        account("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001", 10_000, 1);
        account("Example loan", Scope.PRIVATE, Kind.DEBT, "NL67XMPL0000000004", 100_000, 20);
        account("Student loan", Scope.PRIVATE, Kind.DEBT, null, 50_000, 10);

        String page = get("/wealth").body();

        String section = cardFrom(page, "id=\"wealth-debts\"");
        assertThat(section).contains("Oldest balance:").contains(DateText.longDate(today().minusDays(20))).doesNotContain(DateText.longDate(today().minusDays(10)));
    }

    @Test
    void aDebtLeftOutOfLastYearsTotalIsNamedWithItsReasonUnderTheDetails() throws Exception {
        int lastYear = today().getYear() - 1;
        long full = account("Full loan", Scope.PRIVATE, Kind.DEBT, "NL67XMPL0000000004");
        accounts.addBalance(full, Money.eur(100_000), LocalDate.of(lastYear, 6, 30));
        debts.addTerms(full, DebtKind.GENERAL, LocalDate.of(lastYear - 1, 1, 1), 6_000, Money.eur(10_000));
        long late = account("Late loan", Scope.PRIVATE, Kind.DEBT, null);
        accounts.addBalance(late, Money.eur(50_000), today().minusDays(2));
        debts.addTerms(late, DebtKind.GENERAL, today().minusDays(2), 6_000, Money.eur(10_000));

        String page = get("/wealth").body();

        String section = cardFrom(page, "id=\"wealth-debts\"");
        assertThat(section).contains("Interest in " + lastYear + ":").contains("Over 1 of 2 debt accounts").contains("Late loan")
                .contains("no month of the year with a balance and terms");
    }

    @Test
    void aGetStoresNothing() throws Exception {
        account("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001", 10_000, 0);
        List<Long> before = rowCounts();

        assertThat(get("/wealth").statusCode()).isEqualTo(200);

        assertThat(rowCounts()).isEqualTo(before);
    }

    @Test
    void aDebtLargerThanTheAssetsShowsANegativeNetWorthWithItsSign() throws Exception {
        account("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001", 10_000, 20, 10_000, 0);
        account("Example loan", Scope.PRIVATE, Kind.DEBT, "NL67XMPL0000000004", 25_000, 20, 25_000, 0);

        String page = get("/wealth").body();

        assertThat(page).contains("-€150.00").contains("Below zero: you owe more than you have.").contains("owes €250.00");
    }

    @Test
    void oneCompleteDayIsNotEnoughForAChart() throws Exception {
        account("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001", 10_000, 0);

        String page = get("/wealth").body();

        assertThat(page).contains("€100.00").contains("Not enough history yet").doesNotContain("class=\"line-chart\"");
    }

    @Test
    void whenTheLineStopsBeforeTodayThePageSaysSoAndNamesTheDay() throws Exception {
        long everyday = account("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        for (int back : new int[] {60, 50, 40, 30, 20, 10, 0}) {
            accounts.addBalance(everyday, Money.eur(10_000), today().minusDays(back));
        }
        account("Rainy day", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002", 50_000, 120, 50_000, 60);

        String page = get("/wealth").body();

        assertThat(page).contains("class=\"line-chart\"").contains("The line stops on " + longDate(today().minusDays(60 - 45)) + ":")
                .contains("<table class=\"chart-details\">").doesNotContain(": €0.00\"");
    }

    private void deposit(long account, long cents, int daysAgo) {
        investments.addFlow(account, InvestmentFlow.Direction.DEPOSIT, Money.eur(cents), today().minusDays(daysAgo));
    }

    @Test
    void theTotalGainOfTheInvestmentAccountsShowsWithWhatWasPutInTheReturnAndTheAgeOfTheValues() throws Exception {
        long a = account("Investments A", Scope.PRIVATE, Kind.INVESTMENT, null, 123_456, 40);
        deposit(a, 100_000, 60);
        long b = account("Investments B", Scope.BUSINESS, Kind.INVESTMENT, null, 90_000, 10);
        deposit(b, 100_000, 60);
        deposit(b, 50_000, 2);

        String page = get("/wealth").body();

        assertThat(page).contains("id=\"wealth-investments\"").contains("€134.56").contains("€2,000.00").contains("6.7%").contains("not per year")
                .contains("Oldest value:").contains("40 days ago").doesNotContain("Over 2 of 2").doesNotContain("Left out of the total");
        assertThat(page).doesNotContain("class=\"amount negative\">€134.56");
    }

    @Test
    void aTotalBelowZeroShowsItsMinusSignAndTheNegativeClass() throws Exception {
        long a = account("Investments A", Scope.PRIVATE, Kind.INVESTMENT, null, 110_000, 5);
        deposit(a, 100_000, 30);
        long b = account("Investments B", Scope.PRIVATE, Kind.INVESTMENT, null, 75_000, 5);
        deposit(b, 100_000, 30);

        String page = get("/wealth").body();

        assertThat(page).contains("class=\"amount negative\"").contains("-€150.00").contains("Below zero: the investment accounts counted");
    }

    @Test
    void anInvestmentAccountWithoutAGainIsLeftOutByNameAndThePageSaysHowManyCount() throws Exception {
        long a = account("Investments A", Scope.PRIVATE, Kind.INVESTMENT, null, 120_000, 5);
        deposit(a, 100_000, 30);
        account("Investments empty", Scope.PRIVATE, Kind.INVESTMENT, null);
        long late = account("Investments late", Scope.PRIVATE, Kind.INVESTMENT, null, 5_000, 10);
        deposit(late, 5_000, 2);

        String page = get("/wealth").body();

        assertThat(page).contains("€200.00").contains("Over 1 of 3 investment accounts").contains("Left out of the total").contains("Investments empty")
                .contains("no value entered yet").contains("Investments late").contains("no deposit or withdrawal on or before the day of its value");
    }

    @Test
    void withInvestmentAccountsButNoneCountedThereIsNoAmountOnlyTheNames() throws Exception {
        account("Investments empty", Scope.PRIVATE, Kind.INVESTMENT, null);

        String page = get("/wealth").body();

        assertThat(page).contains("id=\"wealth-investments\"").contains("No total gain or loss yet").contains("Investments empty")
                .doesNotContain("Put in (at the day of each value)");
    }

    @Test
    void withoutAnInvestmentAccountTheSectionIsAbsentAndAnArchivedOneDoesNotCount() throws Exception {
        account("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001", 10_000, 0);
        long old = account("Old investments", Scope.PRIVATE, Kind.INVESTMENT, null, 12_000, 5);
        deposit(old, 10_000, 30);
        accounts.archive(old);

        String page = get("/wealth").body();

        assertThat(page).doesNotContain("id=\"wealth-investments\"").doesNotContain("Old investments");
    }

    @Test
    void aStaleCountedValueCarriesTheStaleMarkButAStaleLeftOutAccountDoesNot() throws Exception {
        long a = account("Investments A", Scope.PRIVATE, Kind.INVESTMENT, null, 120_000, 200);
        deposit(a, 100_000, 300);
        account("Investments stale empty", Scope.PRIVATE, Kind.INVESTMENT, null, 5_000, 200);

        String page = get("/wealth").body();
        String section = cardFrom(page, "id=\"wealth-investments\"");

        assertThat(section).contains("investment value that may be out of date").contains("200 days ago");
        assertThat(section.indexOf("<strong>Investments A</strong>")).isPositive();
        assertThat(section).doesNotContain("<strong>Investments stale empty</strong>");
    }

    // ----- savings goals on the page (issue #285)

    private long savings(String name, long... centsFromDaysAgo) {
        return account(name, Scope.PRIVATE, Kind.SAVINGS, null, centsFromDaysAgo);
    }

    /** From a marker to the end of its card: the cards are in the order of issue #729, so a later card is not a safe end. */
    private static String cardFrom(String page, String marker) {
        int from = page.indexOf(marker);
        assertThat(from).as(marker).isPositive();
        return page.substring(from, page.indexOf("</section>", from));
    }

    private static String section(String page) {
        int from = page.indexOf("id=\"wealth-goals\"");
        assertThat(from).as("the goals section").isPositive();
        return page.substring(from, page.indexOf("</section>", from));
    }

    @Test
    void twoGoalsWithSharesOnOneAccountAreBothListedWithTheirOwnProgress() throws Exception {
        long id = savings("Rainy day", 110_000, 0);
        goals.add(id, "New bike", Money.eur(100_000), today().plusMonths(7), Money.eur(50_000));
        goals.add(id, "Holiday fund", Money.eur(120_000), null, Money.eur(60_000));

        String goalsSection = section(get("/wealth").body());

        assertThat(goalsSection).contains("href=\"/accounts/" + id + "\"").contains("href=\"/goals\"").contains("New bike")
                .contains("Progress: €500.00 of €1,000.00")
                .contains("Holiday fund").contains("Progress: €600.00 of €1,200.00").doesNotContain("€0.00");
        // Issue #729: the card is the goals in short; the share, the date and the monthly amount are on the goals page.
        assertThat(goalsSection).doesNotContain("50% of the target").doesNotContain("Put aside").doesNotContain("No target date")
                .doesNotContain("Share:").doesNotContain("Still needed");
    }

    @Test
    void aPausedGoalIsMarkedAndHasNoMonthlyAmountAndAReachedGoalIsNotListed() throws Exception {
        long id = savings("Rainy day", 100_000, 0);
        var paused = goals.add(id, "New bike", Money.eur(100_000), today().plusMonths(7), Money.eur(30_000));
        goals.pause(paused.id());
        var done = goals.add(id, "Winter tyres", Money.eur(40_000), null, Money.eur(10_000));
        goals.markReached(done.id());

        String page = get("/wealth").body();

        assertThat(section(page)).contains("New bike").contains("Paused").doesNotContain("a month").doesNotContain("Winter tyres");
        assertThat(get("/goals").body()).contains("Winter tyres");
    }

    @Test
    void theGoalsOfAnArchivedAccountAreNotListed() throws Exception {
        savings("Rainy day", 100_000, 0);
        long old = savings("Old savings", 100_000, 0);
        goals.add(old, "Old plan", Money.eur(50_000), null, null);
        accounts.archive(old);

        String page = get("/wealth").body();

        assertThat(page).doesNotContain("Old plan").contains("id=\"wealth-goals-none\"");
    }

    @Test
    void aGoalOnAnAccountWithoutABalanceShowsNoProgress() throws Exception {
        long id = savings("Rainy day");
        goals.add(id, "New bike", Money.eur(100_000), null, null);

        String goalsSection = section(get("/wealth").body());

        assertThat(goalsSection).contains("New bike").contains("No balance entered yet").doesNotContain("Progress:").doesNotContain("€0.00");
    }

    @Test
    void aGoalOnAStaleAccountShowsTheBalanceDateAndTheStaleMark() throws Exception {
        long id = savings("Rainy day", 50_000, 300);
        goals.add(id, "New bike", Money.eur(100_000), null, null);

        String goalsSection = section(get("/wealth").body());

        assertThat(goalsSection).contains("Progress is as of " + longDate(today().minusDays(300))).contains(StaleSign.SIGN).contains("not updated for 300 days");
    }

    @Test
    void underWaterAndPastDateGoalsCarryTheirMarks() throws Exception {
        long id = savings("Rainy day", 120_000, 0);
        goals.add(id, "New bike", Money.eur(100_000), today().plusMonths(7), Money.eur(50_000));
        goals.add(id, "Holiday fund", Money.eur(120_000), null, Money.eur(60_000));
        var late = goals.add(id, "Late", Money.eur(10_000), today().plusDays(30), Money.eur(1_000));
        jdbc.sql("update savings_goal set target_date = ? where id = ?").params(today().minusDays(20).toString(), late.id()).update();
        accounts.addBalance(id, Money.eur(10_000), today());

        String goalsSection = section(get("/wealth").body());

        // Issue #729: the account's own notice says once (the warning component draws the sign, #851), that the goals are under water; the rows do not say it again.
        assertThat(goalsSection).contains("Under water by").doesNotContain("⚠ Under water by").contains("class=\"notice warning goal-shortfall\"").contains("Past its target date (" + longDate(today().minusDays(20)) + ")");
        assertThat(goalsSection).doesNotContain("goal-mark under-water").contains("class=\"goal-mark past-date\"");
        assertThat(goalsSection.split("Under water", -1)).as("said once").hasSize(2);
    }

    @Test
    void withAccountsButNoGoalTheSectionSaysSoAndLinksToTheGoalsPage() throws Exception {
        savings("Rainy day", 100_000, 0);

        String goalsSection = section(get("/wealth").body());

        assertThat(goalsSection).contains("id=\"wealth-goals-none\"").contains("href=\"/goals\"");
    }

    @Test
    void withoutAccountsThereIsNoGoalsSection() throws Exception {
        assertThat(get("/wealth").body()).doesNotContain("wealth-goals");
    }

    @Test
    void goalsNeverChangeAFigureOnThePageAndAGetStoresNothing() throws Exception {
        long id = savings("Rainy day", 100_000, 0);
        account("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001", 123_456, 20, 123_456, 0);
        goals.add(id, "New bike", Money.eur(100_000), today().plusMonths(7), Money.eur(50_000));
        List<Long> before = rowCounts();
        String withGoals = get("/wealth").body();
        assertThat(rowCounts()).isEqualTo(before);

        jdbc.sql("delete from savings_goal").update();
        String without = get("/wealth").body();

        String untilGoals = "id=\"wealth-goals\"";
        assertThat(withGoals.substring(0, withGoals.indexOf(untilGoals))).isEqualTo(without.substring(0, without.indexOf(untilGoals)));
        assertThat(withGoals.substring(withGoals.indexOf("id=\"wealth-accounts\"")))
                .isEqualTo(without.substring(without.indexOf("id=\"wealth-accounts\"")));
    }

    @Test
    void theKeyFigureAndTheChartComeFirstAndTheRestIsInCards() throws Exception {
        account("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001", 123_456, 20, 123_456, 10, 123_456, 0);
        account("Example loan", Scope.PRIVATE, Kind.DEBT, "NL67XMPL0000000004", 10_000, 20, 10_000, 0);

        String page = get("/wealth").body();

        int total = page.indexOf("id=\"wealth-total\"");
        int history = page.indexOf("id=\"wealth-history\"");
        int cards = page.indexOf("class=\"cards\"");
        assertThat(total).isPositive().isLessThan(history);
        assertThat(history).isLessThan(cards);
        for (String section : new String[] {"wealth-debts", "wealth-kinds", "wealth-scopes", "wealth-goals", "wealth-accounts"}) {
            assertThat(page.indexOf("id=\"" + section + "\"")).as(section).isGreaterThan(cards);
            assertThat(page).contains("<section class=\"card\" id=\"" + section + "\"");
        }
        // Issue #729: no explanation sits above the figure; the page's own text is one Details at the end and the key figure is the big one.
        assertThat(page).doesNotContain("class=\"page-help\"").contains("amount wealth-amount");
        assertThat(page.indexOf("class=\"details wealth-intro\"")).isGreaterThan(page.indexOf("id=\"wealth-accounts\""));
        assertThat(page.indexOf("amount wealth-amount")).isLessThan(page.indexOf("wealth-what"));
        assertThat(page).contains("aria-label=\"Net worth over time\"");
    }

    @Test
    void theInterestStillToPayIsShownOverTheDebtsWithAPayoffMonthAndPartialWhenOneHasNone() throws Exception {
        LocalDate balanceDay = YearMonth.from(today()).minusMonths(1).atEndOfMonth();
        LocalDate from = balanceDay.minusMonths(2);
        long loan = account("Example loan", Scope.PRIVATE, Kind.DEBT, "NL67XMPL0000000004");
        accounts.addBalance(loan, Money.eur(100_000), balanceDay);
        debts.addTerms(loan, DebtKind.GENERAL, from, 6_000, Money.eur(10_000));
        long expected = finances.money.DebtSchedule.project(new finances.money.DebtSchedule.Balance(balanceDay, 100_000),
                List.of(new finances.money.DebtSchedule.Terms(from, 6_000, 10_000)), today()).interestToPay();
        assertThat(expected).isPositive();

        String section = debtsSection(get("/wealth").body());

        assertThat(section).contains("id=\"wealth-debts-topay\"").contains("Interest still to pay:").contains(Money.eur(expected).format())
                .doesNotContain("wealth-debts-topay-partial");

        account("Student loan", Scope.PRIVATE, Kind.DEBT, null, 50_000, 10);
        String partial = debtsSection(get("/wealth").body());
        assertThat(partial).contains(Money.eur(expected).format()).contains("Over 1 of 2 debt accounts. The others have no payoff month");
    }

    @Test
    void withoutAnyPayoffMonthTheInterestStillToPayHasNoFigureAndNotZero() throws Exception {
        account("Example loan", Scope.PRIVATE, Kind.DEBT, "NL67XMPL0000000004", 100_000, 5);

        String section = debtsSection(get("/wealth").body());

        assertThat(section).contains("Interest still to pay:").contains("No figure: no debt has a payoff month.");
    }

    private static String debtsSection(String page) {
        return cardFrom(page, "id=\"wealth-debts\"");
    }

    @Test
    void theTotalPutInSinceTheNewestValuesIsShownAndNotPartOfTheGain() throws Exception {
        long a = account("Investments A", Scope.PRIVATE, Kind.INVESTMENT, null, 123_456, 40);
        deposit(a, 100_000, 60);
        deposit(a, 25_000, 5);
        long b = account("Investments B", Scope.BUSINESS, Kind.INVESTMENT, null, 90_000, 10);
        deposit(b, 100_000, 60);
        investments.addFlow(b, InvestmentFlow.Direction.WITHDRAWAL, Money.eur(5_000), today().minusDays(2));

        String section = investmentsSection(get("/wealth").body());

        assertThat(section).contains("id=\"wealth-investments-putinsince\"").contains("Put in since the newest values (not in the gain yet)")
                .contains("€200.00").as("250.00 - 50.00").contains("€134.56").as("the gain does not change");
    }

    @Test
    void withoutADepositAfterTheNewestValuesThePutInSinceIsZeroNotMissing() throws Exception {
        long a = account("Investments A", Scope.PRIVATE, Kind.INVESTMENT, null, 123_456, 40);
        deposit(a, 100_000, 60);

        assertThat(investmentsSection(get("/wealth").body())).contains("id=\"wealth-investments-putinsince\"").contains("€0.00");
    }

    private static String investmentsSection(String page) {
        return cardFrom(page, "id=\"wealth-investments\"");
    }

    @Test
    void theGainIsSplitPerScopeWhenBothScopesHaveAnInvestmentAccountAndOnlyThen() throws Exception {
        long a = account("Investments A", Scope.PRIVATE, Kind.INVESTMENT, null, 123_456, 40);
        deposit(a, 100_000, 60);
        assertThat(get("/wealth").body()).as("one scope: the split would be the total").doesNotContain("id=\"wealth-investments-scopes\"");

        long b = account("Investments B", Scope.BUSINESS, Kind.INVESTMENT, null, 90_000, 10);
        deposit(b, 100_000, 60);
        String split = get("/wealth").body();
        String scopes = cardFrom(split, "id=\"wealth-investments-scopes\"");

        assertThat(scopes).contains("Per scope").contains("Private").contains("€234.56").contains("Business").contains("class=\"amount negative\">-€100.00")
                .doesNotContain("Over ");

        long c = account("Investments C", Scope.BUSINESS, Kind.INVESTMENT, null);
        deposit(c, 100, 60);
        String partial = get("/wealth").body();
        assertThat(cardFrom(partial, "id=\"wealth-investments-scopes\""))
                .contains("Over 1 of 2 investment accounts");
    }

    @Test
    void theInvestmentsHaveAChartOfTheirValueAndTheAmountPutInOnlyWhenThereAreTwoDaysToDraw() throws Exception {
        long a = account("Investments A", Scope.PRIVATE, Kind.INVESTMENT, null, 100_000, 0);
        deposit(a, 100_000, 60);
        assertThat(get("/wealth").body()).as("one day with a value is not a line").doesNotContain("id=\"wealth-investments-history\"");

        accounts.addBalance(a, Money.eur(90_000), today().minusDays(20));
        accounts.addBalance(a, Money.eur(123_456), today().minusDays(2));
        String page = get("/wealth").body();

        String chart = cardFrom(page, "id=\"wealth-investments-history\"");
        assertThat(chart).contains("Value and amount put in over time").contains("class=\"put-in\"").contains("Solid line: value. Dashed line: amount put in.")
                .contains("€1,234.56").contains("€1,000.00").contains("class=\"line-chart\"");
    }
}
