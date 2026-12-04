package finances.accounts;

import finances.money.Money;
import java.time.Instant;

/**
 * "Not an income source" (issue #167): what the owner rejected, kept until the owner undoes it. A proposal of the same payer whose amount
 * is within the matching tolerance ({@link ReservationService#amountClose}) of {@code amount} is hidden.
 */
public record IncomeRejection(long id, String name, String counterpartyIban, String nameKey, Money amount, Instant rejectedAt) {
}
