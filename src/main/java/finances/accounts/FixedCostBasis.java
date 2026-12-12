package finances.accounts;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * What the "still to come" of one scope rests on once fixed costs are matched against transactions (issue #63, hard rule 9): the
 * accounts whose transactions decide it, and the oldest of their latest deliveries. {@code oldestDelivery} is empty when one of those
 * accounts never had a delivery. Whether they are stale is {@code FreshnessService}'s to say.
 *
 * <p>Only an account that can deliver transactions counts (issue #703): one linked to a bank or fed by the private-expenses source, or one
 * that holds at least one transaction. An account that only ever has typed balances has no delivery to wait for.
 */
public record FixedCostBasis(Set<Long> accountIds, Optional<Instant> oldestDelivery) {

    public FixedCostBasis {
        accountIds = Set.copyOf(accountIds);
    }

    /**
     * The basis of the {@code candidates} that count: those in {@code deliver} (see {@code TransactionService.accountsThatDeliver}). Empty
     * when there is no candidate at all; present with no account and no age when there are candidates but none counts; the age is empty when
     * one of the accounts that count never had a delivery, else the oldest of their latest deliveries.
     */
    public static Optional<FixedCostBasis> of(Set<Long> candidates, Set<Long> deliver, Map<Long, Instant> delivered) {
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        Set<Long> counted = new TreeSet<>();
        for (long accountId : candidates) {
            if (deliver.contains(accountId)) {
                counted.add(accountId);
            }
        }
        Instant oldest = null;
        for (long accountId : counted) {
            Instant at = delivered.get(accountId);
            if (at == null) {
                return Optional.of(new FixedCostBasis(counted, Optional.empty()));
            }
            if (oldest == null || at.isBefore(oldest)) {
                oldest = at;
            }
        }
        return Optional.of(new FixedCostBasis(counted, Optional.ofNullable(oldest)));
    }
}
