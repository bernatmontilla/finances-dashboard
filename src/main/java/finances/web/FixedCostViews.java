package finances.web;

import finances.accounts.AccountService;
import finances.accounts.FixedCost;
import finances.accounts.FixedCostFlag;
import finances.accounts.FixedCostHistoryEntry;
import finances.accounts.FixedCostMonth;
import finances.accounts.FixedCostSummary;
import finances.accounts.Scope;
import finances.accounts.Transaction;
import finances.money.Freshness;
import finances.sync.FreshnessService;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongFunction;

/**
 * What the fixed costs page and the overview show of fixed costs (issues #21 and #63): the figures come from {@code FixedCostService}
 * and {@code finances.money.ChargeSchedule}; this class only formats them and picks message keys. It adds, subtracts and compares no
 * amounts, and nothing here logs.
 */
final class FixedCostViews {

    private FixedCostViews() {
    }

    /**
     * One fixed cost. {@code status} is the lower-case status code (paid, still_to_come, not_this_month, paused, ended);
     * {@code expected} is this month's charge date and {@code nextDue} the first charge after this month (both null when none).
     * {@code paidOn} and {@code paidAmount} are the booking date and the amount of the transaction that marked it paid (both null
     * unless a match did, and not when the owner ticked it). {@code flags} are the things to look at (issue #22), usually none. {@code perYear} is what
     * it adds up to in a year, null when it is charged once a year (the amount says it) and when it is paused or ended.
     */
    record Row(long id, String name, String amount, String rhythmKey, String firstDue, String counterparty, String account,
            String status, String expected, String nextDue, String endedOn, boolean overdue, String paidOn, String paidAmount,
            List<FlagRow> flags, String category, String nextState, List<HistoryRow> history, boolean transfer, String perYear) {

        /** A row that is not marked as a transfer (issue #662 adds the mark). */
        Row(long id, String name, String amount, String rhythmKey, String firstDue, String counterparty, String account,
                String status, String expected, String nextDue, String endedOn, boolean overdue, String paidOn, String paidAmount,
                List<FlagRow> flags, String category, String nextState, List<HistoryRow> history) {
            this(id, name, amount, rhythmKey, firstDue, counterparty, account, status, expected, nextDue, endedOn, overdue, paidOn,
                    paidAmount, flags, category, nextState, history, false, null);
        }

        public boolean hasPerYear() {
            return perYear != null;
        }

        /** A row without next month's state (the overview, a paused or an ended one). */
        Row(long id, String name, String amount, String rhythmKey, String firstDue, String counterparty, String account, String status,
                String expected, String nextDue, String endedOn, boolean overdue, String paidOn, String paidAmount, List<FlagRow> flags,
                String category) {
            this(id, name, amount, rhythmKey, firstDue, counterparty, account, status, expected, nextDue, endedOn, overdue, paidOn,
                    paidAmount, flags, category, null, List.of());
        }

        /** There are past charges to list (issue #183). */
        public boolean hasHistory() {
            return !history.isEmpty();
        }

        /** Next month has a charge that is still open: it can be ticked early (issue #67). */
        public boolean nextOpen() {
            return "open".equals(nextState);
        }

        /** The owner ticked next month's charge early (issue #67). */
        public boolean nextTicked() {
            return "ticked".equals(nextState);
        }

        /** A transaction is already matched to next month's charge (issue #67). */
        public boolean nextMatched() {
            return "matched".equals(nextState);
        }

        /** The category the owner gave it (issue #194); null for none. */
        public boolean hasCategory() {
            return category != null;
        }

        public boolean hasFlags() {
            return !flags.isEmpty();
        }

        /** The month of this month's charge, as the skip forms post it. */
        public String expectedMonth() {
            return expected == null ? null : expected.substring(0, 7);
        }

        /** That month as a name, for {@code Skip July}. */
        public String expectedMonthName() {
            return expected == null ? null : DateText.monthName(YearMonth.parse(expectedMonth()));
        }

        /** A charge did not arrive: the flag has its own mark paid, skip and end, so the row does not offer a second skip. */
        public boolean hasMissing() {
            return flags.stream().anyMatch(FlagRow::missing);
        }

        /** The code of the one word that says where it stands: a missing charge first, then a changed price, else its status (issue #313). */
        public String wordCode() {
            if (hasMissing()) {
                return "missing";
            }
            return flags.stream().anyMatch(FlagRow::priceChange) ? "price_changed" : status;
        }

        public String wordKey() {
            return "fixedcosts.status." + wordCode();
        }

        /** The sign beside the word, so the state is never a colour alone. */
        public String signKey() {
            return "fixedcosts.sign." + wordCode();
        }

        /** The colour class of the word: money in is green, still to come is slate, a thing to look at is amber, the rest is muted. */
        public String wordClass() {
            return switch (wordCode()) {
                case "paid" -> "paid";
                case "still_to_come" -> "planned";
                case "missing", "price_changed" -> "attention";
                default -> "muted";
            };
        }

        public boolean stillToCome() {
            return status.equals("still_to_come");
        }

        public boolean skipped() {
            return status.equals("skipped");
        }

        public boolean hasPayment() {
            return paidOn != null;
        }

        public boolean hasCounterparty() {
            return counterparty != null;
        }

        public boolean hasAccount() {
            return account != null;
        }

        public boolean hasExpected() {
            return expected != null;
        }

        public boolean hasNextDue() {
            return nextDue != null;
        }

        public boolean hasEndedOn() {
            return endedOn != null;
        }

        /** The dates as a page shows them (issue #736): {@code 5 January 2027}; the ISO fields stay the data. */
        public String expectedText() {
            return longText(expected);
        }

        public String nextDueText() {
            return longText(nextDue);
        }

        public String firstDueText() {
            return longText(firstDue);
        }

        public String endedOnText() {
            return longText(endedOn);
        }

        public String paidOnText() {
            return longText(paidOn);
        }

        /** It can be ticked or unticked: a charge this month and still running. */
        public boolean tickable() {
            return status.equals("paid") || status.equals("still_to_come") || status.equals("skipped");
        }

        public boolean paid() {
            return status.equals("paid");
        }

        public boolean paused() {
            return status.equals("paused");
        }

        /** The date of its tile on the list: this month's charge, or the next one when it is not charged this month (issue #727); null for none. */
        private LocalDate tileDate() {
            String date = status.equals("not_this_month") ? (nextDue != null ? nextDue : expected) : (expected != null ? expected : nextDue);
            return date == null ? null : LocalDate.parse(date);
        }

        public boolean hasTile() {
            return tileDate() != null;
        }

        public String tileDay() {
            return DateText.tileDay(tileDate());
        }

        public String tileMonth() {
            return DateText.tileMonth(tileDate());
        }

        /** When it was paid, as {@code 4 Dec}; the year is shown when it is not the year of this month's charge (issue #727). */
        public String paidShort() {
            LocalDate paid = LocalDate.parse(paidOn);
            return DateText.shortDate(paid, expected == null ? paid : LocalDate.parse(expected));
        }

        /** The word needs saying in a row of the list: the state is not already the section the row is in, and no decision card says it (one place per cause). */
        public boolean showWord() {
            return !hasFlags() && !(status.equals("paid") || status.equals("still_to_come"));
        }

        public boolean ended() {
            return status.equals("ended");
        }
    }

    /**
     * One past charge of a fixed cost (issue #183): {@code kind} is the lower-case code of {@link FixedCostHistoryEntry.Kind}; {@code paidOn}
     * and {@code paidAmount} and {@code transaction} are set only when a transaction paid it.
     */
    record HistoryRow(String month, String expected, String kind, String paidOn, String paidAmount, Long transaction) {

        public String expectedText() {
            return longText(expected);
        }

        public String paidOnText() {
            return longText(paidOn);
        }

        public String kindKey() {
            return "fixedcosts.history." + kind;
        }

        public boolean hasPayment() {
            return transaction != null;
        }
    }

    /** {@code 5 January 2027} for an ISO date kept in a view, or null for none (issue #736). */
    static String longText(String iso) {
        return iso == null ? null : DateText.longDate(LocalDate.parse(iso));
    }

    private static HistoryRow historyRow(FixedCostHistoryEntry entry) {
        return new HistoryRow(entry.month().toString(), entry.expected().toString(), entry.kind().name().toLowerCase(Locale.ROOT),
                entry.payment().map(p -> p.booked().toString()).orElse(null), entry.payment().map(p -> p.amount().format()).orElse(null),
                entry.payment().map(FixedCostHistoryEntry.Payment::transactionId).orElse(null));
    }

    /**
     * One flag of a fixed cost (issue #22): {@code kind} is {@code price_change} or {@code missing}; {@code month} is the occurrence's
     * month and {@code expected} its date; {@code transaction} and {@code charged} (the amount of the latest charge) and {@code booked}
     * (its booking date) are null for a missing charge.
     */
    record FlagRow(String kind, String month, String expected, String transaction, String charged, String booked) {

        public String expectedText() {
            return longText(expected);
        }

        public String bookedText() {
            return longText(booked);
        }

        public boolean priceChange() {
            return kind.equals("price_change");
        }

        public boolean missing() {
            return kind.equals("missing");
        }

        /** The word and the sign of the label of a decision card (issue #727). */
        public String wordKey() {
            return missing() ? "fixedcosts.status.missing" : "fixedcosts.status.price_changed";
        }

        public String signKey() {
            return missing() ? "fixedcosts.sign.missing" : "fixedcosts.sign.price_changed";
        }

        /** The month of the flag as a name, for {@code Skip December}. */
        public String monthName() {
            return DateText.monthName(java.time.YearMonth.parse(month));
        }
    }

    /** One decision card of the list (issue #727): the fixed cost and the flag it asks about. */
    record Decision(Row row, FlagRow flag) {
    }

    /** Every flag of every running fixed cost, in the order of the groups. */
    static List<Decision> decisions(List<Group> groups) {
        return groups.stream().flatMap(group -> group.running().stream()).flatMap(row -> row.flags().stream().map(flag -> new Decision(row, flag)))
                .toList();
    }

    /**
     * A proposal (issue #71): what repeating transactions suggest. {@code latestBooked} is the booking date of its latest charge, its
     * age (hard rule 9); {@code scopeKey} is the message key of its scope.
     */
    record ProposalRow(long id, String name, String amount, String rhythmKey, String scopeKey, int charges, String latestBooked,
            String counterpartyIban, String proposedAccount, List<ChargeRow> chargeList, String perYear) {

        /** Not for one that is charged once a year: the amount says it. */
        public boolean hasPerYear() {
            return perYear != null;
        }

        public boolean hasChargeList() {
            return !chargeList.isEmpty();
        }

        public boolean hasCounterpartyIban() {
            return counterpartyIban != null;
        }

        public boolean hasProposedAccount() {
            return proposedAccount != null;
        }
    }

    /** One charge of a proposal's run (issue #74): the transaction (issue #131), its booking date, the amount paid and the account it was booked on. */
    record ChargeRow(long transactionId, String booked, String amount, String account) {
    }

    /**
     * One payment the owner can choose for a fixed cost's charge this month (issue #68): {@code current} is the one linked now,
     * {@code marksOther} one that already marks another fixed cost's month (shown, not selectable).
     */
    record PaymentRow(long id, String date, String account, String counterparty, String description, String amount, boolean likely,
            boolean current, boolean marksOther) {
    }

    static PaymentRow paymentRow(finances.accounts.PaymentChoice choice, LocalDate today) {
        Transaction t = choice.transaction();
        return new PaymentRow(t.id(), DateText.shortDate(t.bookingDate(), today), t.accountName(), t.shownCounterparty(), t.shownDescription(),
                paid(t), choice.likely(), choice.current(), choice.marksOther());
    }

    /** A charge the owner left out of proposals (issue #133), with what is needed to take it back. */
    record ExcludedRow(long transactionId, String booked, String amount, String counterparty, String account) {

        public boolean hasCounterparty() {
            return counterparty != null && !counterparty.isBlank();
        }
    }

    static ExcludedRow excludedRow(finances.accounts.ExcludedCharge charge, LocalDate today) {
        return new ExcludedRow(charge.transactionId(), DateText.shortDate(charge.booked(), today), charge.amount().format(), charge.counterparty(), charge.account());
    }

    /** One fixed cost and the category proposed for it (issue #387); {@code pick} is what is posted back as {@code fixedCost:category}. */
    record CategoryProposalRow(long id, String name, String scopeKey, String amount, String rhythmKey, String counterparty, String category,
            long categoryId) {

        public String pick() {
            return id + ":" + categoryId;
        }

        public boolean hasCounterparty() {
            return counterparty != null;
        }
    }

    static CategoryProposalRow categoryProposalRow(finances.accounts.FixedCostCategoryProposal proposal, String categoryName) {
        FixedCost cost = proposal.cost();
        return new CategoryProposalRow(cost.id(), cost.name(), "scope." + cost.scope().code(), cost.amount().format(), "rhythm." + cost.rhythm().code(),
                cost.counterpartyName(), categoryName, proposal.categoryId());
    }

    /** A rejected proposal, kept until the owner undoes it. */
    record RejectionRow(long id, String name, String amount, String scopeKey) {
    }

    /** {@code proposedAccount} is the name of the account confirming would preselect (issue #140), null when none. */
    static ProposalRow proposalRow(finances.accounts.FixedCostProposal proposal, List<finances.accounts.FixedCostProposalCharge> charges,
            String proposedAccount, LocalDate today) {
        return new ProposalRow(proposal.id(), proposal.name(), proposal.amount().format(), "rhythm." + proposal.rhythm().code(),
                "scope." + proposal.scope().code(), proposal.charges(), DateText.longDate(proposal.latestBooked()), proposal.counterpartyIban(),
                proposedAccount,
                charges.stream().map(c -> new ChargeRow(c.transactionId(), DateText.shortDate(c.bookingDate(), today), c.amount().format(), c.accountName())).toList(),
                perYear(proposal.amount(), proposal.rhythm()));
    }

    static RejectionRow rejectionRow(finances.accounts.FixedCostRejection rejection) {
        return new RejectionRow(rejection.id(), rejection.name(), rejection.amount().format(), "scope." + rejection.scope().code());
    }

    /**
     * The fixed costs of one scope: totals, then the running ones, the paused ones and the ended ones. {@code carried} are the charges of last month
     * that are still to come: in the total, so listed too, but no part of how many of this month's are paid.
     */
    record Group(String slug, String labelKey, String perMonth, String perYear, String stillToComeTotal, List<Row> running, List<Row> paused,
            List<Row> ended, Basis basis, List<Row> carried) {

        public boolean hasBasis() {
            return basis != null;
        }

        public boolean isEmpty() {
            return running.isEmpty() && paused.isEmpty() && ended.isEmpty();
        }

        public boolean hasRunning() {
            return !running.isEmpty();
        }

        /** Last month's charges that are still open, then the running ones whose charge this month is, in the order of the list (issue #727). */
        public List<Row> stillToComeRows() {
            return java.util.stream.Stream.concat(carried.stream(), running.stream().filter(Row::stillToCome)).toList();
        }

        public List<Row> paidRows() {
            return running.stream().filter(Row::paid).toList();
        }

        /** Nothing is charged this month, or the owner skipped it. */
        public List<Row> notThisMonthRows() {
            return running.stream().filter(row -> row.status().equals("not_this_month") || row.skipped()).toList();
        }

        /** How many of this month's charges are paid ({@link #payable()} counts the paid and the still open ones): counting rows, not adding amounts. */
        public int paidCount() {
            return paidRows().size();
        }

        public int payable() {
            return paidCount() + (int) running.stream().filter(Row::stillToCome).count();
        }

        public boolean hasPayable() {
            return payable() > 0;
        }

        /** The paused ones, then the ended ones: one fold. */
        public List<Row> closedRows() {
            return java.util.stream.Stream.concat(paused.stream(), ended.stream()).toList();
        }

        public boolean hasClosed() {
            return !paused.isEmpty() || !ended.isEmpty();
        }
    }

    /** How many rows of what is still to come Today lists per group; the rest is one tap away on the fixed costs page (issue #724). */
    static final int TODAY_ROWS = 5;

    /** What is still to come this month in one scope of the overview. */
    record Coming(String slug, String labelKey, String total, List<Row> rows, Basis basis) {

        public boolean hasBasis() {
            return basis != null;
        }

        /** The rows Today lists: the first {@link #TODAY_ROWS}. */
        public List<Row> visible() {
            return rows.size() <= TODAY_ROWS ? rows : rows.subList(0, TODAY_ROWS);
        }

        /** How many are past their date and not marked as paid. */
        public long overdueCount() {
            return rows.stream().filter(Row::overdue).count();
        }

        /** How many rows Today does not list. */
        public int hiddenCount() {
            return Math.max(0, rows.size() - TODAY_ROWS);
        }
    }

    /**
     * How old the transactions are that "still to come" rests on (hard rule 9): the delivery of the least current account involved
     * ({@code delivery} is null when one of them never had one) and, when one of them is stale, why.
     */
    record Basis(AccountViews.DeliveryView delivery, AccountViews.StaleView stale) {
    }

    static Row row(FixedCostMonth month, LongFunction<String> accountName) {
        return row(month, accountName, List.of());
    }

    static Row row(FixedCostMonth month, LongFunction<String> accountName, List<FixedCostFlag> flags) {
        return row(month, accountName, id -> null, flags);
    }

    static Row row(FixedCostMonth month, LongFunction<String> accountName, LongFunction<String> categoryName, List<FixedCostFlag> flags) {
        return row(month, accountName, categoryName, flags, null);
    }

    /** {@code next} is where next month's charge stands (issue #67); null for none. */
    static Row row(FixedCostMonth month, LongFunction<String> accountName, LongFunction<String> categoryName, List<FixedCostFlag> flags,
            finances.accounts.FixedCostNext next) {
        return row(month, accountName, categoryName, flags, next, List.of());
    }

    /** {@code history} are the past charges of issue #183, newest first. */
    static Row row(FixedCostMonth month, LongFunction<String> accountName, LongFunction<String> categoryName, List<FixedCostFlag> flags,
            finances.accounts.FixedCostNext next, List<FixedCostHistoryEntry> history) {
        return row(month, accountName, categoryName, flags, next, history, Set.of());
    }

    /** {@code transfers} are the ids of the costs that count as a transfer between own accounts: {@code FixedCostService.transferCosts()} (issue #662). */
    static Row row(FixedCostMonth month, LongFunction<String> accountName, LongFunction<String> categoryName, List<FixedCostFlag> flags,
            finances.accounts.FixedCostNext next, List<FixedCostHistoryEntry> history, Set<Long> transfers) {
        FixedCost cost = month.cost();
        return new Row(cost.id(), cost.name(), cost.amount().format(), "rhythm." + cost.rhythm().code(), cost.firstDue().toString(),
                cost.counterpartyName(), cost.accountId() == null ? null : accountName.apply(cost.accountId()),
                month.status().name().toLowerCase(Locale.ROOT), month.expected().map(Object::toString).orElse(null),
                month.nextDue().map(Object::toString).orElse(null), cost.endedOn() == null ? null : cost.endedOn().toString(), month.overdue(),
                month.payment().map(t -> t.bookingDate().toString()).orElse(null), month.payment().map(FixedCostViews::paid).orElse(null),
                flags.stream().map(FixedCostViews::flagRow).toList(),
                cost.categoryId() == null ? null : categoryName.apply(cost.categoryId()),
                next == null ? null : next.state().name().toLowerCase(Locale.ROOT),
                history.stream().map(FixedCostViews::historyRow).toList(), transfers.contains(cost.id()),
                month.status() == FixedCostMonth.Status.PAUSED || month.status() == FixedCostMonth.Status.ENDED ? null : perYear(cost.amount(), cost.rhythm()));
    }

    /** What an amount adds up to in a year, or null when it is charged once a year. */
    private static String perYear(finances.money.Money amount, finances.money.Rhythm rhythm) {
        return rhythm.perYear() == 1 ? null : finances.money.Money.ofCents(rhythm.yearlyCents(amount.cents())).format();
    }

    private static FlagRow flagRow(FixedCostFlag flag) {
        return new FlagRow(flag.kind().name().toLowerCase(Locale.ROOT), flag.month().toString(), flag.expected().toString(),
                flag.transactionId().map(Object::toString).orElse(null), flag.charged().map(finances.money.Money::format).orElse(null),
                flag.booked().map(Object::toString).orElse(null));
    }

    /** The stale reason of every account in use and every archived one: {@link FreshnessService#staleOfAll()}. */
    static Map<Long, Freshness.Stale> staleOfAll(AccountService accounts, FreshnessService freshness) {
        return freshness.staleOfAll();
    }

    /** What was paid, as a positive amount: the transaction is spending, so its amount is negative. */
    private static String paid(Transaction payment) {
        return payment.amount().negate().format();
    }

    /** The age and the stale mark of what a summary rests on; null when none of its fixed costs can be matched. */
    static Basis basis(FixedCostSummary summary, ZoneId zone, LocalDate today, Map<Long, Freshness.Stale> stale) {
        return summary.basis().map(basis -> {
            Freshness.Stale first = FreshnessService.firstStale(Optional.of(basis), stale);
            return new Basis(basis.oldestDelivery().map(at -> AccountViews.delivery(at, zone, today)).orElse(null), AccountViews.stale(first));
        }).orElse(null);
    }

    static Group group(Scope scope, FixedCostSummary summary, List<FixedCostMonth> months, LongFunction<String> accountName,
            LongFunction<String> categoryName, Basis basis, Map<Long, List<FixedCostFlag>> flags) {
        return group(scope, summary, months, accountName, categoryName, basis, flags, FixedCostSort.NONE);
    }

    /** The same with the running costs in the order of {@code sort} (issue #431); the paused and the ended ones keep their order. */
    static Group group(Scope scope, FixedCostSummary summary, List<FixedCostMonth> months, LongFunction<String> accountName,
            LongFunction<String> categoryName, Basis basis, Map<Long, List<FixedCostFlag>> flags, FixedCostSort sort) {
        return group(scope, summary, months, accountName, categoryName, basis, flags, sort, Map.of());
    }

    /** {@code next} is where next month's charge stands for each fixed cost (issue #67). */
    static Group group(Scope scope, FixedCostSummary summary, List<FixedCostMonth> months, LongFunction<String> accountName,
            LongFunction<String> categoryName, Basis basis, Map<Long, List<FixedCostFlag>> flags, FixedCostSort sort,
            Map<Long, finances.accounts.FixedCostNext> next) {
        return group(scope, summary, months, accountName, categoryName, basis, flags, sort, next, Map.of());
    }

    /** {@code history} are the past charges of each fixed cost, newest first (issue #183). */
    static Group group(Scope scope, FixedCostSummary summary, List<FixedCostMonth> months, LongFunction<String> accountName,
            LongFunction<String> categoryName, Basis basis, Map<Long, List<FixedCostFlag>> flags, FixedCostSort sort,
            Map<Long, finances.accounts.FixedCostNext> next, Map<Long, List<FixedCostHistoryEntry>> history) {
        return group(scope, summary, months, accountName, categoryName, basis, flags, sort, next, history, Set.of());
    }

    /** {@code transfers} are the costs that count as a transfer between own accounts (issue #662): their rows say so. */
    static Group group(Scope scope, FixedCostSummary summary, List<FixedCostMonth> months, LongFunction<String> accountName,
            LongFunction<String> categoryName, Basis basis, Map<Long, List<FixedCostFlag>> flags, FixedCostSort sort,
            Map<Long, finances.accounts.FixedCostNext> next, Map<Long, List<FixedCostHistoryEntry>> history, Set<Long> transfers) {
        List<Row> running = sort.apply(months).stream().filter(m -> m.status() != FixedCostMonth.Status.PAUSED
                && m.status() != FixedCostMonth.Status.ENDED)
                .map(m -> row(m, accountName, categoryName, flags.getOrDefault(m.cost().id(), List.of()), next.get(m.cost().id()),
                        history.getOrDefault(m.cost().id(), List.of()), transfers)).toList();
        List<Row> paused = months.stream().filter(m -> m.status() == FixedCostMonth.Status.PAUSED)
                .map(m -> row(m, accountName, categoryName, List.of(), null, history.getOrDefault(m.cost().id(), List.of()), transfers)).toList();
        List<Row> ended = months.stream().filter(m -> m.status() == FixedCostMonth.Status.ENDED)
                .map(m -> row(m, accountName, categoryName, List.of(), null, history.getOrDefault(m.cost().id(), List.of()), transfers)).toList();
        // The summary also holds what is still open of last month; the months are this month's, one for each cost.
        List<Row> carried = summary.stillToCome().stream().filter(m -> !months.contains(m)).map(m -> row(m, accountName, categoryName, List.of(), null,
                List.of(), transfers)).toList();
        return new Group(scope.code(), AccountViews.scopeKey(scope), summary.perMonth().format(), summary.perYear().format(),
                summary.stillToComeTotal().format(), running, paused, ended, basis, carried);
    }

    // ----- the order of the running costs (issue #431)

    /** One sort choice: where choosing it leads, whether it is the current order, its {@code aria-sort} value and the words of it. */
    record SortHeader(String labelKey, String href, boolean current, String ariaSort, String orderKey) {
    }

    /** The three columns that have an order. */
    record SortView(SortHeader name, SortHeader amount, SortHeader date) {

        public List<SortHeader> headers() {
            return List.of(name, amount, date);
        }
    }

    static SortView sortView(String path, FixedCostSort sort) {
        return new SortView(header(path, sort, FixedCostSort.Column.NAME, "fixedcosts.column.name"),
                header(path, sort, FixedCostSort.Column.AMOUNT, "fixedcosts.column.amount"),
                header(path, sort, FixedCostSort.Column.DATE, "fixedcosts.column.date"));
    }

    private static SortHeader header(String path, FixedCostSort sort, FixedCostSort.Column column, String labelKey) {
        boolean current = sort.column() == column;
        String ariaSort = !current ? "none" : sort.order() == FixedCostSort.Order.ASC ? "ascending" : "descending";
        FixedCostSort next = sort.choose(column);
        return new SortHeader(labelKey, path + "?sort=" + next.column().code() + "&order=" + next.order().code(), current, ariaSort,
                current ? "fixedcosts.sort." + column.code() + "." + sort.order().code() : null);
    }

    /** One scope of the overview: the total still to come and each one with its expected date; null when nothing is to come. */
    static Coming coming(Scope scope, FixedCostSummary summary, LongFunction<String> accountName, Basis basis) {
        if (!summary.hasStillToCome()) {
            return null;
        }
        return new Coming(scope.code(), AccountViews.scopeKey(scope), summary.stillToComeTotal().format(),
                summary.stillToCome().stream().map(m -> row(m, accountName)).toList(), basis);
    }
}
