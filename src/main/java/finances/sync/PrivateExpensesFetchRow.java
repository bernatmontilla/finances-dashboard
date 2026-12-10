package finances.sync;

import java.time.Instant;
import java.time.LocalDate;

/**
 * One recorded fetch of the private-expenses source. {@code outcome} is {@code ok}, {@code failed} or {@code guarded}; {@code reason} is a short
 * code ({@link PrivateExpensesReason#code()}), null when it went well, and {@code reasonField} the contract field a refusal concerns (or null).
 * {@code asOf} is the answer's moment (null without a valid answer). {@code wouldRemove} is what a guarded fetch would have marked removed;
 * {@code olderNote} says a valid answer was older than what was applied and wrote nothing. {@code earlierSource} (issue #681) says the
 * fetch was made from an address that is not the configured one any more; it is worked out when read and never stored.
 */
public record PrivateExpensesFetchRow(Instant startedAt, Instant finishedAt, String trigger, String outcome, String reason, String reasonField,
        LocalDate requestedFrom, Instant asOf, int added, int updated, int removed, int restored, int wouldRemove, boolean olderNote,
        boolean earlierSource) {

    public PrivateExpensesFetchRow(Instant startedAt, Instant finishedAt, String trigger, String outcome, String reason, String reasonField,
            LocalDate requestedFrom, Instant asOf, int added, int updated, int removed, int restored, int wouldRemove, boolean olderNote) {
        this(startedAt, finishedAt, trigger, outcome, reason, reasonField, requestedFrom, asOf, added, updated, removed, restored, wouldRemove,
                olderNote, false);
    }

    PrivateExpensesFetchRow withCounts(int added, int updated, int removed, int restored, int wouldRemove) {
        return new PrivateExpensesFetchRow(startedAt, finishedAt, trigger, outcome, reason, reasonField, requestedFrom, asOf, added, updated, removed,
                restored, wouldRemove, olderNote, earlierSource);
    }

    PrivateExpensesFetchRow withOlderNote() {
        return new PrivateExpensesFetchRow(startedAt, finishedAt, trigger, outcome, reason, reasonField, requestedFrom, asOf, added, updated, removed,
                restored, wouldRemove, true, earlierSource);
    }

    public boolean ok() {
        return "ok".equals(outcome);
    }

    public boolean guarded() {
        return "guarded".equals(outcome);
    }
}
