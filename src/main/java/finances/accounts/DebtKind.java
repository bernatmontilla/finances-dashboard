package finances.accounts;

import java.util.Locale;

/**
 * The two kinds of debt (issue #125). Both are calculated the same way; the kind only decides whether a pause (a monthly payment of zero)
 * is allowed: a student loan can pause, a general loan has a fixed payment.
 */
public enum DebtKind {
    GENERAL,
    STUDENT;

    public String code() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static DebtKind parse(String code) {
        for (DebtKind kind : values()) {
            if (kind.code().equals(code)) {
                return kind;
            }
        }
        throw new DebtException(DebtException.Reason.INVALID_KIND);
    }
}
