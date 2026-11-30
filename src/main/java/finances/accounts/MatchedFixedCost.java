package finances.accounts;

import java.time.YearMonth;

/** The fixed cost and the month of its expected charge that a transaction was matched to (issue #63), as the transaction's page shows it. */
public record MatchedFixedCost(long fixedCostId, String name, YearMonth month) {
}
