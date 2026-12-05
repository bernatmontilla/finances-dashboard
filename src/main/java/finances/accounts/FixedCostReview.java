package finances.accounts;

import java.time.YearMonth;
import java.util.List;

/**
 * What happened to the fixed costs of one scope in one past month, for the monthly review (issue #242): one {@link Line} per fixed cost that had a
 * charge in that month, worked out on read from {@link FixedCostService#history} (the same status rules as the fixed costs page, so the two never
 * disagree) and never stored. {@code covered} is false for a month the history does not reach (more than twelve full months back, or not over yet):
 * there is then nothing to say, which is not the same as nothing happened.
 */
public record FixedCostReview(YearMonth month, boolean covered, List<Line> lines) {

    public FixedCostReview {
        lines = List.copyOf(lines);
    }

    /**
     * One fixed cost in that month: the fixed cost as it is now, what happened to its charge, and for a charge paid by a booked transaction whether it
     * was paid at another price than the fixed cost's stored amount (beyond the one tolerance of the matching, {@link ReservationService#amountClose}).
     */
    public record Line(FixedCost cost, FixedCostHistoryEntry entry, boolean priceChanged) {

        public boolean paid() {
            return entry.kind() == FixedCostHistoryEntry.Kind.PAID_BY_MATCH || entry.kind() == FixedCostHistoryEntry.Kind.PAID_BY_HAND;
        }

        /** A fixed cost with a counterparty whose charge was not found: its window closed ({@code MISSING}) or is still open ({@code OPEN}). */
        public boolean unmatched() {
            return entry.kind() == FixedCostHistoryEntry.Kind.MISSING || entry.kind() == FixedCostHistoryEntry.Kind.OPEN;
        }
    }

    public List<Line> paid() {
        return lines.stream().filter(Line::paid).toList();
    }

    public List<Line> unmatched() {
        return lines.stream().filter(Line::unmatched).toList();
    }

    public List<Line> missing() {
        return lines.stream().filter(line -> line.entry().kind() == FixedCostHistoryEntry.Kind.MISSING).toList();
    }

    public List<Line> notMarked() {
        return lines.stream().filter(line -> line.entry().kind() == FixedCostHistoryEntry.Kind.NOT_MARKED).toList();
    }

    public List<Line> skipped() {
        return lines.stream().filter(line -> line.entry().kind() == FixedCostHistoryEntry.Kind.SKIPPED).toList();
    }

    public List<Line> priceChanges() {
        return lines.stream().filter(Line::priceChanged).toList();
    }

    public boolean hasLines() {
        return !lines.isEmpty();
    }
}
