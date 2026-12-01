package finances.accounts;

import finances.money.Money;
import java.time.LocalDate;

/**
 * Two transactions that look like the two sides of a move between own accounts, but no IBAN says so (issue #148). Worked out when
 * read, never stored; the owner pairs them or rejects them.
 *
 * @param outId the outgoing transaction
 * @param inId the incoming transaction
 * @param outAccountName the account the money left
 * @param inAccountName the account the money arrived on
 * @param outDate when the outgoing one was booked
 * @param inDate when the incoming one was booked
 * @param amount the amount moved, positive
 */
public record TransferProposal(long outId, long inId, String outAccountName, String inAccountName, LocalDate outDate, LocalDate inDate, Money amount) {
}
