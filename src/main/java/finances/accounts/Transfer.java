package finances.accounts;

/**
 * What a transaction is as far as transfers go (issue #96), for showing it.
 *
 * @param transactionId the transaction
 * @param kind what it is
 * @param otherId the other side of the pair ({@link Kind#PAIRED} only), else null
 * @param otherAccountName the account of the other side, when paired
 * @param ownAccountName the own account the counterparty IBAN names, when there is one
 * @param crossesScope the money moves between a private and a business account
 */
public record Transfer(long transactionId, Kind kind, Long otherId, String otherAccountName, String ownAccountName, boolean crossesScope) {

    public enum Kind {
        /** Two transactions, one on each own account. */
        PAIRED,
        /** The counterparty IBAN is an own account's, and the other side is not a transaction in the dashboard. */
        OWN_ACCOUNT,
        /** The owner marked it as a transfer. */
        HAND,
        /** The owner said it is not a transfer, so the automatic recognition leaves it alone. */
        NOT_TRANSFER
    }

    /** Whether it counts as a transfer: left out of spending and income. */
    public boolean isTransferKind() {
        return kind != Kind.NOT_TRANSFER;
    }

    /** The owner decided this one; it can be handed back to the dashboard. */
    public boolean isByHand() {
        return kind == Kind.HAND || kind == Kind.NOT_TRANSFER;
    }
}
