package finances.accounts;

import finances.accounts.RepeatingCharges.Charge;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;

/**
 * The rule that says whether the incoming payments of one payer look like an irregular income source (issue #530): paid in several of the
 * recent months, on no rhythm. Plain values in, a result or nothing out: no clock, no database, no names. The caller groups the payments by
 * payer and tries {@link RepeatingCharges} first (a payer with a rhythm is a repeating proposal).
 *
 * <p>The window is the {@link #WINDOW_MONTHS} calendar months that end with the month of {@code today}. A payer needs payments in at least
 * {@link #MINIMUM_MONTHS} distinct booking months of it and one in this month or the {@link #RECENT_MONTHS} before (otherwise it has
 * stopped). The expected amount is the median of the monthly totals (payments of one month added together, only months with a payment):
 * the lower of the two middle totals for an even count, so there is no averaging and no rounding (hard rule 8).
 */
final class IrregularIncome {

    static final int WINDOW_MONTHS = 12;
    static final int MINIMUM_MONTHS = 3;
    static final int RECENT_MONTHS = 2;

    private IrregularIncome() {
    }

    /** The expected amount in cents, how many months of the window paid, and the payments of the window, newest first. */
    record Found(long expectedCents, int months, List<Charge> charges) {

        Charge newest() {
            return charges.getFirst();
        }
    }

    /**
     * @param chargesOldestFirst the payer's booked incoming payments ordered by booking date, then id
     * @param today the application's calendar day
     */
    static Optional<Found> find(List<Charge> chargesOldestFirst, LocalDate today) {
        YearMonth current = YearMonth.from(today);
        YearMonth oldest = current.minusMonths(WINDOW_MONTHS - 1L);
        TreeMap<YearMonth, Long> totals = new TreeMap<>();
        List<Charge> inWindow = new ArrayList<>();
        for (Charge charge : chargesOldestFirst) {
            YearMonth month = YearMonth.from(charge.booked());
            if (month.isBefore(oldest) || month.isAfter(current)) {
                continue;
            }
            totals.merge(month, charge.cents(), Long::sum);
            inWindow.add(charge);
        }
        if (totals.size() < MINIMUM_MONTHS || totals.lastKey().isBefore(current.minusMonths(RECENT_MONTHS))) {
            return Optional.empty();
        }
        List<Long> sorted = totals.values().stream().sorted().toList();
        long median = sorted.get((sorted.size() - 1) / 2);
        List<Charge> newestFirst = new ArrayList<>(inWindow);
        java.util.Collections.reverse(newestFirst);
        return Optional.of(new Found(median, totals.size(), List.copyOf(newestFirst)));
    }
}
