package finances.accounts;

/** A rule of the debt terms that refused a change. The message names the reason only, never a value (hard rule 11). */
public class DebtException extends RuntimeException {

    public enum Reason {
        NOT_FOUND,
        NOT_DEBT,
        ARCHIVED,
        BOOKKEEPING,
        INVALID_KIND,
        KIND_REQUIRED,
        /** Changing to a general loan while a pause is entered: a general loan has a fixed payment. */
        KIND_HAS_PAUSE,
        RATE_REQUIRED,
        RATE_INVALID,
        RATE_SIGNED,
        RATE_DECIMALS,
        RATE_TOO_HIGH,
        PAYMENT_NEGATIVE,
        /** A payment of zero (a pause) on a general loan: only a student loan can pause. */
        PAUSE_NOT_GENERAL,
        DATE_REQUIRED,
        DATE_INVALID,
        DATE_TAKEN,
        /** A lender IBAN that is not an IBAN (issue #287). */
        LENDER_IBAN_INVALID,
        LENDER_TOO_LONG,
        /** The row is not (any longer) a suggestion for this debt: another confirmed it, it no longer fits, or it was dismissed. */
        PROPOSAL_GONE,
        /** Two confirmations of one transaction at once: the primary key decides. */
        LINK_TAKEN,
        /** The terms in force have no monthly payment (none entered yet, not started, or a pause): there is no fixed cost to offer (issue #288). */
        NO_PAYMENT,
        /** The debt has a fixed cost for its monthly payment already (issue #288): a second one would sit beside it, unlinked. */
        FIXED_COST_EXISTS
    }

    private final Reason reason;

    public DebtException(Reason reason) {
        super("refused: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
