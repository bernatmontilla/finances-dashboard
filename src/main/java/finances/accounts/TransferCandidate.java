package finances.accounts;

import finances.money.Money;
import java.time.LocalDate;

/**
 * A transaction that could be the other side of a transfer the owner pairs by hand (issue #148).
 *
 * @param id the transaction
 * @param accountName the own account it is on
 * @param bookingDate when it was booked
 * @param amount its amount, the opposite of the transaction it is offered for
 */
public record TransferCandidate(long id, String accountName, LocalDate bookingDate, Money amount) {
}
