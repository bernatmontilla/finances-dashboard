package finances.categories;

import java.time.LocalDate;
import java.time.YearMonth;

/**
 * How one budget stands in one month (issue #119): what is left, whether it is near or over, whether spending is on track for the day of
 * the month. Pure and in whole cents with {@code Math.*Exact} (hard rule 8): a percentage is worked out only to show it and decides
 * nothing; every comparison multiplies instead of dividing. Spent may be below zero (a refund) and is taken as it is.
 *
 * <p>Issue #194: {@code committedCents} is what the private fixed costs of the category that are still to come this month will take (0 for
 * any other month). It lowers what is left and counts towards near and over, as money that is already spoken for; pace and percent
 * stay on what was spent, because they say how fast money goes and committed money has not gone yet.
 *
 * @param committedCents the fixed costs still to come this month, in this category; 0 when none
 * @param left the limit minus what was spent and what is committed; negative when over
 * @param over what was spent and what is committed together are more than the limit
 * @param near not over, and what was spent and what is committed together are at least the near percent of the limit
 * @param pace {@link Pace#NONE} for any month but the current one
 * @param percent what was spent as a whole percent of the limit, rounded down; 0 when nothing (or less) was spent
 */
public record BudgetProgress(long spentCents, long committedCents, long limitCents, long leftCents, boolean over, boolean near, Pace pace, int percent) {

    /** Spending against the line a limit spread evenly over the days of the month draws. */
    public enum Pace {
        /** Not asked: a month that is over or not begun has no pace. */
        NONE,
        ON_TRACK,
        AHEAD
    }

    public static BudgetProgress of(long spentCents, long limitCents, int nearPercent, YearMonth month, LocalDate today) {
        return of(spentCents, 0L, limitCents, nearPercent, month, today);
    }

    public static BudgetProgress of(long spentCents, long committedCents, long limitCents, int nearPercent, YearMonth month,
            LocalDate today) {
        if (limitCents <= 0) {
            throw new IllegalArgumentException("A limit is more than zero.");
        }
        if (committedCents < 0) {
            throw new IllegalArgumentException("What is committed is not below zero.");
        }
        long taken = Math.addExact(spentCents, committedCents);
        long left = Math.subtractExact(limitCents, taken);
        boolean over = taken > limitCents;
        boolean near = !over && Math.multiplyExact(taken, 100L) >= Math.multiplyExact(limitCents, (long) nearPercent);
        Pace pace = Pace.NONE;
        if (YearMonth.from(today).equals(month)) {
            boolean onTrack = Math.multiplyExact(spentCents, (long) month.lengthOfMonth())
                    <= Math.multiplyExact(limitCents, (long) today.getDayOfMonth());
            pace = onTrack ? Pace.ON_TRACK : Pace.AHEAD;
        }
        int percent = spentCents <= 0 ? 0 : (int) Math.min(Integer.MAX_VALUE, Math.floorDiv(Math.multiplyExact(spentCents, 100L), limitCents));
        return new BudgetProgress(spentCents, committedCents, limitCents, left, over, near, pace, percent);
    }

    /**
     * What a budget bar draws (issue #416): what was spent (0 when below zero) plus what is committed, as a whole percent of the limit,
     * rounded down. Not capped: the view caps it at the bar's length. A picture only; percent, pace, near and over do not read it.
     */
    public int drawnPercent() {
        long drawn = Math.addExact(Math.max(spentCents, 0L), committedCents);
        return (int) Math.min(Integer.MAX_VALUE, Math.floorDiv(Math.multiplyExact(drawn, 100L), limitCents));
    }

    /**
     * How far through the month we are, as a whole percent rounded down (issue #312): where a line sits on a budget bar so spending can be
     * seen against the days. It is the same share the pace rule uses ({@code day / length of month}); -1 for any month but the current one,
     * which has no such line. A picture only: it decides nothing.
     */
    public static int monthElapsedPercent(YearMonth month, LocalDate today) {
        if (!YearMonth.from(today).equals(month)) {
            return -1;
        }
        return (int) Math.floorDiv(Math.multiplyExact((long) today.getDayOfMonth(), 100L), (long) month.lengthOfMonth());
    }
}
