package finances.categories;

import finances.money.Money;

/** One part of a split without a category as stored (the CSV export, issue #258); the amount has the sign of the transaction. */
public record StoredNoCategoryPart(long id, long transactionId, int position, Money amount, String note) {
}
