package finances.accounts;

import java.util.Locale;

/** How an income source pays (issue #118): on a rhythm like a fixed cost, or in months the owner names. */
public enum IncomeKind {
    REPEATING,
    IRREGULAR;

    public String code() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The kind with this stored code; an unknown code is an {@link IllegalArgumentException}. */
    public static IncomeKind parse(String code) {
        for (IncomeKind kind : values()) {
            if (kind.code().equals(code)) {
                return kind;
            }
        }
        throw new IllegalArgumentException("unknown income kind");
    }
}
