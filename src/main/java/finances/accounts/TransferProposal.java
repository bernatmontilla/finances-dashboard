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
 * @param basis why the pair is proposed (issue #611); null for a rejected pair, which is not worked out again
 */
public record TransferProposal(long outId, long inId, String outAccountName, String inAccountName, LocalDate outDate, LocalDate inDate, Money amount,
        Basis basis) {

    /** What one row says about the other side's account: nothing, its counterparty name is the account's name, or its IBAN is the account's. */
    public enum Evidence {
        NOTHING,
        NAME,
        IBAN
    }

    /** What each side says (issue #611). Both {@link Evidence#NOTHING}: only the amount and the dates match, and neither row shows an IBAN. */
    public record Basis(Evidence out, Evidence in) {
    }

    /** A pair as the rejection list holds it: nothing to say about why. */
    public TransferProposal(long outId, long inId, String outAccountName, String inAccountName, LocalDate outDate, LocalDate inDate, Money amount) {
        this(outId, inId, outAccountName, inAccountName, outDate, inDate, amount, null);
    }
}
