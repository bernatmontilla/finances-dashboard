package finances.categories;

import java.time.LocalDate;
import java.time.YearMonth;

/**
 * How one budget stands in one month (issue #119): what is left, whether it is near or over, whether spending is on track for the day of
 * the month. Pure and in whole cents with {@code Math.*Exact} (hard rule 8): a percentage is worked out only to show it and decides
 * nothing; every comparison multiplies instead of dividing. Spent may be below zero (a refund) and is taken as it is.
 *
 * @param left the limit minus what was spent; negative when over
 * @param over what was spent is more than the limit
 * @param near not over, and what was spent is at least the near percent of the limit
 * @param pace {@link Pace#NONE} for any month but the current one
 * @param percent what was spent as a whole percent of the limit, rounded down; 0 when nothing (or less) was spent
 */
public record BudgetProgress(long spentCents, long limitCents, long leftCents, boolean over, boolean near, Pace pace, int percent) {

    /** Spending against the line a limit spread evenly over the days of the month draws. */
    public enum Pace {
        /** Not asked: a month that is over or not begun has no pace. */
        NONE,
        ON_TRACK,
        AHEAD
    }

    public static BudgetProgress of(long spentCents, long limitCents, int nearPercent, YearMonth month, LocalDate today) {
        if (limitCents <= 0) {
            throw new IllegalArgumentException("A limit is more than zero.");
        }
        long left = Math.subtractExact(limitCents, spentCents);
        boolean over = spentCents > limitCents;
        boolean near = !over && Math.multiplyExact(spentCents, 100L) >= Math.multiplyExact(limitCents, (long) nearPercent);
        Pace pace = Pace.NONE;
        if (YearMonth.from(today).equals(month)) {
            boolean onTrack = Math.multiplyExact(spentCents, (long) month.lengthOfMonth())
                    <= Math.multiplyExact(limitCents, (long) today.getDayOfMonth());
            pace = onTrack ? Pace.ON_TRACK : Pace.AHEAD;
        }
        int percent = spentCents <= 0 ? 0 : (int) Math.min(Integer.MAX_VALUE, Math.floorDiv(Math.multiplyExact(spentCents, 100L), limitCents));
        return new BudgetProgress(spentCents, limitCents, left, over, near, pace, percent);
    }
}
