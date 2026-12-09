package finances.categories;

import finances.money.Money;
import java.time.Instant;

/**
 * One advanced part of a split as stored (the CSV export, issue #156); the amount has the sign of the transaction. {@code writeOff} is what the owner
 * wrote off of it (issue #517), null when nothing was.
 */
public record StoredAdvance(long id, long transactionId, int position, String person, Money amount, String note, WriteOff writeOff) {

    /** The category the open rest was written off into, how much it was (more than zero) and when. */
    public record WriteOff(long categoryId, String category, Money amount, Instant at) {
    }
}
