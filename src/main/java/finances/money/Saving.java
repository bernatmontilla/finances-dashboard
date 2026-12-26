package finances.money;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;

/**
 * The rules of a savings goal (issue #126), the only place where progress, what is still needed, the monthly amount and "under water"
 * are worked out. Pure rules on plain values in whole cents: the day is an argument, nothing reads a clock or a database, nothing logs.
 * Months are counted as {@link Reserving#monthsLeft} counts them, because a goal mirrors a reservation.
 */
public final class Saving {

    private Saving() {
    }

    /** A balance below zero shows no progress: the goal has nothing set aside yet. */
    public static long progress(long shareOrBalance) {
        return Math.max(0, shareOrBalance);
    }

    /** What is still needed to reach the target; zero once it is reached or passed. */
    public static long stillNeeded(long target, long progress) {
        return Math.max(0, Math.subtractExact(target, progress));
    }

    /** Whole percent of the target, truncated; empty when the product would not fit a {@code long} (the page then leaves it out). */
    public static OptionalInt percent(long target, long progress) {
        try {
            long percent = Math.multiplyExact(progress, 100L) / target;
            return percent > Integer.MAX_VALUE ? OptionalInt.empty() : OptionalInt.of((int) percent);
        } catch (ArithmeticException e) {
            return OptionalInt.empty();
        }
    }

    /**
     * What to put aside each month from {@code today} to the target date: what is still needed over the whole months left, rounded up.
     * Empty when there is no date, the date is not after today, or nothing is still needed.
     */
    public static OptionalLong monthly(long stillNeeded, LocalDate today, LocalDate targetDate) {
        if (targetDate == null || !today.isBefore(targetDate) || stillNeeded <= 0) {
            return OptionalLong.empty();
        }
        return OptionalLong.of(Math.ceilDiv(stillNeeded, Reserving.monthsLeft(today, targetDate)));
    }

    /** An open goal without a share: it takes what the balance leaves for it (docs/decisions/goals-and-budgets-little-upkeep.md). */
    public record Unshared(long id, long target, LocalDate targetDate, boolean paused) {
    }

    /** The order in which goals without a share are filled: a paused one last, then the earliest date first and no date after them, then the oldest goal. */
    private static final Comparator<Unshared> FILL_ORDER = Comparator.comparing(Unshared::paused)
            .thenComparing(Unshared::targetDate, Comparator.nullsLast(Comparator.naturalOrder())).thenComparingLong(Unshared::id);

    /**
     * What each goal without a share holds of {@code rest} (the balance without the shares of the other goals), by id in the order they are filled: one
     * goal is filled up to its target before the next one gets anything, and what is over stays with no goal.
     */
    public static Map<Long, Long> fill(long rest, List<Unshared> goals) {
        Map<Long, Long> held = new LinkedHashMap<>();
        long left = Math.max(0, rest);
        for (Unshared goal : goals.stream().sorted(FILL_ORDER).toList()) {
            long takes = Math.min(left, goal.target());
            held.put(goal.id(), takes);
            left -= takes;
        }
        return held;
    }

    /** The pace of saving is measured over at most this many months. */
    public static final int PACE_MONTHS = 6;

    /** A balance that is known for a shorter time than this says nothing about a pace. */
    public static final int PACE_MIN_DAYS = 60;

    /**
     * How much a balance grew in a month of average length (365.25 days a year) between two days; below zero when it fell. Empty when the days are
     * closer than {@value #PACE_MIN_DAYS} days, or the figures would not fit.
     */
    public static OptionalLong pace(long before, LocalDate from, long now, LocalDate to) {
        long days = ChronoUnit.DAYS.between(from, to);
        if (days < PACE_MIN_DAYS) {
            return OptionalLong.empty();
        }
        try {
            return OptionalLong.of(Math.multiplyExact(Math.subtractExact(now, before), 36_525L) / Math.multiplyExact(days, 1_200L));
        } catch (ArithmeticException e) {
            return OptionalLong.empty();
        }
    }

    /**
     * The month in which {@code toGo} has been saved at a pace, counted from the day of the balance and never before {@code today}'s month. Empty when
     * the balance does not grow or it would take longer than a goal may be set ahead.
     */
    public static Optional<YearMonth> reachedIn(long toGo, long paceAMonth, LocalDate balanceDate, LocalDate today) {
        if (paceAMonth <= 0) {
            return Optional.empty();
        }
        long months = Math.ceilDiv(Math.max(0, toGo), paceAMonth);
        if (months > Reserving.MAX_YEARS_AHEAD * 12L) {
            return Optional.empty();
        }
        YearMonth reached = YearMonth.from(balanceDate.plusMonths(months));
        YearMonth thisMonth = YearMonth.from(today);
        return Optional.of(reached.isBefore(thisMonth) ? thisMonth : reached);
    }

    /** An open goal with a date that is before today: it stays open and is flagged. */
    public static boolean pastDate(LocalDate targetDate, LocalDate today) {
        return targetDate != null && today.isAfter(targetDate);
    }

    /** What is assigned to goals; refused (never wrapped) when the sum does not fit. */
    public static long assigned(long... shares) {
        long total = 0;
        for (long share : shares) {
            total = Math.addExact(total, share);
        }
        return total;
    }

    /** A balance below zero holds nothing for goals: the same limit a share is checked against when it is saved. */
    private static long available(long balance) {
        return Math.max(0, balance);
    }

    /** The balance is below what is assigned: the shares are kept as they are and shown as under water. Nothing assigned is never under water. */
    public static boolean underWater(long balance, long assigned) {
        return assigned > available(balance);
    }

    /** How much is missing for the assigned shares to be covered; zero when they are. */
    public static long shortfall(long balance, long assigned) {
        return Math.max(0, Math.subtractExact(assigned, available(balance)));
    }

    /** What is not assigned to any goal; never negative (see {@link #shortfall}). */
    public static long unassigned(long balance, long assigned) {
        return Math.max(0, Math.subtractExact(available(balance), assigned));
    }
}
