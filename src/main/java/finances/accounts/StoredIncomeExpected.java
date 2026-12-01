package finances.accounts;

import finances.money.Money;
import java.time.Instant;
import java.time.YearMonth;

/** An expected amount of an irregular income source for one month, as stored (the CSV export, issue #213). */
public record StoredIncomeExpected(long sourceId, YearMonth month, Money amount, Instant setAt) {
}
