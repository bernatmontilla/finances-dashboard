package finances.accounts;

import java.time.Instant;

/** A rejection of a proposed deposit or withdrawal as it is stored (issue #279), for the CSV export. */
public record StoredFlowRejection(long transactionId, Instant rejectedAt) {
}
