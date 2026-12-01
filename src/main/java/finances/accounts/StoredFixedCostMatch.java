package finances.accounts;

import java.time.Instant;
import java.time.YearMonth;

/** A stored link between a fixed cost's month and the booked transaction that paid it (issues #63 and #212), as stored. */
public record StoredFixedCostMatch(long fixedCostId, YearMonth month, long transactionId, Instant matchedAt) {
}
