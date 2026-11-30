package finances.web;

import finances.accounts.Transaction;
import finances.accounts.TransactionPage;
import finances.money.Money;
import java.util.List;
import java.util.Objects;

/**
 * What a page shows of transactions: amounts formatted by {@code Money}, the texts are message
 * keys in the templates. A transaction always shows its booking date (hard rule 9).
 */
final class TransactionViews {

    private TransactionViews() {
    }

    /**
     * A transaction as listed: the clean counterparty and description (issue #81), and, apart from them, what the bank delivered.
     * {@code deliveredCounterparty} and {@code deliveredDescription} are only shown (under "As delivered") when they differ.
     */
    record Row(long id, long accountId, String accountName, String date, String counterparty, String description,
            String amount, boolean incoming, boolean pending, boolean noLongerReported, String note,
            String deliveredCounterparty, String deliveredDescription) {

        /** The bank's text differs from the clean text shown, so it is offered under "As delivered". */
        public boolean hasDelivered() {
            return !Objects.equals(collapse(deliveredCounterparty), collapse(counterparty))
                    || !collapse(deliveredDescription).equals(collapse(description));
        }

        /** Spaces do not count as a difference: the browser shows them collapsed anyway. */
        private static String collapse(String text) {
            return text == null ? null : text.strip().replaceAll("\\s+", " ");
        }

        public boolean hasDeliveredCounterparty() {
            return deliveredCounterparty != null;
        }

        public boolean hasDeliveredDescription() {
            return !deliveredDescription.isEmpty();
        }

        public boolean hasCounterparty() {
            return counterparty != null;
        }

        public boolean hasDescription() {
            return !description.isEmpty();
        }

        public boolean hasNote() {
            return note != null;
        }
    }

    record PageView(List<Row> rows, int page, boolean hasPrevious, boolean hasNext, int previous, int next) {

        public boolean isEmpty() {
            return rows.isEmpty();
        }
    }

    /** The page number of a query parameter; anything that is not a number is the first page. */
    static int pageNumber(String text) {
        try {
            return Math.max(0, Integer.parseInt(text.strip()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Money coming in: above zero. The template never compares amounts, so the sign is decided here. */
    static boolean isIncoming(Money amount) {
        return !amount.isNegative() && !amount.isZero();
    }

    static Row row(Transaction t) {
        return new Row(t.id(), t.accountId(), t.accountName(), t.bookingDate().toString(), t.shownCounterparty(),
                t.shownDescription(), t.amount().format(), isIncoming(t.amount()), t.pending(), t.noLongerReported(), t.note(),
                t.counterpartyName(), t.description());
    }

    static PageView page(TransactionPage page) {
        return new PageView(page.items().stream().map(TransactionViews::row).toList(), page.page(), page.hasPrevious(),
                page.hasNext(), page.page() - 1, page.page() + 1);
    }
}
