package finances.accounts;

import finances.money.Money;

/**
 * What a filtered set of transactions comes to (issue #84): how many there are, how many of them are pending, and the sums of the
 * <b>booked</b> ones coming in and going out. A pending transaction can still change or be removed by a sync, so it is counted but
 * not added. Booked transfers between the owner's own accounts (issue #96) are neither incoming nor outgoing: they are only counted, in
 * {@code transferCount}.
 */
public record TransactionTotals(long count, long pendingCount, Money incoming, Money outgoing, long transferCount) {

    /** Totals of a set with no transfers counted. */
    public TransactionTotals(long count, long pendingCount, Money incoming, Money outgoing) {
        this(count, pendingCount, incoming, outgoing, 0);
    }
}
