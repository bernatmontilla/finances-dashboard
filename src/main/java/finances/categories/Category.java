package finances.categories;

import finances.accounts.Scope;

/**
 * What a transaction is about, for adding up what is spent where (issue #88).
 *
 * @param scope the one scope this category applies to, or null for both
 * @param archived no longer offered; kept on the transactions that have it
 */
public record Category(long id, String name, Scope scope, boolean archived) {

    /** A transaction of an account of this scope can have the category. */
    public boolean appliesTo(Scope accountScope) {
        return scope == null || scope == accountScope;
    }

    public boolean forBoth() {
        return scope == null;
    }
}
