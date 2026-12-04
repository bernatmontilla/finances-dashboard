package finances.categories;

import finances.money.Money;
import java.time.Instant;

/** What one incoming transaction pays back of one advance, as stored (the CSV export, issue #156); the amount is more than zero. */
public record StoredAdvanceSettlement(long advanceId, long transactionId, Money amount, Instant setAt) {
}
