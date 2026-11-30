package finances.accounts;

/** A hand action on transfers (issue #96) that was refused. The message names the reason only, never a value. */
public class TransferException extends RuntimeException {

    public enum Reason {
        NOT_FOUND,
        /** A pending row is never a transfer: a sync may remove it. */
        NOT_BOOKED,
        ALREADY_TRANSFER,
        /** A private expense of the bookkeeping tool (issue #117) is never a transfer between own accounts. */
        BOOKKEEPING
    }

    private final Reason reason;

    public TransferException(Reason reason) {
        super("refused: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
