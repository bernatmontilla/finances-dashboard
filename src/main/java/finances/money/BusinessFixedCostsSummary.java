package finances.money;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * The business fixed costs the bookkeeping tool reports (issue #175), in short: what they come to per month and per year, and which are
 * still to come this month. Pure rules on plain values: no clock, no database, no web layer. These costs are shown only. Nothing here is
 * subtracted from any headline number (the after-tax amount from the same tool already counts them), and they are never added to the
 * owner's own fixed costs: the two lists have different ages.
 *
 * <p>A cost is <em>still to come</em> when its next due date is on or before the last day of the current month; one dated before today is
 * also <em>overdue</em> (the tool has not seen it paid). A later one is listed, but not still to come.
 */
public final class BusinessFixedCostsSummary {

    private BusinessFixedCostsSummary() {
    }

    /** One cost as the tool reports it: {@code amount} is one charge, {@code nextDue} the next one the tool has not seen paid. */
    public record Cost(String id, String name, Money amount, Rhythm rhythm, LocalDate nextDue, String counterparty) {
    }

    /** A cost with where it stands today. */
    public record Entry(Cost cost, boolean stillToCome, boolean overdue) {
    }

    /**
     * @param entries every cost, the earliest next due date first (then by name, then by id)
     * @param stillToCome the entries still to come this month, in the same order
     * @param perMonth a twelfth of a year, rounded up: a cost is never shown lower than it is
     * @param stillToComeTotal the amounts of the costs still to come
     */
    public record Summary(List<Entry> entries, List<Entry> stillToCome, Money perMonth, Money perYear, Money stillToComeTotal) {

        public Summary {
            entries = List.copyOf(entries);
            stillToCome = List.copyOf(stillToCome);
        }

        public boolean isEmpty() {
            return entries.isEmpty();
        }

        public boolean hasStillToCome() {
            return !stillToCome.isEmpty();
        }
    }

    public static Summary of(List<Cost> costs, LocalDate today) {
        LocalDate monthEnd = YearMonth.from(today).atEndOfMonth();
        List<Entry> entries = costs.stream()
                .sorted(Comparator.comparing(Cost::nextDue).thenComparing(cost -> cost.name().toLowerCase(Locale.ROOT)).thenComparing(Cost::id))
                .map(cost -> new Entry(cost, !cost.nextDue().isAfter(monthEnd), cost.nextDue().isBefore(today)))
                .toList();
        long perYear = 0;
        for (Entry entry : entries) {
            Cost cost = entry.cost();
            if (!Regional.currency().equals(cost.amount().currency())) {
                throw new IllegalArgumentException("Business fixed costs are in the installation's currency.");
            }
            perYear = Math.addExact(perYear, cost.rhythm().yearlyCents(cost.amount().cents()));
        }
        List<Entry> toCome = entries.stream().filter(Entry::stillToCome).toList();
        return new Summary(entries, toCome, Money.ofCents(Math.ceilDiv(perYear, 12L)), Money.ofCents(perYear),
                Money.sum(toCome.stream().map(entry -> entry.cost().amount()).toList()));
    }
}
