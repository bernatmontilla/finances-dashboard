package finances.categories;

import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.TreeSet;

/**
 * Which limit applies in a month, and how merging two categories combines their limits (issue #119, docs/decisions/119-budgets.md). Pure:
 * no database, no clock. A budget is a list of steps, each meaning "from this month on, the limit is X"; a step without a limit means the
 * budget was removed from that month on. The limit of a month is the step with the greatest month not after it.
 */
public final class BudgetHistory {

    private BudgetHistory() {
    }

    /**
     * One step of a budget.
     *
     * @param from the first month the limit applies in
     * @param limitCents the monthly limit in cents (more than 0), or null when the budget was removed from this month on
     */
    public record Step(YearMonth from, Long limitCents) {

        public Step {
            Objects.requireNonNull(from);
            if (limitCents != null && limitCents <= 0) {
                throw new IllegalArgumentException("A limit is more than zero.");
            }
        }
    }

    /** The limit that applies in {@code month}: empty before the first step and after a removal. The steps may be in any order. */
    public static OptionalLong limitIn(List<Step> steps, YearMonth month) {
        Step latest = null;
        for (Step step : steps) {
            if (!step.from().isAfter(month) && (latest == null || step.from().isAfter(latest.from()))) {
                latest = step;
            }
        }
        return latest == null || latest.limitCents() == null ? OptionalLong.empty() : OptionalLong.of(latest.limitCents());
    }

    /**
     * What the steps of a category become when another category is merged into it: after the merge its spending includes the merged
     * category's, so at every month either of them has a step the limit is the sum of the two limits that applied then. A limit that
     * is missing or removed counts as nothing, and nothing plus nothing stays a removal. Sorted by month.
     */
    public static List<Step> combine(List<Step> target, List<Step> merged) {
        TreeSet<YearMonth> boundaries = new TreeSet<>(Comparator.naturalOrder());
        target.forEach(step -> boundaries.add(step.from()));
        merged.forEach(step -> boundaries.add(step.from()));
        List<Step> combined = new ArrayList<>();
        for (YearMonth month : boundaries) {
            OptionalLong mine = limitIn(target, month);
            OptionalLong theirs = limitIn(merged, month);
            Long sum = mine.isEmpty() && theirs.isEmpty() ? null : Math.addExact(mine.orElse(0), theirs.orElse(0));
            combined.add(new Step(month, sum));
        }
        return combined;
    }
}
