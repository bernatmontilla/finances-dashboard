package finances.web;

import finances.accounts.BalanceEntry;
import finances.money.Money;
import java.time.Instant;
import java.time.LocalDate;

/**
 * The views the parts page (issue #722) hands to the age line and the stale mark. The view records are package-private, so the demo, which lives in
 * another package, gets them through here. Test scope only; fictional data.
 */
public final class DemoPartsViews {

    private DemoPartsViews() {
    }

    /** A balance of today, or of {@code daysAgo} days ago. */
    public static Object balance(LocalDate today, long daysAgo) {
        LocalDate date = today.minusDays(daysAgo);
        return AccountViews.balance(new BalanceEntry(1, 1, Money.eur(123456), date, Instant.parse("2026-11-26T12:00:00Z")), today);
    }

    /** A stale mark, as a figure that was not updated for {@code days} days has. */
    public static Object stale(long days) {
        return new AccountViews.StaleView("stale.reason.not_updated", days, null);
    }
}
