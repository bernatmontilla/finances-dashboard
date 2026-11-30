package finances.accounts;

import finances.money.Money;
import java.time.Instant;
import java.time.LocalDate;

/**
 * A balance row exactly as stored, for the CSV export (issue #163). {@code type}, {@code asOf} and {@code basis} are null for a balance
 * typed in or imported, and set for one a bank reported ({@link BalanceEntry} leaves them out).
 */
public record StoredBalance(long id, long accountId, Money amount, LocalDate date, Instant enteredAt, String type, Instant asOf,
        AsOfBasis basis) {
}
