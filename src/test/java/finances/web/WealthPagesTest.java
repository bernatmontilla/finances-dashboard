package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.InvestmentFlow;
import finances.accounts.InvestmentService;
import finances.accounts.Kind;
import finances.accounts.Scope;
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
    Clock clock;

    @BeforeEach
    void emptyDatabase() {
        for (String table : new String[] {"savings_goal", "fixed_cost_paid", "fixed_cost_unpaid", "fixed_cost_skipped", "fixed_cost_match", "fixed_cost_price_kept",
                "fixed_cost", "reservation", "budget", "income_choice", "income_expected", "income_source", "transaction_split_part",
                "transaction_split", "transaction_category", "transactions", "investment_flow", "balance", "account"}) {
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

        assertThat(page).contains("Net worth today").contains("€1,246.90").contains("Owes €100.00").contains("id=\"wealth-kinds\"")
                .contains("id=\"wealth-scopes\"").contains("Company current").contains("href=\"/build-up/business\"").contains("Business available")
                .contains("class=\"line-chart\"").contains("Oldest balance:").contains("href=\"/accounts/").doesNotContain("<script");
        assertThat(page).contains("href=\"/wealth\" aria-current=\"page\"");
        assertThat(get("/").body()).contains("href=\"/wealth\"").doesNotContain("href=\"/wealth\" aria-current=\"page\"");
        assertThat(page).as("fresh figures carry no stale mark").doesNotContain("may be out of date");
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

        assertThat(page).contains("-€150.00").contains("Below zero: you owe more than you have.").contains("Owes €250.00");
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

        assertThat(page).contains("class=\"line-chart\"").contains("The line stops on " + today().minusDays(60 - 45) + ":");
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
        String section = page.substring(page.indexOf("id=\"wealth-investments\""), page.indexOf("id=\"wealth-scopes\""));

        assertThat(section).contains("investment value that may be out of date").contains("200 days ago");
        assertThat(section.indexOf("<strong>Investments A</strong>")).isPositive();
        assertThat(section).doesNotContain("<strong>Investments stale empty</strong>");
    }
}
