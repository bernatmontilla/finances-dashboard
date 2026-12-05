package finances.accounts;

import java.time.Instant;

/**
 * Who the payments of a debt go to (issue #287): the IBAN or the name the owner entered, as {@code FixedCostService} keeps a fixed
 * cost's counterparty. At least one of the two is set; the IBAN is stored compact and upper case.
 */
public record DebtLender(long accountId, String counterpartyName, String counterpartyIban, Instant changedAt) {
}
