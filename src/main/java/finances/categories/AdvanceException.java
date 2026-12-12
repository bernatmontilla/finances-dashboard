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
        /** A repayment cannot be linked to an advance that was written off: undo the write-off first (issue #517). */
        WRITTEN_OFF,
        /** The advance is already written off (issue #517). */
        ALREADY_WRITTEN_OFF,
        /** The category of a write-off is not one that can be chosen: unknown, archived or only for the business (issue #517). */
        CATEGORY_INVALID
    }

    private final Reason reason;
    private final long count;
    private final Long advanceId;

    public AdvanceException(Reason reason) {
        this(reason, 0);
    }

    public AdvanceException(Reason reason, long count) {
        this(reason, count, null);
    }

    /** A refusal about the amount of one advance of the form (issue #708). The message does not change. */
    public AdvanceException(Reason reason, long count, Long advanceId) {
        super("refused: " + reason);
        this.reason = reason;
        this.count = count;
        this.advanceId = advanceId;
    }

    public Reason reason() {
        return reason;
    }

    /** The difference in cents of amounts that do not add up. Never in the message. */
    public long count() {
        return count;
    }

    /** The id of the advance whose amount was refused ({@code AMOUNT_INVALID}, {@code MORE_THAN_OPEN}), or null (issue #708). Never in the message. */
    public Long advanceId() {
        return advanceId;
    }
}
