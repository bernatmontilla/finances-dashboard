package finances.web;

import finances.accounts.Account;
import finances.accounts.AccountException;
import finances.accounts.MatchedFixedCost;
import finances.accounts.Reservation;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.Transaction;
import finances.accounts.TransactionFilter;
import finances.accounts.TransactionPage;
import finances.accounts.TransactionSort;
import finances.accounts.TransactionTotals;
import finances.accounts.Transfer;
import finances.categories.Assignment;
import finances.money.AmountFormatException;
import finances.money.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.web.util.UriComponentsBuilder;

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
            String amount, boolean incoming, boolean pending, boolean noLongerReported, String noLongerReportedKey, String note,
            String deliveredCounterparty, String deliveredDescription, CategoryViews.Label category, TransferView transfer, String back,
            boolean nameCompleted, boolean possibleTransfer) {

        /**
         * Where the row leads: the page of the transaction, which remembers the list it was opened from (issue #137) in {@code back}, the query
         * of that list. Null for a list that has nothing to remember (no filter, the default order, the first page).
         */
        public String href() {
            return back == null ? "/transactions/" + id
                    : UriComponentsBuilder.fromPath("/transactions/" + id).queryParam("back", back).build().encode().toUriString();
        }

        /** The transaction is a transfer between own accounts (issue #96): it shows that instead of a category. */
        public boolean hasTransfer() {
            return transfer != null;
        }

        /** An expense the bookkeeping tool removed (issue #117): kept, not counted, shown dimmed. */
        public boolean hasRemovedExpense() {
            return noLongerReported && "transactions.removedInBookkeeping".equals(noLongerReportedKey);
        }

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

        /** The description is too long for the row: it is cut off and opens to the whole text (issue #109). */
        public boolean hasLongDescription() {
            return LongText.isLong(description, LongText.DESCRIPTION);
        }

        public boolean hasNote() {
            return note != null;
        }

        /** The note is too long for the row (issue #221): it is cut off and opens to the whole text, like a description. */
        public boolean hasLongNote() {
            return LongText.isLong(note, LongText.NOTE);
        }
    }

    /** The links of the pager are ready-made, with the filters in them (issue #84). */
    record PageView(List<Row> rows, int page, boolean hasPrevious, boolean hasNext, String newerHref, String olderHref, boolean filtered,
            SortView sort) {

        /** A page without sortable headers (the page of an account): the table shows plain headers. */
        PageView(List<Row> rows, int page, boolean hasPrevious, boolean hasNext, String newerHref, String olderHref, boolean filtered) {
            this(rows, page, hasPrevious, hasNext, newerHref, olderHref, filtered, null);
        }

        public boolean hasSort() {
            return sort != null;
        }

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

    /**
     * What a transfer (issue #96) says about a transaction: a message key, the other account when paired, and where the other side is.
     * {@code notTransfer} is the owner's "this is not a transfer", shown on the page of the transaction only.
     */
    record TransferView(String key, String account, Long otherId, boolean byHand, boolean crossesScope, boolean notTransfer) {

        public boolean hasAccount() {
            return account != null;
        }

        public boolean hasOther() {
            return otherId != null;
        }
    }

    /** A transaction the owner can pair the one on the page with by hand (issue #148). */
    record CandidateView(long id, String accountName, String date, String amount) {
    }

    static List<CandidateView> candidates(List<finances.accounts.TransferCandidate> found) {
        return found.stream().map(c -> new CandidateView(c.id(), c.accountName(), c.bookingDate().toString(), c.amount().format())).toList();
    }

    /** How a transfer is shown, or null for a transaction that is none (and for the owner's "not a transfer" when {@code onlyTransfers}). */
    static TransferView transferView(Transfer transfer, boolean incoming, boolean onlyTransfers) {
        if (transfer == null || (onlyTransfers && !transfer.isTransferKind())) {
            return null;
        }
        return switch (transfer.kind()) {
            case PAIRED -> new TransferView(incoming ? "transfer.from" : "transfer.to", transfer.otherAccountName(), transfer.otherId(), false,
                    transfer.crossesScope(), false);
            case HAND_PAIRED -> new TransferView(incoming ? "transfer.from" : "transfer.to", transfer.otherAccountName(), transfer.otherId(), true,
                    transfer.crossesScope(), false);
            case OWN_ACCOUNT -> new TransferView("transfer.own", null, null, false, transfer.crossesScope(), false);
            case OWN_IBAN -> new TransferView(incoming ? "transfer.from" : "transfer.to", transfer.ownAccountName(), null, false, transfer.crossesScope(),
                    false);
            case HAND -> new TransferView("transfer.own", null, null, true, transfer.crossesScope(), false);
            case NOT_TRANSFER -> new TransferView("transfer.not", null, null, true, false, true);
        };
    }

    /** What a row the source no longer reports says: the bank stopped reporting a pending row, the bookkeeping tool removed an expense (issue #117). */
    static String noLongerReportedKey(Transaction t) {
        return t.source() == Source.BOOKKEEPING ? "transactions.removedInBookkeeping" : "transactions.noLongerReported";
    }

    static Row row(Transaction t, Assignment assignment) {
        return row(t, assignment, null);
    }

    static Row row(Transaction t, Assignment assignment, Transfer transfer) {
        return row(t, assignment, transfer, null);
    }

    static Row row(Transaction t, Assignment assignment, Transfer transfer, String back) {
        return row(t, assignment, transfer, back, false);
    }

    /** {@code possibleTransfer}: the row is one side of a pair the dashboard proposes (issue #228); it shows a mark that leads to the proposals. */
    static Row row(Transaction t, Assignment assignment, Transfer transfer, String back, boolean possibleTransfer) {
        return new Row(t.id(), t.accountId(), t.accountName(), t.bookingDate().toString(), t.shownCounterparty(),
                t.shownDescription(), t.amount().format(), isIncoming(t.amount()), t.pending(), t.noLongerReported(), noLongerReportedKey(t), t.note(),
                t.counterpartyName(), t.description(), CategoryViews.label(assignment),
                transferView(transfer, isIncoming(t.amount()), true), back, t.nameCompleted(), possibleTransfer);
    }

    /** A page of transactions with the category of each and how it was set (issue #88). */
    static PageView page(TransactionPage page, String path, FilterForm form, Map<Long, Assignment> assignments) {
        return page(page, path, form, assignments, Map.of());
    }

    /** The same, with which of them are transfers between own accounts (issue #96). */
    static PageView page(TransactionPage page, String path, FilterForm form, Map<Long, Assignment> assignments, Map<Long, Transfer> transfers) {
        return page(page, path, form, TransactionSort.DEFAULT, assignments, transfers, false);
    }

    /** The same in the order of {@code sort}, with the pager links keeping it; {@code sortable} gives the table headers that choose the order (issue #397). */
    static PageView page(TransactionPage page, String path, FilterForm form, TransactionSort sort, Map<Long, Assignment> assignments,
            Map<Long, Transfer> transfers, boolean sortable) {
        return page(page, path, form, sort, assignments, transfers, java.util.Set.of(), sortable);
    }

    /** The same, with the ids of the rows that are one side of a proposed transfer (issue #228). */
    static PageView page(TransactionPage page, String path, FilterForm form, TransactionSort sort, Map<Long, Assignment> assignments,
            Map<Long, Transfer> transfers, java.util.Set<Long> proposed, boolean sortable) {
        // The rows of the transactions page remember the list they are in (issue #137).
        return page(page, path, form, sort, assignments, transfers, proposed, sortable, sortable, false);
    }

    /** The page of the transactions list while the owner is choosing several rows (issue #577): the pager and the sort headers keep that mode. */
    static PageView page(TransactionPage page, String path, FilterForm form, TransactionSort sort, Map<Long, Assignment> assignments,
            Map<Long, Transfer> transfers, java.util.Set<Long> proposed, boolean sortable, boolean choosing) {
        return page(page, path, form, sort, assignments, transfers, proposed, sortable, sortable, choosing);
    }

    /** The page of one account in the order of {@code sort} (issue #488): sortable headers, no filters, and rows that have no list to go back to. */
    static PageView accountPage(TransactionPage page, String path, TransactionSort sort, Map<Long, Assignment> assignments, Map<Long, Transfer> transfers) {
        return page(page, path, FilterForm.EMPTY, sort, assignments, transfers, java.util.Set.of(), true, false, false);
    }

    private static PageView page(TransactionPage page, String path, FilterForm form, TransactionSort sort, Map<Long, Assignment> assignments,
            Map<Long, Transfer> transfers, java.util.Set<Long> proposed, boolean sortable, boolean rowsRememberTheList, boolean choosing) {
        String back = rowsRememberTheList ? backQuery(form, sort, page.page()) : null;
        return new PageView(page.items().stream().map(t -> row(t, assignments.get(t.id()), transfers.get(t.id()), back, proposed.contains(t.id()))).toList(), page.page(), page.hasPrevious(),
                page.hasNext(), href(path, form, sort, page.page() - 1, choosing), href(path, form, sort, page.page() + 1, choosing), !form.equals(FilterForm.EMPTY),
                sortable ? sortView(path, form, sort, choosing) : null);
    }

    // ----- the list a transaction was opened from (issue #137)

    /** The list a page of one transaction goes back to: its filters, order and page. */
    record ListContext(FilterForm form, TransactionSort sort, int page) {

        /** The address of the list. */
        String href(String path) {
            return TransactionViews.href(path, form, sort, page);
        }
    }

    /** The query that tells the page of a transaction which list it was opened from; null for the plain first page of everything. */
    static String backQuery(FilterForm form, TransactionSort sort, int page) {
        String href = href("/transactions", form, sort, page);
        int mark = href.indexOf('?');
        return mark < 0 ? null : href.substring(mark + 1);
    }

    /**
     * The list that a {@code back} value stands for. It is read like the query of the list itself, so only the known filters, the order and the page
     * survive and the address is rebuilt from them: whatever else a link carried is dropped, and the result always leads to the list page.
     */
    static ListContext listContext(String back) {
        try {
            return readListContext(back);
        } catch (IllegalArgumentException e) {
            // A hand-edited address with a broken escape: the plain list, never an error page.
            return readListContext(null);
        }
    }

    private static ListContext readListContext(String back) {
        var params = back == null || back.isBlank() ? new org.springframework.util.LinkedMultiValueMap<String, String>()
                : UriComponentsBuilder.fromUriString("?" + back).build().getQueryParams();
        java.util.function.Function<String, String> get = name -> {
            List<String> values = params.get(name);
            return values == null || values.isEmpty() ? "" : org.springframework.web.util.UriUtils.decode(values.get(0), java.nio.charset.StandardCharsets.UTF_8);
        };
        FilterForm form = new FilterForm(get.apply("q"), get.apply("account"), get.apply("scope"), get.apply("from"), get.apply("to"),
                get.apply("direction"), get.apply("min"), get.apply("max"), get.apply("category"), get.apply("income"), get.apply("hint"));
        return new ListContext(form, TransactionSort.parse(get.apply("sort"), get.apply("order")), pageNumber(get.apply("page").isEmpty() ? "0" : get.apply("page")));
    }

    // ----- the order (issue #397)

    /** One sortable header: where choosing it leads, whether it is the current order, its {@code aria-sort} value and the words of the order. */
    record SortHeader(String href, boolean current, String ariaSort, String orderKey) {
    }

    /** The sortable headers of the transactions table (issue #487 added description, category and account). */
    record SortView(SortHeader date, SortHeader counterparty, SortHeader description, SortHeader category, SortHeader account, SortHeader amount) {
    }

    static SortView sortView(String path, FilterForm form, TransactionSort sort) {
        return sortView(path, form, sort, false);
    }

    /** The same while choosing several rows (issue #577): a header leads to the same list in the new order, still choosing. */
    static SortView sortView(String path, FilterForm form, TransactionSort sort, boolean choosing) {
        return new SortView(header(path, form, sort, TransactionSort.Column.DATE, choosing), header(path, form, sort, TransactionSort.Column.COUNTERPARTY, choosing),
                header(path, form, sort, TransactionSort.Column.DESCRIPTION, choosing), header(path, form, sort, TransactionSort.Column.CATEGORY, choosing),
                header(path, form, sort, TransactionSort.Column.ACCOUNT, choosing), header(path, form, sort, TransactionSort.Column.AMOUNT, choosing));
    }

    private static SortHeader header(String path, FilterForm form, TransactionSort sort, TransactionSort.Column column, boolean choosing) {
        boolean current = sort.column() == column;
        TransactionSort.Order shown = current ? sort.order() : column.firstOrder();
        String ariaSort = !current ? "none" : sort.order() == TransactionSort.Order.ASC ? "ascending" : "descending";
        // The words say what the order is now (current) or what choosing the header gives (not yet current): both read as "newest first" and so on.
        return new SortHeader(href(path, form, sort.choose(column), 0, choosing), current, ariaSort,
                current ? "transactions.sort." + column.code() + "." + shown.code() : null);
    }

    /** The page of an account: no filters. */
    static PageView page(TransactionPage page, String path, Map<Long, Assignment> assignments) {
        return page(page, path, FilterForm.EMPTY, assignments, Map.of());
    }

    static PageView page(TransactionPage page, String path, Map<Long, Assignment> assignments, Map<Long, Transfer> transfers) {
        return page(page, path, FilterForm.EMPTY, assignments, transfers);
    }

    // ----- the filters (issue #84)

    /** What the filter form posted, as typed (stripped, never null): it goes back into the form and into the links, so a filtered view can be bookmarked. */
    record FilterForm(String q, String account, String scope, String from, String to, String direction, String min, String max,
            String category, String income, String hint) {

        static final FilterForm EMPTY = new FilterForm("", "", "", "", "", "", "", "", "", "", "");

        /** A form without a category hint part (issue #590). */
        FilterForm(String q, String account, String scope, String from, String to, String direction, String min, String max, String category,
                String income) {
            this(q, account, scope, from, to, direction, min, max, category, income, "");
        }

        /** A form without an income source part (issue #248). */
        FilterForm(String q, String account, String scope, String from, String to, String direction, String min, String max, String category) {
            this(q, account, scope, from, to, direction, min, max, category, "");
        }

        /** A form without a category part. */
        FilterForm(String q, String account, String scope, String from, String to, String direction, String min, String max) {
            this(q, account, scope, from, to, direction, min, max, "");
        }

        FilterForm {
            q = tidy(q);
            account = tidy(account);
            scope = tidy(scope);
            from = tidy(from);
            to = tidy(to);
            direction = tidy(direction);
            min = tidy(min);
            max = tidy(max);
            category = tidy(category);
            income = tidy(income);
            hint = tidy(hint);
        }

        FilterForm between(LocalDate first, LocalDate last) {
            return new FilterForm(q, account, scope, first.toString(), last.toString(), direction, min, max, category, income, hint);
        }

        /** Something other than the search phrase is set: the other filters are shown open at phone width. */
        public boolean hasMore() {
            return !(account.isEmpty() && scope.isEmpty() && from.isEmpty() && to.isEmpty() && direction.isEmpty() && min.isEmpty()
                    && max.isEmpty() && category.isEmpty() && income.isEmpty() && hint.isEmpty());
        }

        private static String tidy(String text) {
            return text == null ? "" : text.strip();
        }
    }

    /** The value of {@code ?income=} for other income (issue #671): the incoming rows counted for no source, with no category and no split. */
    static final String OTHER_INCOME = "other";

    /**
     * The filter read from the form, or the message keys of what could not be read: then no list and no totals are shown.
     * {@code incomeSourceId} is the source chosen, {@link TransactionFilter.IncomeRows#OTHER} for other income, null for neither.
     */
    record Parsed(TransactionFilter filter, List<String> errors, Long incomeSourceId) {

        Parsed(TransactionFilter filter, List<String> errors) {
            this(filter, errors, null);
        }

        public boolean valid() {
            return errors.isEmpty();
        }
    }

    static Parsed parse(FilterForm form) {
        List<String> errors = new ArrayList<>();
        List<Long> accountIds = accountIds(form.account(), errors);
        Scope scope = null;
        if (!form.scope().isEmpty()) {
            try {
                scope = Scope.parse(form.scope());
            } catch (AccountException e) {
                errors.add("transactions.filter.error.scope");
            }
        }
        LocalDate from = date(form.from(), "transactions.filter.error.from", errors);
        LocalDate to = date(form.to(), "transactions.filter.error.to", errors);
        if (from != null && to != null && from.isAfter(to)) {
            errors.add("transactions.filter.error.dates");
        }
        TransactionFilter.Direction direction = null;
        if (form.direction().equals("in")) {
            direction = TransactionFilter.Direction.IN;
        } else if (form.direction().equals("out")) {
            direction = TransactionFilter.Direction.OUT;
        } else if (!form.direction().isEmpty()) {
            errors.add("transactions.filter.error.direction");
        }
        Long min = amount(form.min(), "transactions.filter.error.min", errors);
        Long max = amount(form.max(), "transactions.filter.error.max", errors);
        if (min != null && max != null && min > max) {
            errors.add("transactions.filter.error.amounts");
        }
        Long category = null;
        if (form.category().equals("none")) {
            category = TransactionFilter.NO_CATEGORY;
        } else if (form.category().equals("transfers")) {
            category = TransactionFilter.TRANSFERS;
        } else if (!form.category().isEmpty()) {
            try {
                category = Long.parseLong(form.category());
                if (category < 0) {
                    throw new NumberFormatException();
                }
            } catch (NumberFormatException e) {
                category = null;
                errors.add("transactions.filter.error.category");
            }
        }
        // One account is the single account of the filter, two or more are the several accounts (issue #136).
        Long accountId = accountIds.size() == 1 ? accountIds.get(0) : null;
        List<Long> moreAccountIds = accountIds.size() > 1 ? accountIds : List.of();
        // The income source is only the choice here: the rows it counts are worked out by the caller (issue #248). "other" is other income
        // (issue #671): a word, so it cannot be a source id, and it reads as IncomeRows.OTHER, which no source has.
        Long incomeSourceId = null;
        if (OTHER_INCOME.equals(form.income())) {
            incomeSourceId = TransactionFilter.IncomeRows.OTHER;
        } else if (!form.income().isEmpty()) {
            try {
                incomeSourceId = Long.parseLong(form.income());
                if (incomeSourceId <= 0) {
                    throw new NumberFormatException();
                }
            } catch (NumberFormatException e) {
                incomeSourceId = null;
                errors.add("transactions.filter.error.income");
            }
        }
        return new Parsed(new TransactionFilter(form.q(), accountId, scope, from, to, direction, min, max, category, moreAccountIds).withHint(form.hint()),
                List.copyOf(errors), incomeSourceId);
    }

    /** The accounts of the {@code account} parameter: one id, or several separated by commas (a repeated parameter arrives like that). */
    static List<Long> accountIds(String text, List<String> errors) {
        List<Long> ids = new ArrayList<>();
        if (text.isEmpty()) {
            return ids;
        }
        for (String part : text.split(",", -1)) {
            if (part.isBlank()) {
                continue;
            }
            try {
                long id = Long.parseLong(part.strip());
                if (!ids.contains(id)) {
                    ids.add(id);
                }
            } catch (NumberFormatException e) {
                errors.add("transactions.filter.error.account");
                return List.of();
            }
        }
        return ids;
    }

    private static LocalDate date(String text, String errorKey, List<String> errors) {
        if (text.isEmpty()) {
            return null;
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            errors.add(errorKey);
            return null;
        }
    }

    /** The size of an amount in cents; a negative amount is refused: the direction is its own filter. */
    private static Long amount(String text, String errorKey, List<String> errors) {
        if (text.isEmpty()) {
            return null;
        }
        try {
            Money money = Money.parse(text);
            if (money.isNegative()) {
                errors.add(errorKey);
                return null;
            }
            return money.cents();
        } catch (AmountFormatException e) {
            errors.add(errorKey);
            return null;
        }
    }

    /** The address of a page with these filters. The page number is left out for the first page. */
    static String href(String path, FilterForm form, int page) {
        return href(path, form, TransactionSort.DEFAULT, page);
    }

    /** The same in an order: {@code sort} and {@code order} come after the filters and before the page, and are left out for the default order. */
    static String href(String path, FilterForm form, TransactionSort sort, int page) {
        return href(path, form, sort, page, false);
    }

    /**
     * The same, with {@code choosing} keeping the mode of choosing several rows (issue #577): {@code select=1} comes after the order and before the
     * page. Only the links that stay on the list carry it; the ticks themselves are per page and never travel.
     */
    static String href(String path, FilterForm form, TransactionSort sort, int page, boolean choosing) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromPath(path);
        param(builder, "q", form.q());
        param(builder, "account", form.account());
        param(builder, "scope", form.scope());
        param(builder, "from", form.from());
        param(builder, "to", form.to());
        param(builder, "direction", form.direction());
        param(builder, "min", form.min());
        param(builder, "max", form.max());
        param(builder, "category", form.category());
        param(builder, "income", form.income());
        param(builder, "hint", form.hint());
        if (!sort.isDefault()) {
            builder.queryParam("sort", sort.code());
            builder.queryParam("order", sort.orderCode());
        }
        if (choosing) {
            builder.queryParam("select", "1");
        }
        if (page > 0) {
            builder.queryParam("page", page);
        }
        return builder.build().encode().toUriString();
    }

    private static void param(UriComponentsBuilder builder, String name, String value) {
        if (!value.isEmpty()) {
            builder.queryParam(name, value);
        }
    }

    /** One of the quick choices of dates: a message key and where it leads. */
    record Quick(String key, String href) {
    }

    /** This month, last month and this year, each keeping the other filters (the dates are whole periods). */
    static List<Quick> quickChoices(FilterForm form, LocalDate today) {
        return quickChoices(form, TransactionSort.DEFAULT, today);
    }

    /** The same, keeping the order (issue #397). */
    static List<Quick> quickChoices(FilterForm form, TransactionSort sort, LocalDate today) {
        return quickChoices(form, sort, today, false);
    }

    /** The same while choosing several rows (issue #577): a quick choice of dates keeps the mode. */
    static List<Quick> quickChoices(FilterForm form, TransactionSort sort, LocalDate today, boolean choosing) {
        LocalDate monthStart = today.withDayOfMonth(1);
        LocalDate lastMonthStart = monthStart.minusMonths(1);
        return List.of(
                new Quick("transactions.filter.thisMonth", href("/transactions", form.between(monthStart, monthStart.plusMonths(1).minusDays(1)), sort, 0, choosing)),
                new Quick("transactions.filter.lastMonth", href("/transactions", form.between(lastMonthStart, monthStart.minusDays(1)), sort, 0, choosing)),
                new Quick("transactions.filter.thisYear", href("/transactions", form.between(today.withDayOfYear(1),
                        today.withDayOfYear(today.lengthOfYear())), sort, 0, choosing)));
    }

    /** One line of the summary of the filters that the totals cover: a message key and its value. */
    record Chip(String key, String value) {
    }

    /** What the filters are, in words, for the line that says what the totals cover. Empty when there is no filter. */
    static List<Chip> summary(TransactionFilter filter, String accountName) {
        return summary(filter, accountName, null);
    }

    /** The same, with the name of the category of the filter, when there is one. */
    static List<Chip> summary(TransactionFilter filter, String accountName, String categoryName) {
        return summary(filter, accountName, categoryName, null);
    }

    /** The same, with the name of the income source of the filter, when there is one (issue #248). */
    static List<Chip> summary(TransactionFilter filter, String accountName, String categoryName, String incomeName) {
        List<Chip> chips = new ArrayList<>();
        if (filter.text() != null) {
            chips.add(new Chip("transactions.filter.summary.q", filter.text()));
        }
        if (filter.accountId() != null || !filter.accountIds().isEmpty()) {
            chips.add(new Chip("transactions.filter.summary.account", accountName == null ? "#" + filter.accountId() : accountName));
        }
        if (filter.scope() != null) {
            chips.add(new Chip("transactions.filter.summary.scope." + filter.scope().code(), ""));
        }
        if (filter.from() != null) {
            chips.add(new Chip("transactions.filter.summary.from", filter.from().toString()));
        }
        if (filter.to() != null) {
            chips.add(new Chip("transactions.filter.summary.to", filter.to().toString()));
        }
        if (filter.direction() != null) {
            chips.add(new Chip("transactions.filter.summary." + (filter.direction() == TransactionFilter.Direction.IN ? "in" : "out"), ""));
        }
        if (filter.categoryId() != null) {
            chips.add(filter.categoryId() == TransactionFilter.TRANSFERS ? new Chip("transactions.filter.summary.transfers", "")
                    : filter.categoryId() == TransactionFilter.NO_CATEGORY ? new Chip("transactions.filter.summary.noCategory", "")
                    : new Chip("transactions.filter.summary.category", categoryName == null ? "#" + filter.categoryId() : categoryName));
        }
        if (filter.incomeRows() != null) {
            chips.add(filter.incomeRows().isOther() ? new Chip("transactions.filter.summary.incomeOther", "")
                    : new Chip("transactions.filter.summary.income", incomeName == null ? "#" + filter.incomeRows().sourceId() : incomeName));
        }
        if (filter.hint() != null) {
            chips.add(new Chip("transactions.filter.summary.hint", filter.hint()));
        }
        if (filter.minCents() != null) {
            chips.add(new Chip("transactions.filter.summary.min", Money.eur(filter.minCents()).format()));
        }
        if (filter.maxCents() != null) {
            chips.add(new Chip("transactions.filter.summary.max", Money.eur(filter.maxCents()).format()));
        }
        return chips;
    }

    /** The totals as a page shows them; {@code countKey} picks the singular or the plural. */
    record TotalsView(String countKey, long count, long pending, String incoming, String outgoing, long transfers) {

        public boolean hasPending() {
            return pending > 0;
        }

        /** Some of them are transfers between own accounts (issue #96): counted, but not in the sums. */
        public boolean hasTransfers() {
            return transfers > 0;
        }

        /** Everything listed is a transfer, so there is nothing to add up: the page shows no In and Out then. */
        public boolean isOnlyTransfers() {
            return count > 0 && transfers == count;
        }

        public String transfersKey() {
            return transfers == 1 ? "transactions.totals.transfer" : "transactions.totals.transfers";
        }
    }

    static TotalsView totals(TransactionTotals totals) {
        return new TotalsView(totals.count() == 1 ? "transactions.totals.one" : "transactions.totals.many", totals.count(),
                totals.pendingCount(), totals.incoming().format(), totals.outgoing().format(), totals.transferCount());
    }

    // ----- one transaction

    record Link(long id, String name, String month) {

        public boolean hasMonth() {
            return month != null;
        }
    }

    /** Everything about one transaction: the fields as delivered, the clean ones, what refers to it. */
    record Detail(long id, long accountId, String accountName, String date, String valueDate, String amount, boolean incoming,
            boolean pending, String sourceKey, String reference, boolean noLongerReported, String noLongerReportedKey, String firstSeen, String lastSeen,
            String counterparty, String description, String deliveredCounterparty, String deliveredIban, String cleanIban,
            String deliveredDescription, String raw, String note, List<Link> reservations, Link fixedCost, TransferView transfer,
            boolean nameCompleted) {

        public boolean hasTransfer() {
            return transfer != null;
        }

        /**
         * A private expense of the bookkeeping tool (issue #117): the owner never pairs it or marks it by hand, so the page offers no transfer
         * action. It can still show as a transfer on its own (issue #296): paid to one of the owner's own IBANs, recognised by
         * {@code TransferService}.
         */
        public boolean hasBookkeepingSource() {
            return "source.bookkeeping".equals(sourceKey);
        }

        /** It counts as a transfer between own accounts (issue #96), so it has no category. */
        public boolean isTransferred() {
            return transfer != null && !transfer.notTransfer();
        }

        public boolean hasValueDate() {
            return valueDate != null;
        }

        public boolean hasReference() {
            return reference != null;
        }

        public boolean hasCounterparty() {
            return counterparty != null;
        }

        public boolean hasDescription() {
            return !description.isEmpty();
        }

        public boolean hasDeliveredCounterparty() {
            return deliveredCounterparty != null;
        }

        public boolean hasDeliveredIban() {
            return deliveredIban != null;
        }

        public boolean hasCleanIban() {
            return cleanIban != null && !cleanIban.equals(deliveredIban);
        }

        public boolean hasDeliveredDescription() {
            return !deliveredDescription.isEmpty();
        }

        public boolean hasNote() {
            return note != null;
        }

        public boolean hasFixedCost() {
            return fixedCost != null;
        }

        public boolean hasReservations() {
            return !reservations.isEmpty();
        }

        public boolean hasLinks() {
            return hasFixedCost() || hasReservations();
        }
    }

    private static final DateTimeFormatter MOMENT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    static Detail detail(Transaction t, String raw, List<Reservation> reservations, MatchedFixedCost match, ZoneId zone) {
        return detail(t, raw, reservations, match, zone, null);
    }

    static Detail detail(Transaction t, String raw, List<Reservation> reservations, MatchedFixedCost match, ZoneId zone, Transfer transfer) {
        return new Detail(t.id(), t.accountId(), t.accountName(), t.bookingDate().toString(),
                t.valueDate() == null ? null : t.valueDate().toString(), t.amount().format(), isIncoming(t.amount()), t.pending(),
                "source." + t.source().code(), t.reference(), t.noLongerReported(), noLongerReportedKey(t), moment(t.firstSeenAt(), zone),
                moment(t.lastSeenAt(), zone),
                t.shownCounterparty(), t.shownDescription(), t.counterpartyName(), t.counterpartyIban(), t.cleanCounterpartyIban(),
                t.description(), raw, t.note(), reservations.stream().map(r -> new Link(r.id(), r.name(), null)).toList(),
                match == null ? null : new Link(match.fixedCostId(), match.name(), match.month().toString()),
                transferView(transfer, isIncoming(t.amount()), false), t.nameCompleted());
    }

    private static String moment(Instant instant, ZoneId zone) {
        return MOMENT.format(instant.atZone(zone));
    }

    /** One entry of the income source choice (issue #248). */
    record IncomeOption(long id, String name, boolean selected) {
    }

    /** The income sources to choose from; the one the dashboard keeps itself has no payer rows of its own and is not offered. */
    static List<IncomeOption> incomeOptions(List<finances.accounts.IncomeSource> sources, String selected) {
        return sources.stream().filter(source -> !source.builtIn())
                .map(source -> new IncomeOption(source.id(), source.name(), String.valueOf(source.id()).equals(selected))).toList();
    }

    /** One entry of the account choice: archived accounts are in it, because the list includes their history. */
    record AccountOption(long id, String name, boolean archived, boolean selected) {
    }

    /** The accounts to choose from; {@code selected} is the {@code account} parameter: one id or several separated by commas (issue #136). */
    static List<AccountOption> accountOptions(List<Account> accounts, String selected) {
        List<String> chosen = List.of(selected.split(","));
        return accounts.stream().map(a -> new AccountOption(a.id(), a.name(), a.archived(), chosen.contains(String.valueOf(a.id())))).toList();
    }

    /** The names of the accounts a filter is for, in the order of the list, joined for the summary; null when it has no account part. */
    static String accountNames(TransactionFilter filter, List<Account> accounts) {
        List<Long> ids = new ArrayList<>(filter.accountIds());
        if (filter.accountId() != null) {
            ids.add(filter.accountId());
        }
        if (ids.isEmpty()) {
            return null;
        }
        List<String> names = new ArrayList<>();
        for (Account account : accounts) {
            if (ids.contains(account.id())) {
                names.add(account.name());
            }
        }
        // An id that is no account is shown as it is: the filter then lists nothing for it.
        return names.size() == ids.size() ? String.join(", ", names) : null;
    }
}
