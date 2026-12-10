package finances.sync;

import java.time.Instant;

/**
 * What the business-fixed-costs source changing left behind (issue #626): how many stored costs come from an earlier source and are set
 * apart, and the moment ({@code as_of}) of the answer they came from. It carries no address, host or fingerprint.
 */
public record BusinessFixedCostsSourceChange(int count, Instant asOf) {
}
