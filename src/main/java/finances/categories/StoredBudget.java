package finances.categories;

import finances.money.Money;
import java.time.Instant;
import java.time.YearMonth;

/** One row of the budget table (the CSV export, issue #213): from {@code fromMonth} on the limit is {@code limit}; null means removed. */
public record StoredBudget(long categoryId, YearMonth fromMonth, Money limit, Instant setAt) {
}
