package finances.importing;

/** What an import did with the balance-after column, described for the newest day of the file. */
public enum BalanceResult {
    /** The mapping has no balance column, or no row had a balance. */
    NONE,
    /** Which row is the newest cannot be told: rows were refused, or the newest day holds different balances in an order the file does not give. */
    NOT_DETERMINABLE,
    UPDATED,
    /** The same balance on the same date was already recorded. */
    UNCHANGED,
    /** The history already has another balance on the newest day's date (typed, corrected or imported); the file's one is left out. */
    OLDER,
    /** The owner removed what an earlier import stored for the newest day's date, so it is not stored again (issue #534). */
    REMOVED,
    /** The account's rules refuse it (a debt cannot hold a negative amount owed). */
    REFUSED
}
