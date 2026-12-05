package finances.accounts;

/** A hand action on transfers (issue #96) that was refused. The message names the reason only, never a value. */
public class TransferException extends RuntimeException {

    public enum Reason {
        NOT_FOUND,
        /** A pending row is never a transfer: a sync may remove it. */
        NOT_BOOKED,
        ALREADY_TRANSFER,
        /** A private expense of the bookkeeping tool (issue #117) is never a transfer between own accounts. */
        BOOKKEEPING,
        /** A pair by hand needs two different own accounts (issue #148). */
        SAME_ACCOUNT,
        /** The other row is no candidate: not the opposite amount, too far apart in time, the same row, or not a current proposal (issue #148). */
        NOT_A_CANDIDATE,
        /** One of the rows is already one side of a pair; it is freed first with "Not a transfer" (issue #148). */
        IN_PAIR,
        /** Freeing the row would show a hand choice or split part of another scope than its account's, which would count as spending of that account (issue #531). */
        SCOPE_CHOICE
    }

    private final Reason reason;
    private final transient java.util.List<Long> blocking;

    public TransferException(Reason reason) {
        this(reason, java.util.List.of());
    }

    /** @param blocking the transactions that cause {@code SCOPE_CHOICE}: the rows the refusal lists (issue #503); ids only, never a name or an amount */
    public TransferException(Reason reason, java.util.List<Long> blocking) {
        super("refused: " + reason);
        this.reason = reason;
        this.blocking = java.util.List.copyOf(blocking);
    }

    public java.util.List<Long> blocking() {
        return blocking;
    }

    public Reason reason() {
        return reason;
    }
}
