package finances.accounts;

/**
 * How a delivery of the private-expenses source treats the expenses the answer no longer lists (issue #117,
 * {@code docs/contracts/private-expenses-source.md}, "Removal").
 */
public enum Removal {
    /** An answer that would remove every stored expense of its window, or more than {@link TransactionService#MAX_UNCONFIRMED_REMOVALS}, is not applied. */
    GUARDED,
    /** The owner confirmed: the removals are applied whatever their number. */
    CONFIRMED
}
