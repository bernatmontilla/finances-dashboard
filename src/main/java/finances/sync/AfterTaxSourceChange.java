package finances.sync;

import java.time.Instant;

/**
 * What the after-tax source changing left behind (issue #45): how many stored values come from an earlier source and are set apart, and the
 * earliest and latest moment ({@code as_of}) among them. It carries no address, host or fingerprint.
 */
public record AfterTaxSourceChange(int count, Instant first, Instant last) {
}
