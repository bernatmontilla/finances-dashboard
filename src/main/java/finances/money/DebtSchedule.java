package finances.money;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;

/**
 * What a debt costs and when it ends (issue #125): month by month from a balance the lender gave and the terms the owner entered. Pure
 * rules on plain values: no clock, no database, no web layer, and whole cents in {@code long} only (hard rule 8), so no {@code double},
 * {@code float} or decimal. The decision is written in {@code docs/decisions/125-debt-terms.md}.
 *
 * <p>One step per month, on the last day of the month. In a step the interest of the month is added to the balance and then the
 * payment is taken off. The terms of a step are those with the newest {@code appliesFrom} on or before the day of the step; a month
 * whose last day comes before the first terms has no step. A balance dated D already includes every step dated on or before D: the
 * steps after it start with the first month-end after D (D itself when D is not a month-end, else the next one).
 *
 * <p>The one rounding rule: {@code interest = (balance * rate + 600_000) / 1_200_000} with the rate in thousandths of a percent and
 * everything in cents, that is the annual rate divided by twelve, rounded half up to the cent. The last payment is the smaller of the
 * payment and what is owed, so the balance ends at exactly zero. Any multiplication or sum that does not fit a {@code long} throws an
 * {@link ArithmeticException}; nothing wraps.
 *
 * <p>Linked payments (issue #287, {@link Paid}): a month in which the owner linked a payment takes the sum of the links booked in it
 * after the date the calculation starts from, instead of the payment of the terms; any other month takes the payment of the terms. A
 * payment booked on or before the date of a balance is already in that balance. Without links every figure is as it was in #125.
 */
public final class DebtSchedule {

    /** A projection stops after this many years (a payoff later than that is shown as such, not as a date). */
    public static final int MAX_YEARS = 35;

    private static final long HALF_A_TWELFTH = 600_000;
    private static final long A_TWELFTH_OF_ONE_HUNDRED_PERCENT = 1_200_000;

    private DebtSchedule() {
    }

    /** The terms from a day on: the yearly rate in thousandths of a percent ({@code 2565} is 2.565%) and the monthly payment in cents. */
    public record Terms(LocalDate appliesFrom, long rateThousandths, long paymentCents) {
    }

    /** A balance the lender gave: the amount owed on a day. */
    public record Balance(LocalDate day, long cents) {
    }

    /** A payment the owner linked to a transaction: the day it was booked and what was paid, in positive cents. */
    public record Paid(LocalDate day, long cents) {
    }

    /** One month: the interest added, the payment taken (never more than was owed) and what is owed afterwards. */
    public record Step(LocalDate day, long interestCents, long paymentCents, long balanceCents) {
    }

    /** The interest of one month of a balance, the one rounding rule. */
    public static long interest(long balanceCents, long rateThousandths) {
        long product = Math.multiplyExact(balanceCents, rateThousandths);
        return Math.addExact(product, HALF_A_TWELFTH) / A_TWELFTH_OF_ONE_HUNDRED_PERCENT;
    }

    /** The terms in force on a day: the newest {@code appliesFrom} on or before it. {@code sorted} is oldest first. */
    public static Optional<Terms> termsOn(List<Terms> sorted, LocalDate day) {
        Terms found = null;
        for (Terms terms : sorted) {
            if (!terms.appliesFrom().isAfter(day)) {
                found = terms;
            }
        }
        return Optional.ofNullable(found);
    }

    private static YearMonth firstMonthAfter(LocalDate day) {
        YearMonth month = YearMonth.from(day);
        return day.equals(month.atEndOfMonth()) ? month.plusMonths(1) : month;
    }

    /**
     * What is taken in the month of {@code day} when the calculation runs from a balance dated {@code from}: the sum of the payments
     * linked in that month and booked after {@code from} when the month has any link (even all before {@code from}: they are in the
     * balance), else the payment of the terms.
     */
    private static long taken(LocalDate day, LocalDate from, long termsPayment, List<Paid> paid) {
        YearMonth month = YearMonth.from(day);
        long sum = 0;
        boolean linked = false;
        for (Paid link : paid) {
            if (YearMonth.from(link.day()).equals(month)) {
                linked = true;
                if (link.day().isAfter(from)) {
                    sum = Math.addExact(sum, link.cents());
                }
            }
        }
        return linked ? sum : termsPayment;
    }

    /** One step, or null when no terms apply on its day. */
    private static Step step(LocalDate day, long balance, List<Terms> sorted, LocalDate from, List<Paid> paid) {
        Optional<Terms> terms = termsOn(sorted, day);
        if (terms.isEmpty()) {
            return null;
        }
        long owed = Math.addExact(balance, interest(balance, terms.get().rateThousandths()));
        long interest = owed - balance;
        long payment = Math.min(taken(day, from, terms.get().paymentCents(), paid), owed);
        return new Step(day, interest, payment, owed - payment);
    }

    /**
     * The steps after a balance up to and including {@code through}, oldest first; it stops when the balance reaches zero. Empty when no
     * month-end falls in between, or no terms apply yet, or nothing is owed.
     *
     * @throws ArithmeticException when an amount does not fit a {@code long}
     */
    public static List<Step> steps(Balance from, List<Terms> sorted, LocalDate through) {
        return steps(from, sorted, through, List.of());
    }

    /** The same with the payments the owner linked (issue #287): see the class comment for what a month with a link takes. */
    public static List<Step> steps(Balance from, List<Terms> sorted, LocalDate through, List<Paid> paid) {
        List<Step> steps = new ArrayList<>();
        long balance = from.cents();
        YearMonth month = firstMonthAfter(from.day());
        while (balance > 0 && !month.atEndOfMonth().isAfter(through)) {
            Step step = step(month.atEndOfMonth(), balance, sorted, from.day(), paid);
            if (step != null) {
                steps.add(step);
                balance = step.balanceCents();
            }
            month = month.plusMonths(1);
        }
        return steps;
    }

    // ----- the projection

    /** How a projection ended. */
    public enum Outcome {
        /** The balance reaches zero: {@code payoff} is the month-end of the last payment. */
        PAID_OFF,
        /** Nothing is owed. */
        ALREADY_PAID,
        /** No terms are entered. */
        NO_TERMS,
        /** The balance is still above zero 35 years ({@link #MAX_YEARS}) from today. */
        TOO_LONG,
        /** The last terms pay something, but not more than the interest: the balance never goes down. */
        DOES_NOT_COVER,
        /** The last terms are a pause: no payment, and no end entered. */
        PAUSED_NO_END,
        /** An amount does not fit a {@code long}. */
        TOO_LARGE
    }

    /** @param payoff the day (a month-end) the balance reaches zero; only for {@link Outcome#PAID_OFF}, else null */
    public record Projection(Outcome outcome, LocalDate payoff, long interestToPay) {
    }

    /**
     * Runs the terms forward from the newest balance. The interest still to pay is the interest of the steps dated after
     * {@code today}; the steps between the balance and today are in the run (the balance may be old) but are not "still to pay".
     */
    public static Projection project(Balance newest, List<Terms> sorted, LocalDate today) {
        if (sorted.isEmpty()) {
            return new Projection(Outcome.NO_TERMS, null, 0);
        }
        if (newest.cents() == 0) {
            return new Projection(Outcome.ALREADY_PAID, null, 0);
        }
        LocalDate limit = today.plusYears(MAX_YEARS);
        Terms last = sorted.getLast();
        long balance = newest.cents();
        long toPay = 0;
        YearMonth month = firstMonthAfter(newest.day());
        try {
            while (true) {
                LocalDate day = month.atEndOfMonth();
                if (day.isAfter(limit)) {
                    return new Projection(Outcome.TOO_LONG, null, 0);
                }
                Step step = step(day, balance, sorted, newest.day(), List.of());
                month = month.plusMonths(1);
                if (step == null) {
                    continue;
                }
                Terms used = termsOn(sorted, day).orElseThrow();
                if (used.equals(last) && used.paymentCents() <= step.interestCents()) {
                    return new Projection(used.paymentCents() == 0 ? Outcome.PAUSED_NO_END : Outcome.DOES_NOT_COVER, null, 0);
                }
                if (day.isAfter(today)) {
                    toPay = Math.addExact(toPay, step.interestCents());
                }
                balance = step.balanceCents();
                if (balance == 0) {
                    return new Projection(Outcome.PAID_OFF, day, toPay);
                }
            }
        } catch (ArithmeticException e) {
            return new Projection(Outcome.TOO_LARGE, null, 0);
        }
    }

    // ----- what the figures of the past say

    /**
     * The interest of one calendar year: the interest of the steps dated in that year and on or before {@code today}, each calculated
     * from the balance before it. Every balance the lender gave starts the calculation again (the lender wins): the steps of a balance
     * run up to the next balance, the steps of the newest one up to today. Empty when no step falls in the year (no balance or no terms
     * then).
     *
     * @param tooLarge an amount did not fit a {@code long}: no figure
     * @param from the first month of the year with a step; the figure is of the months from there on (January: the whole year)
     */
    public record YearInterest(boolean tooLarge, long cents, YearMonth from) {
    }

    /** @param balances one per day, oldest first */
    public static Optional<YearInterest> interestInYear(List<Balance> balances, List<Terms> sorted, int year, LocalDate today) {
        return interestInYear(balances, sorted, year, today, List.of());
    }

    /** The same with the payments the owner linked (issue #287). */
    public static Optional<YearInterest> interestInYear(List<Balance> balances, List<Terms> sorted, int year, LocalDate today, List<Paid> paid) {
        try {
            long total = 0;
            YearMonth first = null;
            for (Step step : chain(balances, sorted, today, paid)) {
                if (step.day().getYear() == year) {
                    total = Math.addExact(total, step.interestCents());
                    if (first == null) {
                        first = YearMonth.from(step.day());
                    }
                }
            }
            return first == null ? Optional.empty() : Optional.of(new YearInterest(false, total, first));
        } catch (ArithmeticException e) {
            return Optional.of(new YearInterest(true, 0, null));
        }
    }

    /** Every step from the first balance to today, each balance starting the calculation again. */
    private static List<Step> chain(List<Balance> balances, List<Terms> sorted, LocalDate today, List<Paid> paid) {
        List<Step> all = new ArrayList<>();
        for (int i = 0; i < balances.size(); i++) {
            LocalDate through = i + 1 < balances.size() ? balances.get(i + 1).day() : today;
            for (Step step : steps(balances.get(i), sorted, through, paid)) {
                if (!step.day().isAfter(today)) {
                    all.add(step);
                }
            }
        }
        return all;
    }

    /** The newest balance minus what the calculation from the one before expected on its day. */
    public record Difference(boolean tooLarge, long cents) {
    }

    /**
     * What the lender's newest balance differs from the calculation by: the balance before it, run forward over the terms to the day
     * of the newest one. Empty when there is no earlier balance, or no step falls between the two (nothing was expected).
     */
    public static Optional<Difference> difference(List<Balance> balances, List<Terms> sorted) {
        return difference(balances, sorted, List.of());
    }

    /** The same with the payments the owner linked (issue #287): the page must not contradict its own balance for today. */
    public static Optional<Difference> difference(List<Balance> balances, List<Terms> sorted, List<Paid> paid) {
        if (balances.size() < 2) {
            return Optional.empty();
        }
        Balance newest = balances.getLast();
        Balance before = balances.get(balances.size() - 2);
        try {
            List<Step> steps = steps(before, sorted, newest.day(), paid);
            if (steps.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(new Difference(false, Math.subtractExact(newest.cents(), steps.getLast().balanceCents())));
        } catch (ArithmeticException e) {
            return Optional.of(new Difference(true, 0));
        }
    }

    // ----- what the linked payments say (issue #287)

    /**
     * The balance for today: the newest balance the lender gave, run forward over the months with the linked payments, then the links
     * booked after both the newest balance and the last month-end (up to today) taken off. The interest of the month in progress is not
     * added: it comes at its month-end. Never below zero.
     *
     * @param tooLarge an amount did not fit a {@code long}: no figure
     * @param newestPaid the booking date of the newest link up to today
     */
    public record Today(boolean tooLarge, long cents, LocalDate newestPaid) {
    }

    /** Empty when there is no balance, no terms, or no link booked after the newest balance (up to {@code today}). */
    public static Optional<Today> balanceToday(List<Balance> balances, List<Terms> sorted, List<Paid> paid, LocalDate today) {
        if (balances.isEmpty() || sorted.isEmpty()) {
            return Optional.empty();
        }
        Balance newest = balances.getLast();
        LocalDate newestPaid = null;
        for (Paid link : paid) {
            if (link.day().isAfter(newest.day()) && !link.day().isAfter(today) && (newestPaid == null || link.day().isAfter(newestPaid))) {
                newestPaid = link.day();
            }
        }
        if (newestPaid == null) {
            return Optional.empty();
        }
        try {
            long balance = newest.cents();
            LocalDate since = newest.day();
            List<Step> steps = steps(newest, sorted, today, paid);
            if (!steps.isEmpty()) {
                balance = steps.getLast().balanceCents();
                since = steps.getLast().day();
            }
            for (Paid link : paid) {
                if (link.day().isAfter(since) && !link.day().isAfter(today)) {
                    balance = Math.max(0, Math.subtractExact(balance, link.cents()));
                }
            }
            return Optional.of(new Today(false, balance, newestPaid));
        } catch (ArithmeticException e) {
            return Optional.of(new Today(true, 0, newestPaid));
        }
    }

    /**
     * The months, oldest first, that have a step on or before {@code today}, are in or after the month of the first link and have no
     * link: they took the payment of the terms (a pause: nothing). The page names them so a link that is missing is never silent.
     */
    public static List<YearMonth> assumedMonths(List<Balance> balances, List<Terms> sorted, List<Paid> paid, LocalDate today) {
        TreeSet<YearMonth> linked = new TreeSet<>();
        for (Paid link : paid) {
            if (!link.day().isAfter(today)) {
                linked.add(YearMonth.from(link.day()));
            }
        }
        if (linked.isEmpty()) {
            return List.of();
        }
        List<YearMonth> assumed = new ArrayList<>();
        try {
            for (Step step : chain(balances, sorted, today, paid)) {
                YearMonth month = YearMonth.from(step.day());
                if (!month.isBefore(linked.first()) && !linked.contains(month)) {
                    assumed.add(month);
                }
            }
        } catch (ArithmeticException e) {
            return List.of(); // the page says "too large" for the figures; nothing is named from a calculation that does not fit
        }
        return assumed;
    }
}
