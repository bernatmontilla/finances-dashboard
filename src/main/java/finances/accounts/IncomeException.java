package finances.accounts;

/** A rule of the income sources that refused a change. The message names the reason only, never a value. */
public class IncomeException extends RuntimeException {

    public enum Reason {
        NAME_REQUIRED,
        NAME_TOO_LONG,
        INVALID_KIND,
        KIND_FIXED,
        INVALID_RHYTHM,
        AMOUNT_REQUIRED,
        AMOUNT_NOT_POSITIVE,
        AMOUNT_TOO_LARGE,
        REPEATING_ONLY_FIELDS,
        /** An expected amount for this month is only for an irregular source (issue #530). */
        EXPECTED_IRREGULAR_ONLY,
        FIRST_DUE_REQUIRED,
        FIRST_DUE_INVALID,
        FIRST_DUE_TOO_FAR,
        END_DATE_INVALID,
        END_BEFORE_FIRST_DUE,
        PAYER_TOO_LONG,
        PAYER_TAKEN,
        NOT_FOUND,
        NOT_IRREGULAR,
        MONTH_INVALID,
        MONTH_OUT_OF_RANGE,
        NOT_INCOME,
        NO_CHOICE,
        BUILT_IN,
        /** Only the built-in source can be renamed through {@code renameBuiltIn} (issue #300); an ordinary one is edited. */
        NOT_BUILT_IN,
        HAS_EXPENSES,
        /** The transaction is linked as the repayment of an advance (issue #156): it is no income, so no source can take it. */
        REPAYMENT,
        /** Only a repeating source can be paused (issue #168): an irregular one expects an amount only in the months the owner enters. */
        NOT_REPEATING,
        ALREADY_PAUSED,
        NOT_PAUSED,
        PROPOSAL_NOT_OPEN,
        REJECTION_NOT_FOUND
    }

    private final Reason reason;

    public IncomeException(Reason reason) {
        super("refused: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
