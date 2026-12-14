package finances.categories;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The one group offered above the card of the one-at-a-time inbox (issue #725): several rows that look like one thing. Pure: no database. The rows
 * are those of the first inbox page, newest first; what each is has been looked up by the caller.
 *
 * @param kind which kind of group it is
 * @param rowId a row to open the group from (a row of the counterparty; the newest one of them)
 * @param count how many rows the group has
 */
public record QueueGroup(Kind kind, long rowId, long count) {

    public enum Kind {
        /** Rows that look like transfers between the owner's own accounts. */
        TRANSFERS,
        /** Rows of one counterparty. */
        COUNTERPARTY
    }

    /** At least this many rows that look like transfers make a group. */
    public static final int MIN_TRANSFERS = 2;

    /** At least this many rows of one counterparty make a group. */
    public static final int MIN_COUNTERPARTY = 3;

    /**
     * Own accounts first: when at least {@link #MIN_TRANSFERS} of {@code ids} are in {@code transferIds}, that is the group. Otherwise the
     * counterparty with the most rows ({@code counterpartyCounts}: the inbox row to how many rows its counterparty has), at least
     * {@link #MIN_COUNTERPARTY}; equal counts go to the row that comes first in {@code ids}, the newest. Nothing when no group qualifies.
     */
    public static Optional<QueueGroup> pick(List<Long> ids, Set<Long> transferIds, Map<Long, Long> counterpartyCounts) {
        List<Long> proposed = ids.stream().filter(transferIds::contains).toList();
        if (proposed.size() >= MIN_TRANSFERS) {
            return Optional.of(new QueueGroup(Kind.TRANSFERS, proposed.get(0), proposed.size()));
        }
        QueueGroup best = null;
        for (Long id : ids) {
            long count = counterpartyCounts.getOrDefault(id, 0L);
            if (count >= MIN_COUNTERPARTY && (best == null || count > best.count())) {
                best = new QueueGroup(Kind.COUNTERPARTY, id, count);
            }
        }
        return Optional.ofNullable(best);
    }
}
