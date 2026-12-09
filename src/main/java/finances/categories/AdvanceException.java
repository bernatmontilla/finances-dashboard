package finances.categories;

/** A rule of the advances that refused something (issue #156). The message names the reason only, never a name, an amount or a counterparty. */
public class AdvanceException extends RuntimeException {

    public enum Reason {
        /** There is no such transaction. */
        NOT_FOUND,
        /** Only a booked, incoming row of a private account that is not a transfer and not the bookkeeping account can pay an advance back. */
        NOT_A_REPAYMENT,
        /** The money came from one of the owner's own accounts: that is a transfer, never a repayment. */
        OWN_ACCOUNT,
        /** The row has a split: it is not wholly a repayment. */
        HAS_SPLIT,
        /** The row is linked to an income source (or marked as no income) on the Income page: unlink it there first. */
        HAS_INCOME_LINK,
        /** No amount was filled in. */
        NOTHING_FILLED,
        /** An amount is not a plain amount such as 12.34 (a minus sign, a plus sign, 0.00 and text are refused). */
        AMOUNT_INVALID,
        /** An advance is not open (any more), or the form named something that is not an advance. */
        UNKNOWN_ADVANCE,
        /** The same advance twice in one form. */
        DUPLICATE_ADVANCE,
        /** An amount is more than what is still open of its advance. */
        MORE_THAN_OPEN,
        /** The amounts add up to more than the incoming amount; {@link #count()} is the difference in cents. (Less is allowed since issue #518.) */
        SUM_OVER,
        /** The advance is written off (issue #517): undo the write-off before money that came back is linked to it. */
        WRITTEN_OFF,
        /** A write-off needs a category that exists, is not archived and can be used for private spending. */
        CATEGORY_INVALID
    }

    private final Reason reason;
    private final long count;

    public AdvanceException(Reason reason) {
        this(reason, 0);
    }

    public AdvanceException(Reason reason, long count) {
        super("refused: " + reason);
        this.reason = reason;
        this.count = count;
    }

    public Reason reason() {
        return reason;
    }

    /** The difference in cents of amounts that do not add up. Never in the message. */
    public long count() {
        return count;
    }
}
