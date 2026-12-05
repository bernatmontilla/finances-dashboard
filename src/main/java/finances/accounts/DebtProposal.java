package finances.accounts;

import finances.money.Money;
import java.time.LocalDate;

/** A booked transaction that looks like a payment of a debt (issue #287), waiting for the owner to confirm or dismiss it. */
public record DebtProposal(long transactionId, LocalDate bookingDate, String accountName, Money amount) {
}
