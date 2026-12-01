package finances.categories;

import java.time.Instant;

/** A category the owner chose by hand for a transaction, as stored (the CSV export, issue #214). */
public record StoredCategoryChoice(long transactionId, long categoryId, Instant setAt) {
}
