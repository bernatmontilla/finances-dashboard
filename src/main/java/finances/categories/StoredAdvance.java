package finances.categories;

import finances.money.Money;

/** One advanced part of a split as stored (the CSV export, issue #156); the amount has the sign of the transaction. */
public record StoredAdvance(long id, long transactionId, int position, String person, Money amount, String note) {
}
