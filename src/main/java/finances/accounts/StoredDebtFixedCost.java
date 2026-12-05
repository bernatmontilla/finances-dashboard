package finances.accounts;

import java.time.Instant;

/** The fixed cost that stands for the monthly payment of a debt, as stored, for the data export (issue #288). */
public record StoredDebtFixedCost(long accountId, long fixedCostId, Instant linkedAt) {
}
