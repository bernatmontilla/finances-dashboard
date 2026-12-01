package finances.accounts;

/**
 * An IBAN of the owner that has no account in the dashboard (issue #149), so that a transfer to or from it is recognised.
 *
 * @param id the entry
 * @param iban the compact upper-case IBAN
 * @param name what the transfer shows ("Transfer to ...")
 * @param scope private or business: decides whether a move is income (docs/decisions/96-transfers.md)
 * @param isAccount an account in the dashboard has this IBAN now, so the entry is ignored and can be removed
 */
public record OwnIban(long id, String iban, String name, Scope scope, boolean isAccount) {
}
