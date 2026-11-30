package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import finances.accounts.AccountService;
import finances.accounts.FixedCostService;
import finances.accounts.Kind;
import finances.accounts.ReservationService;
import finances.accounts.Scope;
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
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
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
                .contains("aria-current=\"page\"").contains("What this estimate assumed").doesNotContain("Lowest expected balance");
        assertThat(get("/").body()).doesNotContain("id=\"forecast-warning\"");
    }

    @Test
    void aLowBalanceABigFixedCostAndAReservationShowTheLowestPointAndWarnOnTheOverview() throws Exception {
        everyday(100_000, today());
        fixedCosts.create("Example Landlord", Scope.PRIVATE, Money.eur(120_000), Rhythm.MONTHLY, today().plusDays(3), null, null, null);
        reservations.create("Holiday", Scope.PRIVATE, Money.eur(60_000), today().plusMonths(1).plusDays(5), false, Money.zero());

        String page = get("/forecast").body();

        assertThat(page).contains("An estimate of what the balance").contains("Starting from the balances of today (" + today() + "): €1,000.00")
                .contains("id=\"forecast-lowest\"").contains("Lowest expected balance: -").contains("The balance is expected to go below zero.")
                .contains("Example Landlord").contains("Fixed cost").contains("Holiday").contains("Reservation")
                .contains("A budget stands in for everyday spending");
        assertThat(page).as("each period opens on its own, without a script").contains("<details id=\"period-").doesNotContain("<script");
        assertThat(page).as("the age of what the figure rests on").contains("class=\"age muted headline-age\"");

        String overview = get("/").body();
        assertThat(overview).contains("id=\"forecast-warning\"").contains("href=\"/forecast\"").contains("Expected lowest balance: -")
                .contains("The balance is expected to go below zero.").contains("class=\"age muted headline-age\"");
        assertThat(overview.indexOf("id=\"forecast-warning\"")).as("outside the headlines").isGreaterThan(overview.indexOf("</section>"));
    }

    @Test
    void aBalanceThatStaysAboveZeroGivesNoWarning() throws Exception {
        everyday(100_000, today());

        assertThat(get("/forecast").body()).contains("Lowest expected balance: €1,000.00").doesNotContain("class=\"notice warning\" id=\"forecast-lowest\"");
        assertThat(get("/").body()).doesNotContain("id=\"forecast-warning\"");
    }

    @Test
    void aStaleBalanceMarksTheForecastAndTheWarningStaleWithItsAge() throws Exception {
        everyday(10_000, today().minusDays(400));
        reservations.create("Holiday", Scope.PRIVATE, Money.eur(60_000), today().plusDays(10), false, Money.zero());

        String page = get("/forecast").body();
        String overview = get("/").body();

        assertThat(page).contains("Stale").contains("This forecast starts from a figure that may be out of date").contains("400 days ago");
        assertThat(overview).contains("id=\"forecast-warning\"").contains("Stale").contains("400 days ago");
    }

    @Test
    void aStaleTransactionBasisAloneMarksTheForecastStaleWhileTheStartIsFresh() throws Exception {
        everyday(10_000, today());
        long savings = accounts.addManual("Rainy day", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002").id();
        accounts.addBalance(savings, Money.eur(500_000), today().minusDays(400));
        reservations.create("Holiday", Scope.PRIVATE, Money.eur(60_000), today().plusDays(10), false, Money.zero());

        String page = get("/forecast").body();
        String overview = get("/").body();

        assertThat(page).as("the start is fresh, so no start reason").doesNotContain("This forecast starts from a figure that may be out of date");
        assertThat(page).contains("Spending is read from transactions").contains("Stale");
        assertThat(overview).contains("id=\"forecast-warning\"").contains("Spending is read from transactions").contains("Stale");
    }

    @Test
    void loadingThePagesStoresNothingAndLogsNoNameOrAmount() throws Exception {
        everyday(123_456, today());
        fixedCosts.create("SecretFixedCost", Scope.PRIVATE, Money.eur(98_765), Rhythm.MONTHLY, today().plusDays(2), null, null, null);
        List<Long> before = rowCounts();
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        Level level = root.getLevel();
        ListAppender<ILoggingEvent> log = new ListAppender<>();
        log.start();
        root.addAppender(log);
        root.setLevel(Level.DEBUG);
        try {
            assertThat(get("/forecast").body()).contains("SecretFixedCost");
            assertThat(get("/").statusCode()).isEqualTo(200);
        } finally {
            root.detachAppender(log);
            root.setLevel(level);
        }

        assertThat(rowCounts()).as("no table changed").isEqualTo(before);
        String everything = String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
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
        assertThat(page.body()).contains("Not shown: an amount is too large to add up exactly.").doesNotContain("Lowest expected balance");
        assertThat(get("/").statusCode()).isEqualTo(200);
    }
}
