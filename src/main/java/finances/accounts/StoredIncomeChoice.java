package finances.accounts;

import java.time.Instant;
import java.time.YearMonth;

/**
 * The owner's word about one incoming transaction, as stored (the CSV export, issue #213): {@code sourceId} and {@code month} are both
 * null when the owner said it is no income of any source.
 */
public record StoredIncomeChoice(long transactionId, Long sourceId, YearMonth month, Instant chosenAt) {
}
