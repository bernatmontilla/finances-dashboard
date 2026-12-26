package finances.sync;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;

/**
 * What needs the owner, in the order of urgency (issue #724). The principle: first what already makes a shown figure wrong, then what soon will,
 * then the work queues. The order is this class's rule, not the page's: the web layer only turns the ordered needs into cards and links. A need
 * is a kind, a count and a reference; it carries no amount, no name and no figure, so nothing here has an age to show (hard rule 9 is the page's).
 * Pure: it reads nothing and nothing here logs.
 */
public final class Needs {

    /** The {@code ref} of a {@link Kind#SOURCE_CHANGED} need for the after-tax source. */
    public static final long AFTER_TAX = 0;
    /** The {@code ref} of a {@link Kind#SOURCE_CHANGED} need for the private-expenses source. */
    public static final long PRIVATE_EXPENSES = 1;
    /** The {@code ref} of a {@link Kind#SOURCE_CHANGED} need for the business-fixed-costs source. */
    public static final long BUSINESS_FIXED_COSTS = 2;

    private Needs() {
    }

    /**
     * The kinds of need, most urgent first (the declaration order is the order of urgency). {@code countKind} says that the {@code count} is
     * how many things wait: such a need with a count of 0 or less is nothing and is dropped.
     */
    public enum Kind {
        CONSENT_EXPIRED(false),
        SOURCE_CHANGED(false),
        ACCOUNTS_STALE(true),
        AFTER_TAX_STALE(false),
        PRIVATE_EXPENSES_STALE(false),
        BUSINESS_FIXED_COSTS_STALE(false),
        FORECAST_BELOW_ZERO(false),
        FORECAST_BELOW_THRESHOLD(false),
        CONSENT_ENDS(false),
        NOTIFICATION_FAILED(false),
        BACKUP_FAILED(false),
        TO_CATEGORISE(true),
        FIXED_COSTS(true),
        TRANSFERS(true),
        INCOME(true),
        SPLITS(true);

        private final boolean countKind;

        Kind(boolean countKind) {
            this.countKind = countKind;
        }

        public boolean countKind() {
            return countKind;
        }
    }

    /**
     * One thing that needs the owner. {@code count} is how many things wait (a count kind), or for {@link Kind#CONSENT_ENDS} the days left;
     * {@code ref} tells apart needs of one kind (a consent's id, or {@link #AFTER_TAX} and the like for a changed source) and is null when there
     * is only one.
     */
    public record Need(Kind kind, long count, Long ref) {
    }

    /**
     * The needs in the order of urgency: by kind; consents that end with the fewest days left first; ties by {@code ref} (none first). A
     * count kind with a count of 0 or less is dropped. The input is not changed.
     */
    public static List<Need> ordered(Collection<Need> needs) {
        return orderedBy(needs, Function.identity());
    }

    /**
     * The same order for things that carry a need (a card with its need): the items in the order of their needs, those whose need is dropped left out.
     * Two items with equal needs both stay, in their input order (the sort is stable).
     */
    public static <T> List<T> orderedBy(Collection<T> items, Function<T, Need> needOf) {
        Comparator<Need> order = Comparator.comparing((Need need) -> need.kind())
                .thenComparingLong(need -> need.kind() == Kind.CONSENT_ENDS ? need.count() : 0)
                .thenComparing(Need::ref, Comparator.nullsFirst(Comparator.naturalOrder()));
        return items.stream().filter(item -> {
            Need need = needOf.apply(item);
            return !need.kind().countKind() || need.count() > 0;
        }).sorted(Comparator.comparing(needOf, order)).toList();
    }
}
