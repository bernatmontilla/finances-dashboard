package finances.money;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.money.BalanceSeries.DayValue;
import finances.money.BalanceSeries.Segment;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class BalanceSeriesTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 3, 1);

    private static DayValue day(String date, long cents) {
        return new DayValue(LocalDate.parse(date), cents);
    }

    @Test
    void twoValuesExactlyTheLimitApartStayOneContinuousLine() {
        List<Segment> segments = BalanceSeries.of(List.of(day("2026-01-01", 10_000), day("2026-01-15", 20_000)), TODAY, 14);

        assertThat(segments).hasSize(1);
        assertThat(segments.getFirst().steps()).hasSize(2);
        assertThat(segments.getFirst().steps().get(0).to()).isEqualTo(LocalDate.parse("2026-01-15"));
        assertThat(segments.getFirst().steps().get(1).from()).isEqualTo(LocalDate.parse("2026-01-15"));
    }

    @Test
    void oneDayMoreThanTheLimitBreaksTheLineAndNothingIsDrawnInBetween() {
        List<Segment> segments = BalanceSeries.of(List.of(day("2026-01-01", 10_000), day("2026-01-16", 20_000)), TODAY, 14);

        assertThat(segments).hasSize(2);
        assertThat(segments.get(0).to()).isEqualTo(LocalDate.parse("2026-01-15"));
        assertThat(segments.get(1).from()).isEqualTo(LocalDate.parse("2026-01-16"));
    }

    @Test
    void theLastValueIsCarriedOnlyAsFarAsTheLimitOrToToday() {
        LocalDate old = TODAY.minusDays(30);
        LocalDate recent = TODAY.minusDays(3);

        assertThat(BalanceSeries.of(List.of(new DayValue(old, 5)), TODAY, 14).getFirst().to()).isEqualTo(old.plusDays(14));
        assertThat(BalanceSeries.of(List.of(new DayValue(recent, 5)), TODAY, 14).getFirst().to()).isEqualTo(TODAY);
        assertThat(BalanceSeries.of(List.of(new DayValue(TODAY, 5)), TODAY, 14).getFirst().to()).isEqualTo(TODAY);
    }

    @Test
    void noValuesGiveNoSegmentsAndNoStepEverHoldsAValueThatWasNotGiven() {
        assertThat(BalanceSeries.of(List.of(), TODAY, 14)).isEmpty();

        List<Segment> segments = BalanceSeries.of(
                List.of(day("2025-01-01", 7_000), day("2025-06-01", 9_000), day("2025-06-05", 8_000)), TODAY, 14);
        assertThat(segments.stream().flatMap(s -> s.steps().stream()).map(BalanceSeries.Step::cents).toList())
                .containsExactly(7_000L, 9_000L, 8_000L);
        assertThat(segments).hasSize(2);
    }

    @Test
    void daysOutOfOrderOrRepeatedAreRefused() {
        assertThatThrownBy(() -> BalanceSeries.of(List.of(day("2026-01-02", 1), day("2026-01-01", 2)), TODAY, 14))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> BalanceSeries.of(List.of(day("2026-01-01", 1), day("2026-01-01", 2)), TODAY, 14))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void valueOnGivesTheStepThatStartsLastAndNothingInAGap() {
        List<Segment> segments = BalanceSeries.of(List.of(day("2026-01-01", 10_000), day("2026-01-10", 20_000), day("2026-02-20", 30_000)), TODAY, 14);

        assertThat(BalanceSeries.valueOn(segments, LocalDate.parse("2025-12-31"))).as("before the first balance").isEmpty();
        assertThat(BalanceSeries.valueOn(segments, LocalDate.parse("2026-01-05")).getAsLong()).isEqualTo(10_000);
        assertThat(BalanceSeries.valueOn(segments, LocalDate.parse("2026-01-10")).getAsLong()).as("a new balance replaces the old on its own day").isEqualTo(20_000);
        assertThat(BalanceSeries.valueOn(segments, LocalDate.parse("2026-01-24")).getAsLong()).as("the last day of the limit").isEqualTo(20_000);
        assertThat(BalanceSeries.valueOn(segments, LocalDate.parse("2026-01-25"))).as("the gap").isEmpty();
        assertThat(BalanceSeries.valueOn(segments, LocalDate.parse("2026-02-20")).getAsLong()).isEqualTo(30_000);
    }
}
