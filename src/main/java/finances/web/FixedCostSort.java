package finances.web;

import finances.accounts.FixedCostMonth;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * How the running fixed costs of the fixed-costs page are ordered (issue #431): a column and a direction, like the transactions table (issue
 * #397). Only the order of the rows changes, never a figure. {@link #NONE} keeps the order the page always had.
 *
 * <p>The columns that have an order: the name (A to Z, without case), the amount (what it comes to in a year, so a yearly and a monthly cost
 * compare; largest first) and the date (this month's charge, else the next one; a cost without any comes last whichever way). The state is
 * a word, not an order, so it has no sort. Every order ends with the name and then the id, so it is total.
 */
record FixedCostSort(Column column, Order order) {

    enum Column {
        NAME, AMOUNT, DATE;

        String code() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** The order the first choice of this column gives: A to Z, largest first, soonest first. */
        Order firstOrder() {
            return this == AMOUNT ? Order.DESC : Order.ASC;
        }
    }

    enum Order {
        ASC, DESC;

        String code() {
            return name().toLowerCase(Locale.ROOT);
        }

        Order flipped() {
            return this == ASC ? DESC : ASC;
        }
    }

    /** No sort chosen: the rows stay in the order they come in. */
    static final FixedCostSort NONE = new FixedCostSort(null, null);

    /** The sort of two query values; nothing here is an error: an unknown column is {@link #NONE}, an unknown order the column's first one. */
    static FixedCostSort parse(String sort, String order) {
        String wanted = sort == null ? "" : sort.strip().toLowerCase(Locale.ROOT);
        for (Column column : Column.values()) {
            if (column.code().equals(wanted)) {
                String direction = order == null ? "" : order.strip().toLowerCase(Locale.ROOT);
                return new FixedCostSort(column, direction.equals("asc") ? Order.ASC : direction.equals("desc") ? Order.DESC : column.firstOrder());
            }
        }
        return NONE;
    }

    boolean isNone() {
        return column == null;
    }

    /** The sort a click on {@code target} leads to: the current column flips its order, another one starts at its first order. */
    FixedCostSort choose(Column target) {
        return target == column ? new FixedCostSort(column, order.flipped()) : new FixedCostSort(target, target.firstOrder());
    }

    /** The rows in this order; the list given is not changed. {@link #NONE} returns it as it is. */
    List<FixedCostMonth> apply(List<FixedCostMonth> months) {
        if (isNone()) {
            return months;
        }
        Comparator<FixedCostMonth> ties = Comparator.comparing((FixedCostMonth m) -> m.cost().name().toLowerCase(Locale.ROOT))
                .thenComparingLong(m -> m.cost().id());
        Comparator<FixedCostMonth> main = switch (column) {
            case NAME -> Comparator.comparing((FixedCostMonth m) -> m.cost().name().toLowerCase(Locale.ROOT));
            case AMOUNT -> Comparator.comparingLong(FixedCostSort::perYearCents);
            case DATE -> null;
        };
        if (column == Column.DATE) {
            // A cost with no date comes last in either direction, so only the dates are turned around.
            Comparator<LocalDate> byDate = order == Order.ASC ? Comparator.naturalOrder() : Comparator.reverseOrder();
            Comparator<FixedCostMonth> dated = Comparator.comparing(FixedCostSort::date, Comparator.nullsLast(byDate));
            return months.stream().sorted(dated.thenComparing(ties)).toList();
        }
        return months.stream().sorted((order == Order.ASC ? main : main.reversed()).thenComparing(ties)).toList();
    }

    /** What the cost comes to in a year, in cents: the amount of one charge times how many times it is charged. */
    private static long perYearCents(FixedCostMonth month) {
        return Math.multiplyExact(month.cost().amount().cents(), (long) month.cost().rhythm().perYear());
    }

    /** This month's charge date, else the next one; null for neither. */
    private static LocalDate date(FixedCostMonth month) {
        return month.expected().orElse(month.nextDue().orElse(null));
    }
}
