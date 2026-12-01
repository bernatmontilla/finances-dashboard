package finances.accounts;

import finances.money.Money;
import java.time.Instant;

/**
 * A price the owner kept (issues #22 and #212): the charge {@code transactionId} was accepted at its price. {@code amount} is null for a
 * row stored before the amount was kept and whose transaction could not fill it in.
 */
public record KeptPrice(long fixedCostId, long transactionId, Money amount, Instant keptAt) {
}
