package finances.money;

import java.time.LocalDate;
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
