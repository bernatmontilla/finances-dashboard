package finances.accounts;

import java.time.Instant;

/** A dismissed suggestion for a debt as stored, for the data export (issue #287). */
public record StoredDebtRejection(long accountId, long transactionId, Instant rejectedAt) {
}
