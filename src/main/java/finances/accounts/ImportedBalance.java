package finances.accounts;

/** What recording the newest day's balance of an imported file did: added to the history, already there, another balance already on that date, or refused. */
public enum ImportedBalance {
    UPDATED,
    UNCHANGED,
    OLDER,
    REFUSED
}
