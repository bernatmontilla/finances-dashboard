package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.FixedCost;
import finances.accounts.FixedCostMonth;
import finances.accounts.FixedCostSummary;
import finances.accounts.Scope;
import finances.money.Money;
import finances.money.Rhythm;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The lists of the fixed costs page add up to its total when a charge of last month is still open. Fictional data only. */
class FixedCostGroupTest {

    @Test
    void aChargeOfLastMonthThatIsStillOpenIsListedNextToThisMonthsButNotCountedAsOneOfThisMonth() {
        FixedCost rent = new FixedCost(1, "Rent", Scope.PRIVATE, Money.parse("1000.00"), Rhythm.MONTHLY, LocalDate.parse("2026-07-31"), "Example Landlord",
                null, null, Instant.parse("2026-07-01T12:00:00Z"), null, null, null, null, false);
        FixedCostMonth july = open(rent, "2026-07-31", true);
        FixedCostMonth august = open(rent, "2026-08-31", false);
        FixedCostSummary summary = new FixedCostSummary(Scope.PRIVATE, 1, rent.amount(), Money.parse("12000.00"), List.of(july, august),
                Money.parse("2000.00"), Optional.empty());

        FixedCostViews.Group group = FixedCostViews.group(Scope.PRIVATE, summary, List.of(august), id -> null, id -> null, null, Map.of());

        assertThat(group.stillToComeTotal()).isEqualTo("€2,000.00");
        assertThat(group.stillToComeRows()).extracting(FixedCostViews.Row::expected).containsExactly("2026-07-31", "2026-08-31");
        assertThat(group.payable()).as("one charge this month").isEqualTo(1);
        assertThat(group.paidCount()).isZero();
    }

    private static FixedCostMonth open(FixedCost cost, String expected, boolean overdue) {
        return new FixedCostMonth(cost, FixedCostMonth.Status.STILL_TO_COME, Optional.of(LocalDate.parse(expected)), Optional.empty(), overdue,
                Optional.empty(), false);
    }
}
