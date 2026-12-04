package finances.accounts;

import java.util.Locale;

/**
 * How the transactions page is ordered (issue #397): a column and a direction. It is not part of {@link TransactionFilter}: the totals,
 * the "filtered" state and the export do not depend on the order. The default is the order the page always had: newest booking date first.
 */
public record TransactionSort(Column column, Order order) {

    /** The sortable columns. */
    public enum Column {
        DATE, COUNTERPARTY, AMOUNT;

        public String code() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** The order the first choice of this column gives: newest first, A to Z, largest first. */
        public Order firstOrder() {
            return this == COUNTERPARTY ? Order.ASC : Order.DESC;
        }
    }

    public enum Order {
        ASC, DESC;

        public String code() {
            return name().toLowerCase(Locale.ROOT);
        }

        public Order flipped() {
            return this == ASC ? DESC : ASC;
        }
    }

    /** Newest booking date first. */
    public static final TransactionSort DEFAULT = new TransactionSort(Column.DATE, Order.DESC);

    /**
     * The sort of two query values. An unknown or missing column is the default; an unknown or missing order is the first order of the column.
     * Nothing here is an error: an order cannot make a figure wrong.
     */
    public static TransactionSort parse(String sort, String order) {
        Column column = null;
        for (Column candidate : Column.values()) {
            if (candidate.code().equals(sort == null ? "" : sort.strip().toLowerCase(Locale.ROOT))) {
                column = candidate;
            }
        }
        if (column == null) {
            return DEFAULT;
        }
        String wanted = order == null ? "" : order.strip().toLowerCase(Locale.ROOT);
        Order direction = wanted.equals("asc") ? Order.ASC : wanted.equals("desc") ? Order.DESC : column.firstOrder();
        return new TransactionSort(column, direction);
    }

    public boolean isDefault() {
        return equals(DEFAULT);
    }

    public String code() {
        return column.code();
    }

    public String orderCode() {
        return order.code();
    }

    /** The sort a click on {@code target} leads to: the current column flips its order, another column starts at its first order. */
    public TransactionSort choose(Column target) {
        return target == column ? new TransactionSort(column, order.flipped()) : new TransactionSort(target, target.firstOrder());
    }

    /**
     * The {@code order by} of the page query on the aliases of {@code TransactionService}. Every order ends with the date newest first and the
     * highest id, so it is total and offset paging stays stable.
     */
    String orderBy() {
        String direction = order == Order.ASC ? " asc" : " desc";
        return switch (column) {
            case DATE -> "t.booking_date" + direction + ", t.id" + direction;
            case AMOUNT -> "abs(t.amount_cents)" + direction + ", t.booking_date desc, t.id desc";
            case COUNTERPARTY -> "(" + TransactionService.SHOWN_NOW + " is null or " + TransactionService.SHOWN_NOW + " = '') asc, lower("
                    + TransactionService.SHOWN_NOW + ")" + direction + ", t.booking_date desc, t.id desc";
        };
    }
}
