package finances.sync;

import java.time.Instant;

/**
 * One recorded fetch of the after-tax source. {@code reason} is a short code ({@link AfterTaxReason#code()}), null when it went well.
 * {@code earlierSource} (issue #625) is true when the fetch was made from another address than the configured one (the address changed since,
 * and the owner has not answered "same source"); it is worked out when the row is read and never stored. The address itself is never in here.
 */
public record AfterTaxFetchRow(Instant startedAt, Instant finishedAt, String trigger, boolean ok, String reason, Integer httpStatus,
        boolean earlierSource) {

    public AfterTaxFetchRow(Instant startedAt, Instant finishedAt, String trigger, boolean ok, String reason, Integer httpStatus) {
        this(startedAt, finishedAt, trigger, ok, reason, httpStatus, false);
    }
}
