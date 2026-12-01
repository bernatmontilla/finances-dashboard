package finances.accounts;

/** A change to the list of own IBANs (issue #149) that was refused. The message names the reason only, never a value. */
public class OwnIbanException extends RuntimeException {

    public enum Reason {
        IBAN_INVALID,
        /** The IBAN is on the list already. */
        IBAN_TAKEN,
        /** The IBAN belongs to an account in the dashboard: use the account. */
        ACCOUNT_IBAN,
        NAME_EMPTY,
        NAME_TOO_LONG,
        /** The scope is neither private nor business. */
        SCOPE_INVALID,
        NOT_FOUND
    }

    private final Reason reason;

    public OwnIbanException(Reason reason) {
        super("refused: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
