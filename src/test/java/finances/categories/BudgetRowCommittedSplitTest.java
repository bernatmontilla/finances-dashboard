package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.FixedCost;
import finances.accounts.FixedCostMonth;
import finances.accounts.Scope;
import finances.money.Money;
import finances.money.Rhythm;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** What a budget row says of its committed fixed costs (issue #388): the part that is overdue and the part that is due later this month. */
class BudgetRowCommittedSplitTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 5, 15);

    private static FixedCostMonth month(long id, long cents, LocalDate expected, boolean overdue) {
        FixedCost cost = new FixedCost(id, "Example Cost " + id, Scope.PRIVATE, Money.eur(cents), Rhythm.MONTHLY, LocalDate.of(2026, 1, 1), null, null, null,
                null, null, Instant.EPOCH, Instant.EPOCH, 1L, false);
        return new FixedCostMonth(cost, FixedCostMonth.Status.STILL_TO_COME, Optional.of(expected), Optional.empty(), overdue, Optional.empty(), false);
    }

    private static BudgetService.BudgetRow row(FixedCostMonth... months) {
        long committed = 0;
        for (FixedCostMonth month : months) {
            committed += month.amount().cents();
        }
        BudgetProgress progress = BudgetProgress.of(10000, committed, 40000, 80, YearMonth.of(2026, 5), TODAY);
        return new BudgetService.BudgetRow(new Category(1, "Groceries", Scope.PRIVATE, false), progress, List.of(months));
    }

    @Test
    void theCommittedAmountSplitsIntoWhatIsOverdueAndWhatIsDueLater() {
        BudgetService.BudgetRow row = row(month(1, 2500, LocalDate.of(2026, 5, 1), true), month(2, 1000, LocalDate.of(2026, 5, 20), false),
                month(3, 300, LocalDate.of(2026, 5, 15), false));

        assertThat(row.committedCents()).isEqualTo(3800);
        assertThat(row.overdueCommittedCents()).isEqualTo(2500);
        assertThat(row.dueLaterCommittedCents()).isEqualTo(1300);
        assertThat(row.overdueCommittedCents() + row.dueLaterCommittedCents()).as("the two parts add up to the committed amount").isEqualTo(row.committedCents());
    }

    @Test
    void nothingOverdueMeansTheWholeCommittedAmountIsDueLaterAndNothingCommittedMeansZeros() {
        BudgetService.BudgetRow later = row(month(1, 2500, LocalDate.of(2026, 5, 20), false));
        assertThat(later.overdueCommittedCents()).isZero();
        assertThat(later.dueLaterCommittedCents()).isEqualTo(2500);

        BudgetService.BudgetRow none = row();
        assertThat(none.overdueCommittedCents()).isZero();
        assertThat(none.dueLaterCommittedCents()).isZero();
    }
}
