package finances.accounts;

import java.util.Locale;

/**
 * Where an account's data comes from (PRODUCT: Words). {@code MANUAL} and {@code CSV} can be chosen; {@code BANK} comes with the bank
 * sync; {@code BOOKKEEPING} is the one read-only account of the private-expenses source (issue #117): it holds no balance, can be neither
 * edited nor archived nor linked, and is left out of {@code AccountService.list}.
 */
public enum Source {
    MANUAL,
    CSV,
    BANK,
    BOOKKEEPING;

    public String code() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Source parse(String code) {
        return valueOf(code.toUpperCase(Locale.ROOT));
    }

    /** What a form says: an unknown code is refused as a reason, not as a stack trace. */
    public static Source choose(String code) {
        for (Source source : values()) {
            if (source.code().equals(code)) {
                return source;
            }
        }
        throw new AccountException(AccountException.Reason.INVALID_SOURCE);
    }
}
