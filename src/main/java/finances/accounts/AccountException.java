package finances.accounts;

/** A rule of the accounts domain that refused a change. The message names the reason only, never a value. */
public class AccountException extends RuntimeException {

    public enum Reason {
        NAME_REQUIRED,
        NAME_TOO_LONG,
        INVALID_SCOPE,
        INVALID_KIND,
        IBAN_INVALID,
        IBAN_DUPLICATE,
        /** The IBAN is on the list of own IBANs without an account (issue #236): remove the entry first, then give the account the IBAN. */
        IBAN_OWN_ENTRY,
        NOT_FOUND,
        DATE_REQUIRED,
        DATE_INVALID,
        DATE_IN_FUTURE,
        NOT_MANUAL,
        NOT_CSV,
        INVALID_SOURCE,
        ARCHIVED,
        DEBT_NEGATIVE,
        KIND_CHANGE_HAS_BALANCES,
        /** An investment account with deposits or withdrawals entered (issue #124) cannot become another kind: the amount put in would stop counting. */
        KIND_CHANGE_HAS_PUT_IN,
        /** A debt account with terms entered (issue #125) cannot become another kind: the terms would stop counting. */
        KIND_CHANGE_HAS_TERMS,
        /** A savings or investment account with a goal that is not reached (issue #126) cannot become another kind: the goal would stop meaning anything. */
        KIND_CHANGE_HAS_GOALS,
        ALREADY_BANK,
        /** The account of the private-expenses source: read-only, nothing about it is changed by hand. */
        BOOKKEEPING,
        /** A rename of the private-expenses account (issue #174) was asked for an account that is not that one. */
        NOT_BOOKKEEPING
    }

    private final Reason reason;

    public AccountException(Reason reason) {
        super("refused: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
