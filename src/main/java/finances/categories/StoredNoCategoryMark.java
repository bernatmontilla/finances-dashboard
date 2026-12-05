package finances.categories;

import java.time.Instant;

/** A "no category, rules leave it alone" mark the owner set by hand, as stored (the data export, issue #256). */
public record StoredNoCategoryMark(long transactionId, Instant setAt) {
}
