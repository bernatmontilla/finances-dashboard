package finances.accounts;

import finances.money.Money;
import java.time.Instant;
import java.time.LocalDate;

/** A payment the owner confirmed for a debt (issue #287): the transaction that paid it, with what the page shows of it. */
public record DebtLink(long transactionId, long accountId, LocalDate bookingDate, String accountName, Money amount, Instant linkedAt) {
}
