package finances.accounts;

import finances.money.Money;
import java.time.LocalDate;

/**
 * One charge of the run a fixed cost proposal rests on (issue #74), as the transaction is now: {@code amount} is positive (what was
 * paid) and {@code accountName} is the account it was booked on. Read only; a booked past fact with its booking date beside it.
 */
public record FixedCostProposalCharge(long transactionId, LocalDate bookingDate, Money amount, String accountName) {
}
