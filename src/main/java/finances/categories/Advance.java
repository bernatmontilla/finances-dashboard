package finances.categories;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * One part of a split that was advanced for a person (issue #156), with what is still open of it. The open rest is worked out when read, never
 * stored: the size of the advance minus the repayments whose incoming row still counts (booked, not a transfer, still reported by its source).
 *
 * @param sizeCents what was advanced, more than zero (the part's amount without its sign)
 * @param openCents what is still owed, from 0 to {@code sizeCents}
 * @param counterparty the shown counterparty of the transaction that was paid; may be null
 * @param note the part's own note; null when there is none
 * @param counted the transaction is still booked, not a transfer and still reported: only then it is listed and in the total owed
 * @param settlements every repayment linked to it, those that no longer count included (they lower nothing)
 * @param writeOff the owner wrote the open rest off (issue #517); null when not. A written-off advance is owed no more and no repayment can be linked to it
 */
public record Advance(long id, long transactionId, int position, LocalDate booked, String person, String note, String counterparty, long sizeCents,
        long openCents, boolean counted, List<Settlement> settlements, WriteOff writeOff) {

    /** What the owner wrote off: the open rest at that time, counted as spending in the booking month of the advance, in this category. */
    public record WriteOff(long categoryId, String categoryName, long amountCents, Instant at) {
    }

    /** What one incoming row paid back; {@code counts} is false while that row is a transfer or no longer reported. */
    public record Settlement(long transactionId, LocalDate booked, long amountCents, boolean counts) {
    }

    public Advance {
        settlements = List.copyOf(settlements);
    }

    public boolean hasNote() {
        return note != null;
    }

    /** Something is still owed: there is a rest and it was not written off. */
    public boolean hasOpenRest() {
        return openCents > 0 && writeOff == null;
    }

    /** What is owed, in cents: nothing for a written-off advance, else the open rest. */
    public long owedCents() {
        return writeOff == null ? openCents : 0;
    }

    public boolean isWrittenOff() {
        return writeOff != null;
    }

    /** Some of it was paid back and some is still owed. */
    public boolean partlyRepaid() {
        return openCents > 0 && openCents < sizeCents;
    }
}
