package finances.accounts;

import java.time.Instant;

/** A charge the owner left out of every fixed cost proposal (issues #133 and #212), as stored. */
public record StoredExclusion(long transactionId, Instant excludedAt) {
}
