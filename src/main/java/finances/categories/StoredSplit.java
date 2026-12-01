package finances.categories;

import finances.money.Money;
import java.time.Instant;

/** A split as stored (the CSV export, issue #213): {@code amount} is the transaction's amount when the split was saved, as stored. */
public record StoredSplit(long transactionId, Money amount, Instant setAt) {
}
