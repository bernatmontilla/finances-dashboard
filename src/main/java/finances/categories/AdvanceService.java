package finances.categories;

import static finances.categories.AdvanceException.Reason;

import finances.accounts.FixedCostService;
import finances.accounts.TransactionService;
import finances.accounts.TransferService;
import finances.money.AmountFormatException;
import finances.money.Money;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Money advanced for someone else (issue #156, {@code docs/decisions/156-advances.md}): the list of open advances, and linking an incoming
 * transaction to the advances it pays back. An advance is a part of a split that the owner marked as advanced for a person; only
 * {@link CategoryService} writes those. The only table written here is {@code advance_settlement}, and only by the owner's own action: no
 * delivery, sync, import, restore or migration writes it (hard rule 10).
 *
 * <p>What is still open of an advance is worked out when read: its size minus the repayments whose incoming row is still booked, not a transfer
 * and still reported. An advance is listed and counted only while its own transaction is booked, not a transfer and still reported. So a row that
 * later becomes a transfer changes the figures without anything being deleted. A repayment is always the whole incoming row: the amounts linked
 * add up exactly to the incoming amount. Nothing here logs a name, an amount or a counterparty (hard rule 11); a refusal names its reason only.
 */
@Service
public class AdvanceService {

    private static final Logger LOG = LoggerFactory.getLogger(AdvanceService.class);

    private static final String ADVANCES = """
            select a.id, a.transaction_id, a.position, a.amount_cents, a.person, a.note, t.booking_date,
                   case when t.clean_description is not null then t.clean_counterparty else t.counterparty_name end as counterparty,
                   (t.status = 'booked' and t.is_transfer = 0 and t.no_longer_reported_at is null) as counted,
                   w.category_id as wo_category, (select c.name from category c where c.id = w.category_id) as wo_category_name,
                   w.amount_cents as wo_cents, w.written_off_at as wo_at
            from split_advance a join transactions t on t.id = a.transaction_id left join advance_write_off w on w.advance_id = a.id
            """;

    private final JdbcClient jdbc;
    private final Clock clock;
    private final TransactionTemplate inTransaction;

    @Autowired
    public AdvanceService(JdbcClient jdbc, Clock clock, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.inTransaction = new TransactionTemplate(transactions);
    }

    /** One row of the repayment form as typed: the advance's id and the amount (a size, no sign). A row with no amount is ignored. */
    public record Entry(String advance, String amount) {

        public Entry {
            advance = advance == null ? "" : advance.strip();
            amount = amount == null ? "" : amount.strip();
        }
    }

    /** What one incoming row pays back of one advance, for the page of that row. */
    public record Link(long advanceId, String person, String note, long advanceTransactionId, LocalDate advanceBooked, String counterparty,
            long amountCents) {

        public boolean hasNote() {
            return note != null;
        }
    }

    // ----- the list

    /** Every advance that counts, oldest first (booking date, then transaction, then position), with what is open of it. */
    public List<Advance> advances() {
        return load(" where (t.status = 'booked' and t.is_transfer = 0 and t.no_longer_reported_at is null)", Map.of(), -1);
    }

    /** The advances something is still owed on, oldest first. */
    public List<Advance> open() {
        return advances().stream().filter(Advance::hasOpenRest).toList();
    }

    /** The advances that were paid back in full (and not written off), oldest first. */
    public List<Advance> repaid() {
        return advances().stream().filter(a -> !a.hasOpenRest() && !a.isWrittenOff()).toList();
    }

    /** The advances the owner wrote off, oldest first (issue #517). */
    public List<Advance> writtenOff() {
        return advances().stream().filter(Advance::isWrittenOff).toList();
    }

    /** What is owed in all, in cents: the sum of the open rests of the advances that count. */
    public long totalOwedCents() {
        return totalOwed(advances());
    }

    /** The sum of the open rests of these advances, in cents: the one place that adds them up, for the page too. */
    public static long totalOwed(List<Advance> advances) {
        long total = 0;
        for (Advance advance : advances) {
            total = Math.addExact(total, advance.owedCents());
        }
        return total;
    }

    /** What one person still owes: the sum of the open rests of their advances and how many advances that is (issue #520). */
    public record PersonTotal(String person, long openCents, int advances) {
    }

    /**
     * The open total per person, the largest first (equal totals: whose advance is the oldest first): the one place that adds the open rests per person, so the figures here always add up
     * to {@link #totalOwed}. A name is the same person when it reads the same ignoring case and the spaces around it; the spelling of the oldest
     * advance is the one shown. An advance with nothing open is not counted.
     */
    public static List<PersonTotal> totalsPerPerson(List<Advance> advances) {
        Map<String, String> shown = new java.util.LinkedHashMap<>();
        Map<String, Long> owed = new HashMap<>();
        Map<String, Integer> counts = new HashMap<>();
        for (Advance advance : advances) {
            if (!advance.hasOpenRest()) {
                continue;
            }
            String key = advance.person().strip().toLowerCase(java.util.Locale.ROOT);
            shown.putIfAbsent(key, advance.person().strip());
            owed.merge(key, advance.openCents(), Math::addExact);
            counts.merge(key, 1, Integer::sum);
        }
        List<PersonTotal> totals = new ArrayList<>();
        shown.forEach((key, name) -> totals.add(new PersonTotal(name, owed.get(key), counts.get(key))));
        totals.sort(java.util.Comparator.comparingLong(PersonTotal::openCents).reversed()); // stable: equal totals keep the oldest advance first
        return List.copyOf(totals);
    }

    /** The advances of one transaction in the order of the split, also when it no longer counts (it is a transfer now). */
    public List<Advance> ofTransaction(long transactionId) {
        return load(" where a.transaction_id = :tx", Map.of("tx", transactionId), -1);
    }

    /**
     * The advances the form of {@code incomingTransaction} offers: those that count and have something open, the open rest worked out without
     * what this same row already pays back (saving again replaces it). Oldest first.
     */
    public List<Advance> openFor(long incomingTransaction) {
        return load(" where (t.status = 'booked' and t.is_transfer = 0 and t.no_longer_reported_at is null)", Map.of(), incomingTransaction).stream()
                .filter(Advance::hasOpenRest).toList();
    }

    /** What an incoming row pays back, oldest advance first; empty when it is linked to nothing. */
    public List<Link> linksOf(long incomingTransaction) {
        return jdbc.sql("""
                        select s.advance_id, s.amount_cents, a.person, a.note, a.transaction_id, t.booking_date,
                               case when t.clean_description is not null then t.clean_counterparty else t.counterparty_name end as counterparty
                        from advance_settlement s join split_advance a on a.id = s.advance_id join transactions t on t.id = a.transaction_id
                        where s.transaction_id = ? order by t.booking_date, a.transaction_id, a.position
                        """)
                .param(incomingTransaction)
                .query((rs, row) -> new Link(rs.getLong("advance_id"), rs.getString("person"), rs.getString("note"), rs.getLong("transaction_id"),
                        LocalDate.parse(rs.getString("booking_date")), rs.getString("counterparty"), rs.getLong("amount_cents")))
                .list();
    }

    /**
     * The advances matching {@code where} (it may name the alias {@code t} for the transaction and {@code a} for the advance), with their
     * settlements. {@code ignoring} is a transaction whose settlements do not lower the open rest (the row being linked again), or -1.
     */
    private List<Advance> load(String where, Map<String, Object> params, long ignoring) {
        record Head(long id, long transactionId, int position, long size, String person, String note, LocalDate booked, String counterparty, boolean counted,
                Advance.WriteOff writeOff) {
        }
        List<Head> heads = jdbc.sql(ADVANCES + where + " order by t.booking_date, a.transaction_id, a.position")
                .params(params)
                .query((rs, row) -> new Head(rs.getLong("id"), rs.getLong("transaction_id"), rs.getInt("position"), Math.abs(rs.getLong("amount_cents")),
                        rs.getString("person"), rs.getString("note"), LocalDate.parse(rs.getString("booking_date")), rs.getString("counterparty"),
                        rs.getInt("counted") == 1, writeOff(rs)))
                .list();
        if (heads.isEmpty()) {
            return List.of();
        }
        Map<Long, List<Advance.Settlement>> settlements = new HashMap<>();
        Map<Long, Long> repaid = new HashMap<>();
        Set<Long> ids = new HashSet<>();
        heads.forEach(head -> ids.add(head.id()));
        jdbc.sql("""
                        select s.advance_id, s.transaction_id, r.booking_date, s.amount_cents,
                               (r.status = 'booked' and r.is_transfer = 0 and r.no_longer_reported_at is null) as counts
                        from advance_settlement s join transactions r on r.id = s.transaction_id
                        where s.advance_id in (:ids) order by r.booking_date, s.transaction_id
                        """)
                .param("ids", ids)
                .query((RowCallbackHandler) rs -> {
                    long advance = rs.getLong("advance_id");
                    long transaction = rs.getLong("transaction_id");
                    boolean counts = rs.getInt("counts") == 1;
                    long cents = rs.getLong("amount_cents");
                    settlements.computeIfAbsent(advance, k -> new ArrayList<>())
                            .add(new Advance.Settlement(transaction, LocalDate.parse(rs.getString("booking_date")), cents, counts));
                    if (counts && transaction != ignoring) {
                        repaid.merge(advance, cents, Math::addExact);
                    }
                });
        List<Advance> advances = new ArrayList<>();
        for (Head head : heads) {
            // A repayment that counted twice (its row was a transfer for a while) can add up to more than the advance: the rest is never below 0.
            long open = Math.max(0, head.size() - repaid.getOrDefault(head.id(), 0L));
            advances.add(new Advance(head.id(), head.transactionId(), head.position(), head.booked(), head.person(), head.note(), head.counterparty(),
                    head.size(), open, head.counted(), settlements.getOrDefault(head.id(), List.of()), head.writeOff()));
        }
        return List.copyOf(advances);
    }

    /** One open advance by its id, or empty when it is not open (any more): it is not listed, or nothing is owed on it. */
    public Optional<Advance> openAdvance(long advanceId) {
        return open().stream().filter(a -> a.id() == advanceId).findFirst();
    }

    /** An incoming row the owner may pick as the money that paid an advance back (issue #519). */
    public record Candidate(long transactionId, LocalDate booked, String counterparty, String description, long amountCents) {

        public boolean hasCounterparty() {
            return counterparty != null && !counterparty.isBlank();
        }
    }

    /** How many candidates the page of an advance lists at most: the newest ones. */
    static final int CANDIDATE_LIMIT = 100;

    /**
     * The incoming rows that can pay this advance back, newest first: booked on or after the day the advance was paid, and able to be a repayment
     * by every rule of {@link #link} (booked, not a transfer, a private account that is not the bookkeeping one, not from an own IBAN, no split,
     * no income link) and not linked to any advance yet (a linked row is edited on its own page). Empty when the advance is not open.
     */
    public List<Candidate> candidatesFor(long advanceId) {
        Optional<Advance> advance = openAdvance(advanceId);
        if (advance.isEmpty()) {
            return List.of();
        }
        Set<String> own = TransferService.ownIbans(jdbc);
        List<Candidate> found = new ArrayList<>();
        jdbc.sql("""
                        select t.id, t.booking_date, t.amount_cents, coalesce(t.clean_counterparty_iban, t.counterparty_iban) as iban,
                               case when t.clean_description is not null then t.clean_counterparty else t.counterparty_name end as counterparty,
                               case when t.clean_description is not null then t.clean_description else t.description end as description
                        from transactions t join account a on a.id = t.account_id
                        where t.amount_cents > 0 and t.status = 'booked' and t.is_transfer = 0 and t.no_longer_reported_at is null
                          and a.scope = 'private' and a.source <> 'bookkeeping' and t.booking_date >= ?
                          and not exists (select 1 from transaction_split sp where sp.transaction_id = t.id)
                          and not exists (select 1 from income_choice c where c.transaction_id = t.id)
                          and not exists (select 1 from advance_settlement s where s.transaction_id = t.id)
                        order by t.booking_date desc, t.id desc
                        """)
                .param(advance.get().booked().toString())
                .query((RowCallbackHandler) rs -> {
                    if (found.size() >= CANDIDATE_LIMIT) {
                        return;
                    }
                    String iban = FixedCostService.compactIban(rs.getString("iban"));
                    if (iban != null && !iban.isEmpty() && own.contains(iban)) {
                        return;
                    }
                    String description = rs.getString("description");
                    found.add(new Candidate(rs.getLong("id"), LocalDate.parse(rs.getString("booking_date")), rs.getString("counterparty"),
                            description == null ? "" : description, rs.getLong("amount_cents")));
                });
        return List.copyOf(found);
    }

    private static Advance.WriteOff writeOff(java.sql.ResultSet rs) throws java.sql.SQLException {
        long category = rs.getLong("wo_category");
        if (rs.wasNull()) {
            return null;
        }
        return new Advance.WriteOff(category, rs.getString("wo_category_name"), rs.getLong("wo_cents"), Instant.parse(rs.getString("wo_at")));
    }

    // ----- writing off (issue #517)

    /**
     * Writes off what is still open of an advance: it is owed no more, and that rest counts as spending in the booking month of the advance, in the
     * category chosen ({@link SpendingService}). Only an open advance can be written off, and only into a category that is not archived and can be used
     * for private spending. The amount is the open rest now and is stored: a repayment can no longer be linked to it, so it stays what the owner wrote
     * off. Refused with nothing changed otherwise. Logs no name, no amount and no category.
     */
    public synchronized void writeOff(long advanceId, long categoryId) {
        Advance advance = openAdvance(advanceId).orElseThrow(() -> new AdvanceException(Reason.UNKNOWN_ADVANCE));
        Boolean usable = jdbc.sql("select archived = 0 and (scope is null or scope = 'private') from category where id = ?").param(categoryId)
                .query(Boolean.class).optional().orElse(false);
        if (!usable) {
            throw new AdvanceException(Reason.CATEGORY_INVALID);
        }
        String now = Instant.now(clock).toString();
        inTransaction.executeWithoutResult(status -> jdbc
                .sql("insert into advance_write_off (advance_id, category_id, amount_cents, written_off_at) values (?, ?, ?, ?)")
                .params(advanceId, categoryId, advance.openCents(), now).update());
        LOG.info("Wrote off an advance");
    }

    /** Takes a write-off back: the advance is owed again for its open rest. Nothing happens when it was not written off. */
    public synchronized void undoWriteOff(long advanceId) {
        int removed = inTransaction.execute(status -> jdbc.sql("delete from advance_write_off where advance_id = ?").param(advanceId).update());
        if (removed > 0) {
            LOG.info("Took back a write-off of an advance");
        }
    }

    // ----- linking a repayment

    /** What an incoming transaction is as far as repayments go: its amount in cents, or why it cannot be one. */
    private long incomingAmount(long transactionId) {
        record Row(long amount, String status, int transfer, String scope, String source, String iban) {
        }
        Row row = jdbc.sql("""
                        select t.amount_cents, t.status, t.is_transfer, a.scope, a.source, coalesce(t.clean_counterparty_iban, t.counterparty_iban) as iban
                        from transactions t join account a on a.id = t.account_id where t.id = ?
                        """)
                .param(transactionId)
                .query((rs, n) -> new Row(rs.getLong("amount_cents"), rs.getString("status"), rs.getInt("is_transfer"), rs.getString("scope"),
                        rs.getString("source"), rs.getString("iban")))
                .optional()
                .orElseThrow(() -> new AdvanceException(Reason.NOT_FOUND));
        if (row.amount() <= 0 || !"booked".equals(row.status()) || row.transfer() == 1 || !"private".equals(row.scope())
                || "bookkeeping".equals(row.source())) {
            throw new AdvanceException(Reason.NOT_A_REPAYMENT);
        }
        // The money may come from a person, never from one of the owner's own accounts: that is a transfer (issue #96).
        String iban = FixedCostService.compactIban(row.iban());
        if (iban != null && !iban.isEmpty() && TransferService.ownIbans(jdbc).contains(iban)) {
            throw new AdvanceException(Reason.OWN_ACCOUNT);
        }
        if (count("select count(*) from transaction_split where transaction_id = ?", transactionId) > 0) {
            throw new AdvanceException(Reason.HAS_SPLIT);
        }
        if (count("select count(*) from income_choice where transaction_id = ?", transactionId) > 0) {
            throw new AdvanceException(Reason.HAS_INCOME_LINK);
        }
        return row.amount();
    }

    private long count(String sql, long id) {
        return jdbc.sql(sql).param(id).query(Long.class).single();
    }

    /**
     * What is left of an incoming row after what it pays back, in cents: the part that counts as it would without the link (issue #518). 0 when the
     * row pays nothing back, or all of it. The one place that works it out, for the page too.
     */
    public long leftOverCents(long transactionId) {
        return jdbc.sql("""
                        select t.amount_cents - coalesce(sum(s.amount_cents), 0) from transactions t
                        join advance_settlement s on s.transaction_id = t.id where t.id = ?
                        """)
                .param(transactionId).query(Long.class).optional().map(rest -> Math.max(0, rest)).orElse(0L);
    }

    /** Why this transaction cannot be linked to advances, or empty when it can (also when it is linked already: it is then edited). */
    public Optional<Reason> refusal(long transactionId) {
        try {
            incomingAmount(transactionId);
            return Optional.empty();
        } catch (AdvanceException e) {
            return Optional.of(e.reason());
        }
    }

    /**
     * Links an incoming transaction to the advances it pays back, replacing what it paid back before. Only the rows with an amount count. Every
     * amount is at most what is still open of its advance (not counting what this row paid back before), and together they are at most the incoming
     * amount. What is linked is neither income nor a refund; when the row is larger than that, the rest counts as it would without the link
     * (issue #518, {@link TransactionService#SETTLED_CENTS}). Refused with nothing changed when anything is wrong.
     */
    public synchronized void link(long transactionId, List<Entry> entries) {
        long incoming = incomingAmount(transactionId);
        Map<Long, Long> wanted = new java.util.LinkedHashMap<>();
        for (Entry entry : entries) {
            if (entry.amount().isEmpty()) {
                continue;
            }
            long advance = advanceId(entry.advance());
            if (wanted.putIfAbsent(advance, cents(entry.amount())) != null) {
                throw new AdvanceException(Reason.DUPLICATE_ADVANCE);
            }
        }
        if (wanted.isEmpty()) {
            throw new AdvanceException(Reason.NOTHING_FILLED);
        }
        Map<Long, Long> open = new HashMap<>();
        openFor(transactionId).forEach(advance -> open.put(advance.id(), advance.openCents()));
        long sum = 0;
        for (Map.Entry<Long, Long> one : wanted.entrySet()) {
            Long rest = open.get(one.getKey());
            if (rest == null) {
                boolean writtenOff = jdbc.sql("select count(*) from advance_write_off where advance_id = ?").param(one.getKey()).query(Long.class).single() > 0;
                throw new AdvanceException(writtenOff ? Reason.WRITTEN_OFF : Reason.UNKNOWN_ADVANCE);
            }
            if (one.getValue() > rest) {
                throw new AdvanceException(Reason.MORE_THAN_OPEN);
            }
            sum = Math.addExact(sum, one.getValue());
        }
        if (sum > incoming) {
            throw new AdvanceException(Reason.SUM_OVER, sum - incoming);
        }
        String now = Instant.now(clock).toString();
        inTransaction.executeWithoutResult(status -> {
            jdbc.sql("delete from advance_settlement where transaction_id = ?").param(transactionId).update();
            wanted.forEach((advance, cents) -> jdbc
                    .sql("insert into advance_settlement (advance_id, transaction_id, amount_cents, set_at) values (?, ?, ?, ?)")
                    .params(advance, transactionId, cents, now).update());
        });
        LOG.info("Linked money paid back to {} advances", wanted.size());
    }

    /** Takes everything an incoming transaction pays back away: the advances are open again. Nothing happens when it paid nothing back. */
    public synchronized void unlink(long transactionId) {
        int removed = inTransaction.execute(status -> jdbc.sql("delete from advance_settlement where transaction_id = ?").param(transactionId).update());
        if (removed > 0) {
            LOG.info("Unlinked money paid back from advances");
        }
    }

    private static long advanceId(String text) {
        try {
            long id = Long.parseLong(text);
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException e) {
            // falls through to the refusal
        }
        throw new AdvanceException(Reason.UNKNOWN_ADVANCE);
    }

    /** The size of an amount in cents: more than zero, read by {@link Money#parse}, no sign typed. */
    private static long cents(String text) {
        if (text.charAt(0) == '-' || text.charAt(0) == '+') {
            throw new AdvanceException(Reason.AMOUNT_INVALID);
        }
        long cents;
        try {
            cents = Money.parse(text).cents();
        } catch (AmountFormatException e) {
            throw new AdvanceException(Reason.AMOUNT_INVALID);
        }
        if (cents <= 0) {
            throw new AdvanceException(Reason.AMOUNT_INVALID);
        }
        return cents;
    }
}
