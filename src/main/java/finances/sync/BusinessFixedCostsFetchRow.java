package finances.sync;

import java.time.Instant;

/**
 * One recorded fetch of the business-fixed-costs source. {@code outcome} is {@code ok} or {@code failed}; {@code reason} is a short code
 * ({@link BusinessFixedCostsReason#code()}), null when it went well, and {@code reasonField} the contract field a refusal concerns (or
 * null). {@code asOf} is the answer's moment (null without a valid answer), {@code stored} how many costs the fetch stored, and
 * {@code olderNote} says a valid answer was older than what was applied and wrote nothing. {@code earlierSource} (issue #626) is true when the
 * fetch was made from another address than the configured one (the address changed since); it is worked out on read, never stored.
 */
public record BusinessFixedCostsFetchRow(Instant startedAt, Instant finishedAt, String trigger, String outcome, String reason, String reasonField,
        Instant asOf, int stored, boolean olderNote, boolean earlierSource) {

    /** A fetch not marked as from an earlier source: how a record is made before the store reads it back. */
    public BusinessFixedCostsFetchRow(Instant startedAt, Instant finishedAt, String trigger, String outcome, String reason, String reasonField,
            Instant asOf, int stored, boolean olderNote) {
        this(startedAt, finishedAt, trigger, outcome, reason, reasonField, asOf, stored, olderNote, false);
    }

    BusinessFixedCostsFetchRow withStored(int stored) {
        return new BusinessFixedCostsFetchRow(startedAt, finishedAt, trigger, outcome, reason, reasonField, asOf, stored, olderNote, earlierSource);
    }

    BusinessFixedCostsFetchRow withOlderNote() {
        return new BusinessFixedCostsFetchRow(startedAt, finishedAt, trigger, outcome, reason, reasonField, asOf, stored, true, earlierSource);
    }

    public boolean ok() {
        return "ok".equals(outcome);
    }
}
