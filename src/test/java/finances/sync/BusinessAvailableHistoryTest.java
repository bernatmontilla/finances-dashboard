package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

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
 * The daily snapshot of Business available (issue #276): the row is the headline's figure and nothing is calculated again; only the row of today
 * is ever written; a hidden figure stores nothing; a stale figure is stored as stale. Fictional data only; the clock is the harness's.
 */
class BusinessAvailableHistoryTest {

    private static final LocalDate DAY_ONE = LocalDate.of(2026, 11, 26);

    @TempDir
    Path folder;

    BankHarness h;
    FakeAfterTaxSource source;
    AfterTaxService afterTax;
    HeadlineService headlines;
    ReservationService reservations;
    BusinessAvailableHistory history;

    @BeforeEach
    void open() throws Exception {
        h = new BankHarness(folder.resolve("data"), false);
        source = new FakeAfterTaxSource();
        reservations = new ReservationService(h.jdbc, h.clock, h.accounts, h.transactions);
        afterTax = afterTaxFor(source.url());
        headlines = headlinesFor(afterTax);
        history = new BusinessAvailableHistory(h.jdbc, headlines, h.accounts, h.clock);
    }

    @AfterEach
    void close() throws Exception {
        source.close();
        h.close();
    }

    private AfterTaxService afterTaxFor(String url) {
        AfterTaxClient client = new AfterTaxClient(new AfterTaxToken(h.dataFolder), url, Duration.ofSeconds(5));
        return new AfterTaxService(client, new AfterTaxStore(h.jdbc), Freshness.Limits.defaults(), h.clock, h.manager);
    }

    private HeadlineService headlinesFor(AfterTaxService service) {
        FreshnessService freshness = new FreshnessService(h.accounts, h.status, h.sessions, h.privateExpenses, Freshness.Limits.defaults(), h.clock);
        return new HeadlineService(h.accounts, freshness, service, reservations);
    }

    private void moveDays(long days) {
        h.clock.set(h.clock.instant().plus(Duration.ofDays(days)));
    }

    private int rows() {
        return h.count("select count(*) from business_available_day");
    }

    @Test
    void aShownFigureStoresOneRowOfTodayThatEqualsTheHeadline() {
        afterTax.test();
        reservations.create("Example Telecom bundle", Scope.BUSINESS, Money.eur(30_000), DAY_ONE.plusDays(30), false, Money.eur(10_000));

        assertThat(history.record()).isTrue();

        var result = headlines.headlines().business().result();
        assertThat(history.days()).containsExactly(new BusinessAvailableHistory.Day(DAY_ONE, result.total().cents(), result.reserved().cents(), false));
        assertThat(result.reserved().cents()).isEqualTo(10_000);
        assertThat(history.startedOn()).isEqualTo(DAY_ONE);
    }

    @Test
    void recordingTwiceOnTheSameDayLeavesOneRowAndANewReservationChangesIt() {
        afterTax.test();
        history.record();
        long before = history.days().getFirst().availableCents();
        history.record();
        assertThat(history.days()).hasSize(1);
        assertThat(history.days().getFirst().availableCents()).isEqualTo(before);

        reservations.create("Example Telecom bundle", Scope.BUSINESS, Money.eur(30_000), DAY_ONE.plusDays(30), false, Money.eur(5_000));
        history.record();

        assertThat(history.days()).hasSize(1);
        assertThat(history.days().getFirst().reservedCents()).isEqualTo(5_000);
        assertThat(history.days().getFirst().availableCents()).isEqualTo(before - 5_000);
    }

    @Test
    void aNewDayAddsARowAndYesterdaysRowIsNeverChanged() {
        afterTax.test();
        history.record();
        Map<String, Object> yesterday = h.jdbc.sql("select * from business_available_day where day = '2026-11-26'").query().singleRow();

        moveDays(1);
        reservations.create("Example Telecom bundle", Scope.BUSINESS, Money.eur(30_000), DAY_ONE.plusDays(30), false, Money.eur(5_000));
        history.record();

        assertThat(history.days()).extracting(BusinessAvailableHistory.Day::day).containsExactly(DAY_ONE, DAY_ONE.plusDays(1));
        assertThat(h.jdbc.sql("select * from business_available_day where day = '2026-11-26'").query().singleRow()).isEqualTo(yesterday);
    }

    @Test
    void aClockMovedBackWritesOnlyThatDaysRow() {
        afterTax.test();
        moveDays(1);
        history.record();
        Map<String, Object> later = h.jdbc.sql("select * from business_available_day where day = '2026-11-27'").query().singleRow();

        moveDays(-1);
        history.record();

        assertThat(history.days()).extracting(BusinessAvailableHistory.Day::day).containsExactly(DAY_ONE, DAY_ONE.plusDays(1));
        assertThat(h.jdbc.sql("select * from business_available_day where day = '2026-11-27'").query().singleRow()).isEqualTo(later);
    }

    @Test
    void aHiddenFigureStoresNothingAndKeepsAnEarlierRowOfTheSameDay() {
        HeadlineService noSource = headlinesFor(afterTaxFor(""));
        BusinessAvailableHistory without = new BusinessAvailableHistory(h.jdbc, noSource, h.accounts, h.clock);
        assertThat(without.record()).as("no source").isFalse();
        assertThat(rows()).isZero();

        assertThat(history.record()).as("a source with no value yet").isFalse();
        assertThat(rows()).isZero();

        afterTax.test();
        history.record();
        assertThat(without.record()).isFalse();
        assertThat(rows()).isEqualTo(1);
        assertThat(history.days().getFirst().availableCents()).isPositive();
    }

    @Test
    void aStaleFigureIsStoredAsStaleAndLeftOutOfTheSeries() {
        afterTax.test();
        history.record();
        moveDays(1);
        h.clock.set(h.clock.instant().plus(Duration.ofHours(60)));
        history.record();

        List<BusinessAvailableHistory.Day> days = history.days();

        assertThat(days).extracting(BusinessAvailableHistory.Day::stale).containsExactly(false, true);
        assertThat(BusinessAvailableHistory.series(days)).extracting(BalanceSeries.DayValue::day).containsExactly(DAY_ONE);
    }

    @Test
    void aStaleReadingLaterTheSameDayNeverReplacesTheGoodRow() {
        // the source's as_of is 2026-11-26T06:00Z and the limit is 48 hours: still good at 05:00 on the 28th, stale at 07:00 the same day
        afterTax.test();
        h.clock.set(Instant.parse("2026-11-28T05:00:00Z"));
        history.record();
        BusinessAvailableHistory.Day good = history.days().getFirst();
        assertThat(good.stale()).isFalse();

        h.clock.set(Instant.parse("2026-11-28T07:00:00Z"));
        history.record();

        assertThat(rows()).isEqualTo(1);
        assertThat(history.days().getFirst()).as("the good value of the day stays").isEqualTo(good);
    }

    @Test
    void aGoodReadingReplacesAStaleRowOfTheSameDay() {
        afterTax.test();
        h.clock.set(Instant.parse("2026-11-28T07:00:00Z"));
        history.record();
        assertThat(history.days().getFirst().stale()).isTrue();

        source.answer(FakeAfterTaxSource.valid(Instant.parse("2026-11-28T06:30:00Z")));
        afterTax.test();
        history.record();

        assertThat(rows()).isEqualTo(1);
        assertThat(history.days().getFirst().stale()).isFalse();
    }

    @Test
    void privateReservationsNeverChangeTheReservedAmount() {
        afterTax.test();
        reservations.create("Example Insurance premium", Scope.PRIVATE, Money.eur(120_000), DAY_ONE.plusDays(30), false, Money.eur(50_000));

        history.record();

        assertThat(history.days().getFirst().reservedCents()).isZero();
    }

    @Test
    void readingTheHistoryWritesNothing() {
        afterTax.test();
        history.record();
        history.days();
        history.startedOn();

        assertThat(rows()).isEqualTo(1);
        assertThat(Instant.parse((String) h.jdbc.sql("select recorded_at from business_available_day").query().singleRow().get("recorded_at")))
                .isEqualTo(h.clock.instant());
    }
}
