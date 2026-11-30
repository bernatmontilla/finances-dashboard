package finances.accounts;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Repairs a counterparty name that a bank delivered cut off (issue #113, docs/decisions/113-truncated-counterparty-names.md).
 * Works on the rows of <em>one</em> counterparty IBAN: a name that is a strict prefix (ignoring case and spacing) of exactly
 * one longer name seen for that IBAN becomes that longer name. Two different longer names, or none, leave the name as it is.
 * A chain of prefixes ({@code Example G}, {@code Example Gy}, {@code Example Gym}) resolves to its longest member. Pure code:
 * no database, no lookup, no logging.
 */
final class TruncatedNames {

    /** A row of one IBAN group: its id, booking date (ISO, for "newest") and the name it has before any repair. */
    record Row(long id, String bookingDate, String baseName) {
    }

    private TruncatedNames() {
    }

    /** The name every row should have, by row id: its own base name unless it is a cut-off form of exactly one longer name. */
    static Map<Long, String> targets(List<Row> group) {
        // The text of each distinct (normalised) name comes from the newest row that carries it: highest booking date, then id.
        Map<String, Row> newest = new LinkedHashMap<>();
        for (Row row : group) {
            String normal = TransactionService.normalise(row.baseName());
            if (normal.isEmpty()) {
                continue;
            }
            Row known = newest.get(normal);
            if (known == null || isNewer(row, known)) {
                newest.put(normal, row);
            }
        }
        Map<String, String> repairedTo = new HashMap<>();
        for (String normal : newest.keySet()) {
            List<String> longer = new ArrayList<>();
            for (String other : newest.keySet()) {
                if (other.length() > normal.length() && other.startsWith(normal)) {
                    longer.add(other);
                }
            }
            List<String> maximal = longer.stream()
                    .filter(c -> longer.stream().noneMatch(d -> d.length() > c.length() && d.startsWith(c)))
                    .toList();
            if (maximal.size() == 1) {
                repairedTo.put(normal, newest.get(maximal.getFirst()).baseName());
            }
        }
        Map<Long, String> targets = new HashMap<>();
        for (Row row : group) {
            String normal = TransactionService.normalise(row.baseName());
            targets.put(row.id(), normal.isEmpty() ? row.baseName() : repairedTo.getOrDefault(normal, row.baseName()));
        }
        return targets;
    }

    private static boolean isNewer(Row row, Row known) {
        int byDate = String.valueOf(row.bookingDate()).compareTo(String.valueOf(known.bookingDate()));
        return byDate > 0 || (byDate == 0 && row.id() > known.id());
    }
}
