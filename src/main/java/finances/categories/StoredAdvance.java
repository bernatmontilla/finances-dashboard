package finances.categories;

import finances.money.Money;
import java.time.Instant;

/**
 * One advanced part of a split as stored (the CSV export, issue #156); the amount has the sign of the transaction. The last three fields are the
 * write-off of the advance (issue #517) and are null when it was not written off.
 */
public record StoredAdvance(long id, long transactionId, int position, String person, Money amount, String note, Instant writtenOffAt,
        Long writtenOffCategoryId, String writtenOffCategory) {
}
