package finances.accounts;

import finances.money.Money;
import finances.money.Saving;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * The income of one calendar month (issue #118): per source what was expected, what was received and the difference, the incoming money
 * that belongs to no source ("other income") and the totals. Worked out when read from booked incoming transactions; only the owner's
 * choices and expected amounts are stored. All sums are whole cents through {@link Money}; no page adds anything.
 *
 * <p>{@code categorised} (issue #244) are the incoming rows of the month that rule 1 counts as a refund of their category (they have a
 * category or a split and no source claims them): they are in no figure of the month, listed so that the owner can still link one to a
 * source, which makes it income and takes it out of its category's spending.
 *
 * <p>{@code basis} is what the received figures rest on (hard rule 9): the private accounts in use and the oldest of their latest
 * deliveries, empty when there is no such account.
 */
public record IncomeMonth(YearMonth month, List<SourceMonth> sources, List<Received> other, List<Received> categorised, Money expectedTotal,
        Money receivedFromSources, Money otherTotal, Money allIncome, Optional<FixedCostBasis> basis) {

    /**
     * One incoming transaction as the income page lists it: {@code counterparty} is the shown one (may be null), {@code counted} the month it
     * counts for and {@code byHand} whether the owner chose that.
     */
    public record Received(long transactionId, LocalDate booked, String counterparty, long accountId, String accountName, Money amount,
            YearMonth counted, boolean byHand) {

        /** The months a hand link may name: the booking month, the one before and the one after. */
        public List<YearMonth> linkMonths() {
            YearMonth bookedIn = YearMonth.from(booked);
            return List.of(bookedIn, bookedIn.minusMonths(1), bookedIn.plusMonths(1));
        }
    }

    /**
     * One source this month: {@code expected} is empty when nothing is expected; {@code difference} is received minus expected (0 for none).
     * {@code paused} says that the owner paused it for this month (issue #168), which is why {@code expected} is empty although its schedule has a date.
     */
    public record SourceMonth(IncomeSource source, Optional<Money> expected, Money received, Money difference, List<Received> rows,
            boolean paused) {

        /** Without a pause (issue #168 added the last component). */
        public SourceMonth(IncomeSource source, Optional<Money> expected, Money received, Money difference, List<Received> rows) {
            this(source, expected, received, difference, rows, false);
        }

        /** Whole percent of what was expected that was received, truncated (the page's bar); empty when nothing is expected. */
        public OptionalInt percent() {
            if (expected.isEmpty() || expected.get().cents() == 0) {
                return OptionalInt.empty();
            }
            return Saving.percent(expected.get().cents(), received.cents());
        }
    }

    public boolean isEmpty() {
        return sources.isEmpty() && other.isEmpty();
    }
}
