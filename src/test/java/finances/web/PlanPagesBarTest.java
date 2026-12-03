package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** What the bars and the one state word of the plan pages say (issue #313), without the web layer. */
class PlanPagesBarTest {

    private static FixedCostViews.Row cost(String status, List<FixedCostViews.FlagRow> flags) {
        return new FixedCostViews.Row(1, "Example Gym", "€10.00", "rhythm.monthly", "2026-01-01", null, null, status, "2026-05-01", null, null,
                false, null, null, flags, null);
    }

    private static final FixedCostViews.FlagRow MISSING = new FixedCostViews.FlagRow("missing", "2026-05", "2026-05-01", null, null, null);
    private static final FixedCostViews.FlagRow PRICE = new FixedCostViews.FlagRow("price_change", "2026-05", "2026-05-01", "7", "€15.00", "2026-05-02");

    @Test
    void theWordIsTheStatusUnlessAFlagSaysMore() {
        assertThat(cost("paid", List.of()).wordKey()).isEqualTo("fixedcosts.status.paid");
        assertThat(cost("paid", List.of()).wordClass()).isEqualTo("paid");
        assertThat(cost("still_to_come", List.of()).wordClass()).isEqualTo("planned");
        assertThat(cost("skipped", List.of()).wordClass()).isEqualTo("muted");
        assertThat(cost("paused", List.of()).wordClass()).isEqualTo("muted");
        assertThat(cost("ended", List.of()).wordClass()).isEqualTo("muted");
        assertThat(cost("not_this_month", List.of()).wordClass()).isEqualTo("muted");
    }

    @Test
    void aMissingChargeAndAChangedPriceHaveTheirOwnWordAndWhenBothOpenMissingWins() {
        assertThat(cost("still_to_come", List.of(PRICE)).wordKey()).isEqualTo("fixedcosts.status.price_changed");
        assertThat(cost("still_to_come", List.of(PRICE)).wordClass()).isEqualTo("attention");
        assertThat(cost("still_to_come", List.of(MISSING)).wordKey()).isEqualTo("fixedcosts.status.missing");
        assertThat(cost("paid", List.of(PRICE, MISSING)).wordKey()).isEqualTo("fixedcosts.status.missing");
        assertThat(cost("paid", List.of(PRICE, MISSING)).signKey()).isEqualTo("fixedcosts.sign.missing");
        assertThat(cost("paid", List.of(PRICE, MISSING)).wordClass()).isEqualTo("attention");
    }

    @Test
    void aReservationBarIsCappedAtAFullBarAndNeverBelowEmpty() {
        assertThat(new ReservationViews.Row(1, "Example Insurance premium", "€100.00", "2026-12-31", "€50.00", null, false, false, 50).bar()).isEqualTo(50);
        assertThat(new ReservationViews.Row(1, "x", "€1.00", "2026-12-31", "€1.00", null, false, false, 250).bar()).isEqualTo(100);
        assertThat(new ReservationViews.Row(1, "x", "€1.00", "2026-12-31", "€0.00", null, false, false, -5).bar()).isZero();
    }

    @Test
    void anIncomeBarIsOnlyDrawnWhenSomethingIsExpectedAndIsCappedAtAFullBar() {
        IncomeViews.SourceRow more = source(250);
        assertThat(more.hasBar()).isTrue();
        assertThat(more.bar()).isEqualTo(100);
        assertThat(source(-20).hasBar()).as("received something negative: an empty bar").isTrue();
        assertThat(source(-20).bar()).isZero();
        assertThat(source(null).hasBar()).as("nothing expected: no picture").isFalse();
        assertThat(source(null).bar()).isZero();
    }

    private static IncomeViews.SourceRow source(Integer percent) {
        return new IncomeViews.SourceRow(1, "Monthly subsidy", false, null, null, null, "€100.00", "100.00", "€250.00", "€150.00", "above", List.of(), false,
                percent);
    }
}
