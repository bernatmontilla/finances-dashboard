package finances.accounts;

import static finances.data.VisitMemory.once;

import finances.accounts.FixedCostException.Reason;
import finances.money.Money;
import finances.money.Regional;
import finances.money.Reserving;
import finances.money.Rhythm;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Fixed costs (issues #21 and #63): what repeats whether one looks or not. No money moves and nothing is subtracted from a headline
 * number. This is the only code that writes the {@code fixed_cost}, {@code fixed_cost_paid}, {@code fixed_cost_match} and
 * {@code fixed_cost_unpaid}, {@code fixed_cost_skipped} and {@code fixed_cost_price_kept} tables, and no sync, import or restore path
 * touches them except through {@link #matchPayments()}, which only adds links (hard rule 10). When a charge falls is {@link finances.money.ChargeSchedule}; "today" is the application's own
 * calendar day, as everywhere. Nothing here logs: names, IBANs and amounts are the owner's data (hard rule 11).
 *
 * <p>This month a fixed cost with a charge is paid when the owner ticked it for the month, when a booked transaction matched it
 * (see {@link #matchPayments()}) and the owner did not untick the match, or when a booked charge of its counterparty has arrived in
 * the occurrence's window without being matched (issue #384, at any amount, worked out on read and never stored); it is still to
 * come otherwise (also when its date has passed). A tick is kept per month, so editing the day, the rhythm or the amount never loses it.
 *
 * <p>Issue #22 adds the flags of {@link #flags()} (a price change, a missing charge) and the owner's answers to them: mark paid, skip,
 * take over the new amount, keep the old one. A flag is worked out when read and never stored; what the owner answers is stored.
 */
@Service
public class FixedCostService {

    private static final String COLUMNS = """
            id, name, scope, amount_cents, currency, rhythm, first_due, counterparty_name, counterparty_iban, account_id, paused_at,
            ended_on, created_at, changed_at, category_id, transfer_by_hand""";

    private final JdbcClient jdbc;
    private final Clock clock;
    private final AccountService accounts;
    private final TransactionService transactions;

    public FixedCostService(JdbcClient jdbc, Clock clock, AccountService accounts, TransactionService transactions) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.accounts = accounts;
        this.transactions = transactions;
    }

    // ----- reading

    public Optional<FixedCost> find(long id) {
        return jdbc.sql("select " + COLUMNS + " from fixed_cost where id = ?").param(id).query(FixedCostService::map).optional();
    }

    public FixedCost get(long id) {
        return find(id).orElseThrow(() -> new FixedCostException(Reason.NOT_FOUND));
    }

    /** Every fixed cost, running, paused and ended, in {@code id} order (the CSV export, issue #163). */
    public List<FixedCost> all() {
        return jdbc.sql("select " + COLUMNS + " from fixed_cost order by id").query(FixedCostService::map).list();
    }

    /** Every stored tick (marked paid) of every fixed cost and month, by fixed cost then month (the CSV export, issue #212). */
    public List<FixedCostTick> ticks() {
        return monthRows("fixed_cost_paid", "ticked_at");
    }

    /** Every stored untick of a matched month, by fixed cost then month (the CSV export, issue #212). */
    public List<FixedCostTick> unticks() {
        return monthRows("fixed_cost_unpaid", "unticked_at");
    }

    /** Every stored skip of a missing charge, by fixed cost then month (the CSV export, issue #212). */
    public List<FixedCostTick> skips() {
        return monthRows("fixed_cost_skipped", "skipped_at");
    }

    /** Every stored link of a fixed cost's month to a transaction, by fixed cost then month (the CSV export, issue #212). */
    public List<StoredFixedCostMatch> links() {
        return jdbc.sql("select fixed_cost_id, month, transaction_id, matched_at, chosen_by_hand from fixed_cost_match "
                + "order by fixed_cost_id, month")
                .query((rs, row) -> new StoredFixedCostMatch(rs.getLong(1), YearMonth.parse(rs.getString(2)), rs.getLong(3),
                        Instant.parse(rs.getString(4)), rs.getInt(5) == 1)).list();
    }

    /** Every kept price, by fixed cost then transaction (the CSV export, issue #212). */
    public List<KeptPrice> keptPrices() {
        return jdbc.sql("select fixed_cost_id, transaction_id, amount_cents, kept_at from fixed_cost_price_kept "
                + "order by fixed_cost_id, transaction_id").query((rs, row) -> {
                    long cents = rs.getLong(3);
                    Money amount = rs.wasNull() ? null : Money.ofCents(cents);
                    return new KeptPrice(rs.getLong(1), rs.getLong(2), amount, Instant.parse(rs.getString(4)));
                }).list();
    }

    // The table and column names are constants of this class, never input.
    private List<FixedCostTick> monthRows(String table, String momentColumn) {
        return jdbc.sql("select fixed_cost_id, month, " + momentColumn + " from " + table + " order by fixed_cost_id, month")
                .query((rs, row) -> new FixedCostTick(rs.getLong(1), YearMonth.parse(rs.getString(2)), Instant.parse(rs.getString(3)))).list();
    }

    /** Every fixed cost of a scope as it stands this month, by name: the running ones, then paused, then ended. */
    public List<FixedCostMonth> months(Scope scope) {
        return new ArrayList<>(once(() -> readMonths(scope), this, "months", scope, accounts.today()));
    }

    private List<FixedCostMonth> readMonths(Scope scope) {
        LocalDate today = accounts.today();
        YearMonth month = YearMonth.from(today);
        Set<Long> ticked = idsOfMonth("fixed_cost_paid", month);
        Set<Long> unticked = idsOfMonth("fixed_cost_unpaid", month);
        Set<Long> skipped = idsOfMonth("fixed_cost_skipped", month);
        Map<Long, Long> links = linksOfMonth(month);
        List<FixedCost> costs = jdbc.sql("select " + COLUMNS + " from fixed_cost where scope = ? order by name collate nocase, id")
                .param(scope.code()).query(FixedCostService::map).list();
        List<FixedCostMonth> result = new ArrayList<>();
        for (FixedCost cost : costs) {
            result.add(standing(cost, today, month, ticked.contains(cost.id()), unticked.contains(cost.id()), skipped.contains(cost.id()),
                    links.get(cost.id())));
        }
        return result;
    }

    /**
     * The private fixed costs with a category that are still to come this month, by category (issue #194): what a budget of that category
     * counts as committed. Paid, skipped, paused, ended and not-this-month ones are left out (a paid one is already in what was spent
     * through its categorised transaction, and so is one whose charge has arrived without being matched, issue #384); an overdue one
     * stays in, one of last month that can still arrive included ({@link #carriedOver}: it will be booked, and spent, in this month). The status is {@link #months(Scope)}'s, not a second rule. A transfer to an own account ({@link #transferCosts()}) is
     * not spending and is left out (issue #422).
     */
    public Map<Long, List<FixedCostMonth>> committed() {
        Map<Long, List<FixedCostMonth>> committed = new HashMap<>();
        Set<Long> transfers = transferCosts();
        List<FixedCostMonth> open = months(Scope.PRIVATE);
        open.addAll(carriedOver(Scope.PRIVATE, accounts.today()));
        for (FixedCostMonth month : open) {
            if (month.isStillToCome() && month.cost().categoryId() != null && !transfers.contains(month.cost().id())) {
                committed.computeIfAbsent(month.cost().categoryId(), key -> new ArrayList<>()).add(month);
            }
        }
        return committed;
    }

    /**
     * The ids of the fixed costs that are a transfer between own accounts (issue #422): the counterparty IBAN is that of any account or an
     * entry of the list of own IBANs (compared compact and upper case, as decision 96 does), and not the IBAN of the fixed cost's own
     * account, or the owner marked it by hand (issue #482, {@code transfer_by_hand}). Nothing is guessed from a name. The mark only adds:
     * an own IBAN still makes a transfer when the box is unchecked. Worked out on read; the stored category stays (hard rule 10).
     */
    public Set<Long> transferCosts() {
        return new HashSet<>(once(this::readTransferCosts, this, "transferCosts"));
    }

    private Set<Long> readTransferCosts() {
        Set<Long> ids = transferCostsByIban();
        jdbc.sql("select id from fixed_cost where transfer_by_hand = 1").query((RowCallbackHandler) rs -> ids.add(rs.getLong("id")));
        return ids;
    }

    /** The IBAN rule of {@link #transferCosts()} alone (issue #482): why the form says a cost is a transfer when its box is unchecked. */
    public Set<Long> transferCostsByIban() {
        Set<String> own = TransferService.ownIbans(jdbc);
        Set<Long> ids = new HashSet<>();
        if (own.isEmpty()) {
            return ids;
        }
        Map<Long, String> accountIbans = new HashMap<>();
        jdbc.sql("select id, iban from account").query((RowCallbackHandler) rs ->
                accountIbans.put(rs.getLong("id"), compactIban(rs.getString("iban"))));
        jdbc.sql("select id, counterparty_iban, account_id from fixed_cost where counterparty_iban is not null")
                .query((RowCallbackHandler) rs -> {
                    String iban = compactIban(rs.getString("counterparty_iban"));
                    long account = rs.getLong("account_id");
                    String leavesFrom = rs.wasNull() ? null : accountIbans.get(account);
                    if (iban != null && own.contains(iban) && !iban.equals(leavesFrom)) {
                        ids.add(rs.getLong("id"));
                    }
                });
        return ids;
    }

    /**
     * The ids of the fixed costs that only move money between the given accounts (issue #453): the counterparty IBAN is that of one of
     * {@code accountIds} (compared compact and upper case) and not the IBAN of the fixed cost's own account. The forecast passes the
     * accounts it counts, so such a cost does not change the counted total. The IBAN is the only evidence; an account without an IBAN
     * never matches. Worked out on read, nothing is stored (hard rule 10).
     */
    public Set<Long> transfersWithin(Set<Long> accountIds) {
        Set<Long> ids = new HashSet<>();
        if (accountIds.isEmpty()) {
            return ids;
        }
        Map<Long, String> accountIbans = new HashMap<>();
        jdbc.sql("select id, iban from account").query((RowCallbackHandler) rs ->
                accountIbans.put(rs.getLong("id"), compactIban(rs.getString("iban"))));
        Set<String> within = new HashSet<>();
        for (long account : accountIds) {
            String iban = accountIbans.get(account);
            if (iban != null && !iban.isEmpty()) {
                within.add(iban);
            }
        }
        if (within.isEmpty()) {
            return ids;
        }
        jdbc.sql("select id, counterparty_iban, account_id from fixed_cost where counterparty_iban is not null")
                .query((RowCallbackHandler) rs -> {
                    String iban = compactIban(rs.getString("counterparty_iban"));
                    long account = rs.getLong("account_id");
                    String leavesFrom = rs.wasNull() ? null : accountIbans.get(account);
                    if (iban != null && within.contains(iban) && !iban.equals(leavesFrom)) {
                        ids.add(rs.getLong("id"));
                    }
                });
        return ids;
    }

    /**
     * The category to offer for a fixed cost that has none (issue #194): that of its newest matched transaction. Only an offer for the
     * form, never stored (hard rule 10). Empty when it has no match, or when the offer would not be accepted: see
     * {@link #offeredCategoryOf(long, Scope)}.
     */
    public Optional<Long> offeredCategory(long id) {
        FixedCost cost = get(id);
        return jdbc.sql("select transaction_id from fixed_cost_match where fixed_cost_id = ? order by month desc limit 1").param(id)
                .query(Long.class).optional().flatMap(transactionId -> offeredCategoryOf(transactionId, cost.scope()));
    }

    /**
     * The category of one transaction as the owner would see it (the one chosen by hand, else the one a rule gave), offered only when the
     * transaction is not split and is not a transfer (issue #422) and the category is active and of {@code scope} or of both scopes.
     */
    public Optional<Long> offeredCategoryOf(long transactionId, Scope scope) {
        return jdbc.sql("""
                select coalesce(h.category_id, t.rule_category_id) from transactions t
                left join transaction_category h on h.transaction_id = t.id
                join category c on c.id = coalesce(h.category_id, t.rule_category_id)
                where t.id = ? and t.is_transfer = 0 and not exists (select 1 from transaction_split sp where sp.transaction_id = t.id)
                  and c.archived = 0 and (c.scope is null or c.scope = ?)""")
                .params(transactionId, scope.code()).query(Long.class).optional();
    }

    /**
     * The category to propose for every fixed cost that has none (issue #387): what {@link #offeredCategory} offers for each, by scope
     * then name. A fixed cost that has a category (the owner's choice is never replaced), one that ended and one with nothing to offer
     * is not listed. Read only: the category is stored by {@link #acceptCategoryProposals} when the owner confirms, never before.
     */
    public List<FixedCostCategoryProposal> categoryProposals() {
        List<FixedCostCategoryProposal> proposals = new ArrayList<>();
        LocalDate today = accounts.today();
        for (FixedCost cost : jdbc.sql("select " + COLUMNS + " from fixed_cost where category_id is null order by scope, name collate nocase, id")
                .query(FixedCostService::map).list()) {
            if (!cost.isEnded(today)) {
                offeredCategory(cost.id()).ifPresent(category -> proposals.add(new FixedCostCategoryProposal(cost, category)));
            }
        }
        return proposals;
    }

    /**
     * Stores the categories the owner confirmed, as {@code fixedCostId -> categoryId} (issue #387): the same words as the owner's save of
     * one fixed cost, in one transaction. Every pick must still be what {@link #categoryProposals} proposes (the fixed cost has no
     * category yet, has not ended, and the category is still the one offered), otherwise nothing is stored and
     * {@code CATEGORY_NOT_OFFERED} says the proposals changed since they were shown. Only {@code category_id} (and the change moment)
     * is written: nothing about matching changes.
     *
     * @return how many fixed costs got a category
     */
    @Transactional
    public int acceptCategoryProposals(Map<Long, Long> picks) {
        LocalDate today = accounts.today();
        for (Map.Entry<Long, Long> pick : picks.entrySet()) {
            FixedCost cost = find(pick.getKey()).orElseThrow(() -> new FixedCostException(Reason.CATEGORY_NOT_OFFERED));
            if (cost.categoryId() != null || cost.isEnded(today) || !offeredCategory(cost.id()).equals(Optional.of(pick.getValue()))) {
                throw new FixedCostException(Reason.CATEGORY_NOT_OFFERED);
            }
            checkCategory(pick.getValue(), cost.scope());
        }
        for (Map.Entry<Long, Long> pick : picks.entrySet()) {
            jdbc.sql("update fixed_cost set category_id = ?, changed_at = ? where id = ?").params(pick.getValue(), now(), pick.getKey()).update();
        }
        return picks.size();
    }

    /** One fixed cost as it stands this month. */
    public FixedCostMonth month(long id) {
        FixedCost cost = get(id);
        LocalDate today = accounts.today();
        YearMonth month = YearMonth.from(today);
        return standing(cost, today, month, rowExists("fixed_cost_paid", id, month), rowExists("fixed_cost_unpaid", id, month),
                rowExists("fixed_cost_skipped", id, month), linksOfMonth(month).get(id));
    }

    /** The totals of a scope and what is still to come this month. */
    public FixedCostSummary summary(Scope scope) {
        LocalDate today = accounts.today();
        List<FixedCostMonth> all = months(scope);
        Set<Long> flagged = new HashSet<>();
        for (FixedCostFlag flag : flags()) {
            if (flag.cost().scope() == scope) {
                flagged.add(flag.cost().id());
            }
        }
        long perYear = 0;
        int running = 0;
        for (FixedCostMonth month : all) {
            FixedCost cost = month.cost();
            if (cost.isPaused() || cost.isEnded(today)) {
                continue;
            }
            running++;
            perYear = Math.addExact(perYear, Math.multiplyExact(cost.amount().cents(), (long) cost.rhythm().perYear()));
        }
        List<FixedCostMonth> open = new ArrayList<>(all);
        open.addAll(carriedOver(scope, today));
        List<FixedCostMonth> toCome = open.stream().filter(FixedCostMonth::isStillToCome)
                .sorted(Comparator.comparing((FixedCostMonth m) -> m.expected().orElseThrow()).thenComparing(m -> m.cost().name().toLowerCase(java.util.Locale.ROOT))
                        .thenComparingLong(m -> m.cost().id()))
                .toList();
        // A month is a twelfth of a year, rounded up: a cost is never shown lower than it is (as Reserving does).
        return new FixedCostSummary(scope, running, Money.ofCents(Math.ceilDiv(perYear, 12L)), Money.ofCents(perYear), toCome,
                Money.sum(toCome.stream().map(FixedCostMonth::amount).toList()), basis(scope, open, flagged));
    }

    /**
     * Every charge of a scope that is still to come from {@code from} to {@code to}, by date (issue #122): the months it falls in are
     * read with the same status rules as {@link #months}, so a tick, a match that was not unticked or an arrived charge (issue #384)
     * means paid, a skip means skipped, and a paused or ended fixed cost has none. A charge of {@code from}'s month that is dated before {@code from} and not paid is
     * overdue and is listed too, and so is one of the month before while it can still arrive ({@link #carriedOver}). The dates come from {@link finances.money.ChargeSchedule}; nothing is worked out twice and nothing
     * is stored.
     */
    public List<FixedCostMonth> chargesToCome(Scope scope, LocalDate from, LocalDate to) {
        LocalDate today = accounts.today();
        List<FixedCost> costs = jdbc.sql("select " + COLUMNS + " from fixed_cost where scope = ? order by name collate nocase, id")
                .param(scope.code()).query(FixedCostService::map).list();
        List<FixedCostMonth> coming = new ArrayList<>(carriedOver(scope, from));
        for (YearMonth month = YearMonth.from(from); !month.isAfter(YearMonth.from(to)); month = month.plusMonths(1)) {
            Set<Long> ticked = idsOfMonth("fixed_cost_paid", month);
            Set<Long> unticked = idsOfMonth("fixed_cost_unpaid", month);
            Set<Long> skipped = idsOfMonth("fixed_cost_skipped", month);
            Map<Long, Long> links = linksOfMonth(month);
            for (FixedCost cost : costs) {
                FixedCostMonth charge = standing(cost, today, month, ticked.contains(cost.id()), unticked.contains(cost.id()),
                        skipped.contains(cost.id()), links.get(cost.id()));
                if (charge.isStillToCome() && !charge.expected().orElseThrow().isAfter(to)) {
                    coming.add(charge);
                }
            }
        }
        coming.sort(Comparator.comparing((FixedCostMonth m) -> m.expected().orElseThrow())
                .thenComparing(m -> m.cost().name().toLowerCase(java.util.Locale.ROOT)).thenComparingLong(m -> m.cost().id()));
        return coming;
    }

    /**
     * The charges of the month before {@code day}'s that are still to come although a new month has begun: due at the end of that month, not
     * booked yet and inside the window in which a payment still matches them ({@link #MATCH_DAYS}); after it, the missing flag takes over. Only
     * for a fixed cost that {@link #canBeMatched}: nothing would ever say that another one was paid, because a tick is for this month.
     */
    private List<FixedCostMonth> carriedOver(Scope scope, LocalDate day) {
        return once(() -> readCarriedOver(scope, day), this, "carriedOver", scope, day);
    }

    private List<FixedCostMonth> readCarriedOver(Scope scope, LocalDate day) {
        YearMonth month = YearMonth.from(day).minusMonths(1);
        if (month.atEndOfMonth().plusDays(MATCH_DAYS).isBefore(day)) {
            return List.of();
        }
        LocalDate today = accounts.today();
        Set<Long> ticked = idsOfMonth("fixed_cost_paid", month);
        Set<Long> unticked = idsOfMonth("fixed_cost_unpaid", month);
        Set<Long> skipped = idsOfMonth("fixed_cost_skipped", month);
        Map<Long, Long> links = linksOfMonth(month);
        List<FixedCostMonth> carried = new ArrayList<>();
        for (FixedCost cost : jdbc.sql("select " + COLUMNS + " from fixed_cost where scope = ? order by name collate nocase, id")
                .param(scope.code()).query(FixedCostService::map).list()) {
            Optional<LocalDate> expected = cost.schedule().chargeIn(month);
            if (!canBeMatched(cost) || expected.isEmpty() || expected.get().plusDays(MATCH_DAYS).isBefore(day)) {
                continue;
            }
            FixedCostMonth charge = standing(cost, today, month, ticked.contains(cost.id()), unticked.contains(cost.id()),
                    skipped.contains(cost.id()), links.get(cost.id()));
            if (charge.isStillToCome()) {
                carried.add(charge);
            }
        }
        return carried;
    }

    /**
     * What "still to come" rests on (issue #63, hard rule 9): present when a fixed cost that is still to come, or paid by a match,
     * can be matched at all. Its accounts are its own account when it has one, otherwise every account in use of the scope; the age
     * is the oldest latest delivery among them, so the figure is never read as more current than its least current source. A fixed
     * cost with a flag (issue #22) rests on its transactions as well, so it counts here too.
     */
    private Optional<FixedCostBasis> basis(Scope scope, List<FixedCostMonth> months, Set<Long> flagged) {
        Set<Long> involved = new TreeSet<>();
        boolean scopeWide = false;
        for (FixedCostMonth month : months) {
            if (!(month.isStillToCome() || month.isPaidByMatch() || flagged.contains(month.cost().id())) || !canBeMatched(month.cost())) {
                continue;
            }
            if (month.cost().accountId() == null) {
                scopeWide = true;
            } else {
                involved.add(month.cost().accountId());
            }
        }
        if (scopeWide) {
            accounts.list(false).stream().filter(s -> s.account().scope() == scope).forEach(s -> involved.add(s.account().id()));
        }
        if (involved.isEmpty()) {
            return Optional.empty();
        }
        return FixedCostBasis.of(involved, transactions.accountsThatDeliver(), transactions.lastDelivered());
    }

    private static boolean canBeMatched(FixedCost cost) {
        return cost.counterpartyIban() != null || cost.counterpartyName() != null;
    }

    /**
     * The status of this month's charge, the first rule that applies: a tick of the owner means paid by hand; the owner's skip means
     * skipped; the owner's untick means still to come; a matched transaction means paid by a match; a booked charge of the
     * counterparty in the occurrence's window that is linked to nothing means paid by that charge (issue #384, once the window has
     * begun, at any amount, newest wins; only for a fixed cost that {@link #canBeMatched}); otherwise still to come.
     */
    private FixedCostMonth standing(FixedCost cost, LocalDate today, YearMonth month, boolean ticked, boolean unticked, boolean skipped,
            Long linkedTransaction) {
        Optional<LocalDate> expected = cost.schedule().chargeIn(month);
        boolean ended = cost.isEnded(today);
        Optional<LocalDate> next = cost.isPaused() || ended ? Optional.empty()
                : cost.schedule().nextOnOrAfter(month.plusMonths(1).atDay(1));
        FixedCostMonth.Status status;
        Optional<Transaction> payment = Optional.empty();
        boolean byHand = false;
        if (ended) {
            status = FixedCostMonth.Status.ENDED;
            expected = Optional.empty();
        } else if (cost.isPaused()) {
            status = FixedCostMonth.Status.PAUSED;
            expected = Optional.empty();
        } else if (expected.isPresent()) {
            if (ticked) {
                status = FixedCostMonth.Status.PAID;
                byHand = true;
            } else if (skipped) {
                status = FixedCostMonth.Status.SKIPPED;
            } else if (!unticked && linkedTransaction != null) {
                status = FixedCostMonth.Status.PAID;
                payment = Optional.of(transactions.get(linkedTransaction));
            } else {
                Optional<Charge> arrived = unticked || linkedTransaction != null ? Optional.empty()
                        : arrivedCharge(cost, month, expected.get(), today);
                if (arrived.isPresent()) {
                    status = FixedCostMonth.Status.PAID;
                    payment = Optional.of(transactions.get(arrived.get().id()));
                } else {
                    status = FixedCostMonth.Status.STILL_TO_COME;
                }
            }
        } else {
            status = FixedCostMonth.Status.NOT_THIS_MONTH;
        }
        boolean overdue = status == FixedCostMonth.Status.STILL_TO_COME && expected.orElseThrow().isBefore(today);
        return new FixedCostMonth(cost, status, expected, next, overdue, payment, byHand);
    }

    /**
     * The charge that has arrived for an occurrence without being matched (issue #384): the one of {@link #windowCharges} that is
     * {@link #settling} it, only for a fixed cost that {@link #canBeMatched} and once the window has begun. Read only: a link is written by
     * {@link #matchPayments()} only.
     */
    private Optional<Charge> arrivedCharge(FixedCost cost, YearMonth month, LocalDate expected, LocalDate today) {
        if (!canBeMatched(cost) || expected.minusDays(MATCH_DAYS).isAfter(today)) {
            return Optional.empty();
        }
        return settling(cost, month, windowCharges(cost, expected), today);
    }

    /**
     * Which of the unlinked charges in the window of an occurrence pays it: the newest, at any amount (issue #384). When another fixed cost
     * waits for one of the same charges (two policies of one insurer), a charge pays one of them only: the closest amount first, then the
     * closest date, as in {@link #matchPayments()}. A month of the other one that is linked, skipped or unticked waits for nothing; one the
     * owner ticked still has its charge.
     */
    private Optional<Charge> settling(FixedCost cost, YearMonth month, List<Charge> charges, LocalDate today) {
        if (charges.isEmpty()) {
            return Optional.empty();
        }
        return once(() -> divided(cost, month, charges, today), this, "settling", cost, month, charges, today);
    }

    private Optional<Charge> divided(FixedCost cost, YearMonth month, List<Charge> charges, LocalDate today) {
        LocalDate expected = cost.schedule().chargeIn(month).orElseThrow();
        List<Pair> pairs = new ArrayList<>();
        charges.forEach(charge -> pairs.add(pair(cost, month, expected, charge)));
        // Every occurrence that wants one of the charges found so far joins with all of its own, until none is left: so each of them, asked
        // for itself, comes to the same division.
        Set<String> joined = new HashSet<>(Set.of(cost.id() + " " + month));
        Map<Long, List<FixedCost>> sharing = new HashMap<>();
        Deque<Pair> open = new ArrayDeque<>(pairs);
        while (!open.isEmpty()) {
            Pair pair = open.remove();
            for (FixedCost other : sharing.computeIfAbsent(pair.cost().id(), id -> sharingCounterparty(pair.cost()))) {
                for (YearMonth near : List.of(pair.month().minusMonths(1), pair.month(), pair.month().plusMonths(1))) {
                    Optional<LocalDate> due = other.schedule().chargeIn(near);
                    if (joined.contains(other.id() + " " + near) || due.isEmpty() || due.get().minusDays(MATCH_DAYS).isAfter(today)
                            || rowExists("fixed_cost_match", other.id(), near) || rowExists("fixed_cost_skipped", other.id(), near)
                            || rowExists("fixed_cost_unpaid", other.id(), near)) {
                        continue;
                    }
                    List<Pair> wanted = windowCharges(other, due.get()).stream().map(charge -> pair(other, near, due.get(), charge)).toList();
                    if (wanted.stream().anyMatch(w -> w.transactionId() == pair.transactionId())) {
                        joined.add(other.id() + " " + near);
                        pairs.addAll(wanted);
                        open.addAll(wanted);
                    }
                }
            }
        }
        if (joined.size() == 1) {
            return charges.stream().reduce((a, b) -> isLater(b, a) ? b : a);
        }
        Long paying = assign(pairs).get(cost.id() + " " + month);
        return charges.stream().filter(charge -> paying != null && charge.id() == paying).findFirst();
    }

    /** The other fixed costs that run in the scope and may have the same counterparty: the same IBAN or name, or one known by IBAN and one by name only. */
    private List<FixedCost> sharingCounterparty(FixedCost cost) {
        String name = TransactionService.normalise(cost.counterpartyName());
        return jdbc.sql("select " + COLUMNS + " from fixed_cost where id <> ? and scope = ? and paused_at is null and (counterparty_name is not null "
                        + "or counterparty_iban is not null) order by id").params(cost.id(), cost.scope().code()).query(FixedCostService::map).list().stream()
                .filter(other -> cost.counterpartyIban() == null || other.counterpartyIban() == null
                        ? cost.counterpartyIban() != other.counterpartyIban() || name.equals(TransactionService.normalise(other.counterpartyName()))
                        : cost.counterpartyIban().equals(other.counterpartyIban()))
                .toList();
    }

    private static Pair pair(FixedCost cost, YearMonth month, LocalDate expected, Charge charge) {
        return new Pair(cost, month, charge.id(), ReservationService.amountGap(-charge.cents(), cost.amount().cents()),
                Math.abs(ChronoUnit.DAYS.between(charge.bookingDate(), expected)));
    }

    /** One transaction for at most one occurrence and the other way round, the closest amount first, then the closest date: by {@code id month}. */
    private static Map<String, Long> assign(List<Pair> pairs) {
        Map<String, Long> assigned = new HashMap<>();
        Set<Long> used = new HashSet<>();
        pairs.stream().sorted(CLOSEST_FIRST).forEach(pair -> {
            String key = pair.cost().id() + " " + pair.month();
            if (!assigned.containsKey(key) && used.add(pair.transactionId())) {
                assigned.put(key, pair.transactionId());
            }
        });
        return assigned;
    }

    /** The fixed cost and month this transaction was matched to, if any (issue #84), for its page. Read only: a match is written by {@link #matchPayments} only. */
    public Optional<MatchedFixedCost> matchOf(long transactionId) {
        return jdbc.sql("""
                        select f.id, f.name, m.month from fixed_cost_match m join fixed_cost f on f.id = m.fixed_cost_id
                        where m.transaction_id = ?""")
                .param(transactionId)
                .query((rs, row) -> new MatchedFixedCost(rs.getLong("id"), rs.getString("name"), YearMonth.parse(rs.getString("month"))))
                .optional();
    }

    private Set<Long> idsOfMonth(String table, YearMonth month) {
        return new HashSet<>(jdbc.sql("select fixed_cost_id from " + table + " where month = ?").param(month.toString())
                .query(Long.class).list());
    }

    private Map<Long, Long> linksOfMonth(YearMonth month) {
        Map<Long, Long> links = new HashMap<>();
        jdbc.sql("select fixed_cost_id, transaction_id from fixed_cost_match where month = ?").param(month.toString())
                .query((rs, row) -> links.put(rs.getLong(1), rs.getLong(2))).list();
        return links;
    }

    /**
     * The transactions that count as the payment of a fixed cost (issue #207): every match whose month the owner did not untick, the
     * same rule as "a match that was not unticked means paid". Read only; the forecast leaves these rows out of the average of a category,
     * because the fixed cost already leaves once.
     */
    public Set<Long> matchedTransactions() {
        return new HashSet<>(jdbc.sql("""
                select transaction_id from fixed_cost_match m
                where not exists (select 1 from fixed_cost_unpaid u where u.fixed_cost_id = m.fixed_cost_id and u.month = m.month)""")
                .query(Long.class).list());
    }

    /**
     * The transactions that have arrived as the payment of a fixed cost without being matched (issue #504), for the occurrences of the
     * months {@code from} to {@code to}: the same newest booked charge of the counterparty in the window that {@link #standing} counts as
     * paid (issue #384, any amount), for an occurrence that no link marks, that the owner did not untick or skip, whose window has begun,
     * of a fixed cost that is not paused and {@link #canBeMatched}. Differences from {@code standing}, on purpose: a month the owner ticked
     * still counts (the fixed cost already left once, so its charge is not everyday spending), and an ended fixed cost counts for the
     * months before its end date. The occurrences read reach one month before {@code from} and one after {@code to}, because a payment
     * is booked up to {@code MATCH_DAYS} days from its date and so can belong to a neighbouring month. A payment made before the owner's
     * first charge date counts too, when it would have matched had the rhythm begun earlier (the window and the amount of
     * {@link #matchPayments()}): the fixed cost says what it costs from now on, so the average must not say it again. Together with {@link #matchedTransactions()} these are the rows the
     * forecast does not average, because the fixed cost already leaves as an event of its own. Read only; nothing is stored.
     */
    public Set<Long> arrivedPayments(YearMonth from, YearMonth to) {
        LocalDate today = accounts.today();
        Set<String> marked = new HashSet<>();
        for (String table : List.of("fixed_cost_match", "fixed_cost_unpaid", "fixed_cost_skipped")) {
            marked.addAll(jdbc.sql("select fixed_cost_id || ' ' || month from " + table).query(String.class).list());
        }
        Set<Long> arrived = new HashSet<>();
        List<Pair> beforeFirst = new ArrayList<>();
        // The charges of every fixed cost in one read per scope: a read for each would go through the same months again and again.
        Map<Scope, List<Spent>> spentIn = new java.util.EnumMap<>(Scope.class);
        for (FixedCost cost : jdbc.sql("select " + COLUMNS + " from fixed_cost where paused_at is null").query(FixedCostService::map).list()) {
            if (!canBeMatched(cost)) {
                continue;
            }
            Map<YearMonth, LocalDate> occurrences = new java.util.TreeMap<>();
            Map<YearMonth, LocalDate> earlier = new java.util.TreeMap<>();
            for (YearMonth month = from.minusMonths(1); !month.isAfter(to.plusMonths(1)); month = month.plusMonths(1)) {
                Optional<LocalDate> expected = cost.schedule().chargeIn(month);
                if (expected.isPresent() && !marked.contains(cost.id() + " " + month) && !expected.get().minusDays(MATCH_DAYS).isAfter(today)) {
                    occurrences.put(month, expected.get());
                }
                YearMonth early = month;
                cost.schedule().beforeFirstIn(month).ifPresent(day -> earlier.put(early, day));
            }
            List<LocalDate> days = new ArrayList<>(occurrences.values());
            days.addAll(earlier.values());
            if (days.isEmpty()) {
                continue;
            }
            List<Charge> charges = chargesOf(cost, spentIn.computeIfAbsent(cost.scope(), scope -> spentBetween(scope,
                    from.minusMonths(1).atDay(1).minusDays(MATCH_DAYS), to.plusMonths(1).atEndOfMonth().plusDays(MATCH_DAYS))));
            occurrences.forEach((month, expected) ->
                    settling(cost, month, inWindow(charges, expected), today).ifPresent(charge -> arrived.add(charge.id())));
            earlier.forEach((month, day) -> beforeFirst.addAll(candidates(cost, month, day, charges)));
        }
        beforeFirst.removeIf(pair -> arrived.contains(pair.transactionId()));
        arrived.addAll(assign(beforeFirst).values());
        return arrived;
    }

    private boolean rowExists(String table, long id, YearMonth month) {
        return jdbc.sql("select count(*) from " + table + " where fixed_cost_id = ? and month = ?").params(id, month.toString())
                .query(Integer.class).single() > 0;
    }

    // ----- writing

    @Transactional
    public FixedCost create(String name, Scope scope, Money amount, Rhythm rhythm, LocalDate firstDue, String counterpartyName,
            String counterpartyIban, Long accountId) {
        return create(name, scope, amount, rhythm, firstDue, counterpartyName, counterpartyIban, accountId, null);
    }

    /** As above, with the category the owner chose by hand (issue #194); null for none. Not marked as a transfer. */
    @Transactional
    public FixedCost create(String name, Scope scope, Money amount, Rhythm rhythm, LocalDate firstDue, String counterpartyName,
            String counterpartyIban, Long accountId, Long categoryId) {
        return create(name, scope, amount, rhythm, firstDue, counterpartyName, counterpartyIban, accountId, categoryId, false);
    }

    /** As above, with the owner's mark that this is a transfer to one of their own accounts (issue #482). */
    @Transactional
    public FixedCost create(String name, Scope scope, Money amount, Rhythm rhythm, LocalDate firstDue, String counterpartyName,
            String counterpartyIban, Long accountId, Long categoryId, boolean transferByHand) {
        String cleanName = cleanName(name);
        requireScope(scope);
        requireRhythm(rhythm);
        checkAmount(amount);
        checkFirstDue(firstDue, accounts.today());
        String cleanCounterparty = cleanCounterparty(counterpartyName);
        String cleanIban = AccountService.cleanIban(counterpartyIban);
        checkAccount(accountId, scope);
        checkCategory(categoryId, scope);
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("""
                insert into fixed_cost (name, scope, amount_cents, rhythm, first_due, counterparty_name, counterparty_iban, account_id,
                    created_at, category_id, transfer_by_hand, currency)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(cleanName, scope.code(), amount.cents(), rhythm.code(), firstDue.toString(), cleanCounterparty, cleanIban,
                        accountId, now(), categoryId, transferByHand ? 1 : 0, Regional.currency())
                .update(key);
        matchPayments();
        return get(key.getKey().longValue());
    }

    /** Changes a fixed cost and keeps the category it has; the ticks stay. An ended fixed cost is not edited. */
    @Transactional
    public FixedCost update(long id, String name, Scope scope, Money amount, Rhythm rhythm, LocalDate firstDue, String counterpartyName,
            String counterpartyIban, Long accountId) {
        return update(id, name, scope, amount, rhythm, firstDue, counterpartyName, counterpartyIban, accountId, get(id).categoryId());
    }

    /**
     * Changes a fixed cost and sets its category (issue #194); null takes the category away. The ticks stay. An ended fixed cost is not
     * edited. Keeping the stored category passes even when it has been archived since; a new or changed one, and the stored one after a
     * change of scope, must be active and fit the scope. The transfer mark stays as stored (issue #482).
     */
    @Transactional
    public FixedCost update(long id, String name, Scope scope, Money amount, Rhythm rhythm, LocalDate firstDue, String counterpartyName,
            String counterpartyIban, Long accountId, Long categoryId) {
        return update(id, name, scope, amount, rhythm, firstDue, counterpartyName, counterpartyIban, accountId, categoryId,
                get(id).transferByHand());
    }

    /** As above, with the owner's mark that this is a transfer to one of their own accounts (issue #482). */
    @Transactional
    public FixedCost update(long id, String name, Scope scope, Money amount, Rhythm rhythm, LocalDate firstDue, String counterpartyName,
            String counterpartyIban, Long accountId, Long categoryId, boolean transferByHand) {
        FixedCost current = get(id);
        requireNotEnded(current);
        String cleanName = cleanName(name);
        requireScope(scope);
        requireRhythm(rhythm);
        checkAmount(amount);
        LocalDate today = accounts.today();
        if (firstDue == null) {
            throw new FixedCostException(Reason.FIRST_DUE_REQUIRED);
        }
        if (!firstDue.equals(current.firstDue())) {
            checkFirstDue(firstDue, today);
        }
        if (current.endedOn() != null && firstDue.isAfter(current.endedOn())) {
            throw new FixedCostException(Reason.END_BEFORE_FIRST_DUE);
        }
        String cleanCounterparty = cleanCounterparty(counterpartyName);
        String cleanIban = AccountService.cleanIban(counterpartyIban);
        // An account archived since it was linked stays linked: only a new account or a new scope is checked.
        if (!java.util.Objects.equals(accountId, current.accountId()) || scope != current.scope()) {
            checkAccount(accountId, scope);
        }
        if (!java.util.Objects.equals(categoryId, current.categoryId()) || scope != current.scope()) {
            checkCategory(categoryId, scope);
        }
        jdbc.sql("""
                update fixed_cost set name = ?, scope = ?, amount_cents = ?, rhythm = ?, first_due = ?, counterparty_name = ?,
                    counterparty_iban = ?, account_id = ?, category_id = ?, transfer_by_hand = ?, changed_at = ? where id = ?""")
                .params(cleanName, scope.code(), amount.cents(), rhythm.code(), firstDue.toString(), cleanCounterparty, cleanIban,
                        accountId, categoryId, transferByHand ? 1 : 0, now(), id)
                .update();
        // What was matched under the old terms may no longer fit, but only when a field that matching uses changed (a new name or
        // nothing at all leaves every link): then the links of this month and later go and are worked out again. The owner's ticks and
        // unticks stay, so do the links of earlier months, and so does the link of a month the owner unticked: dropping it would let its
        // transaction match another fixed cost with the same counterparty (issue #22).
        boolean termsChanged = scope != current.scope() || !java.util.Objects.equals(cleanCounterparty, current.counterpartyName())
                || !java.util.Objects.equals(cleanIban, current.counterpartyIban())
                || !java.util.Objects.equals(accountId, current.accountId());
        boolean matchingChanged = termsChanged || !amount.equals(current.amount()) || rhythm != current.rhythm()
                || !firstDue.equals(current.firstDue());
        if (matchingChanged) {
            jdbc.sql("""
                    delete from fixed_cost_match where fixed_cost_id = ? and month >= ? and chosen_by_hand = 0
                      and month not in (select month from fixed_cost_unpaid where fixed_cost_id = ?)""")
                    .params(id, YearMonth.from(today).toString(), id).update();
        }
        // The links of earlier months stay when only a price changed (issue #69), but a changed counterparty, account or scope means they
        // may belong to something else now (#184), and a changed rhythm or first charge date can leave a month without a charge (#375):
        // those that no longer fit go, and matchPayments below links the months again.
        boolean scheduleChanged = rhythm != current.rhythm() || !firstDue.equals(current.firstDue());
        if (termsChanged || scheduleChanged) {
            dropEarlierLinksThatNoLongerFit(get(id), YearMonth.from(today), termsChanged);
        }
        matchPayments();
        return get(id);
    }

    /**
     * Drops the links of months before {@code current} whose month has no charge under the saved schedule (a month off the new rhythm
     * or before the new first charge, issue #375) and, when {@code termsChanged}, those whose transaction is no longer on an account of
     * the fixed cost's scope (or its own account) or no longer the counterparty's (issue #184). The amount and the window are not
     * checked again: the link passed them when it was made. A month the owner unticked keeps its link, as for this month and later
     * (issue #22); ticks, unticks, skips and kept prices are never touched. One read, then one delete for all the months.
     */
    private void dropEarlierLinksThatNoLongerFit(FixedCost cost, YearMonth current, boolean termsChanged) {
        String wantedIban = cost.counterpartyIban();
        String wantedName = TransactionService.normalise(cost.counterpartyName());
        List<String> gone = jdbc.sql("""
                select m.month, t.account_id, a.scope, a.source, t.counterparty_name, t.counterparty_iban,
                       t.clean_counterparty, t.clean_counterparty_iban, t.clean_version
                from fixed_cost_match m join transactions t on t.id = m.transaction_id join account a on a.id = t.account_id
                where m.fixed_cost_id = ? and m.month < ? and m.chosen_by_hand = 0
                  and m.month not in (select month from fixed_cost_unpaid where fixed_cost_id = ?)""")
                .params(cost.id(), current.toString(), cost.id())
                .query((rs, row) -> {
                    if (cost.schedule().chargeIn(YearMonth.parse(rs.getString("month"))).isEmpty()) {
                        return rs.getString("month");
                    }
                    if (!termsChanged) {
                        return null;
                    }
                    boolean onAccount = cost.scope().code().equals(rs.getString("scope")) && !"bookkeeping".equals(rs.getString("source"))
                            && (cost.accountId() == null || cost.accountId() == rs.getLong("account_id"));
                    return onAccount && isCounterparty(wantedIban, wantedName, rs) ? null : rs.getString("month");
                }).list().stream().filter(java.util.Objects::nonNull).toList();
        if (!gone.isEmpty()) {
            jdbc.sql("delete from fixed_cost_match where fixed_cost_id = ? and month in (" + "?,".repeat(gone.size() - 1) + "?)")
                    .params(java.util.stream.Stream.concat(java.util.stream.Stream.of((Object) cost.id()), gone.stream()).toList()).update();
        }
    }

    /** A paused fixed cost is listed but not counted and never still to come. */
    @Transactional
    public FixedCost pause(long id) {
        FixedCost current = get(id);
        requireNotEnded(current);
        if (current.isPaused()) {
            throw new FixedCostException(Reason.ALREADY_PAUSED);
        }
        jdbc.sql("update fixed_cost set paused_at = ?, changed_at = ? where id = ?").params(now(), now(), id).update();
        return get(id);
    }

    /** Runs a paused or an ended fixed cost again. */
    @Transactional
    public FixedCost resume(long id) {
        FixedCost current = get(id);
        boolean ended = current.isEnded(accounts.today());
        if (!current.isPaused() && !ended) {
            throw new FixedCostException(Reason.NOT_PAUSED_OR_ENDED);
        }
        // An end date still ahead is the owner's: it is only cleared when the fixed cost has actually ended.
        jdbc.sql("update fixed_cost set paused_at = null, ended_on = case when ? then null else ended_on end, changed_at = ? where id = ?")
                .params(ended ? 1 : 0, now(), id).update();
        matchPayments();
        return get(id);
    }

    /**
     * Ends a fixed cost: nothing is charged after the date (today when null), and it stays listed under Ended. It cannot end before
     * its first charge.
     */
    @Transactional
    public FixedCost end(long id, LocalDate endedOn) {
        FixedCost current = get(id);
        requireNotEnded(current);
        LocalDate date = endedOn == null ? accounts.today() : endedOn;
        if (date.isBefore(current.firstDue())) {
            throw new FixedCostException(Reason.END_BEFORE_FIRST_DUE);
        }
        jdbc.sql("update fixed_cost set ended_on = ?, changed_at = ? where id = ?").params(date.toString(), now(), id).update();
        dropLinksAfterEnd(get(id));
        return get(id);
    }

    /**
     * Drops the links made by matching to a charge after the end date (issue #484): a month whose charge no longer exists under the
     * saved schedule ({@code ChargeSchedule.chargeIn} is empty once the end date is set), so its payment is ordinary spending again.
     * The links the owner chose by hand and those of a month the owner unticked stay, as for an edit (hard rule 10, issue #22); ticks,
     * unticks, skips and kept prices are never touched. Pausing drops nothing: a paused fixed cost keeps its schedule. Resuming an
     * ended fixed cost runs {@link #matchPayments()}, which links the months again.
     */
    private void dropLinksAfterEnd(FixedCost cost) {
        List<String> gone = jdbc.sql("""
                select m.month from fixed_cost_match m
                where m.fixed_cost_id = ? and m.chosen_by_hand = 0
                  and m.month not in (select month from fixed_cost_unpaid where fixed_cost_id = ?)""")
                .params(cost.id(), cost.id()).query(String.class).list().stream()
                .filter(month -> cost.schedule().chargeIn(YearMonth.parse(month)).isEmpty()).toList();
        if (!gone.isEmpty()) {
            jdbc.sql("delete from fixed_cost_match where fixed_cost_id = ? and month in (" + "?,".repeat(gone.size() - 1) + "?)")
                    .params(java.util.stream.Stream.concat(java.util.stream.Stream.of((Object) cost.id()), gone.stream()).toList()).update();
        }
    }

    /** The owner removes a fixed cost that has not ended; its ticks go with it. */
    @Transactional
    public void remove(long id) {
        requireNotEnded(get(id));
        jdbc.sql("delete from fixed_cost where id = ?").param(id).update();
    }

    /** Says this month's charge was paid. Only for this month, and only while it runs and has a charge this month. */
    @Transactional
    public void tick(long id) {
        tickMonth(id, requireTickable(id));
    }

    private void tickMonth(long id, YearMonth month) {
        jdbc.sql("insert or ignore into fixed_cost_paid (fixed_cost_id, month, ticked_at) values (?, ?, ?)")
                .params(id, month.toString(), now()).update();
        // A tick is the owner's last word: an earlier untick and an earlier skip of that month no longer hold.
        jdbc.sql("delete from fixed_cost_unpaid where fixed_cost_id = ? and month = ?").params(id, month.toString()).update();
        jdbc.sql("delete from fixed_cost_skipped where fixed_cost_id = ? and month = ?").params(id, month.toString()).update();
    }

    /**
     * Takes the tick of this month away. When a transaction was matched to it, or a charge has arrived for it (issue #384), the owner's
     * untick is kept, so that neither marks it paid again; otherwise nothing more is kept and a payment that arrives later can still
     * mark it.
     */
    @Transactional
    public void untick(long id) {
        untickMonth(id, requireTickable(id));
    }

    private void untickMonth(long id, YearMonth month) {
        jdbc.sql("delete from fixed_cost_paid where fixed_cost_id = ? and month = ?").params(id, month.toString()).update();
        FixedCost cost = get(id);
        boolean arrived = cost.schedule().chargeIn(month).flatMap(expected -> arrivedCharge(cost, month, expected, accounts.today())).isPresent();
        if (rowExists("fixed_cost_match", id, month) || arrived) {
            jdbc.sql("insert or ignore into fixed_cost_unpaid (fixed_cost_id, month, unticked_at) values (?, ?, ?)")
                    .params(id, month.toString(), now()).update();
        }
    }

    /**
     * Says next month's charge was paid already (issue #67), for the owner who pays ahead: only while it runs and has a charge next
     * month. The same tick as this month's, kept per month, so it holds when next month becomes this month, and a forecast leaves that
     * charge out. A tick beats a match, as for this month.
     */
    @Transactional
    public void tickNext(long id) {
        tickMonth(id, requireNextMonth(id));
    }

    /** Takes next month's tick away; as {@link #untick}, a match or an arrived charge of that month is then not counted either. */
    @Transactional
    public void untickNext(long id) {
        untickMonth(id, requireNextMonth(id));
    }

    private YearMonth requireNextMonth(long id) {
        FixedCost cost = get(id);
        LocalDate today = accounts.today();
        if (cost.isEnded(today)) {
            throw new FixedCostException(Reason.ENDED);
        }
        if (cost.isPaused()) {
            throw new FixedCostException(Reason.PAUSED);
        }
        YearMonth next = YearMonth.from(today).plusMonths(1);
        if (cost.schedule().chargeIn(next).isEmpty()) {
            throw new FixedCostException(Reason.NO_CHARGE_NEXT_MONTH);
        }
        return next;
    }

    /**
     * Where next month's charge stands for every running fixed cost of a scope that has one next month (issue #67), by fixed cost: its
     * expected date and whether the owner ticked it early, a transaction is matched to it, or it is still open. A paused or ended fixed
     * cost, and one with no charge next month, is not in it. Read only.
     */
    public Map<Long, FixedCostNext> nextMonths(Scope scope) {
        LocalDate today = accounts.today();
        YearMonth next = YearMonth.from(today).plusMonths(1);
        Set<Long> ticked = idsOfMonth("fixed_cost_paid", next);
        Set<Long> unticked = idsOfMonth("fixed_cost_unpaid", next);
        Map<Long, Long> links = linksOfMonth(next);
        Map<Long, FixedCostNext> result = new HashMap<>();
        for (FixedCost cost : jdbc.sql("select " + COLUMNS + " from fixed_cost where scope = ? and paused_at is null").param(scope.code())
                .query(FixedCostService::map).list()) {
            Optional<LocalDate> expected = cost.isEnded(today) ? Optional.empty() : cost.schedule().chargeIn(next);
            if (expected.isEmpty()) {
                continue;
            }
            FixedCostNext.State state = ticked.contains(cost.id()) ? FixedCostNext.State.TICKED
                    : !unticked.contains(cost.id()) && links.containsKey(cost.id()) ? FixedCostNext.State.MATCHED : FixedCostNext.State.OPEN;
            result.put(cost.id(), new FixedCostNext(expected.get(), state));
        }
        return result;
    }

    private YearMonth requireTickable(long id) {
        FixedCost cost = get(id);
        LocalDate today = accounts.today();
        if (cost.isEnded(today)) {
            throw new FixedCostException(Reason.ENDED);
        }
        if (cost.isPaused()) {
            throw new FixedCostException(Reason.PAUSED);
        }
        YearMonth month = YearMonth.from(today);
        if (cost.schedule().chargeIn(month).isEmpty()) {
            throw new FixedCostException(Reason.NO_CHARGE_THIS_MONTH);
        }
        return month;
    }

    // ----- the history of past months (issue #183)

    /** How many months before this one the history goes back. */
    static final int HISTORY_MONTHS = 12;

    private record Linked(long transactionId, LocalDate bookingDate, long cents) {
    }

    /**
     * What happened to every charge of the last twelve months before this one, for every fixed cost of a scope (issue #183), newest
     * first, by fixed cost: paid by a match (the transaction), paid by the owner's tick, skipped, or not paid. Worked out on read with the
     * status rules of {@link #standing}, so the history and this month's state never disagree, and never stored. Months before the
     * first charge are not listed, nor a month whose window closed before the fixed cost was entered (an old first charge date is entered
     * as it is, and nothing is known about those months), nor one after a pause began. One read of the transactions per fixed cost that
     * has a counterparty, one read of each stored answer for all of them.
     */
    public Map<Long, List<FixedCostHistoryEntry>> history(Scope scope) {
        LocalDate today = accounts.today();
        YearMonth current = YearMonth.from(today);
        YearMonth from = current.minusMonths(HISTORY_MONTHS);
        Set<String> ticked = keysFrom("fixed_cost_paid", from.toString());
        Set<String> unticked = keysFrom("fixed_cost_unpaid", from.toString());
        Set<String> skipped = keysFrom("fixed_cost_skipped", from.toString());
        Map<String, Linked> links = new HashMap<>();
        jdbc.sql("""
                select m.fixed_cost_id || ' ' || m.month, t.id, t.booking_date, t.amount_cents
                from fixed_cost_match m join transactions t on t.id = m.transaction_id where m.month >= ?""").param(from.toString())
                .query((rs, row) -> links.put(rs.getString(1), new Linked(rs.getLong(2), LocalDate.parse(rs.getString(3)), rs.getLong(4)))).list();
        Map<Long, List<FixedCostHistoryEntry>> result = new HashMap<>();
        for (FixedCost cost : jdbc.sql("select " + COLUMNS + " from fixed_cost where scope = ?").param(scope.code())
                .query(FixedCostService::map).list()) {
            List<YearMonth> months = new ArrayList<>();
            YearMonth last = cost.pausedAt() == null ? current.minusMonths(1)
                    : minMonth(current.minusMonths(1), YearMonth.from(cost.pausedAt().atZone(accounts.zone())));
            for (YearMonth month = last; !month.isBefore(from) && !month.isBefore(YearMonth.from(cost.firstDue())); month = month.minusMonths(1)) {
                if (cost.schedule().chargeIn(month).isPresent()) {
                    months.add(month);
                }
            }
            if (months.isEmpty()) {
                continue;
            }
            List<Charge> unlinked = List.of();
            boolean matchable = canBeMatched(cost);
            if (matchable) {
                List<LocalDate> open = months.stream().filter(m -> {
                    String key = cost.id() + " " + m;
                    return !ticked.contains(key) && !skipped.contains(key) && !unticked.contains(key) && !links.containsKey(key);
                }).map(m -> cost.schedule().chargeIn(m).orElseThrow()).toList();
                if (!open.isEmpty()) {
                    unlinked = chargesBetween(cost, java.util.Collections.min(open).minusDays(MATCH_DAYS),
                            java.util.Collections.max(open).plusDays(MATCH_DAYS));
                }
            }
            LocalDate entered = cost.createdAt().atZone(accounts.zone()).toLocalDate();
            List<FixedCostHistoryEntry> entries = new ArrayList<>();
            for (YearMonth month : months) {
                String key = cost.id() + " " + month;
                LocalDate expected = cost.schedule().chargeIn(month).orElseThrow();
                FixedCostHistoryEntry.Kind kind;
                Optional<FixedCostHistoryEntry.Payment> payment = Optional.empty();
                Linked link = links.get(key);
                if (ticked.contains(key)) {
                    kind = FixedCostHistoryEntry.Kind.PAID_BY_HAND;
                } else if (skipped.contains(key)) {
                    kind = FixedCostHistoryEntry.Kind.SKIPPED;
                } else if (!unticked.contains(key) && link != null) {
                    kind = FixedCostHistoryEntry.Kind.PAID_BY_MATCH;
                    payment = Optional.of(payment(link.transactionId(), link.bookingDate(), link.cents()));
                } else {
                    Charge arrived = unticked.contains(key) || link != null ? null : settling(cost, month, inWindow(unlinked, expected), today).orElse(null);
                    if (arrived != null) {
                        kind = FixedCostHistoryEntry.Kind.PAID_BY_MATCH;
                        payment = Optional.of(payment(arrived.id(), arrived.bookingDate(), arrived.cents()));
                    } else if (expected.plusDays(MATCH_DAYS).isBefore(entered)) {
                        continue;
                    } else if (!matchable) {
                        kind = FixedCostHistoryEntry.Kind.NOT_MARKED;
                    } else {
                        kind = expected.plusDays(MATCH_DAYS).isBefore(today) ? FixedCostHistoryEntry.Kind.MISSING
                                : FixedCostHistoryEntry.Kind.OPEN;
                    }
                }
                entries.add(new FixedCostHistoryEntry(month, expected, kind, payment));
            }
            if (!entries.isEmpty()) {
                result.put(cost.id(), entries);
            }
        }
        return result;
    }

    /**
     * What happened to the fixed costs of a scope in one past month (issue #242), for the monthly review: {@link #history} read for that month, so the
     * review and the fixed costs page say the same. A month that is not over, or more than {@value #HISTORY_MONTHS} full months back, is not
     * {@link FixedCostReview#covered() covered}. A charge paid by a booked transaction is marked as a price change when it was paid at an amount
     * outside the one tolerance of the matching (a tenth), compared with the amount the fixed cost has now, and only for the newest such charge of the fixed cost (as {@link #flags} looks at the latest charge): an older charge was paid at the price of its time. Lines are ordered by name. Reads only.
     */
    public FixedCostReview reviewOf(Scope scope, YearMonth month) {
        YearMonth current = YearMonth.from(accounts.today());
        if (!month.isBefore(current) || month.isBefore(current.minusMonths(HISTORY_MONTHS))) {
            return new FixedCostReview(month, false, List.of());
        }
        Map<Long, List<FixedCostHistoryEntry>> history = history(scope);
        List<FixedCostReview.Line> lines = new ArrayList<>();
        for (FixedCost cost : all()) {
            if (cost.scope() != scope) {
                continue;
            }
            List<FixedCostHistoryEntry> entries = history.getOrDefault(cost.id(), List.of());
            // The newest charge that a booked transaction paid: only that one is compared with the price the fixed cost has now. An older charge paid
            // at the price of its time says nothing about today's price, so it is never marked (the history is newest first).
            FixedCostHistoryEntry latestPaid = entries.stream().filter(e -> e.kind() == FixedCostHistoryEntry.Kind.PAID_BY_MATCH
                    && e.payment().isPresent()).findFirst().orElse(null);
            for (FixedCostHistoryEntry entry : entries) {
                if (entry.month().equals(month)) {
                    lines.add(new FixedCostReview.Line(cost, entry, entry == latestPaid && paidAtAnotherPrice(cost, entry)));
                }
            }
        }
        lines.sort(Comparator.comparing((FixedCostReview.Line line) -> line.cost().name(), String.CASE_INSENSITIVE_ORDER)
                .thenComparingLong(line -> line.cost().id()));
        return new FixedCostReview(month, true, lines);
    }

    private static boolean paidAtAnotherPrice(FixedCost cost, FixedCostHistoryEntry entry) {
        if (entry.kind() != FixedCostHistoryEntry.Kind.PAID_BY_MATCH || entry.payment().isEmpty()) {
            return false;
        }
        long paid = entry.payment().get().amount().cents();
        long gap = ReservationService.amountGap(paid, cost.amount().cents());
        return !ReservationService.amountClose(gap, cost.amount().cents());
    }

    private static YearMonth minMonth(YearMonth a, YearMonth b) {
        return a.isBefore(b) ? a : b;
    }

    private static List<Charge> inWindow(List<Charge> charges, LocalDate expected) {
        return charges.stream().filter(charge -> Math.abs(ChronoUnit.DAYS.between(charge.bookingDate(), expected)) <= MATCH_DAYS).toList();
    }

    private static FixedCostHistoryEntry.Payment payment(long transactionId, LocalDate booked, long cents) {
        return new FixedCostHistoryEntry.Payment(transactionId, booked, Money.ofCents(cents == Long.MIN_VALUE ? Long.MAX_VALUE : -cents));
    }

    // ----- choosing the payment by hand (issue #68)

    /** How far from the expected date a payment is still offered as likely in the picker: wider than the matching window (issue #68). */
    private static final int LIKELY_DAYS = 14;
    private static final int MAX_PAYMENT_CANDIDATES = 100;
    private static final int PAYMENT_DAYS_BEFORE = 60;

    /**
     * The booked payments the owner can choose for this month's charge of a fixed cost (issue #68): booked spending of the cost's scope
     * (archived accounts included, as {@link TransactionService#bookedSpending}) from 60 days before the earlier of today and the
     * expected date, up to today, at most 100. The one linked now comes first, then the likely ones (the counterparty, or an amount
     * within a tenth and a date within 14 days of the expected date; closest amount, then closest date), then the rest, newest first.
     * A transaction that marks another fixed cost's month is listed but cannot be chosen. Read only.
     */
    public List<PaymentChoice> paymentChoices(long id) {
        YearMonth month = requireTickable(id);
        FixedCost cost = get(id);
        LocalDate expected = cost.schedule().chargeIn(month).orElseThrow();
        LocalDate today = accounts.today();
        LocalDate earliest = expected.isBefore(today) ? expected : today;
        List<Transaction> recent = transactions.bookedSpending(cost.scope(), earliest.minusDays(PAYMENT_DAYS_BEFORE), today,
                MAX_PAYMENT_CANDIDATES);
        Long current = linksOfMonth(month).get(id);
        Map<Long, Long> marked = new HashMap<>();
        jdbc.sql("select transaction_id, fixed_cost_id from fixed_cost_match").query((rs, row) -> marked.put(rs.getLong(1), rs.getLong(2))).list();
        String wantedIban = cost.counterpartyIban();
        String wantedName = TransactionService.normalise(cost.counterpartyName());
        List<PaymentChoice> chosen = new ArrayList<>();
        List<PaymentChoice> likely = new ArrayList<>();
        List<PaymentChoice> others = new ArrayList<>();
        for (Transaction transaction : recent) {
            boolean isCurrent = current != null && current == transaction.id();
            boolean marksOther = marked.containsKey(transaction.id()) && !isCurrent;
            boolean close = isCounterparty(wantedIban, wantedName, transaction) || isLikely(cost, expected, transaction);
            PaymentChoice choice = new PaymentChoice(transaction, close, isCurrent, marksOther);
            (isCurrent ? chosen : close ? likely : others).add(choice);
        }
        likely.sort(Comparator.comparingLong((PaymentChoice c) -> gap(cost, c.transaction()))
                .thenComparingLong(c -> Math.abs(ChronoUnit.DAYS.between(c.transaction().bookingDate(), expected)))
                .thenComparingLong(c -> c.transaction().id()));
        chosen.addAll(likely);
        chosen.addAll(others);
        return chosen;
    }

    private static boolean isLikely(FixedCost cost, LocalDate expected, Transaction transaction) {
        return Math.abs(ChronoUnit.DAYS.between(transaction.bookingDate(), expected)) <= LIKELY_DAYS
                && ReservationService.amountClose(gap(cost, transaction), cost.amount().cents());
    }

    private static long gap(FixedCost cost, Transaction transaction) {
        return ReservationService.amountGap(-transaction.amount().cents(), cost.amount().cents());
    }

    private static boolean isCounterparty(String wantedIban, String wantedName, Transaction transaction) {
        if (wantedIban != null) {
            return wantedIban.equals(compactIban(transaction.counterpartyIban()))
                    || transaction.derived() && wantedIban.equals(compactIban(transaction.cleanCounterpartyIban()));
        }
        return !wantedName.isEmpty() && (wantedName.equals(TransactionService.normalise(transaction.counterpartyName()))
                || transaction.derived() && wantedName.equals(TransactionService.normalise(transaction.cleanCounterparty())));
    }

    /**
     * The owner says which transaction paid this month's charge (issue #68), or changes the one that was linked. The link is stored as
     * chosen by hand: matching never moves it and a change of the fixed cost's terms does not drop it (hard rule 10). It is the owner's
     * last word on the month: an earlier tick, untick or skip of it no longer holds. Refused when the fixed cost does not run or has no
     * charge this month, when the transaction is not booked spending of the cost's scope (the picker's rule), or when it already marks
     * another fixed cost's month. The transaction's amount and date are not checked: a payment the matching rules miss is the point;
     * a different amount shows as a price change to answer, as for any linked charge.
     */
    @Transactional
    public void choosePayment(long id, long transactionId) {
        YearMonth month = requireTickable(id);
        FixedCost cost = get(id);
        if (jdbc.sql("select count(*) from transactions where id = ?").param(transactionId).query(Integer.class).single() == 0) {
            throw new FixedCostException(Reason.TRANSACTION_NOT_FOUND);
        }
        if (jdbc.sql("""
                select count(*) from transactions t join account a on a.id = t.account_id
                where t.id = ? and a.scope = ? and a.source <> 'bookkeeping' and t.status = 'booked' and t.is_transfer = 0
                  and t.no_longer_reported_at is null and t.amount_cents < 0""").params(transactionId, cost.scope().code())
                .query(Integer.class).single() == 0) {
            throw new FixedCostException(Reason.TRANSACTION_NOT_A_PAYMENT);
        }
        Optional<String> holder = jdbc.sql("select fixed_cost_id || ' ' || month from fixed_cost_match where transaction_id = ?")
                .param(transactionId).query(String.class).optional();
        if (holder.isPresent() && !holder.get().equals(id + " " + month)) {
            throw new FixedCostException(Reason.TRANSACTION_TAKEN);
        }
        jdbc.sql("delete from fixed_cost_match where fixed_cost_id = ? and month = ?").params(id, month.toString()).update();
        jdbc.sql("insert into fixed_cost_match (fixed_cost_id, month, transaction_id, matched_at, chosen_by_hand) values (?, ?, ?, ?, 1)")
                .params(id, month.toString(), transactionId, now()).update();
        jdbc.sql("delete from fixed_cost_paid where fixed_cost_id = ? and month = ?").params(id, month.toString()).update();
        jdbc.sql("delete from fixed_cost_unpaid where fixed_cost_id = ? and month = ?").params(id, month.toString()).update();
        jdbc.sql("delete from fixed_cost_skipped where fixed_cost_id = ? and month = ?").params(id, month.toString()).update();
    }

    // ----- matching against transactions (issue #63)

    /** How many days around its expected date a payment may be booked and still be this occurrence's. */
    static final int MATCH_DAYS = 7;

    private record Pair(FixedCost cost, YearMonth month, long transactionId, long amountGap, long dateGap) {
    }

    private static final Comparator<Pair> CLOSEST_FIRST = Comparator.comparingLong(Pair::amountGap).thenComparingLong(Pair::dateGap)
            .thenComparingLong(Pair::transactionId).thenComparingLong(p -> p.cost().id());

    /**
     * Marks occurrences paid by a booked transaction that matches them. Called after a bank sync, after a CSV import that stored
     * rows and after a fixed cost is created, changed or resumed; never from a page read.
     *
     * <p>An occurrence is the expected date of a running fixed cost that has a counterparty (an IBAN, else a name), in any month from
     * its first charge up to the next one (a charge due on the 28th and booked on the 2nd must still link, issue #22; older months are
     * back-filled from the transactions already stored, issue #69), once its window has begun. An occurrence the owner skipped is left alone. A transaction matches it when it is booked, is spending, is on an account of the
     * scope (archived ones included; the account of the fixed cost when it has one), has the counterparty (the IBAN when the fixed
     * cost has one, otherwise the name, both normalised), its amount is within a tenth of the fixed cost's and it is booked within
     * {@link #MATCH_DAYS} days of the expected date. The link is keyed by the month of the expected date, not of the booking.
     *
     * <p>One transaction marks at most one fixed cost (a unique index): the pairs are taken closest amount first, then closest date.
     * An occurrence that already has a link, or that the owner unticked, is left alone; a link is never moved. Running it twice
     * stores nothing twice. It writes only {@code fixed_cost_match}. Nothing is logged: names, IBANs and amounts are the owner's.
     *
     * @return how many links were added
     */
    @Transactional
    public int matchPayments() {
        // The first statement is a write that changes nothing, so the single SQLite writer is taken (and waited for) up front instead of
        // upgrading a read lock halfway, which fails at once when another writer committed in between (as TransactionService.store).
        jdbc.sql("update fixed_cost_match set matched_at = matched_at where 0").update();
        LocalDate today = accounts.today();
        YearMonth current = YearMonth.from(today);
        Set<String> linked = new HashSet<>(jdbc.sql("select fixed_cost_id || ' ' || month from fixed_cost_match").query(String.class).list());
        Set<String> unticked = new HashSet<>(jdbc.sql("select fixed_cost_id || ' ' || month from fixed_cost_unpaid").query(String.class).list());
        Set<String> skipped = new HashSet<>(jdbc.sql("select fixed_cost_id || ' ' || month from fixed_cost_skipped").query(String.class).list());
        // Months before the oldest stored booked spending (or after the newest) cannot hold a charge: they are not read, so an old
        // first charge date does not make every sync read the whole history (issue #69).
        String[] bounds = jdbc.sql("select min(booking_date), max(booking_date) from transactions where status = 'booked' and amount_cents < 0")
                .query((rs, row) -> new String[] {rs.getString(1), rs.getString(2)}).single();
        if (bounds[0] == null) {
            return 0;
        }
        LocalDate[] span = {LocalDate.parse(bounds[0]), LocalDate.parse(bounds[1])};
        List<Pair> pairs = new ArrayList<>();
        List<FixedCost> costs = jdbc.sql("select " + COLUMNS + " from fixed_cost where paused_at is null and (counterparty_name is not null "
                + "or counterparty_iban is not null)").query(FixedCostService::map).list();
        for (FixedCost cost : costs) {
            if (cost.isEnded(today)) {
                continue;
            }
            Map<YearMonth, LocalDate> occurrences = new java.util.TreeMap<>();
            for (YearMonth month = YearMonth.from(cost.firstDue()); !month.isAfter(current.plusMonths(1)); month = month.plusMonths(1)) {
                String key = cost.id() + " " + month;
                Optional<LocalDate> expected = cost.schedule().chargeIn(month);
                if (expected.isEmpty() || linked.contains(key) || unticked.contains(key) || skipped.contains(key)
                        || expected.get().minusDays(MATCH_DAYS).isAfter(today) || expected.get().plusDays(MATCH_DAYS).isBefore(span[0])
                        || expected.get().minusDays(MATCH_DAYS).isAfter(span[1])) {
                    continue;
                }
                occurrences.put(month, expected.get());
            }
            if (occurrences.isEmpty()) {
                continue;
            }
            // One read per fixed cost over all its open occurrences, then each charge goes to the occurrences whose window holds it.
            List<Charge> charges = chargesBetween(cost, java.util.Collections.min(occurrences.values()).minusDays(MATCH_DAYS),
                    java.util.Collections.max(occurrences.values()).plusDays(MATCH_DAYS));
            occurrences.forEach((month, expected) -> pairs.addAll(candidates(cost, month, expected, charges)));
        }
        pairs.sort(CLOSEST_FIRST);
        Set<Long> usedTransactions = new HashSet<>(jdbc.sql("select transaction_id from fixed_cost_match").query(Long.class).list());
        int added = 0;
        for (Pair pair : pairs) {
            String key = pair.cost().id() + " " + pair.month();
            if (usedTransactions.contains(pair.transactionId()) || linked.contains(key)) {
                continue;
            }
            jdbc.sql("insert into fixed_cost_match (fixed_cost_id, month, transaction_id, matched_at) values (?, ?, ?, ?)")
                    .params(pair.cost().id(), pair.month().toString(), pair.transactionId(), now()).update();
            usedTransactions.add(pair.transactionId());
            linked.add(key);
            added++;
        }
        return added;
    }

    private static final Pattern WHITE_SPACE = Pattern.compile("\\s+");

    /** A transaction's IBAN as the stored fixed cost IBAN is written: no white space, upper case. Not validated: the bank's text is used. Public for the advances (issue #156). */
    public static String compactIban(String iban) {
        return iban == null ? null : WHITE_SPACE.matcher(iban).replaceAll("").toUpperCase(java.util.Locale.ROOT);
    }

    /** A booked spending transaction in the window of an occurrence that has the fixed cost's counterparty: its amount is spending, negative. */
    private record Charge(long id, LocalDate bookingDate, long cents) {
    }

    /**
     * The booked, unlinked spending of the fixed cost's counterparty in the window around one occurrence, at any amount: on an account
     * of the scope (archived ones included; the fixed cost's own account when it has one). This is the one place that says which
     * transactions are the counterparty's; the matching, the price change and the missing charge all read it. A fixed cost holds the IBAN
     * or name the owner entered, usually as delivered, so a transaction is the counterparty's when its delivered or its clean IBAN (name,
     * without an IBAN) is the cost's (issue #112); the clean values count only once the row is derived (issue #81).
     */
    private List<Charge> windowCharges(FixedCost cost, LocalDate expected) {
        return chargesBetween(cost, expected.minusDays(MATCH_DAYS), expected.plusDays(MATCH_DAYS));
    }

    /** The same read over any range of booking dates (both ends included): one read for all the occurrences of a fixed cost (issue #69). */
    private List<Charge> chargesBetween(FixedCost cost, LocalDate from, LocalDate to) {
        return once(() -> readChargesBetween(cost, from, to), this, "chargesBetween", cost, from, to);
    }

    private static final String UNLINKED_SPENDING = """
            select t.id, t.account_id, t.booking_date, t.amount_cents, t.counterparty_name, t.counterparty_iban,
                   t.clean_counterparty, t.clean_counterparty_iban, t.clean_version
            from transactions t join account a on a.id = t.account_id
            where a.scope = ? and a.source <> 'bookkeeping' and t.status = 'booked' and t.amount_cents < 0 and t.booking_date >= ? and t.booking_date <= ?
              and t.id not in (select transaction_id from fixed_cost_match)""";

    private List<Charge> readChargesBetween(FixedCost cost, LocalDate from, LocalDate to) {
        String sql = UNLINKED_SPENDING + (cost.accountId() == null ? "" : " and t.account_id = ?");
        List<Object> params = new ArrayList<>(List.of(cost.scope().code(), from.toString(), to.toString()));
        if (cost.accountId() != null) {
            params.add(cost.accountId());
        }
        String wantedIban = cost.counterpartyIban();
        String wantedName = TransactionService.normalise(cost.counterpartyName());
        List<Charge> result = new ArrayList<>();
        jdbc.sql(sql).params(params).query((rs, row) -> {
            boolean counterparty = isCounterparty(wantedIban, wantedName, rs);
            long cents = rs.getLong("amount_cents");
            if (counterparty && cents != Long.MIN_VALUE) {
                result.add(new Charge(rs.getLong("id"), LocalDate.parse(rs.getString("booking_date")), cents));
            }
            return null;
        }).list();
        return result;
    }

    /** A row {@link #chargesBetween} chooses from, for any fixed cost of the scope; the clean values are null while the row is not derived. */
    private record Spent(long id, long accountId, LocalDate bookingDate, long cents, String iban, String cleanIban, String name, String cleanName) {
    }

    /** The unlinked booked spending of a scope that {@link #chargesOf} divides: the same {@code where} as {@link #chargesBetween}. */
    private List<Spent> spentBetween(Scope scope, LocalDate from, LocalDate to) {
        return jdbc.sql(UNLINKED_SPENDING).params(scope.code(), from.toString(), to.toString()).query((rs, row) -> {
            boolean derived = rs.getObject("clean_version") != null;
            return new Spent(rs.getLong("id"), rs.getLong("account_id"), LocalDate.parse(rs.getString("booking_date")), rs.getLong("amount_cents"),
                    compactIban(rs.getString("counterparty_iban")), derived ? compactIban(rs.getString("clean_counterparty_iban")) : null,
                    TransactionService.normalise(rs.getString("counterparty_name")),
                    derived ? TransactionService.normalise(rs.getString("clean_counterparty")) : null);
        }).list();
    }

    /** Which of these rows are the fixed cost's: {@link #chargesBetween} for a cost, without a read of its own. */
    private static List<Charge> chargesOf(FixedCost cost, List<Spent> spent) {
        String wantedIban = cost.counterpartyIban();
        String wantedName = TransactionService.normalise(cost.counterpartyName());
        return spent.stream()
                .filter(row -> cost.accountId() == null || cost.accountId() == row.accountId())
                .filter(row -> row.cents() != Long.MIN_VALUE)
                .filter(row -> wantedIban != null ? wantedIban.equals(row.iban()) || wantedIban.equals(row.cleanIban())
                        : !wantedName.isEmpty() && (wantedName.equals(row.name()) || wantedName.equals(row.cleanName())))
                .map(row -> new Charge(row.id(), row.bookingDate(), row.cents())).toList();
    }

    /**
     * Whether a transactions row (with the columns counterparty_name, counterparty_iban, clean_counterparty, clean_counterparty_iban and
     * clean_version) is the fixed cost's counterparty: by the wanted IBAN when it has one, otherwise by the wanted name (already
     * normalised, worked out once per read by the caller). The one test, shared by the matching and by the clean-up of earlier links.
     */
    static boolean isCounterparty(String wantedIban, String wantedName, java.sql.ResultSet rs) throws java.sql.SQLException {
        boolean derived = rs.getObject("clean_version") != null;
        return wantedIban != null
                ? wantedIban.equals(compactIban(rs.getString("counterparty_iban")))
                        || derived && wantedIban.equals(compactIban(rs.getString("clean_counterparty_iban")))
                : !wantedName.isEmpty() && (wantedName.equals(TransactionService.normalise(rs.getString("counterparty_name")))
                        || derived && wantedName.equals(TransactionService.normalise(rs.getString("clean_counterparty"))));
    }

    /** The payments that fit one occurrence of a fixed cost: of the given charges, those in its window whose amount is close. */
    private List<Pair> candidates(FixedCost cost, YearMonth month, LocalDate expected, List<Charge> charges) {
        List<Pair> result = new ArrayList<>();
        for (Charge charge : charges) {
            if (Math.abs(ChronoUnit.DAYS.between(charge.bookingDate(), expected)) > MATCH_DAYS) {
                continue;
            }
            long gap = ReservationService.amountGap(-charge.cents(), cost.amount().cents());
            if (ReservationService.amountClose(gap, cost.amount().cents())) {
                long dateGap = Math.abs(ChronoUnit.DAYS.between(charge.bookingDate(), expected));
                result.add(new Pair(cost, month, charge.id(), gap, dateGap));
            }
        }
        return result;
    }

    // ----- flags and the owner's answers to them (issue #22)

    /** What a flag is worked out from, read once per call: the facts of the occurrences around today. */
    private record Context(LocalDate today, ZoneId zone, Map<Long, Instant> delivered, Map<Long, LocalDate> newestBooked,
            Map<Scope, List<Long>> inUse, Set<String> ticked, Set<String> unticked, Set<String> skipped, Map<String, Long> links,
            Set<String> kept) {
    }

    private Context context() {
        LocalDate today = accounts.today();
        String from = YearMonth.from(today).minusMonths(1).toString();
        Map<Scope, List<Long>> inUse = new java.util.EnumMap<>(Scope.class);
        for (AccountSummary summary : accounts.list(false)) {
            inUse.computeIfAbsent(summary.account().scope(), k -> new ArrayList<>()).add(summary.account().id());
        }
        Map<String, Long> links = new HashMap<>();
        jdbc.sql("select fixed_cost_id || ' ' || month, transaction_id from fixed_cost_match where month >= ?").param(from)
                .query((rs, row) -> links.put(rs.getString(1), rs.getLong(2))).list();
        Set<String> kept = new HashSet<>(jdbc.sql("select fixed_cost_id || ' ' || transaction_id || ' ' || amount_cents from fixed_cost_price_kept "
                + "where amount_cents is not null")
                .query(String.class).list());
        Map<Long, LocalDate> newestBooked = new HashMap<>();
        // One step into the index per account; "max ... group by" reads every transaction there is.
        jdbc.sql("select a.id, (select t.booking_date from transactions t where t.account_id = a.id and t.status = 'booked'"
                + " order by t.booking_date desc, t.id desc limit 1) from account a")
                .query((RowCallbackHandler) rs -> {
                    String date = rs.getString(2);
                    if (date != null) {
                        newestBooked.put(rs.getLong(1), LocalDate.parse(date));
                    }
                });
        return new Context(today, accounts.zone(), transactions.lastDelivered(), newestBooked, inUse, keysFrom("fixed_cost_paid", from),
                keysFrom("fixed_cost_unpaid", from), keysFrom("fixed_cost_skipped", from), links, kept);
    }

    private Set<String> keysFrom(String table, String fromMonth) {
        return new HashSet<>(jdbc.sql("select fixed_cost_id || ' ' || month from " + table + " where month >= ?").param(fromMonth)
                .query(String.class).list());
    }

    /**
     * What the owner should look at, over every running fixed cost that has a counterparty (issue #22): a price change, and a charge
     * that did not arrive. Worked out here from the transactions as they are, never stored, so a page read writes nothing. A paused or
     * ended fixed cost (ended today included) has no flags. One tolerance throughout: {@link ReservationService#amountClose}, the rule
     * the matching uses.
     */
    public List<FixedCostFlag> flags() {
        return new ArrayList<>(once(this::readFlags, this, "flags", accounts.today()));
    }

    private List<FixedCostFlag> readFlags() {
        Context context = context();
        List<FixedCostFlag> result = new ArrayList<>();
        for (FixedCost cost : jdbc.sql("select " + COLUMNS + " from fixed_cost where paused_at is null and (counterparty_name is not null "
                + "or counterparty_iban is not null) order by scope, name collate nocase, id").query(FixedCostService::map).list()) {
            result.addAll(flagsOf(cost, context));
        }
        return result;
    }

    /** The flags of one fixed cost; empty when it has none or does not run. */
    public List<FixedCostFlag> flags(long id) {
        return flagsOf(get(id), context());
    }

    private List<FixedCostFlag> flagsOf(FixedCost cost, Context context) {
        if (cost.isPaused() || !(cost.endedOn() == null || cost.endedOn().isAfter(context.today())) || !canBeMatched(cost)) {
            return List.of();
        }
        List<FixedCostFlag> result = new ArrayList<>();
        priceChange(cost, context).ifPresent(result::add);
        missing(cost, context).ifPresent(result::add);
        return result;
    }

    /**
     * The latest charge over the previous, this and the next occurrence whose window has begun: the linked transaction of an
     * occurrence, or else the newest unlinked booked spending of the counterparty in its window. Flagged when its amount is not
     * within the tolerance of the stored one and the owner did not keep it.
     */
    private Optional<FixedCostFlag> priceChange(FixedCost cost, Context context) {
        YearMonth current = YearMonth.from(context.today());
        Charge latest = null;
        YearMonth latestMonth = null;
        LocalDate latestExpected = null;
        for (YearMonth month : List.of(current.minusMonths(1), current, current.plusMonths(1))) {
            Optional<LocalDate> expected = cost.schedule().chargeIn(month);
            if (expected.isEmpty() || expected.get().minusDays(MATCH_DAYS).isAfter(context.today())) {
                continue;
            }
            Long linked = context.links().get(cost.id() + " " + month);
            Charge charge = null;
            if (linked != null) {
                charge = jdbc.sql("select id, booking_date, amount_cents from transactions where id = ? and status = 'booked'").param(linked)
                        .query((rs, row) -> new Charge(rs.getLong("id"), LocalDate.parse(rs.getString("booking_date")),
                                rs.getLong("amount_cents"))).optional().orElse(null);
            } else {
                charge = settling(cost, month, windowCharges(cost, expected.get()), context.today()).orElse(null);
            }
            if (charge != null && (latest == null || isLater(charge, latest))) {
                latest = charge;
                latestMonth = month;
                latestExpected = expected.get();
            }
        }
        if (latest == null || latest.cents() >= 0 || latest.cents() == Long.MIN_VALUE
                || context.kept().contains(cost.id() + " " + latest.id() + " " + -latest.cents())) {
            return Optional.empty();
        }
        long gap = ReservationService.amountGap(-latest.cents(), cost.amount().cents());
        if (ReservationService.amountClose(gap, cost.amount().cents())) {
            return Optional.empty();
        }
        return Optional.of(new FixedCostFlag(FixedCostFlag.Kind.PRICE_CHANGE, cost, latestMonth, latestExpected,
                Optional.of(latest.id()), Optional.of(Money.ofCents(-latest.cents())), Optional.of(latest.bookingDate())));
    }

    private static boolean isLater(Charge a, Charge b) {
        int byDate = a.bookingDate().compareTo(b.bookingDate());
        return byDate > 0 || (byDate == 0 && a.id() > b.id());
    }

    /**
     * The latest occurrence of the previous or this month whose window has closed ({@code expected + MATCH_DAYS < today}) is missing
     * when the owner did not tick or skip it, no link marks it paid (or the owner unticked the link), no unlinked charge of the
     * counterparty in its window pays it at any amount (that would be a price change), and every account it rests on has had
     * transactions delivered since the window closed: otherwise "not arrived" is not known yet. An occurrence whose window closed
     * before the fixed cost was entered is not flagged either (an old first charge date is entered as it is).
     */
    private Optional<FixedCostFlag> missing(FixedCost cost, Context context) {
        YearMonth current = YearMonth.from(context.today());
        for (YearMonth month : List.of(current, current.minusMonths(1))) {
            Optional<LocalDate> expected = cost.schedule().chargeIn(month);
            if (expected.isEmpty() || !expected.get().plusDays(MATCH_DAYS).isBefore(context.today())) {
                continue;
            }
            // What fell due and closed before the owner entered the fixed cost is not something that went missing.
            if (expected.get().plusDays(MATCH_DAYS).isBefore(cost.createdAt().atZone(context.zone()).toLocalDate())) {
                return Optional.empty();
            }
            String key = cost.id() + " " + month;
            boolean linked = context.links().containsKey(key) && !context.unticked().contains(key);
            if (context.ticked().contains(key) || context.skipped().contains(key) || linked
                    || settling(cost, month, windowCharges(cost, expected.get()), context.today()).isPresent() || !deliveredSince(cost, context, expected.get().plusDays(MATCH_DAYS))) {
                return Optional.empty();
            }
            return Optional.of(new FixedCostFlag(FixedCostFlag.Kind.MISSING, cost, month, expected.get(), Optional.empty(), Optional.empty(),
                    Optional.empty()));
        }
        return Optional.empty();
    }

    /**
     * True when every account the fixed cost rests on had a delivery on a day after {@code day} and has a booked transaction dated
     * after {@code day}: a late import of old transactions says nothing about the days since (issue #71). False when there are none.
     */
    private static boolean deliveredSince(FixedCost cost, Context context, LocalDate day) {
        List<Long> involved = cost.accountId() != null ? List.of(cost.accountId()) : context.inUse().getOrDefault(cost.scope(), List.of());
        if (involved.isEmpty()) {
            return false;
        }
        for (long accountId : involved) {
            Instant at = context.delivered().get(accountId);
            LocalDate newest = context.newestBooked().get(accountId);
            if (at == null || !at.atZone(context.zone()).toLocalDate().isAfter(day) || newest == null || !newest.isAfter(day)) {
                return false;
            }
        }
        return true;
    }

    /** The owner says the charge was paid: ticks that occurrence's month. Only for a month that is flagged as missing, or last month's charge that is still to come ({@link #carriedOver}). */
    @Transactional
    public void markPaid(long id, YearMonth month) {
        FixedCost cost = get(id);
        if (!isCarriedOver(cost, month)) {
            requireMissingFlag(cost, month);
        }
        tickMonth(id, month);
    }

    /**
     * The owner skips a period: that occurrence is neither paid nor still to come and is not flagged. Only the month of a missing
     * flag, last month's charge that is still to come ({@link #carriedOver}) or this month's charge of a running fixed cost that is not paid. A tick of that month takes the skip away.
     */
    @Transactional
    public void skip(long id, YearMonth month) {
        FixedCost cost = get(id);
        boolean flagged = flagsOf(cost, context()).stream().anyMatch(f -> f.isMissing() && f.month().equals(month));
        if (!flagged && !isCarriedOver(cost, month)) {
            YearMonth current = requireTickable(id);
            if (!month.equals(current) || month(id).status() == FixedCostMonth.Status.PAID) {
                throw new FixedCostException(Reason.NOT_FLAGGED);
            }
        }
        jdbc.sql("insert or ignore into fixed_cost_skipped (fixed_cost_id, month, skipped_at) values (?, ?, ?)")
                .params(id, month.toString(), now()).update();
    }

    /** Takes a skip back, so that the month counts again. */
    @Transactional
    public void unskip(long id, YearMonth month) {
        get(id);
        if (jdbc.sql("delete from fixed_cost_skipped where fixed_cost_id = ? and month = ?").params(id, month.toString()).update() == 0) {
            throw new FixedCostException(Reason.NOT_SKIPPED);
        }
        matchPayments();
    }

    /**
     * Takes over the price of the flagged charge: the stored amount becomes its amount, through {@link #update} and its checks. Only
     * for the transaction that is the fixed cost's current price-change flag, so that a stale form changes nothing.
     */
    @Transactional
    public FixedCost takeOverAmount(long id, long transactionId) {
        FixedCost cost = get(id);
        FixedCostFlag flag = requirePriceFlag(cost, transactionId);
        return update(id, cost.name(), cost.scope(), flag.charged().orElseThrow(), cost.rhythm(), cost.firstDue(), cost.counterpartyName(),
                cost.counterpartyIban(), cost.accountId());
    }

    /**
     * Keeps the stored amount: the flagged charge is accepted at its price, and that price is stored with it. A later charge with
     * another price is flagged again, and so is the same charge when the bank corrects its amount (issue #71).
     */
    @Transactional
    public void keepAmount(long id, long transactionId) {
        FixedCostFlag flag = requirePriceFlag(get(id), transactionId);
        jdbc.sql("insert or replace into fixed_cost_price_kept (fixed_cost_id, transaction_id, kept_at, amount_cents) values (?, ?, ?, ?)")
                .params(id, transactionId, now(), flag.charged().orElseThrow().cents()).update();
    }

    private boolean isCarriedOver(FixedCost cost, YearMonth month) {
        return carriedOver(cost.scope(), accounts.today()).stream()
                .anyMatch(m -> m.cost().id() == cost.id() && YearMonth.from(m.expected().orElseThrow()).equals(month));
    }

    private void requireMissingFlag(FixedCost cost, YearMonth month) {
        if (flagsOf(cost, context()).stream().noneMatch(f -> f.isMissing() && f.month().equals(month))) {
            throw new FixedCostException(Reason.NOT_FLAGGED);
        }
    }

    private FixedCostFlag requirePriceFlag(FixedCost cost, long transactionId) {
        return flagsOf(cost, context()).stream().filter(f -> f.isPriceChange() && f.transactionId().orElse(-1L) == transactionId)
                .findFirst().orElseThrow(() -> new FixedCostException(Reason.NOT_FLAGGED));
    }

    // ----- helpers

    private String now() {
        return Instant.now(clock).toString();
    }

    private void requireNotEnded(FixedCost cost) {
        if (cost.isEnded(accounts.today())) {
            throw new FixedCostException(Reason.ENDED);
        }
    }

    private static void requireScope(Scope scope) {
        if (scope == null) {
            throw new FixedCostException(Reason.INVALID_SCOPE);
        }
    }

    private static void requireRhythm(Rhythm rhythm) {
        if (rhythm == null) {
            throw new FixedCostException(Reason.INVALID_RHYTHM);
        }
    }

    private static String cleanName(String name) {
        String clean = name == null ? "" : name.strip();
        if (clean.isEmpty()) {
            throw new FixedCostException(Reason.NAME_REQUIRED);
        }
        if (clean.length() > AccountService.MAX_NAME_LENGTH) {
            throw new FixedCostException(Reason.NAME_TOO_LONG);
        }
        return clean;
    }

    private static String cleanCounterparty(String name) {
        String clean = name == null ? "" : name.strip();
        if (clean.isEmpty()) {
            return null;
        }
        if (clean.length() > AccountService.MAX_NAME_LENGTH) {
            throw new FixedCostException(Reason.COUNTERPARTY_TOO_LONG);
        }
        return clean;
    }

    private static void checkAmount(Money amount) {
        if (amount.cents() <= 0) {
            throw new FixedCostException(Reason.AMOUNT_NOT_POSITIVE);
        }
        if (amount.cents() > Reserving.MAX_AMOUNT_CENTS) {
            throw new FixedCostException(Reason.AMOUNT_TOO_LARGE);
        }
    }

    /** The first charge may be in the past (an existing cost is entered as it is) and at most 50 years ahead. */
    private static void checkFirstDue(LocalDate firstDue, LocalDate today) {
        if (firstDue == null) {
            throw new FixedCostException(Reason.FIRST_DUE_REQUIRED);
        }
        if (firstDue.isAfter(today.plusYears(Reserving.MAX_YEARS_AHEAD))) {
            throw new FixedCostException(Reason.FIRST_DUE_TOO_FAR);
        }
    }

    /** The account a fixed cost leaves from must exist, be in use and be of the same scope. */
    private void checkAccount(Long accountId, Scope scope) {
        if (accountId == null) {
            return;
        }
        Account account = accounts.find(accountId).orElseThrow(() -> new FixedCostException(Reason.ACCOUNT_NOT_FOUND));
        if (account.archived()) {
            throw new FixedCostException(Reason.ACCOUNT_ARCHIVED);
        }
        if (account.scope() != scope) {
            throw new FixedCostException(Reason.ACCOUNT_OUT_OF_SCOPE);
        }
    }

    /** The category of a fixed cost must exist, be in use and be of the fixed cost's scope or of both (issue #194); null is no category. */
    private void checkCategory(Long categoryId, Scope scope) {
        if (categoryId == null) {
            return;
        }
        Optional<Map.Entry<String, Boolean>> category = jdbc.sql("select scope, archived from category where id = ?").param(categoryId)
                .query((rs, row) -> Map.entry(rs.getString(1) == null ? "" : rs.getString(1), rs.getInt(2) == 1)).optional();
        if (category.isEmpty()) {
            throw new FixedCostException(Reason.CATEGORY_NOT_FOUND);
        }
        if (category.get().getValue()) {
            throw new FixedCostException(Reason.CATEGORY_ARCHIVED);
        }
        if (!category.get().getKey().isEmpty() && !category.get().getKey().equals(scope.code())) {
            throw new FixedCostException(Reason.CATEGORY_OUT_OF_SCOPE);
        }
    }

    private static FixedCost map(ResultSet rs, int row) throws SQLException {
        String accountText = rs.getString("account_id");
        String ended = rs.getString("ended_on");
        return new FixedCost(rs.getLong("id"), rs.getString("name"), Scope.parse(rs.getString("scope")),
                Money.of(rs.getLong("amount_cents"), rs.getString("currency")), Rhythm.parse(rs.getString("rhythm")),
                LocalDate.parse(rs.getString("first_due")), rs.getString("counterparty_name"), rs.getString("counterparty_iban"),
                accountText == null ? null : Long.valueOf(accountText), instant(rs.getString("paused_at")),
                ended == null ? null : LocalDate.parse(ended), Instant.parse(rs.getString("created_at")), instant(rs.getString("changed_at")),
                rs.getObject("category_id") == null ? null : rs.getLong("category_id"), rs.getInt("transfer_by_hand") == 1);
    }

    private static Instant instant(String text) {
        return text == null ? null : Instant.parse(text);
    }
}
