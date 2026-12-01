package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.BalanceSeries;
import finances.money.BalanceSeries.DayValue;
import finances.money.Freshness;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The rule of the after-tax history chart (issue #42): one value per local day, and how many days a value counts as current. Fictional amounts only. */
class AfterTaxDaysTest {

    private static final ZoneId UTC = ZoneOffset.UTC;

    private static AfterTaxValue value(long id, String asOf, long cents) {
        return new AfterTaxValue(id, Instant.parse("2026-03-10T00:00:00Z").plusSeconds(id), Instant.parse(asOf), cents, null, false, List.of());
    }

    private static DayValue day(String date, long cents) {
        return new DayValue(LocalDate.parse(date), cents);
    }

    @Test
    void anEmptyHistoryHasNoDaysAndOneValueIsOneDay() {
        assertThat(AfterTaxService.days(List.of(), UTC)).isEmpty();
        assertThat(AfterTaxService.days(List.of(value(1, "2026-03-01T08:00:00Z", 100)), UTC)).containsExactly(day("2026-03-01", 100));
    }

    @Test
    void twoValuesOnOneDayKeepTheLaterMoment() {
        List<AfterTaxValue> values = List.of(value(1, "2026-03-01T08:00:00Z", 100), value(2, "2026-03-01T18:00:00Z", 200));
        assertThat(AfterTaxService.days(values, UTC)).containsExactly(day("2026-03-01", 200));
        assertThat(AfterTaxService.days(List.of(values.get(1), values.get(0)), UTC)).containsExactly(day("2026-03-01", 200));
    }

    @Test
    void theSameMomentTwiceKeepsTheOneReceivedLast() {
        List<AfterTaxValue> values = List.of(value(7, "2026-03-01T08:00:00Z", 100), value(8, "2026-03-01T08:00:00Z", 200));
        assertThat(AfterTaxService.days(values, UTC)).containsExactly(day("2026-03-01", 200));
        assertThat(AfterTaxService.days(List.of(values.get(1), values.get(0)), UTC)).containsExactly(day("2026-03-01", 200));
    }

    @Test
    void anOlderAnswerReceivedLaterLandsOnItsOwnDayAndDoesNotReplaceTheNewerDay() {
        List<AfterTaxValue> values = List.of(value(1, "2026-03-05T08:00:00Z", 500), value(2, "2026-03-03T08:00:00Z", 300));
        assertThat(AfterTaxService.days(values, UTC)).containsExactly(day("2026-03-03", 300), day("2026-03-05", 500));
    }

    @Test
    void anOlderAnswerOnTheSameDayDoesNotWinThatDay() {
        List<AfterTaxValue> values = List.of(value(1, "2026-03-05T18:00:00Z", 500), value(2, "2026-03-05T08:00:00Z", 300));
        assertThat(AfterTaxService.days(values, UTC)).containsExactly(day("2026-03-05", 500));
    }

    @Test
    void momentsAreComparedAsInstantsNotAsText() {
        // "...:00Z" sorts after "...:00.500Z" as text, although it is earlier.
        List<AfterTaxValue> values = List.of(value(1, "2026-03-01T08:00:00Z", 100), value(2, "2026-03-01T08:00:00.500Z", 200));
        assertThat(AfterTaxService.days(values, UTC)).containsExactly(day("2026-03-01", 200));
    }

    @Test
    void theDayIsTheLocalDayOfTheZoneGiven() {
        List<AfterTaxValue> values = List.of(value(1, "2026-03-01T23:30:00Z", 100));
        assertThat(AfterTaxService.days(values, UTC)).containsExactly(day("2026-03-01", 100));
        assertThat(AfterTaxService.days(values, ZoneOffset.ofHours(1))).containsExactly(day("2026-03-02", 100));
    }

    @Test
    void aMismatchedValueKeepsTheAmountTheSourceSent() {
        AfterTaxValue mismatch = new AfterTaxValue(1, Instant.parse("2026-03-10T00:00:00Z"), Instant.parse("2026-03-01T08:00:00Z"), 1234501,
                2000000L, true, List.of(new AfterTaxValue.Reserved("VAT", 420000)));
        assertThat(AfterTaxService.days(List.of(mismatch), UTC)).containsExactly(day("2026-03-01", 1234501));
    }

    @Test
    void theLimitIsTheFreshnessLimitRoundedUpToWholeDaysAndAtLeastOne() {
        assertThat(limitDays(48)).isEqualTo(2);
        assertThat(limitDays(1)).isEqualTo(1);
        assertThat(limitDays(24)).isEqualTo(1);
        assertThat(limitDays(49)).isEqualTo(3);
    }

    @Test
    void valuesTwoDaysApartAreOneLineAndThreeDaysApartAreTwoWithTheDefaultLimit() {
        LocalDate today = LocalDate.parse("2026-03-10");
        int limit = limitDays(48);
        var near = List.of(day("2026-03-01", 100), day("2026-03-03", 200));
        var far = List.of(day("2026-03-01", 100), day("2026-03-04", 200));
        assertThat(BalanceSeries.of(near, today, limit)).hasSize(1);
        assertThat(BalanceSeries.of(far, today, limit)).hasSize(2);
    }

    @Test
    void theLastValueIsCarriedToTodayOnlyWithinTheLimit() {
        int limit = limitDays(48);
        var values = List.of(day("2026-03-01", 100), day("2026-03-02", 200));
        assertThat(BalanceSeries.of(values, LocalDate.parse("2026-03-03"), limit).getFirst().to()).isEqualTo(LocalDate.parse("2026-03-03"));
        assertThat(BalanceSeries.of(values, LocalDate.parse("2026-03-20"), limit).getFirst().to()).isEqualTo(LocalDate.parse("2026-03-04"));
    }

    private static int limitDays(int afterTaxHours) {
        Freshness.Limits limits = new Freshness.Limits(26, 3, 35, 35, 35, afterTaxHours);
        return new AfterTaxService(null, null, limits, Clock.systemUTC(), null).limitDays();
    }
}
