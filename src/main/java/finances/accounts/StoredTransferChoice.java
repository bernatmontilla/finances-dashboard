package finances.accounts;

import java.time.Instant;

/**
 * The owner's word about one transaction being a transfer or not, as stored (the CSV export, issue #213). {@code choice} is the stored
 * code ({@code transfer} or {@code not_transfer}); {@code withTransactionId} is the other side when the owner broke a pair or paired by
 * hand, else null.
 */
public record StoredTransferChoice(long transactionId, String choice, Long withTransactionId, Instant setAt) {
}
