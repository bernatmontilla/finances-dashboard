package finances.money;

import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Monthly limits suggested from what is usually spent (docs/decisions/goals-and-budgets-little-upkeep.md), so that starting with budgets is ticking a
 * list instead of working out amounts. Pure rules on plain values in whole cents: nothing reads a clock or a database, nothing logs. A suggestion is
 * only a proposal: the owner saves it or not.
 */
public final class SuggestedLimits {

    private SuggestedLimits() {
    }

    /** A category with less everyday spending a month than this is not worth a limit. */
    public static final long FROM_CENTS = 1_000;

    /** How much less than usual the owner may aim for, in percent. */
    public static final List<Integer> AIMS = List.of(0, 10, 20);

    /** One category: what was spent in it per month, and how much of that was bills (both may lack a month). */
    public record Facts(long categoryId, String name, Map<YearMonth, Long> spent, Map<YearMonth, Long> bills) {
    }

    /**
     * A category that can get a limit. {@code usualCents} is the usual month with its bills and {@code billsCents} the bills in it, because a budget counts
     * both; {@code regular}: there was everyday spending in at least half of the months, so a limit per month fits.
     */
    public record Suggestion(long categoryId, String name, long usualCents, long billsCents, boolean regular) {

        /** The limit for an aim: the bills stay what they are, the rest goes down by {@code lessPercent}, and the whole is rounded up. */
        public long limitCents(int lessPercent) {
            long everyday = Math.subtractExact(usualCents, billsCents);
            long aimed = Math.ceilDiv(Math.multiplyExact(everyday, 100L - lessPercent), 100L);
            return roundUp(Math.addExact(billsCents, aimed));
        }
    }

    /**
     * The suggestions, the regular ones first and then by size, and the names of the categories that are left out because at least half of what they
     * usually cost is bills: a limit changes nothing about those. {@code months} is how many months the usual rests on; without any there is nothing.
     */
    public record Result(int months, List<Suggestion> suggestions, List<String> mostlyBills) {
    }

    /** The suggestions for the running month {@code month} from the {@code months} whole months before it. */
    public static Result of(YearMonth month, int months, List<Facts> categories) {
        List<Suggestion> suggestions = new ArrayList<>();
        List<String> mostlyBills = new ArrayList<>();
        for (Facts category : months == 0 ? List.<Facts>of() : categories) {
            long spent = 0;
            long bills = 0;
            int with = 0;
            for (int back = 1; back <= months; back++) {
                long all = category.spent().getOrDefault(month.minusMonths(back), 0L);
                long bill = category.bills().getOrDefault(month.minusMonths(back), 0L);
                spent = Math.addExact(spent, all);
                bills = Math.addExact(bills, bill);
                if (all > bill) {
                    with++;
                }
            }
            long usual = MonthlyReview.average(spent, months);
            long usualBills = Math.max(0, MonthlyReview.average(bills, months));
            if (usualBills > 0 && Math.multiplyExact(usualBills, 2L) >= usual) {
                mostlyBills.add(category.name());
            } else if (usual - usualBills >= FROM_CENTS) {
                suggestions.add(new Suggestion(category.categoryId(), category.name(), usual, usualBills, with * 2 >= months));
            }
        }
        suggestions.sort(Comparator.comparing(Suggestion::regular).reversed().thenComparing(Comparator.comparingLong(Suggestion::usualCents).reversed())
                .thenComparingLong(Suggestion::categoryId));
        return new Result(months, List.copyOf(suggestions), List.copyOf(mostlyBills));
    }

    /** Up to a round amount: whole euros below 50.00, steps of 5.00 below 200.00 and steps of 10.00 from there. */
    static long roundUp(long cents) {
        long step = cents < 5_000 ? 100 : cents < 20_000 ? 500 : 1_000;
        return Math.multiplyExact(Math.ceilDiv(cents, step), step);
    }
}
