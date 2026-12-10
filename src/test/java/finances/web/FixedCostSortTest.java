package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.FixedCost;
import finances.accounts.FixedCostMonth;
import finances.accounts.Scope;
import finances.money.Money;
import finances.money.Rhythm;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The order of the running fixed costs (issue #431), without the web layer. Fictional data only. */
class FixedCostSortTest {

    private static FixedCostMonth month(long id, String name, long cents, Rhythm rhythm, String expected, String nextDue) {
        FixedCost cost = new FixedCost(id, name, Scope.PRIVATE, Money.eur(cents), rhythm, LocalDate.of(2026, 1, 1), null, null, null, null, null,
                Instant.parse("2026-01-01T00:00:00Z"), null, null, false);
        return new FixedCostMonth(cost, FixedCostMonth.Status.STILL_TO_COME, Optional.ofNullable(expected).map(LocalDate::parse),
                Optional.ofNullable(nextDue).map(LocalDate::parse), false, Optional.empty(), false);
    }

    private static final List<FixedCostMonth> COSTS = List.of(
            month(1, "Example Telecom", 3000, Rhythm.MONTHLY, "2026-12-20", "2027-01-20"),
            month(2, "example energy", 12000, Rhythm.QUARTERLY, "2026-12-05", "2027-03-05"),
            month(3, "Example Insurance", 90000, Rhythm.YEARLY, null, "2027-06-01"),
            month(4, "Example Gym", 3000, Rhythm.MONTHLY, "2026-12-20", "2027-01-20"),
            month(5, "Example Landlord", 100000, Rhythm.MONTHLY, null, null));

    private static List<Long> ids(FixedCostSort sort) {
        return sort.apply(COSTS).stream().map(m -> m.cost().id()).toList();
    }

    @Test
    void noSortKeepsTheOrderTheRowsCameIn() {
        assertThat(FixedCostSort.NONE.apply(COSTS)).isSameAs(COSTS);
        assertThat(FixedCostSort.parse("", "")).isEqualTo(FixedCostSort.NONE);
        assertThat(FixedCostSort.parse("state", "asc")).isEqualTo(FixedCostSort.NONE);
        assertThat(FixedCostSort.parse(null, null).isNone()).isTrue();
    }

    @Test
    void theNameSortsWithoutCaseBothWays() {
        assertThat(ids(FixedCostSort.parse("name", "asc"))).containsExactly(2L, 4L, 3L, 5L, 1L);
        assertThat(ids(FixedCostSort.parse("name", "desc"))).containsExactly(1L, 5L, 3L, 4L, 2L);
        assertThat(FixedCostSort.parse("name", "")).isEqualTo(new FixedCostSort(FixedCostSort.Column.NAME, FixedCostSort.Order.ASC));
    }

    @Test
    void theAmountSortsByWhatItComesToInAYearAndTiesGoByNameThenId() {
        // Per year: telecom 360.00, energy 480.00, insurance 900.00, gym 360.00, landlord 1,200.00.
        assertThat(ids(FixedCostSort.parse("amount", "desc"))).containsExactly(5L, 3L, 2L, 4L, 1L);
        assertThat(ids(FixedCostSort.parse("amount", "asc"))).containsExactly(4L, 1L, 2L, 3L, 5L);
        assertThat(FixedCostSort.parse("amount", "")).isEqualTo(new FixedCostSort(FixedCostSort.Column.AMOUNT, FixedCostSort.Order.DESC));
    }

    @Test
    void theDateIsThisMonthsChargeElseTheNextOneAndACostWithNoneComesLastWhicheverWay() {
        assertThat(ids(FixedCostSort.parse("date", "asc"))).containsExactly(2L, 4L, 1L, 3L, 5L);
        assertThat(ids(FixedCostSort.parse("date", "desc"))).containsExactly(3L, 4L, 1L, 2L, 5L);
    }

    @Test
    void choosingTheCurrentColumnFlipsItAndAnotherColumnStartsAtItsFirstOrder() {
        FixedCostSort name = FixedCostSort.parse("name", "asc");
        assertThat(name.choose(FixedCostSort.Column.NAME)).isEqualTo(FixedCostSort.parse("name", "desc"));
        assertThat(name.choose(FixedCostSort.Column.AMOUNT)).isEqualTo(FixedCostSort.parse("amount", "desc"));
        assertThat(FixedCostSort.NONE.choose(FixedCostSort.Column.DATE)).isEqualTo(FixedCostSort.parse("date", "asc"));
    }

    @Test
    void theHeadersSayWhichOrderIsCurrentAndWhereEachChoiceLeads() {
        FixedCostViews.SortView view = FixedCostViews.sortView("/fixed-costs", FixedCostSort.parse("amount", "desc"));

        assertThat(view.amount().current()).isTrue();
        assertThat(view.amount().ariaSort()).isEqualTo("descending");
        assertThat(view.amount().href()).isEqualTo("/fixed-costs?sort=amount&order=asc");
        assertThat(view.amount().orderKey()).isEqualTo("fixedcosts.sort.amount.desc");
        assertThat(view.name().ariaSort()).isEqualTo("none");
        assertThat(view.name().href()).isEqualTo("/fixed-costs?sort=name&order=asc");
        assertThat(view.name().orderKey()).isNull();
        assertThat(FixedCostViews.sortView("/fixed-costs", FixedCostSort.NONE).headers()).allSatisfy(header -> assertThat(header.current()).isFalse());
    }
}
