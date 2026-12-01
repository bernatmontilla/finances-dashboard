package finances.accounts;

import java.time.Instant;

/** A debt as stored, for the data export (issue #125): the account, its kind and when the kind was first chosen (UTC). */
public record StoredDebt(long accountId, DebtKind kind, Instant enteredAt) {
}
