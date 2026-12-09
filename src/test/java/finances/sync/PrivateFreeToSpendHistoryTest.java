package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.Kind;
import finances.accounts.ReservationService;
import finances.accounts.Scope;
import finances.money.BalanceSeries;
import finances.money.Freshness;
import finances.money.Money;
import finances.outbound.AfterTaxClient;
import finances.outbound.AfterTaxToken;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The daily snapshot of Private free to spend (issue #601), built like the one of Business available (issue #276): the row is the headline's
 * figure and nothing is calculated again; only the row of today is written; a hidden figure stores nothing; a stale figure is stored as stale
 * and never replaces a good row. Fictional data only; the clock is the harness's.
 */
class PrivateFreeToSpendHistoryTest {

    private static final LocalDate DAY_ONE = LocalDate.of(2026, 11, 26);

    @TempDir
    Path folder;

    BankHarness h;
    FakeAfterTaxSource source;
    HeadlineService headlines;
    ReservationService reservations;
    PrivateFreeToSpendHistory history;

    @BeforeEach
    void open() throws Exception {
        h = new BankHarness(folder.resolve("data"), false);
        source = new FakeAfterTaxSource();
        reservations = new ReservationService(h.jdbc, h.clock, h.accounts, h.transactions);
        AfterTaxClient client = new AfterTaxClient(new AfterTaxToken(h.dataFolder), source.url(), Duration.ofSeconds(5));
        AfterTaxService afterTax = new AfterTaxService(client, new AfterTaxStore(h.jdbc), Freshness.Limits.defaults(), h.clock, h.manager);
        FreshnessService freshness = new FreshnessService(h.accounts, h.status, h.sessions, h.privateExpenses, Freshness.Limits.defaults(), h.clock);
        headlines = new HeadlineService(h.accounts, freshness, afterTax, reservations);
        history = new PrivateFreeToSpendHistory(h.jdbc, headlines, h.accounts, h.clock);
    }

    @AfterEach
    void close() throws Exception {
        source.close();
        h.close();
    }

    private long everyday(long cents) {
        long id = h.accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id();
        h.accounts.addBalance(id, Money.eur(cents), LocalDate.now(h.clock));
        return id;
    }

    private void moveDays(long days) {
        h.clock.set(h.clock.instant().plus(Duration.ofDays(days)));
    }

    private int rows() {
        return h.count("select count(*) from private_free_day");
    }

    @Test
    void aShownFigureStoresOneRowOfTodayThatEqualsTheHeadline() {
        everyday(123_456);
        reservations.create("Example Insurance premium", Scope.PRIVATE, Money.eur(30_000), DAY_ONE.plusDays(30), false, Money.eur(10_000));

        assertThat(history.record()).isTrue();

        var result = headlines.headlines().privateNumber().result();
        assertThat(history.days()).containsExactly(new PrivateFreeToSpendHistory.Day(DAY_ONE, result.total().cents(), result.reserved().cents(), false));
        assertThat(result.total().cents()).isEqualTo(113_456);
        assertThat(result.reserved().cents()).isEqualTo(10_000);
        assertThat(history.startedOn()).isEqualTo(DAY_ONE);
    }

    @Test
    void recordingTwiceOnTheSameDayLeavesOneRowAndANewReservationChangesIt() {
        everyday(123_456);
        history.record();
        history.record();
        assertThat(history.days()).hasSize(1);

        reservations.create("Example Insurance premium", Scope.PRIVATE, Money.eur(30_000), DAY_ONE.plusDays(30), false, Money.eur(5_000));
        history.record();

        assertThat(history.days()).hasSize(1);
        assertThat(history.days().getFirst().reservedCents()).isEqualTo(5_000);
        assertThat(history.days().getFirst().availableCents()).isEqualTo(118_456);
    }

    @Test
    void aNewDayAddsARowAndYesterdaysRowIsNeverChanged() {
        everyday(123_456);
        history.record();
        Map<String, Object> yesterday = h.jdbc.sql("select * from private_free_day where day = '2026-11-26'").query().singleRow();

        moveDays(1);
        reservations.create("Example Insurance premium", Scope.PRIVATE, Money.eur(30_000), DAY_ONE.plusDays(30), false, Money.eur(5_000));
        history.record();

        assertThat(history.days()).extracting(PrivateFreeToSpendHistory.Day::day).containsExactly(DAY_ONE, DAY_ONE.plusDays(1));
        assertThat(h.jdbc.sql("select * from private_free_day where day = '2026-11-26'").query().singleRow()).isEqualTo(yesterday);
    }

    @Test
    void aHiddenFigureStoresNothing() {
        assertThat(history.record()).as("no private current account").isFalse();
        h.accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        assertThat(history.record()).as("an account without a balance yet").isFalse();
        assertThat(rows()).isZero();
    }

    @Test
    void aHiddenFigureKeepsAnEarlierRowOfTheSameDay() {
        long id = everyday(123_456);
        history.record();
        h.accounts.addManual("Second", Scope.PRIVATE, Kind.CURRENT, null);

        assertThat(history.record()).isFalse();

        assertThat(history.days()).hasSize(1);
        assertThat(history.days().getFirst().availableCents()).isEqualTo(123_456);
        assertThat(id).isPositive();
    }

    @Test
    void aNegativeFigureIsStoredAsItIs() {
        everyday(-2_000);

        history.record();

        assertThat(history.days().getFirst().availableCents()).isEqualTo(-2_000);
    }

    @Test
    void aStaleFigureIsStoredAsStaleAndLeftOutOfTheSeriesAndAFreshOneReplacesAStaleRow() {
        long id = everyday(123_456);
        history.record();
        moveDays(1);
        h.clock.set(h.clock.instant().plus(Duration.ofDays(70)));
        history.record();

        List<PrivateFreeToSpendHistory.Day> days = history.days();

        assertThat(days).extracting(PrivateFreeToSpendHistory.Day::stale).containsExactly(false, true);
        assertThat(PrivateFreeToSpendHistory.series(days)).extracting(BalanceSeries.DayValue::day).containsExactly(DAY_ONE);
        h.accounts.addBalance(id, Money.eur(1), LocalDate.now(h.clock));
        history.record();
        assertThat(history.days()).as("a fresh reading replaces the stale row").extracting(PrivateFreeToSpendHistory.Day::stale).containsExactly(false, false);
    }

    @Test
    void businessReservationsNeverChangeTheReservedAmount() {
        everyday(123_456);
        reservations.create("Example Telecom bundle", Scope.BUSINESS, Money.eur(30_000), DAY_ONE.plusDays(30), false, Money.eur(10_000));

        history.record();

        assertThat(history.days().getFirst().reservedCents()).isZero();
    }

    @Test
    void theBusinessHistoryAndThePrivateOneAreSeparateTables() {
        everyday(123_456);
        BusinessAvailableHistory business = new BusinessAvailableHistory(h.jdbc, headlines, h.accounts, h.clock);

        history.record();

        assertThat(rows()).isEqualTo(1);
        assertThat(business.days()).isEmpty();
        assertThat(h.count("select count(*) from business_available_day")).isZero();
    }

    @Test
    void readingTheHistoryWritesNothing() {
        everyday(123_456);
        history.record();
        history.days();
        history.startedOn();

        assertThat(rows()).isEqualTo(1);
        assertThat(Instant.parse((String) h.jdbc.sql("select recorded_at from private_free_day").query().singleRow().get("recorded_at")))
                .isEqualTo(h.clock.instant());
    }
}
