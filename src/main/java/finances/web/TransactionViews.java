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
            boolean nameCompleted, boolean possibleTransfer, String shortDate, String longDate) {

        /**
         * Where the row leads: the page of the transaction, which remembers the list it was opened from (issue #137) in {@code back}, the query
         * of that list. Null for a list that has nothing to remember (no filter, the default order, the first page).
         */
        public String href() {
            return back == null ? "/transactions/" + id
                    : UriComponentsBuilder.fromPath("/transactions/" + id).queryParam("back", back).build().encode().toUriString();
        }

        /** Where the category of the row leads: to the place where it is changed. The list opens its own dialog instead when the script runs. */
        public String categoryHref() {
            return href() + "#category";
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

        public boolean hasNote() {
            return note != null;
        }

        /** The line under the counterparty (issue #726): the description, then the note after a dot. Empty when there is neither. */
        public String subline() {
            String text = description == null ? "" : description.strip();
            String own = note == null ? "" : note.strip();
            return text.isEmpty() ? own : own.isEmpty() ? text : text + " · " + own;
        }

        public boolean hasSubline() {
            return !subline().isEmpty();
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

    static List<CandidateView> candidates(List<finances.accounts.TransferCandidate> found, LocalDate today) {
        return found.stream().map(c -> new CandidateView(c.id(), c.accountName(), DateText.shortDate(c.bookingDate(), today), AmountText.signed(c.amount()))).toList();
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

    /**
     * {@code possibleTransfer}: the row is one side of a pair the dashboard proposes (issue #228); it shows a mark that leads to the proposals.
     * {@code today} only decides how the date is written ({@code 12 Dec} this year, {@code 12 Dec 2025} before, issue #726).
     */
    static Row row(Transaction t, Assignment assignment, Transfer transfer, String back, boolean possibleTransfer, LocalDate today) {
        return new Row(t.id(), t.accountId(), t.accountName(), t.bookingDate().toString(), t.shownCounterparty(),
                t.shownDescription(), AmountText.signed(t.amount()), isIncoming(t.amount()), t.pending(), t.noLongerReported(), noLongerReportedKey(t), t.note(),
                t.counterpartyName(), t.description(), CategoryViews.label(assignment),
                transferView(transfer, isIncoming(t.amount()), true), back, t.nameCompleted(), possibleTransfer,
                DateText.shortDate(t.bookingDate(), today), DateText.longDate(t.bookingDate()));
    }

    /**
     * A page of transactions of the list: the rows remember the list they are in (issue #137), the headers choose the order (issue #397) and
     * {@code choosing} keeps the mode of choosing several rows in the pager and the headers (issue #577). {@code proposed} holds the ids of the rows
     * that are one side of a proposed transfer (issue #228).
     */
    static PageView page(TransactionPage page, String path, FilterForm form, TransactionSort sort, Map<Long, Assignment> assignments,
            Map<Long, Transfer> transfers, java.util.Set<Long> proposed, boolean choosing, LocalDate today) {
        return page(page, path, form, sort, assignments, transfers, proposed, true, true, choosing, today);
    }

    /** The page of one account in the order of {@code sort} (issue #488): sortable headers, no filters, and rows that have no list to go back to. */
    static PageView accountPage(TransactionPage page, String path, TransactionSort sort, Map<Long, Assignment> assignments, Map<Long, Transfer> transfers,
            LocalDate today) {
        return page(page, path, FilterForm.EMPTY, sort, assignments, transfers, java.util.Set.of(), true, false, false, today);
    }

    /** How many of an account's newest transactions its overview shows (issue #755). */
    static final int NEWEST_ROWS = 10;

    /** The newest rows of an account for its overview, and whether the account has more than those (then the Transactions tab is offered). */
    record Newest(PageView view, boolean hasMore) {
    }

    /**
     * The first {@link #NEWEST_ROWS} rows of {@code newest} (the first page of the account in the default order, issue #755): no sortable headers and
     * no pager. {@code assignments} and {@code transfers} need only cover those rows.
     */
    static Newest accountNewest(TransactionPage newest, Map<Long, Assignment> assignments, Map<Long, Transfer> transfers, LocalDate today) {
        List<Transaction> shown = newest.items().stream().limit(NEWEST_ROWS).toList();
        PageView view = new PageView(shown.stream().map(t -> row(t, assignments.get(t.id()), transfers.get(t.id()), null, false, today)).toList(),
                0, false, false, null, null, false);
        return new Newest(view, newest.items().size() > NEWEST_ROWS);
    }

    private static PageView page(TransactionPage page, String path, FilterForm form, TransactionSort sort, Map<Long, Assignment> assignments,
            Map<Long, Transfer> transfers, java.util.Set<Long> proposed, boolean sortable, boolean rowsRememberTheList, boolean choosing, LocalDate today) {
        String back = rowsRememberTheList ? backQuery(form, sort, page.page()) : null;
        return new PageView(page.items().stream().map(t -> row(t, assignments.get(t.id()), transfers.get(t.id()), back, proposed.contains(t.id()), today)).toList(),
                page.page(), page.hasPrevious(), page.hasNext(), href(path, form, sort, page.page() - 1, choosing), href(path, form, sort, page.page() + 1, choosing),
                !form.equals(FilterForm.EMPTY), sortable ? sortView(path, form, sort, choosing) : null);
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
            account = accountList(account);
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

        /** The same without the part that a chip of {@link TransactionViews#summary} names. */
        FilterForm without(String chipKey) {
            String part = chipKey.substring("transactions.filter.summary.".length());
            return switch (part) {
                case "q" -> new FilterForm("", account, scope, from, to, direction, min, max, category, income, hint);
                case "account" -> new FilterForm(q, "", scope, from, to, direction, min, max, category, income, hint);
                case "scope.private", "scope.business" -> new FilterForm(q, account, "", from, to, direction, min, max, category, income, hint);
                case "month" -> new FilterForm(q, account, scope, "", "", direction, min, max, category, income, hint);
                case "from" -> new FilterForm(q, account, scope, "", to, direction, min, max, category, income, hint);
                case "to" -> new FilterForm(q, account, scope, from, "", direction, min, max, category, income, hint);
                case "in", "out" -> new FilterForm(q, account, scope, from, to, "", min, max, category, income, hint);
                case "min" -> new FilterForm(q, account, scope, from, to, direction, "", max, category, income, hint);
                case "max" -> new FilterForm(q, account, scope, from, to, direction, min, "", category, income, hint);
                case "category", "noCategory", "transfers", "filed" -> new FilterForm(q, account, scope, from, to, direction, min, max, "", income, hint);
                case "income", "incomeOther" -> new FilterForm(q, account, scope, from, to, direction, min, max, category, "", hint);
                case "hint" -> new FilterForm(q, account, scope, from, to, direction, min, max, category, income, "");
                default -> throw new IllegalArgumentException("not a part of the filter: " + part);
            };
        }

        FilterForm between(LocalDate first, LocalDate last) {
            return new FilterForm(q, account, scope, first.toString(), last.toString(), direction, min, max, category, income, hint);
        }

        private static String tidy(String text) {
            return text == null ? "" : text.strip();
        }

        /**
         * The accounts as one comma-separated list without empty parts (issue #726): the account select and the boxes under More filters post the
         * same parameter, and the select's "all accounts" arrives as an empty part next to the ticked ones.
         */
        private static String accountList(String text) {
            if (text == null) {
                return "";
            }
            return java.util.Arrays.stream(text.split(",", -1)).map(String::strip).filter(part -> !part.isEmpty()).distinct().collect(java.util.stream.Collectors.joining(","));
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
        } else if (form.category().equals("filed")) {
            category = TransactionFilter.FILED;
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
            chips.add(new Chip("transactions.filter.summary.from", DateText.longDate(filter.from())));
        }
        if (filter.to() != null) {
            chips.add(new Chip("transactions.filter.summary.to", DateText.longDate(filter.to())));
        }
        if (filter.direction() != null) {
            chips.add(new Chip("transactions.filter.summary." + (filter.direction() == TransactionFilter.Direction.IN ? "in" : "out"), ""));
        }
        if (filter.categoryId() != null) {
            chips.add(filter.categoryId() == TransactionFilter.TRANSFERS ? new Chip("transactions.filter.summary.transfers", "")
                    : filter.categoryId() == TransactionFilter.FILED ? new Chip("transactions.filter.summary.filed", "")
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
            chips.add(new Chip("transactions.filter.summary.min", Money.ofCents(filter.minCents()).format()));
        }
        if (filter.maxCents() != null) {
            chips.add(new Chip("transactions.filter.summary.max", Money.ofCents(filter.maxCents()).format()));
        }
        return chips;
    }

    /** A filter in use, in words, with the address of the same list without it. */
    record Applied(Chip chip, String withoutHref) {
    }

    /**
     * The filters in use as the page lists them, each with the way to take it off (docs/decisions/spending-this-month.md). A period that is exactly one
     * month is one filter, "November 2026", not two dates. The order of the list and the mode of choosing rows stay.
     */
    static List<Applied> applied(List<Chip> summary, FilterForm form, TransactionSort sort, boolean choosing) {
        java.time.YearMonth month = wholeMonth(form);
        List<Applied> applied = new ArrayList<>();
        for (Chip chip : summary) {
            if (month != null && chip.key().equals("transactions.filter.summary.to")) {
                continue;
            }
            Chip shown = month != null && chip.key().equals("transactions.filter.summary.from")
                    ? new Chip("transactions.filter.summary.month", DateText.monthAndYear(month)) : chip;
            applied.add(new Applied(shown, href("/transactions", form.without(shown.key()), sort, 0, choosing)));
        }
        return List.copyOf(applied);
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

    static Detail detail(Transaction t, String raw, List<Reservation> reservations, MatchedFixedCost match, ZoneId zone) {
        return detail(t, raw, reservations, match, zone, null);
    }

    static Detail detail(Transaction t, String raw, List<Reservation> reservations, MatchedFixedCost match, ZoneId zone, Transfer transfer) {
        return new Detail(t.id(), t.accountId(), t.accountName(), DateText.longDate(t.bookingDate()),
                t.valueDate() == null ? null : DateText.longDate(t.valueDate()), AmountText.signed(t.amount()), isIncoming(t.amount()), t.pending(),
                "source." + t.source().code(), t.reference(), t.noLongerReported(), noLongerReportedKey(t), moment(t.firstSeenAt(), zone),
                moment(t.lastSeenAt(), zone),
                t.shownCounterparty(), t.shownDescription(), t.counterpartyName(), t.counterpartyIban(), t.cleanCounterpartyIban(),
                t.description(), raw, t.note(), reservations.stream().map(r -> new Link(r.id(), r.name(), null)).toList(),
                match == null ? null : new Link(match.fixedCostId(), match.name(), DateText.monthAndYear(match.month())),
                transferView(transfer, isIncoming(t.amount()), false), t.nameCompleted());
    }

    private static String moment(Instant instant, ZoneId zone) {
        return DateText.moment(instant, zone);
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

    // ----- the filter card (issue #726)

    /** How many months the month select lists: the current one and the 23 before it. */
    static final int MONTHS_LISTED = 24;

    /** The value of the month select that means no period. */
    static final String ANY_MONTH = "any";

    /** One choice of the month select: its value in the address, the words, and whether the filter has it. */
    record MonthOption(String value, String label, boolean selected) {

        /**
         * What the option posts: the one the filter already has posts nothing (an empty month), so a date typed under *More filters* is never
         * overridden by the select that still shows the old month; any other option posts its month.
         */
        public String posted() {
            return selected ? "" : value;
        }
    }

    /**
     * The filter card: the month choices, and whether the account select shows one account or says several. *More filters* stays folded whatever is
     * chosen under it: the filters in use are listed above the rows ({@link #applied}).
     * {@code customDates} is true when {@code from} and {@code to} are set but are not exactly one listed whole month: the select then has one more
     * choice that says the dates are under *More filters*.
     */
    record Card(List<MonthOption> months, boolean customDates, boolean severalAccounts) {
    }

    /** The card for a filter and today. The month option is chosen from {@code from} and {@code to}, never stored. */
    static Card card(FilterForm form, LocalDate today) {
        java.time.YearMonth current = java.time.YearMonth.from(today);
        java.time.YearMonth whole = wholeMonth(form);
        boolean listed = whole != null && !whole.isAfter(current) && !whole.isBefore(current.minusMonths(MONTHS_LISTED - 1L));
        boolean noDates = form.from().isEmpty() && form.to().isEmpty();
        boolean custom = !noDates && !listed;
        List<MonthOption> months = new ArrayList<>();
        months.add(new MonthOption(ANY_MONTH, null, noDates));
        for (int i = 0; i < MONTHS_LISTED; i++) {
            java.time.YearMonth month = current.minusMonths(i);
            months.add(new MonthOption(month.toString(), DateText.monthAndYear(month), listed && month.equals(whole)));
        }
        boolean several = form.account().contains(",");
        return new Card(List.copyOf(months), custom, several);
    }

    /** The month that {@code from} and {@code to} are exactly the first and the last day of, or null. */
    private static java.time.YearMonth wholeMonth(FilterForm form) {
        try {
            LocalDate from = LocalDate.parse(form.from());
            LocalDate to = LocalDate.parse(form.to());
            java.time.YearMonth month = java.time.YearMonth.from(from);
            return from.equals(month.atDay(1)) && to.equals(month.atEndOfMonth()) ? month : null;
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /**
     * A month the month select posted, as the first and the last day of it; {@code null} for a value that is not a month ({@code YYYY-MM}, a real one).
     * The two arrive as one array so a caller cannot mix them up.
     */
    static LocalDate[] monthRange(String value) {
        if (!value.matches("[0-9]{4}-[0-9]{2}")) {
            return null;
        }
        try {
            java.time.YearMonth month = java.time.YearMonth.parse(value);
            return new LocalDate[] {month.atDay(1), month.atEndOfMonth()};
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /**
     * When the newest delivery of the accounts a list covers was, as far as the list is concerned the oldest of them (issue #726, the rule of fixed
     * costs): a list is only as current as its least current account. Accounts that never delivered are left out; empty when none has.
     */
    static java.util.Optional<Instant> oldestDelivery(TransactionFilter filter, List<Account> active, List<Account> every, Map<Long, Instant> delivered) {
        return covered(filter, active, every).map(a -> delivered.get(a.id())).filter(Objects::nonNull).min(java.util.Comparator.naturalOrder());
    }

    /**
     * Why the list is out of date, or null: the stale reason of an active account the list covers (issue #768, hard rule 9; the same accounts as
     * {@link #oldestDelivery}, the same standing as the accounts list). With several, the one of the lowest account id; an archived account the
     * filter names has no standing and so no mark.
     */
    static finances.money.Freshness.Stale listStale(TransactionFilter filter, List<Account> active, Map<Long, finances.money.Freshness.Stale> stale) {
        return covered(filter, active, active).map(Account::id).sorted().map(stale::get).filter(Objects::nonNull).findFirst().orElse(null);
    }

    /** The accounts a list covers: the ones the filter names, else the active ones of its scope, else every active one. */
    private static java.util.stream.Stream<Account> covered(TransactionFilter filter, List<Account> active, List<Account> every) {
        List<Long> ids = new ArrayList<>(filter.accountIds());
        if (filter.accountId() != null) {
            ids.add(filter.accountId());
        }
        if (!ids.isEmpty()) {
            return every.stream().filter(a -> ids.contains(a.id()));
        }
        if (filter.scope() != null) {
            return active.stream().filter(a -> a.scope() == filter.scope());
        }
        return active.stream();
    }
}
