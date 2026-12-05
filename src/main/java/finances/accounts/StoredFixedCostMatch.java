package finances.accounts;

import java.time.Instant;
import java.time.YearMonth;

/**
 * A stored link between a fixed cost's month and the booked transaction that paid it (issues #63 and #212), as stored.
 * {@code chosenByHand} is true when the owner made or changed it in the picker (issue #68), false when matching did.
 */
public record StoredFixedCostMatch(long fixedCostId, YearMonth month, long transactionId, Instant matchedAt, boolean chosenByHand) {
}
