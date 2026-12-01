package finances.categories;

import java.time.Instant;

/** A "leave uncategorised" mark of the review inbox, as stored (the CSV export, issue #214). */
public record StoredReviewSkip(long transactionId, Instant setAt) {
}
