package finances.accounts;

import finances.money.Money;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Optional;

/**
 * What happened to one past charge of a fixed cost (issue #183), as {@link FixedCostService#history} works it out. {@code payment} is
 * present for {@code PAID_BY_MATCH}: the transaction, its booking date and what was paid (positive), at the price it had, which may
 * differ from the stored one.
 */
public record FixedCostHistoryEntry(YearMonth month, LocalDate expected, Kind kind, Optional<Payment> payment) {

    public enum Kind {
        /** A booked transaction is linked to it, or a charge of the counterparty arrived in its window (issue #384). */
        PAID_BY_MATCH,
        /** The owner ticked it. */
        PAID_BY_HAND,
        /** The owner skipped it. */
        SKIPPED,
        /** A fixed cost with a counterparty: its window closed and no payment was found. */
        MISSING,
        /** A fixed cost without a counterparty, which cannot be matched: nothing says whether it was paid. */
        NOT_MARKED,
        /** Its window is still open. */
        OPEN
    }

    public record Payment(long transactionId, LocalDate booked, Money amount) {
    }
}
