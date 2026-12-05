package finances.accounts;

import finances.money.Money;
import java.time.Instant;
import java.time.LocalDate;

/**
 * A stored transaction as listed: the source's fields and, apart from them, the owner's note
 * ({@code null} when there is none). The raw record is not part of it, so a page stays small;
 * {@link TransactionService#raw} reads it.
 *
 * @param cleanCounterparty the counterparty worked out from the delivered fields (issue #81), or null when this row has not been derived yet
 *     (a restored older backup); {@code cleanDescription} and {@code cleanCounterpartyIban} likewise. Use {@link #shownCounterparty()} and
 *     {@link #shownDescription()} to show a transaction: they fall back to the delivered fields
 * @param noLongerReported a pending transaction the bank stopped reporting, kept because it has a note of the owner
 * @param accountName the name of its account, for pages that list several accounts
 */
public record Transaction(
        long id,
        long accountId,
        String accountName,
        LocalDate bookingDate,
        LocalDate valueDate,
        Money amount,
        String counterpartyName,
        String counterpartyIban,
        String description,
        TransactionStatus status,
        Source source,
        String reference,
        Instant firstSeenAt,
        Instant lastSeenAt,
        boolean noLongerReported,
        String note,
        String cleanCounterparty,
        String cleanCounterpartyIban,
        String cleanDescription) {

    /** The clean layer exists for this row. */
    public boolean derived() {
        return cleanDescription != null;
    }

    /** The counterparty to show and match on: the clean one, or the delivered one while the row is not derived. May be null. */
    public String shownCounterparty() {
        return derived() ? cleanCounterparty : counterpartyName;
    }

    /** The description to show: the clean one, or the delivered one while the row is not derived. Never null. */
    public String shownDescription() {
        return derived() ? cleanDescription : description;
    }

    public boolean pending() {
        return status == TransactionStatus.PENDING;
    }

    /**
     * The counterparty name shown is not the one worked out from the delivered fields alone (issues #201, #202): it was completed from other
     * transactions of the same IBAN, either a cut-off name made whole (issue #113) or a missing one filled in. No stored mark: it is what the
     * clean name differs by from {@link CleanText#derive}, so it is true while the repair is in force and not for a cleaning the pattern gives (a row not yet derived again after a new {@link CleanText#VERSION} may show it for a moment).
     */
    public boolean nameCompleted() {
        if (!derived() || cleanCounterparty == null) {
            return false;
        }
        String own = CleanText.derive(counterpartyName, counterpartyIban, description).counterparty();
        return !TransactionService.normalise(cleanCounterparty).equals(TransactionService.normalise(own));
    }
}
