package finances.accounts;

/** A rule of the investment flows that refused a change. The message names the reason only, never a value (hard rule 11). */
public class InvestmentException extends RuntimeException {

    public enum Reason {
        NOT_FOUND,
        NOT_INVESTMENT,
        ARCHIVED,
        BOOKKEEPING,
        INVALID_DIRECTION,
        AMOUNT_ZERO,
        AMOUNT_SIGNED,
        DATE_REQUIRED,
        DATE_INVALID,
        DATE_IN_FUTURE,
        TOTAL_TOO_LARGE,
        PROPOSAL_NOT_OPEN,
        FLOW_NOT_MATCHING,
        MATCHING_FLOW,
        REJECTION_NOT_FOUND
    }

    private final Reason reason;

    public InvestmentException(Reason reason) {
        super("refused: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
