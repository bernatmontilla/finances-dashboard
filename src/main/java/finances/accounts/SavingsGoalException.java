package finances.accounts;

/** A rule of the savings goals that refused a change. The message names the reason only, never a value (hard rule 11). */
public class SavingsGoalException extends RuntimeException {

    public enum Reason {
        NOT_FOUND,
        NOT_SAVINGS_OR_INVESTMENT,
        ARCHIVED,
        BOOKKEEPING,
        NAME_REQUIRED,
        NAME_TOO_LONG,
        TARGET_ZERO,
        TARGET_SIGNED,
        TARGET_TOO_LARGE,
        SHARE_SIGNED,
        SHARE_TOO_LARGE,
        DATE_INVALID,
        DATE_IN_PAST,
        DATE_TOO_FAR,
        SHARES_EXCEED_BALANCE,
        NOT_OPEN,
        NOT_REACHED,
        NOT_PAUSED,
        ALREADY_PAUSED,
        /** A reached goal is history: reopen it before changing it. */
        IS_REACHED
    }

    private final Reason reason;

    public SavingsGoalException(Reason reason) {
        super("refused: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
