package finances.sync;

import java.time.Instant;

/**
 * What the private-expenses source changing left behind (issue #681): how many counted expenses are stored from the earlier source, and the
 * moment ({@code as_of}) of the answer they came from. Fetching is held until the owner says whether it is the same source. It carries no
 * address, host or fingerprint.
 */
public record PrivateExpensesSourceChange(int count, Instant asOf) {
}
