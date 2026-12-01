package finances.accounts;

import java.time.Instant;
import java.time.YearMonth;

/**
 * One stored answer of the owner about a month of a fixed cost (issue #212): a tick, an untick of a matched month or a skip, as stored,
 * with the moment it was stored. Read for the CSV export only; what a month stands at is worked out by {@link FixedCostService}.
 */
public record FixedCostTick(long fixedCostId, YearMonth month, Instant at) {
}
