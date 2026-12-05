package finances.money;

import finances.money.DebtSchedule.Projection;
import finances.money.DebtSchedule.YearInterest;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The debt figures of all debt accounts together (issue #289): adds up what {@link DebtSchedule} says per debt, and changes none of its
 * rules. Pure rules on plain values: no clock, no database, no web layer, whole cents in {@code long} only (hard rule 8).
 *
 * <p>The interest of a year counts a debt only when its own {@link DebtSchedule#interestInYear} has a figure that fits, the figure its
 * account page shows. Every other debt is left out with its reason and is named, so the total is never taken for the interest of all
 * debts when it is not; with none counted there is no figure, never 0. A counted debt whose year starts after January makes the total
 * one of fewer months, and that is reported. The debt-free month is the latest payoff month, and only when every debt has one; otherwise
 * each debt without one is named with its reason. A sum that does not fit a {@code long} is "too large", never a wrapped number.
 */
public final class DebtTotal {

    private DebtTotal() {
    }

    /**
     * One debt account as the schedule saw it. {@code projection} is null while there is no balance; {@code hasTerms} is false while no
     * terms are entered. {@code thisYear} and {@code lastYear} are what {@link DebtSchedule#interestInYear} returned (empty: no month).
     */
    public record Item(long id, String name, boolean hasBalance, boolean hasTerms, Optional<YearInterest> thisYear, Optional<YearInterest> lastYear,
            Projection projection) {
    }

    /** Why a figure of a debt is missing. {@code NO_MONTH} is for interest only; the last three are for the payoff only. */
    public enum Reason {
        NO_BALANCE, NO_TERMS, NO_MONTH, TOO_LARGE, DOES_NOT_COVER, PAUSED_NO_END, TOO_LONG
    }

    /** The interest of one year of one debt: {@code reason} is null when it counts, then {@code cents} and {@code from} are meaningful. */
    public record Interest(Reason reason, long cents, YearMonth from) {

        public boolean counted() {
            return reason == null;
        }

        /** Whether the figure is of fewer than twelve months. */
        public boolean startsLate() {
            return counted() && from.getMonthValue() != 1;
        }
    }

    /**
     * The payoff of one debt: {@code reason} is null when it has an end, then {@code month} is the month of the last step, or null when
     * nothing is owed, and {@code interestToPay} is the interest of the steps still to come (issue #338; 0 when nothing is owed, and
     * meaningless without an end).
     */
    public record Payoff(Reason reason, YearMonth month, long interestToPay) {

        public Payoff(Reason reason, YearMonth month) {
            this(reason, month, 0);
        }

        public boolean hasEnd() {
            return reason == null;
        }

        public boolean owesNothing() {
            return reason == null && month == null;
        }
    }

    /** One debt with its three figures. */
    public record Debt(long id, String name, Interest thisYear, Interest lastYear, Payoff payoff) {
    }

    /** Whether a figure is there: no debt counted, the sum, or a sum that does not fit. */
    public enum Status {
        NONE, KNOWN, TOO_LARGE
    }

    /**
     * The interest of one year over the debts counted.
     *
     * @param cents meaningful only when {@code status} is {@link Status#KNOWN}
     * @param counted how many debts are in the sum, of {@code debts} in all
     * @param missingMonths a debt counted has a year that starts after January
     */
    public record Year(Status status, long cents, int counted, int debts, boolean missingMonths) {

        public boolean partial() {
            return counted > 0 && counted < debts;
        }
    }

    /** What is known of the day all debts are paid off: a month, nothing owed, or no date. */
    public enum FreeStatus {
        MONTH, NOTHING_OWED, NONE
    }

    /** @param month only for {@link FreeStatus#MONTH}, the latest payoff month; {@code withoutEnd} are the debts that have none, when the status is NONE */
    public record DebtFree(FreeStatus status, YearMonth month, List<Debt> withoutEnd) {

        public DebtFree {
            withoutEnd = List.copyOf(withoutEnd);
        }
    }

    /**
     * @param debts the debt accounts, in the order given
     * @param toPay the interest still to pay over the debts that have a payoff month (issue #338); the others are the debts without an end
     *         that {@code debtFree} names. Only {@code status}, {@code cents}, {@code counted} and {@code debts} are meant; there is no year.
     */
    public record Outcome(List<Debt> debts, Year thisYear, Year lastYear, DebtFree debtFree, Year toPay) {

        public Outcome {
            debts = List.copyOf(debts);
        }
    }

    public static Outcome of(List<Item> items) {
        List<Debt> debts = new ArrayList<>();
        for (Item item : items) {
            debts.add(new Debt(item.id(), item.name(), interest(item, item.thisYear()), interest(item, item.lastYear()), payoff(item)));
        }
        return new Outcome(debts, year(debts, true), year(debts, false), debtFree(debts), toPay(debts));
    }

    private static Interest interest(Item item, Optional<YearInterest> year) {
        if (!item.hasBalance()) {
            return new Interest(Reason.NO_BALANCE, 0, null);
        }
        if (!item.hasTerms()) {
            return new Interest(Reason.NO_TERMS, 0, null);
        }
        if (year.isEmpty()) {
            return new Interest(Reason.NO_MONTH, 0, null);
        }
        if (year.get().tooLarge()) {
            return new Interest(Reason.TOO_LARGE, 0, null);
        }
        return new Interest(null, year.get().cents(), year.get().from());
    }

    private static Payoff payoff(Item item) {
        if (!item.hasBalance()) {
            return new Payoff(Reason.NO_BALANCE, null);
        }
        if (!item.hasTerms() || item.projection() == null) {
            return new Payoff(Reason.NO_TERMS, null);
        }
        Projection projection = item.projection();
        return switch (projection.outcome()) {
            case PAID_OFF -> new Payoff(null, YearMonth.from(projection.payoff()), projection.interestToPay());
            case ALREADY_PAID -> new Payoff(null, null);
            case NO_TERMS -> new Payoff(Reason.NO_TERMS, null);
            case TOO_LONG -> new Payoff(Reason.TOO_LONG, null);
            case DOES_NOT_COVER -> new Payoff(Reason.DOES_NOT_COVER, null);
            case PAUSED_NO_END -> new Payoff(Reason.PAUSED_NO_END, null);
            case TOO_LARGE -> new Payoff(Reason.TOO_LARGE, null);
        };
    }

    private static Year year(List<Debt> debts, boolean current) {
        int counted = 0;
        long cents = 0;
        boolean fits = true;
        boolean missingMonths = false;
        for (Debt debt : debts) {
            Interest interest = current ? debt.thisYear() : debt.lastYear();
            if (!interest.counted()) {
                continue;
            }
            counted++;
            missingMonths |= interest.startsLate();
            if (fits) {
                try {
                    cents = Math.addExact(cents, interest.cents());
                } catch (ArithmeticException e) {
                    fits = false;
                }
            }
        }
        if (counted == 0) {
            return new Year(Status.NONE, 0, 0, debts.size(), false);
        }
        return fits ? new Year(Status.KNOWN, cents, counted, debts.size(), missingMonths)
                : new Year(Status.TOO_LARGE, 0, counted, debts.size(), missingMonths);
    }

    /** The interest still to pay: each debt with an end adds its own figure (nothing owed adds 0); one that does not fit makes it "too large". */
    private static Year toPay(List<Debt> debts) {
        int counted = 0;
        long cents = 0;
        boolean fits = true;
        for (Debt debt : debts) {
            if (!debt.payoff().hasEnd()) {
                continue;
            }
            counted++;
            if (fits) {
                try {
                    cents = Math.addExact(cents, debt.payoff().interestToPay());
                } catch (ArithmeticException e) {
                    fits = false;
                }
            }
        }
        if (counted == 0) {
            return new Year(Status.NONE, 0, 0, debts.size(), false);
        }
        return fits ? new Year(Status.KNOWN, cents, counted, debts.size(), false) : new Year(Status.TOO_LARGE, 0, counted, debts.size(), false);
    }

    private static DebtFree debtFree(List<Debt> debts) {
        List<Debt> without = debts.stream().filter(debt -> !debt.payoff().hasEnd()).toList();
        if (!without.isEmpty()) {
            return new DebtFree(FreeStatus.NONE, null, without);
        }
        Optional<YearMonth> latest = debts.stream().map(debt -> debt.payoff().month()).filter(month -> month != null).max(YearMonth::compareTo);
        return latest.map(month -> new DebtFree(FreeStatus.MONTH, month, List.of())).orElseGet(() -> new DebtFree(FreeStatus.NOTHING_OWED, null, List.of()));
    }
}
