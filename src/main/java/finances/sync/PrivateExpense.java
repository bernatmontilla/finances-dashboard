package finances.sync;

import java.time.LocalDate;

/**
 * One expense of a valid answer of the private-expenses source ({@code docs/contracts/private-expenses-source.md}): what the dashboard keeps.
 * {@code amountCents} is as the source gives it, positive for money spent and negative for a refund; the stored amount is its negation.
 * {@code counterpartyIban} is the optional IBAN as the source sent it (null when absent); the transaction store compacts it.
 * {@code raw} is the expense object as compact JSON, kept next to the normalised fields (it holds the {@code category_hint}).
 */
public record PrivateExpense(String id, LocalDate bookingDate, long amountCents, String counterparty, String counterpartyIban, String description,
        String categoryHint, String raw) {
}
