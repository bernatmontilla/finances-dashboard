package finances.accounts;

import finances.money.Money;
import java.time.LocalDate;

/** One payment of the run an income proposal rests on (issue #167), as the transaction is now: a booked past fact with its booking date. */
public record IncomeProposalCharge(long transactionId, LocalDate bookingDate, Money amount, String accountName) {
}
