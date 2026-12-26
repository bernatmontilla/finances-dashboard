package finances.accounts;

import static finances.data.VisitMemory.once;

import finances.accounts.IncomeException.Reason;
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
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Income sources (issue #118, {@code docs/decisions/118-income-sources.md}): where the private income comes from. This is the only code
 * that writes the {@code income_source}, {@code income_expected} and {@code income_choice} tables, and no sync, import, restore or
 * migration touches them (hard rule 10). What was received is never stored: {@link #month} reads the booked incoming transactions of the
 * private accounts and {@link IncomeAttribution} says which source and month each counts for. Nothing here logs: names, IBANs and amounts
 * are the owner's data (hard rule 11), and a refusal names its reason only. The private-expenses (bookkeeping) account is left out of
 * every income query: a positive row there is a refund, never income (#170).
 */
@Service
public class IncomeService {

    /** The name of the built-in source of the private expenses the business paid (issue #296); the migration V30 inserts the same text. */
    public static final String BUSINESS_PAID_NAME = "Paid by the business";
    private static final String BUSINESS_PAID = "business_paid";

    private static final String COLUMNS = """
            id, name, kind, amount_cents, currency, rhythm, first_due, ended_on, counterparty_name, counterparty_iban, created_at, changed_at, builtin""";

    private final JdbcClient jdbc;
    private final Clock clock;
    private final AccountService accounts;
    private final TransactionService transactions;

    public IncomeService(JdbcClient jdbc, Clock clock, AccountService accounts, TransactionService transactions) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.accounts = accounts;
        this.transactions = transactions;
    }

    // ----- reading

    /** Every income source by name. */
    public List<IncomeSource> sources() {
        return new ArrayList<>(once(() -> jdbc.sql("select " + COLUMNS + " from income_source order by name collate nocase, id")
                .query(IncomeService::map).list(), this, "sources"));
    }

    /** Every stored expected amount, by source then month (the CSV export, issue #213). */
    public List<StoredIncomeExpected> storedExpected() {
        return jdbc.sql("select source_id, month, amount_cents, set_at from income_expected order by source_id, month")
                .query((rs, row) -> new StoredIncomeExpected(rs.getLong("source_id"), YearMonth.parse(rs.getString("month")),
                        Money.ofCents(rs.getLong("amount_cents")), Instant.parse(rs.getString("set_at"))))
                .list();
    }

    /** Every stored word about an incoming transaction, "no income of any source" included, by transaction (the CSV export, issue #213). */
    public List<StoredIncomeChoice> storedChoices() {
        return jdbc.sql("select transaction_id, source_id, month, chosen_at from income_choice order by transaction_id")
                .query((rs, row) -> new StoredIncomeChoice(rs.getLong("transaction_id"),
                        rs.getObject("source_id") == null ? null : rs.getLong("source_id"),
                        rs.getString("month") == null ? null : YearMonth.parse(rs.getString("month")),
                        Instant.parse(rs.getString("chosen_at"))))
                .list();
    }

    public Optional<IncomeSource> find(long id) {
        return jdbc.sql("select " + COLUMNS + " from income_source where id = ?").param(id).query(IncomeService::map).optional();
    }

    public IncomeSource get(long id) {
        return find(id).orElseThrow(() -> new IncomeException(Reason.NOT_FOUND));
    }

    /** The expected amount of an irregular source for a month, empty when none was entered. */
    public Optional<Money> expectedOf(long sourceId, YearMonth month) {
        return jdbc.sql("select amount_cents from income_expected where source_id = ? and month = ?").params(sourceId, month.toString())
                .query(Long.class).optional().map(Money::ofCents);
    }

    /** The calendar month of today in the application's own time zone. */
    public YearMonth thisMonth() {
        return YearMonth.from(accounts.today());
    }

    /**
     * The income of one month. One query, streamed, reads the booked incoming rows of the private accounts from the first day of the
     * month before to the last day of the month after (a payment is counted for the month it was meant for, and a hand link may name the
     * month before or after), and any row the owner chose for this month (a later delivery may move its booking date); only what is
     * attributed to {@code month} is kept.
     */
    public IncomeMonth month(YearMonth month) {
        List<IncomeSource> sources = sources();
        List<IncomeAttribution.Payer> payers = payers(sources);
        Map<Long, List<IncomeMonth.Received>> bySource = new HashMap<>();
        Set<Long> shownAccounts = new TreeSet<>();
        List<IncomeMonth.Received> other = new ArrayList<>();
        List<IncomeMonth.Received> categorised = new ArrayList<>();
        jdbc.sql("select t.id, t.account_id, a.name as account_name, t.booking_date, " + RECEIVED_CENTS + " as amount_cents, t.currency, t.counterparty_name,"
                        + " t.counterparty_iban, t.clean_counterparty, t.clean_description, c.transaction_id as chosen, c.source_id, c.month,"
                        + " " + CATEGORISED + " as categorised " + INCOMING_ROWS
                        + " and ((t.booking_date >= ? and t.booking_date <= ?)"
                        // Not "or c.month = ?": a condition on the joined table makes SQLite read every transaction there is.
                        + " or t.id in (select transaction_id from income_choice where month = ?)) order by t.booking_date, t.id")
                .params(month.minusMonths(1).atDay(1).toString(), month.plusMonths(1).atEndOfMonth().toString(), month.toString())
                .query(rs -> {
                    LocalDate booked = LocalDate.parse(rs.getString("booking_date"));
                    IncomeAttribution.Row row = attributionRow(rs, booked);
                    IncomeAttribution.Result result = IncomeAttribution.attribute(row, choice(rs), payers);
                    if (!result.month().equals(month)) {
                        return;
                    }
                    boolean derived = rs.getString("clean_description") != null;
                    IncomeMonth.Received received = new IncomeMonth.Received(row.id(), booked,
                            derived ? rs.getString("clean_counterparty") : rs.getString("counterparty_name"), rs.getLong("account_id"),
                            rs.getString("account_name"), Money.of(rs.getLong("amount_cents"), rs.getString("currency")), result.month(),
                            result.byHand());
                    if (result.isOther() && rs.getInt("categorised") == 1) {
                        // Rule 1 (issue #120): incoming money with a split or a category that counts for no source is a refund, not income. It is
                        // in no figure (so no account is added to the basis either), but it is listed (issue #244) so it can be linked to a source.
                        categorised.add(received);
                        return;
                    }
                    shownAccounts.add(received.accountId());
                    if (result.isOther()) {
                        other.add(received);
                    } else {
                        bySource.computeIfAbsent(result.sourceId(), id -> new ArrayList<>()).add(received);
                    }
                });
        sources.stream().filter(IncomeSource::builtIn).findFirst().ifPresent(source -> {
            List<IncomeMonth.Received> paid = paidByTheBusiness(month);
            if (!paid.isEmpty()) {
                bySource.put(source.id(), paid);
                paid.forEach(received -> shownAccounts.add(received.accountId()));
            }
        });
        Map<Long, List<Pause>> pauses = pausesBySource();
        List<IncomeMonth.SourceMonth> rows = new ArrayList<>();
        List<Money> expectedAll = new ArrayList<>();
        List<Money> receivedAll = new ArrayList<>();
        for (IncomeSource source : sources) {
            // A month the owner paused the source for expects nothing (issue #168); what arrives from its payer still counts for it.
            boolean paused = source.isRepeating() && pausedIn(pauses.get(source.id()), month);
            Optional<Money> expected = paused ? Optional.empty() : source.isRepeating()
                    ? source.schedule().chargeIn(month).map(date -> source.amount())
                    : expectedOf(source.id(), month);
            List<IncomeMonth.Received> received = bySource.getOrDefault(source.id(), List.of());
            Money receivedTotal = Money.sum(received.stream().map(IncomeMonth.Received::amount).toList());
            Money expectedMoney = expected.orElse(Money.zero());
            rows.add(new IncomeMonth.SourceMonth(source, expected, receivedTotal, receivedTotal.minus(expectedMoney), received, paused));
            expectedAll.add(expectedMoney);
            receivedAll.add(receivedTotal);
        }
        Money receivedFromSources = Money.sum(receivedAll);
        Money otherTotal = Money.sum(other.stream().map(IncomeMonth.Received::amount).toList());
        return new IncomeMonth(month, rows, other, categorised, Money.sum(expectedAll), receivedFromSources, otherTotal,
                receivedFromSources.plus(otherTotal), basis(shownAccounts));
    }

    /**
     * The own IBANs of scope business, compacted and upper case: an account's, or an entry of the list that no private account has (issues #296,
     * #292). A subquery for {@code ... in (...)} against {@code upper(replace(iban, ' ', ''))}.
     */
    private static final String BUSINESS_IBANS = """
            select upper(replace(b.iban, ' ', '')) from account b where b.scope = 'business' and b.iban is not null
            union
            select upper(replace(o.iban, ' ', '')) from own_iban o where o.scope = 'business'
               and upper(replace(o.iban, ' ', '')) not in (select upper(replace(x.iban, ' ', '')) from account x where x.iban is not null
                                                           and x.scope = 'private')""";

    /**
     * What the business paid to the owner in each month from {@code from} to {@code to} (issue #292, business runway, owner decision of
     * 4 Dec 2026): the booked incoming rows of the private accounts whose counterparty IBAN is an own IBAN of scope business, summed by
     * booking month. A month without such a row is not in the map. The bookkeeping account is left out (its rows are expenses the business
     * paid, not payments to the owner: #296). Throws {@link ArithmeticException} when a sum does not fit a {@code long}.
     */
    public Map<YearMonth, Long> paidFromBusiness(YearMonth from, YearMonth to) {
        Map<YearMonth, Long> months = new HashMap<>();
        jdbc.sql("""
                select t.booking_date, t.amount_cents
                from transactions t join account a on a.id = t.account_id
                where a.scope = 'private' and a.source <> 'bookkeeping' and t.status = 'booked' and t.amount_cents > 0
                  and t.no_longer_reported_at is null and t.booking_date >= ? and t.booking_date <= ?
                  and upper(replace(coalesce(t.clean_counterparty_iban, t.counterparty_iban), ' ', '')) in (""" + BUSINESS_IBANS + """
                )""")
                .params(from.atDay(1).toString(), to.atEndOfMonth().toString())
                .query(rs -> {
                    YearMonth month = YearMonth.from(LocalDate.parse(rs.getString("booking_date")));
                    months.merge(month, rs.getLong("amount_cents"), Math::addExact);
                });
        return months;
    }

    /** What a figure from the received rows rests on (hard rule 9): see {@link #basis}. */
    public Optional<FixedCostBasis> receivedBasis() {
        return basis(Set.of());
    }

    /**
     * What the business paid for the owner in a month (issue #296): the counted private expenses of the bookkeeping account booked in
     * {@code month}, each as income of the amount spent (the stored amount negated: a purchase is positive, a refund negative), minus what
     * the owner paid back to the business in that month (an outgoing row of a private account to an own business IBAN, below). A
     * transfer to an own account, a removed expense and a pending row are not in it. Only the booking month counts: the expenses carry no
     * "meant for" month. {@code SpendingService} still counts the same expenses as spending, and no income query above reads them.
     */
    private List<IncomeMonth.Received> paidByTheBusiness(YearMonth month) {
        List<IncomeMonth.Received> paid = new ArrayList<>();
        jdbc.sql("""
                select t.id, t.account_id, a.name as account_name, t.booking_date, t.amount_cents, t.currency, t.counterparty_name,
                       t.clean_counterparty, t.clean_description
                from transactions t join account a on a.id = t.account_id
                where a.source = 'bookkeeping' and t.status = 'booked' and t.is_transfer = 0 and t.no_longer_reported_at is null
                  and t.booking_date >= ? and t.booking_date <= ?
                order by t.booking_date, t.id""")
                .params(month.atDay(1).toString(), month.atEndOfMonth().toString())
                .query(rs -> {
                    boolean derived = rs.getString("clean_description") != null;
                    paid.add(new IncomeMonth.Received(rs.getLong("id"), LocalDate.parse(rs.getString("booking_date")),
                            derived ? rs.getString("clean_counterparty") : rs.getString("counterparty_name"), rs.getLong("account_id"),
                            rs.getString("account_name"), Money.of(Math.negateExact(rs.getLong("amount_cents")), rs.getString("currency")), month, false));
                });
        // What the owner paid back to the business (issue #296, owner decision of 1 Dec 2026): an outgoing booked row of a private account
        // whose counterparty IBAN is an own IBAN of scope business (an account's, or an entry of the list that no account has). It is no
        // spending (it is a transfer) and lowers the income from the business by its amount. Only the booking month counts. One the owner
        // marked "not a transfer" is spending (SpendingService reads is_transfer = 0), so it is not taken off the income as well.
        jdbc.sql("""
                select t.id, t.account_id, a.name as account_name, t.booking_date, t.amount_cents, t.currency, t.counterparty_name,
                       t.clean_counterparty, t.clean_description
                from transactions t join account a on a.id = t.account_id
                where a.scope = 'private' and a.source <> 'bookkeeping' and t.status = 'booked' and t.amount_cents < 0 and t.is_transfer = 1
                  and t.no_longer_reported_at is null and t.booking_date >= ? and t.booking_date <= ?
                  and upper(replace(coalesce(t.clean_counterparty_iban, t.counterparty_iban), ' ', '')) in (""" + BUSINESS_IBANS + """
                ) order by t.booking_date, t.id""")
                .params(month.atDay(1).toString(), month.atEndOfMonth().toString())
                .query(rs -> {
                    boolean derived = rs.getString("clean_description") != null;
                    paid.add(new IncomeMonth.Received(rs.getLong("id"), LocalDate.parse(rs.getString("booking_date")),
                            derived ? rs.getString("clean_counterparty") : rs.getString("counterparty_name"), rs.getLong("account_id"),
                            rs.getString("account_name"), Money.of(rs.getLong("amount_cents"), rs.getString("currency")), month, false));
                });
        paid.sort(java.util.Comparator.comparing(IncomeMonth.Received::booked).thenComparingLong(IncomeMonth.Received::transactionId));
        return paid;
    }

    /**
     * The one {@code from} and {@code where} of every query for income: booked incoming rows of the private accounts that are not transfers,
     * the bookkeeping account left out (a positive row there is a refund, never income, #170), and a row that is wholly linked as the repayment of
     * advances left out (issue #156: it is not income and not a refund either). A row linked for only a part of its amount (issue #518) stays: the
     * rest counts as it would without the link, and {@link #RECEIVED_CENTS} is that rest. {@link #month} and the two methods below share it, so "is
     * this row income" is answered in one place.
     */
    private static final String INCOMING_ROWS = """
            from transactions t
            join account a on a.id = t.account_id
            left join income_choice c on c.transaction_id = t.id
            where a.scope = 'private' and a.source <> 'bookkeeping' and t.status = 'booked' and t.amount_cents > 0 and t.is_transfer = 0
              and t.amount_cents > %s""".formatted(TransactionService.PAID_BACK_CENTS);

    /** What counts of an incoming row (alias {@code t}): its amount without what advance repayments took of it (issue #518). */
    private static final String RECEIVED_CENTS = "(t.amount_cents - " + TransactionService.PAID_BACK_CENTS + ")";

    /**
     * 1 when the row has a split or a category (the owner's choice, else a rule's), else 0. Package-private so that
     * {@link IncomeProposalService} asks the same question (issue #677): one rule 1, no copy.
     */
    static final String CATEGORISED = """
            case when exists (select 1 from transaction_split sp where sp.transaction_id = t.id)
                      or coalesce((select h.category_id from transaction_category h where h.transaction_id = t.id), t.rule_category_id) is not null
                 then 1 else 0 end""";

    private List<IncomeAttribution.Payer> payers(List<IncomeSource> sources) {
        List<IncomeAttribution.Payer> payers = new ArrayList<>();
        for (IncomeSource source : sources) {
            if (source.hasPayer()) {
                payers.add(new IncomeAttribution.Payer(source.id(), source.counterpartyIban(),
                        source.counterpartyIban() == null ? TransactionService.normalise(source.counterpartyName()) : "", source.schedule()));
            }
        }
        return payers;
    }

    private static IncomeAttribution.Row attributionRow(ResultSet rs, LocalDate booked) throws SQLException {
        return new IncomeAttribution.Row(rs.getLong("id"), booked, FixedCostService.compactIban(rs.getString("counterparty_iban")),
                TransactionService.normalise(rs.getString("counterparty_name")));
    }

    private static Optional<IncomeAttribution.Choice> choice(ResultSet rs) throws SQLException {
        return rs.getObject("chosen") == null ? Optional.empty()
                : Optional.of(new IncomeAttribution.Choice(rs.getObject("source_id") == null ? null : rs.getLong("source_id"),
                        rs.getString("month") == null ? null : YearMonth.parse(rs.getString("month"))));
    }

    /**
     * The ids of the incoming rows booked from {@code from} to {@code to} (both days included) that {@link IncomeAttribution} gives to an
     * income source, for any month: the same {@code where} as {@link #month} and the same attribution call, never a second rule. Rule 1
     * (issue #120): such a row is income, so category spending leaves it out whatever its category or split.
     */
    public Set<Long> countedForASource(LocalDate from, LocalDate to) {
        return incomeRows(from, to, Counts.SOURCES);
    }

    /**
     * The ids of the incoming rows booked from {@code from} to {@code to} that are income of this month's page one way or the other: the
     * ones {@link #countedForASource} names, and "other income" (counted for no source, with no split and no category). Rule 1 counts a row
     * once, so category spending leaves out all of these; the rest of the incoming rows are refunds that lower a category.
     */
    public Set<Long> countedAsIncome(LocalDate from, LocalDate to) {
        return incomeRows(from, to, Counts.SOURCES_AND_OTHER);
    }

    /**
     * The ids of the incoming rows booked from {@code from} to {@code to} (a null end is open) that the income page lists as <em>other
     * income</em>: counted for no source, with no split and no category (issue #671). The same {@code where}, the same attribution call and
     * the same categorised test as {@link #month}, so the transactions page lists exactly what the reviews call other income; a categorised
     * row that counts for no source is a refund (rule 1 of issue #120) and is not in it.
     */
    public Set<Long> otherIncomeRows(LocalDate from, LocalDate to) {
        return incomeRows(from, to, Counts.OTHER);
    }

    /**
     * The ids of the incoming rows that {@link IncomeAttribution} gives to the income source {@code sourceId}, booked from {@code from} to
     * {@code to} (a null end is open): the same {@code where} and the same attribution call as {@link #month}, so a row is the source's here
     * exactly when it is on the income page (issue #248). Whatever month it counts for, the row is listed by its booking date.
     */
    public List<Long> rowsOfSource(long sourceId, LocalDate from, LocalDate to) {
        List<IncomeAttribution.Payer> payers = payers(sources());
        List<Long> ids = new ArrayList<>();
        jdbc.sql("select t.id, t.booking_date, t.counterparty_name, t.counterparty_iban, c.transaction_id as chosen, c.source_id, c.month "
                        + INCOMING_ROWS + " and t.booking_date >= ? and t.booking_date <= ? order by t.booking_date, t.id")
                .params(from == null ? "0000-01-01" : from.toString(), to == null ? "9999-12-31" : to.toString())
                .query(rs -> {
                    IncomeAttribution.Result result = IncomeAttribution.attribute(attributionRow(rs, LocalDate.parse(rs.getString("booking_date"))),
                            choice(rs), payers);
                    if (result.sourceId() != null && result.sourceId() == sourceId) {
                        ids.add(rs.getLong("id"));
                    }
                });
        return ids;
    }

    /** Which of the income rows {@link #incomeRows} keeps: those counted for a source, those that are other income, or both. */
    private enum Counts {
        SOURCES,
        OTHER,
        SOURCES_AND_OTHER
    }

    private Set<Long> incomeRows(LocalDate from, LocalDate to, Counts counts) {
        return new HashSet<>(once(() -> readIncomeRows(from, to, counts), this, "incomeRows", from, to, counts));
    }

    private Set<Long> readIncomeRows(LocalDate from, LocalDate to, Counts counts) {
        List<IncomeAttribution.Payer> payers = payers(sources());
        Set<Long> ids = new HashSet<>();
        jdbc.sql("select t.id, t.booking_date, t.counterparty_name, t.counterparty_iban, c.transaction_id as chosen, c.source_id, c.month,"
                        + " " + CATEGORISED + " as categorised " + INCOMING_ROWS + " and t.booking_date >= ? and t.booking_date <= ?")
                .params(from == null ? "0000-01-01" : from.toString(), to == null ? "9999-12-31" : to.toString())
                .query(rs -> {
                    IncomeAttribution.Result result = IncomeAttribution.attribute(attributionRow(rs, LocalDate.parse(rs.getString("booking_date"))),
                            choice(rs), payers);
                    boolean other = result.isOther() && rs.getInt("categorised") == 0;
                    boolean source = !result.isOther();
                    if (counts == Counts.SOURCES ? source : counts == Counts.OTHER ? other : source || other) {
                        ids.add(rs.getLong("id"));
                    }
                });
        return ids;
    }

    /**
     * What the received figures rest on (hard rule 9): the private accounts in use and the accounts of the rows shown (an archived one
     * may hold some), and the oldest of their latest deliveries; empty when there is no such account; the oldest is empty when one of
     * them never had a delivery.
     */
    private Optional<FixedCostBasis> basis(Set<Long> shownAccounts) {
        TreeSet<Long> involved = new TreeSet<>(shownAccounts);
        accounts.list(false).stream().filter(s -> s.account().scope() == Scope.PRIVATE).forEach(s -> involved.add(s.account().id()));
        // The received figure of the built-in source rests on the private-expenses source too (hard rule 9).
        if (sources().stream().anyMatch(IncomeSource::builtIn)) {
            accounts.bookkeepingAccount().ifPresent(account -> involved.add(account.id()));
        }
        if (involved.isEmpty()) {
            return Optional.empty();
        }
        return FixedCostBasis.of(involved, transactions.accountsThatDeliver(), transactions.lastDelivered());
    }

    // ----- sources: add, edit, remove

    /**
     * Adds a source. A repeating one needs an amount, a rhythm and a first expected date (which may be in the past, at most 50 years ahead);
     * an irregular one takes none of them, nor an end date.
     */
    @Transactional
    public IncomeSource create(String name, IncomeKind kind, Money amount, Rhythm rhythm, LocalDate firstDue, LocalDate endedOn,
            String payerName, String payerIban) {
        return create(name, kind, amount, rhythm, firstDue, endedOn, payerName, payerIban, null, null);
    }

    /**
     * Adds a source and, for an irregular one (issue #530, confirming a proposal), the amount expected in {@code expectedMonth}, in one
     * transaction: both are stored or neither. A null {@code expected} adds no amount; one for a repeating source is refused.
     */
    @Transactional
    public IncomeSource create(String name, IncomeKind kind, Money amount, Rhythm rhythm, LocalDate firstDue, LocalDate endedOn,
            String payerName, String payerIban, YearMonth expectedMonth, Money expected) {
        Valid valid = validate(name, kind, amount, rhythm, firstDue, endedOn, payerName, payerIban, null);
        if (expected != null) {
            if (kind != IncomeKind.IRREGULAR) {
                throw new IncomeException(Reason.EXPECTED_IRREGULAR_ONLY);
            }
            if (expectedMonth == null) {
                throw new IncomeException(Reason.MONTH_INVALID);
            }
            checkAmount(expected);
        }
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("""
                insert into income_source (name, kind, amount_cents, rhythm, first_due, ended_on, counterparty_name, counterparty_iban,
                    created_at, currency)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(valid.name(), kind.code(), cents(amount), code(rhythm), text(firstDue), text(endedOn), valid.payerName(), valid.payerIban(),
                        now(), Regional.currency())
                .update(key);
        long id = key.getKey().longValue();
        if (expected != null) {
            jdbc.sql("insert into income_expected (source_id, month, amount_cents, set_at) values (?, ?, ?, ?)")
                    .params(id, expectedMonth.toString(), expected.cents(), now()).update();
        }
        return get(id);
    }

    /**
     * Makes sure the built-in source "Paid by the business" exists (issue #296); does nothing when it does. The private-expenses service
     * calls it when an expense is stored, and the migration V30 adds it for an installation that already holds some. A source made again
     * takes the name the owner last chose for it (issue #623, {@code business_paid_name}), else {@link #BUSINESS_PAID_NAME} in the installation's language.
     */
    @Transactional
    public void ensureBusinessPaidSource() {
        jdbc.sql("""
                insert into income_source (name, kind, builtin, created_at, currency)
                select ifnull((select name from business_paid_name where id = 1), ?), 'irregular', ?, ?, ?
                where not exists (select 1 from income_source where builtin = ?)""")
                .params(Regional.language().text("builtin.income.businessPaid"), BUSINESS_PAID, now(), Regional.currency(), BUSINESS_PAID).update();
    }

    /** Changes a source. Its kind never changes: remove it and add another. Expected amounts and the owner's choices stay. */
    @Transactional
    public IncomeSource update(long id, String name, IncomeKind kind, Money amount, Rhythm rhythm, LocalDate firstDue, LocalDate endedOn,
            String payerName, String payerIban) {
        IncomeSource current = get(id);
        if (current.builtIn()) {
            throw new IncomeException(Reason.BUILT_IN);
        }
        if (kind != current.kind()) {
            throw new IncomeException(Reason.KIND_FIXED);
        }
        Valid valid = validate(name, kind, amount, rhythm, firstDue, endedOn, payerName, payerIban, id);
        jdbc.sql("""
                update income_source set name = ?, amount_cents = ?, rhythm = ?, first_due = ?, ended_on = ?, counterparty_name = ?,
                    counterparty_iban = ?, changed_at = ? where id = ?""")
                .params(valid.name(), cents(amount), code(rhythm), text(firstDue), text(endedOn), valid.payerName(), valid.payerIban(), now(), id)
                .update();
        return get(id);
    }

    /**
     * The one thing that can be changed of the built-in source is its name (issue #300, as #174 does for the private-expenses account); the chosen name is also kept in
     * {@code business_paid_name} for a source made again (issue #623). Nothing
     * else is written: the expected amounts, {@code created_at} and the built-in marker stay, and the source is found by that marker, never by its name.
     *
     * @throws IncomeException {@code NOT_FOUND}, {@code NOT_BUILT_IN} for an ordinary source (it is edited with {@code update}),
     *         {@code NAME_REQUIRED}, {@code NAME_TOO_LONG}
     */
    @Transactional
    public IncomeSource renameBuiltIn(long id, String name) {
        IncomeSource current = find(id).orElseThrow(() -> new IncomeException(Reason.NOT_FOUND));
        if (!current.builtIn()) {
            throw new IncomeException(Reason.NOT_BUILT_IN);
        }
        String clean = cleanName(name);
        String changedAt = now();
        jdbc.sql("update income_source set name = ?, changed_at = ? where id = ? and builtin is not null").params(clean, changedAt, id).update();
        jdbc.sql("""
                insert into business_paid_name (id, name, changed_at) values (1, ?, ?)
                on conflict (id) do update set name = excluded.name, changed_at = excluded.changed_at""").params(clean, changedAt).update();
        return get(id);
    }

    /**
     * Removes a source with its expected amounts and the choices that named it; its rows are other income, or another source's. The
     * built-in source is refused while the private-expenses account holds any transaction (issue #296): it would still have to exist.
     */
    @Transactional
    public void remove(long id) {
        IncomeSource source = get(id);
        if (source.builtIn() && accounts.bookkeepingAccount().map(account -> transactions.storedCount(account.id()) > 0).orElse(false)) {
            throw new IncomeException(Reason.HAS_EXPENSES);
        }
        jdbc.sql("delete from income_source where id = ?").param(id).update();
    }

    // ----- pausing a repeating source (issue #168)

    /**
     * One stretch of months in which a source expects nothing: from {@code from} up to, not including, {@code until}; {@code until} is null while
     * the source is still paused.
     */
    public record Pause(long id, long sourceId, YearMonth from, YearMonth until, Instant createdAt) {

        /** Whether the source expects nothing in {@code month}. */
        public boolean covers(YearMonth month) {
            return !month.isBefore(from) && (until == null || month.isBefore(until));
        }
    }

    private static boolean pausedIn(List<Pause> pauses, YearMonth month) {
        return pauses != null && pauses.stream().anyMatch(pause -> pause.covers(month));
    }

    private Map<Long, List<Pause>> pausesBySource() {
        Map<Long, List<Pause>> bySource = new HashMap<>();
        for (Pause pause : pauses()) {
            bySource.computeIfAbsent(pause.sourceId(), id -> new ArrayList<>()).add(pause);
        }
        return bySource;
    }

    /** Every pause, by source then month (the data export, and what {@link #month} reads). */
    public List<Pause> pauses() {
        return jdbc.sql("select id, source_id, from_month, until_month, created_at from income_pause order by source_id, from_month")
                .query((rs, row) -> new Pause(rs.getLong("id"), rs.getLong("source_id"), YearMonth.parse(rs.getString("from_month")),
                        rs.getString("until_month") == null ? null : YearMonth.parse(rs.getString("until_month")),
                        Instant.parse(rs.getString("created_at"))))
                .list();
    }

    /** Whether the source is paused now: it has an open pause. */
    public boolean isPaused(long sourceId) {
        return jdbc.sql("select count(*) from income_pause where source_id = ? and until_month is null").param(sourceId).query(Long.class).single() > 0;
    }

    /**
     * Pauses a repeating source from this month on: it expects nothing in this month and the months after, until it is resumed. Its payer, its
     * schedule and what it received stay, and earlier months keep what they expected. Refused for the built-in source, for an irregular one and
     * for one that is already paused.
     */
    @Transactional
    public void pause(long sourceId) {
        IncomeSource source = get(sourceId);
        if (source.builtIn()) {
            throw new IncomeException(Reason.BUILT_IN);
        }
        if (!source.isRepeating()) {
            throw new IncomeException(Reason.NOT_REPEATING);
        }
        if (isPaused(sourceId)) {
            throw new IncomeException(Reason.ALREADY_PAUSED);
        }
        jdbc.sql("insert into income_pause (source_id, from_month, until_month, created_at) values (?, ?, null, ?)")
                .params(sourceId, thisMonth().toString(), now()).update();
    }

    /**
     * Resumes a paused source: it expects again from this month on. The months it was paused in stay without an expectation. A pause that
     * began in this very month leaves no trace.
     */
    @Transactional
    public void resume(long sourceId) {
        get(sourceId);
        YearMonth now = thisMonth();
        int closed = jdbc.sql("update income_pause set until_month = ? where source_id = ? and until_month is null and from_month < ?")
                .params(now.toString(), sourceId, now.toString()).update();
        if (closed == 0 && jdbc.sql("delete from income_pause where source_id = ? and until_month is null and from_month >= ?")
                .params(sourceId, now.toString()).update() == 0) {
            throw new IncomeException(Reason.NOT_PAUSED);
        }
    }

    // ----- expected amounts of an irregular source

    /** Sets the expected amount of an irregular source for a month; null removes it. Zero or less is refused. */
    @Transactional
    public void setExpected(long sourceId, YearMonth month, Money amount) {
        IncomeSource source = get(sourceId);
        if (source.isRepeating()) {
            throw new IncomeException(Reason.NOT_IRREGULAR);
        }
        if (month == null) {
            throw new IncomeException(Reason.MONTH_INVALID);
        }
        if (amount == null) {
            jdbc.sql("delete from income_expected where source_id = ? and month = ?").params(sourceId, month.toString()).update();
            return;
        }
        checkAmount(amount);
        jdbc.sql("insert or replace into income_expected (source_id, month, amount_cents, set_at) values (?, ?, ?, ?)")
                .params(sourceId, month.toString(), amount.cents(), now()).update();
    }

    // ----- the owner's choices about a transaction

    /**
     * Counts a booked incoming transaction of a private account for a source in a month (its booking month, the one before or the one
     * after). A source that has no payer yet and whose transaction's payer matches no other source (by IBAN, or by name for a source without an IBAN) takes that payer (the IBAN, else the
     * name as delivered), so the next payment of the same payer counts for it without a hand action.
     */
    @Transactional
    public void link(long transactionId, long sourceId, YearMonth month) {
        IncomeSource source = get(sourceId);
        if (source.builtIn()) {
            throw new IncomeException(Reason.BUILT_IN);
        }
        Candidate row = candidate(transactionId);
        refuseRepayment(transactionId);
        if (month == null) {
            throw new IncomeException(Reason.MONTH_INVALID);
        }
        long gap = Math.abs(YearMonth.from(row.booked()).until(month, java.time.temporal.ChronoUnit.MONTHS));
        if (gap > 1) {
            throw new IncomeException(Reason.MONTH_OUT_OF_RANGE);
        }
        jdbc.sql("insert or replace into income_choice (transaction_id, source_id, month, chosen_at) values (?, ?, ?, ?)")
                .params(transactionId, sourceId, month.toString(), now()).update();
        if (!source.hasPayer()) {
            adoptPayer(source, row);
        }
    }

    /** Says a booked incoming transaction is no income of any source, whatever its payer. */
    @Transactional
    public void unlink(long transactionId) {
        candidate(transactionId);
        refuseRepayment(transactionId);
        jdbc.sql("insert or replace into income_choice (transaction_id, source_id, month, chosen_at) values (?, null, null, ?)")
                .params(transactionId, now()).update();
    }

    /** Takes the owner's choice about a transaction away, so the payer decides again. */
    @Transactional
    public void decide(long transactionId) {
        if (jdbc.sql("delete from income_choice where transaction_id = ?").param(transactionId).update() == 0) {
            throw new IncomeException(Reason.NO_CHOICE);
        }
    }

    private record Candidate(LocalDate booked, String iban, String name) {
    }

    /** Only a booked incoming row of a private account (not the bookkeeping one) that is not a transfer can be chosen: a pending row can vanish. */
    private Candidate candidate(long transactionId) {
        return jdbc.sql("""
                select t.booking_date, t.counterparty_iban, t.counterparty_name from transactions t join account a on a.id = t.account_id
                where t.id = ? and a.scope = 'private' and a.source <> 'bookkeeping' and t.status = 'booked' and t.amount_cents > 0 and t.is_transfer = 0""")
                .param(transactionId)
                .query((rs, n) -> new Candidate(LocalDate.parse(rs.getString("booking_date")),
                        FixedCostService.compactIban(rs.getString("counterparty_iban")), rs.getString("counterparty_name")))
                .optional().orElseThrow(() -> new IncomeException(Reason.NOT_INCOME));
    }

    /** A row linked as the repayment of an advance (issue #156) is no income: the owner unlinks it from the advance first. */
    private void refuseRepayment(long transactionId) {
        if (jdbc.sql("select count(*) from advance_settlement where transaction_id = ?").param(transactionId).query(Long.class).single() > 0) {
            throw new IncomeException(Reason.REPAYMENT);
        }
    }

    /** Attribution would already give this row to another source (by IBAN, or by name for a source without an IBAN). */
    private boolean countsForAnotherSource(IncomeSource source, Candidate row) {
        List<IncomeAttribution.Payer> payers = new ArrayList<>();
        for (IncomeSource other : sources()) {
            if (other.id() != source.id() && other.hasPayer()) {
                payers.add(new IncomeAttribution.Payer(other.id(), other.counterpartyIban(),
                        other.counterpartyIban() == null ? TransactionService.normalise(other.counterpartyName()) : "", other.schedule()));
            }
        }
        String name = row.name() == null ? "" : TransactionService.normalise(row.name());
        return IncomeAttribution.payerOf(new IncomeAttribution.Row(0, row.booked(), row.iban(), name), payers).isPresent();
    }

    private void adoptPayer(IncomeSource source, Candidate row) {
        if (countsForAnotherSource(source, row)) {
            return;
        }
        String iban = row.iban() == null || !AccountService.isValidIban(row.iban()) ? null : row.iban();
        String name = row.name() == null || row.name().isBlank() ? null : row.name().strip();
        if (iban != null) {
            if (payerTaken(iban, "", source.id())) {
                return;
            }
            jdbc.sql("update income_source set counterparty_iban = ?, changed_at = ? where id = ?").params(iban, now(), source.id()).update();
        } else if (name != null && name.length() <= AccountService.MAX_NAME_LENGTH) {
            if (payerTaken(null, TransactionService.normalise(name), source.id())) {
                return;
            }
            jdbc.sql("update income_source set counterparty_name = ?, changed_at = ? where id = ?").params(name, now(), source.id()).update();
        }
    }

    // ----- payer and validation

    /** A source with this payer exists already (other than {@code except}): the IBAN, or, with no IBAN, the normalised name. */
    private boolean payerTaken(String iban, String normalisedName, Long except) {
        for (IncomeSource other : sources()) {
            if (except != null && other.id() == except) {
                continue;
            }
            if (iban != null) {
                if (iban.equals(other.counterpartyIban())) {
                    return true;
                }
            } else if (!normalisedName.isEmpty() && other.counterpartyIban() == null
                    && normalisedName.equals(TransactionService.normalise(other.counterpartyName()))) {
                return true;
            }
        }
        return false;
    }

    /** The name of a source: trimmed, not empty, at most {@code AccountService.MAX_NAME_LENGTH} characters (one rule for every way to name one). */
    private static String cleanName(String name) {
        String clean = name == null ? "" : name.strip();
        if (clean.isEmpty()) {
            throw new IncomeException(Reason.NAME_REQUIRED);
        }
        if (clean.length() > AccountService.MAX_NAME_LENGTH) {
            throw new IncomeException(Reason.NAME_TOO_LONG);
        }
        return clean;
    }

    private record Valid(String name, String payerName, String payerIban) {
    }

    private Valid validate(String name, IncomeKind kind, Money amount, Rhythm rhythm, LocalDate firstDue, LocalDate endedOn, String payerName,
            String payerIban, Long except) {
        String cleanName = cleanName(name);
        if (kind == null) {
            throw new IncomeException(Reason.INVALID_KIND);
        }
        if (kind == IncomeKind.REPEATING) {
            if (amount == null) {
                throw new IncomeException(Reason.AMOUNT_REQUIRED);
            }
            checkAmount(amount);
            if (rhythm == null) {
                throw new IncomeException(Reason.INVALID_RHYTHM);
            }
            if (firstDue == null) {
                throw new IncomeException(Reason.FIRST_DUE_REQUIRED);
            }
            if (firstDue.isAfter(accounts.today().plusYears(Reserving.MAX_YEARS_AHEAD))) {
                throw new IncomeException(Reason.FIRST_DUE_TOO_FAR);
            }
            if (endedOn != null && endedOn.isBefore(firstDue)) {
                throw new IncomeException(Reason.END_BEFORE_FIRST_DUE);
            }
        } else if (amount != null || rhythm != null || firstDue != null || endedOn != null) {
            throw new IncomeException(Reason.REPEATING_ONLY_FIELDS);
        }
        String cleanPayer = payerName == null ? "" : payerName.strip();
        if (cleanPayer.length() > AccountService.MAX_NAME_LENGTH) {
            throw new IncomeException(Reason.PAYER_TOO_LONG);
        }
        String storedName = cleanPayer.isEmpty() ? null : cleanPayer;
        String storedIban = AccountService.cleanIban(payerIban);
        if (storedIban != null ? payerTaken(storedIban, "", except)
                : storedName != null && payerTaken(null, TransactionService.normalise(storedName), except)) {
            throw new IncomeException(Reason.PAYER_TAKEN);
        }
        return new Valid(cleanName, storedName, storedIban);
    }

    private static void checkAmount(Money amount) {
        if (amount.cents() <= 0) {
            throw new IncomeException(Reason.AMOUNT_NOT_POSITIVE);
        }
        if (amount.cents() > Reserving.MAX_AMOUNT_CENTS) {
            throw new IncomeException(Reason.AMOUNT_TOO_LARGE);
        }
    }

    // ----- helpers

    private String now() {
        return Instant.now(clock).toString();
    }

    private static Long cents(Money amount) {
        return amount == null ? null : amount.cents();
    }

    private static String code(Rhythm rhythm) {
        return rhythm == null ? null : rhythm.code();
    }

    private static String text(LocalDate date) {
        return date == null ? null : date.toString();
    }

    private static IncomeSource map(ResultSet rs, int row) throws SQLException {
        String rhythm = rs.getString("rhythm");
        String firstDue = rs.getString("first_due");
        String endedOn = rs.getString("ended_on");
        long cents = rs.getLong("amount_cents");
        boolean noAmount = rs.wasNull();
        String changed = rs.getString("changed_at");
        return new IncomeSource(rs.getLong("id"), rs.getString("name"), IncomeKind.parse(rs.getString("kind")),
                noAmount ? null : Money.of(cents, rs.getString("currency")), rhythm == null ? null : Rhythm.parse(rhythm),
                firstDue == null ? null : LocalDate.parse(firstDue), endedOn == null ? null : LocalDate.parse(endedOn),
                rs.getString("counterparty_name"), rs.getString("counterparty_iban"), Instant.parse(rs.getString("created_at")),
                changed == null ? null : Instant.parse(changed), rs.getString("builtin") != null);
    }
}
