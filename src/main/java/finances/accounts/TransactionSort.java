package finances.accounts;

import java.util.Locale;

/**
 * How the transactions page is ordered (issue #397): a column and a direction. It is not part of {@link TransactionFilter}: the totals,
 * the "filtered" state and the export do not depend on the order. The default is the order the page always had: newest booking date first.
 */
public record TransactionSort(Column column, Order order) {

    /** The sortable columns. */
    public enum Column {
        DATE, COUNTERPARTY, DESCRIPTION, CATEGORY, ACCOUNT, AMOUNT;

        public String code() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** The order the first choice of this column gives: newest first, largest first, and A to Z for every text column. */
        public Order firstOrder() {
            return this == DATE || this == AMOUNT ? Order.DESC : Order.ASC;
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
            case COUNTERPARTY -> textFirst(TransactionService.SHOWN_NOW, direction);
            case DESCRIPTION -> textFirst(SHOWN_DESCRIPTION, direction);
            case ACCOUNT -> "lower(a.name)" + direction + ", a.id" + direction + ", t.booking_date desc, t.id desc";
            case CATEGORY -> CATEGORY_TIER + " asc, " + "lower(" + CATEGORY_NAME + ")" + direction + ", t.booking_date desc, t.id desc";
        };
    }

    /** A text order: rows without the text come last in both directions, ties end with the newest booking date and the highest id. */
    private static String textFirst(String text, String direction) {
        return "(" + text + " is null or " + text + " = '') asc, lower(" + text + ")" + direction + ", t.booking_date desc, t.id desc";
    }

    /** The description the page shows, on the alias {@code t} (the clean one, or the delivered one while the row is not derived). */
    private static final String SHOWN_DESCRIPTION = "coalesce(t.clean_description, t.description)";

    private static final String SPLIT_ROW = "exists (select 1 from transaction_split sp where sp.transaction_id = t.id)";

    /**
     * The name of the one category a row shows (issue #487), the way {@code CategoryService.assignments} decides it: a hand choice, else the
     * rule's category unless the owner chose "no category" by hand. Null for a transfer, a split row and a row without a category.
     */
    private static final String CATEGORY_NAME = "(select c.name from category c where t.is_transfer = 0 and not " + SPLIT_ROW + " and c.id = coalesce("
            + "(select h.category_id from transaction_category h where h.transaction_id = t.id), "
            + "case when exists (select 1 from transaction_no_category m where m.transaction_id = t.id) then null else t.rule_category_id end))";

    /** Rows with a named category first, then split rows (the page shows only the word), then transfers and rows without a category. */
    private static final String CATEGORY_TIER = "(case when " + CATEGORY_NAME + " is not null then 0 when t.is_transfer = 0 and " + SPLIT_ROW
            + " then 1 else 2 end)";
}
