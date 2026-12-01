package finances.categories;

import finances.money.Money;

/** One part of a split as stored (the CSV export, issue #213); the amount has the sign of the transaction. */
public record StoredSplitPart(long id, long transactionId, int position, long categoryId, Money amount, String note) {
}
