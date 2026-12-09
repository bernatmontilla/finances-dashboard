package finances.accounts;

/** What recording the newest day's balance of an imported file did: added to the history, already there, another balance already on that date, removed by the owner earlier, or refused. */
public enum ImportedBalance {
    UPDATED,
    UNCHANGED,
    OLDER,
    /** The owner removed what an earlier import stored for the newest day's date: it stays removed (issue #534). */
    REMOVED,
    REFUSED
}
