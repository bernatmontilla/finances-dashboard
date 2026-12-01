package finances.accounts;

import java.time.Instant;

/** A proposed transfer pair the owner rejected, as stored (the CSV export, issue #213). */
public record StoredTransferRejection(long outTransactionId, long inTransactionId, Instant setAt) {
}
