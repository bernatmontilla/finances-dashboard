package finances.accounts;

import finances.money.Money;
import java.time.LocalDate;

/**
 * A charge the owner left out of fixed cost proposals (issue #133), as the transaction is now: its booking date, the amount paid
 * (positive), its counterparty (may be null) and the name of its account.
 */
public record ExcludedCharge(long transactionId, LocalDate booked, Money amount, String counterparty, String account) {
}
