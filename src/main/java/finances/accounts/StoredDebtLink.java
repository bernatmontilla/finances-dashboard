package finances.accounts;

import java.time.Instant;

/** A confirmed payment of a debt as stored, for the data export (issue #287). */
public record StoredDebtLink(long transactionId, long accountId, Instant linkedAt) {
}
