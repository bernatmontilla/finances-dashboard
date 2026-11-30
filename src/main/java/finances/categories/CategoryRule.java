package finances.categories;

import finances.accounts.Scope;
import finances.accounts.TransactionFilter;

/**
 * A rule of the owner: when every part that is set holds for a transaction, the rule's category is the transaction's (issue #88).
 * Rules are tried in {@code position} order and the first match wins.
 *
 * @param counterparty text contained in the clean counterparty, or null
 * @param counterpartyIban the IBAN of the counterparty, compact and upper case, or null
 * @param descriptionWords words that all occur in the clean description, in any order, or null
 * @param accountId limited to this account, or null
 * @param scope limited to accounts of this scope, or null
 * @param direction limited to incoming or outgoing amounts, or null
 * @param categoryScope the scope of the rule's category (null: both); a rule never sets a category on another scope's accounts
 */
public record CategoryRule(long id, int position, String counterparty, String counterpartyIban, String descriptionWords, Long accountId,
        Scope scope, TransactionFilter.Direction direction, long categoryId, Scope categoryScope) {
}
