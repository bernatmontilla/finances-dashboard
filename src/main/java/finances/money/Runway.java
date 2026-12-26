package finances.money;

import java.time.YearMonth;
import java.util.HashMap;
import java.util.Map;
import java.util.OptionalLong;

/**
 * Runway (issue #127, {@code docs/decisions/127-runway.md}): how many months what is in the savings would cover the average monthly
 * spending. Pure rules on plain values: no clock, no database, no web layer, nothing logs, all on whole cents with {@code Math.*Exact}.
 * The service gathers the facts and this class decides; a view only shows what it says. The figure is an estimate and is rounded down to
 * one decimal, so it never promises more than the savings cover.
 */
public final class Runway {

    private Runway() {
    }

    /** Why there is no figure, or {@code OK} when there is one. */
    public enum Status {
        OK,
        /** A counted account has no balance: unknown is never zero. */
        UNKNOWN_BALANCE,
        /** No full month of history to average over. */
        NO_HISTORY,
        /** The average spending is zero or below: there is nothing to divide by. */
        NO_SPENDING,
        /** A sum or the figure does not fit in whole cents. */
        TOO_LARGE
    }

    /**
     * The runway of one set of savings. {@code months} is the n of the average (0 to 12). {@code averageCents} and {@code tenths} are
     * meaningful only when {@code status} allows it: the average from {@code NO_SPENDING} on (it is the reason), {@code tenths} when
     * {@code OK}. {@code tenths} is the runway in tenths of a month, rounded down; 0 when the savings are zero or below.
     */
    public record Result(Status status, int months, long averageCents, long tenths) {

        public boolean shown() {
            return status == Status.OK;
        }

        /** The months as one decimal, "8.1", or "8,1" in a language with a decimal comma. */
        public String monthsText() {
            return Regional.language().decimalText(tenths / 10 + "." + tenths % 10);
        }
    }

    /** What was spent in each month over all categories, "no category" included; throws {@link ArithmeticException} when a sum does not fit. */
    public static Map<YearMonth, Long> monthlyTotals(Map<YearMonth, Map<Long, Long>> spent) {
        Map<YearMonth, Long> totals = new HashMap<>();
        for (Map.Entry<YearMonth, Map<Long, Long>> month : spent.entrySet()) {
            long total = 0;
            for (long cents : month.getValue().values()) {
                total = Math.addExact(total, cents);
            }
            totals.put(month.getKey(), total);
        }
        return totals;
    }

    /**
     * The runway of {@code savingsCents} (empty: a counted account has no balance) against the average of the {@code months} full months
     * before {@code before} (the first of them is the month right before it). A month that is not in {@code monthlySpent} had no spending.
     * The average is rounded to the nearest cent as the monthly review does; the months figure is {@code savings / average} rounded down
     * to a tenth, 0.0 when the savings are zero or below.
     */
    public static Result of(OptionalLong savingsCents, Map<YearMonth, Long> monthlySpent, YearMonth before, int months) {
        if (months <= 0) {
            return new Result(savingsCents.isEmpty() ? Status.UNKNOWN_BALANCE : Status.NO_HISTORY, 0, 0, 0);
        }
        try {
            long sum = 0;
            for (int back = 1; back <= months; back++) {
                sum = Math.addExact(sum, monthlySpent.getOrDefault(before.minusMonths(back), 0L));
            }
            long average = MonthlyReview.average(sum, months);
            if (savingsCents.isEmpty()) {
                return new Result(Status.UNKNOWN_BALANCE, months, average, 0);
            }
            if (average <= 0) {
                return new Result(Status.NO_SPENDING, months, average, 0);
            }
            long savings = savingsCents.getAsLong();
            if (savings <= 0) {
                return new Result(Status.OK, months, average, 0);
            }
            return new Result(Status.OK, months, average, Math.multiplyExact(savings, 10L) / average);
        } catch (ArithmeticException e) {
            return new Result(Status.TOO_LARGE, months, 0, 0);
        }
    }

    /** The result when the monthly totals themselves do not fit. */
    public static Result tooLarge(int months) {
        return new Result(Status.TOO_LARGE, months, 0, 0);
    }
}
