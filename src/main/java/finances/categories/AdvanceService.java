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
 * later becomes a transfer changes the figures without anything being deleted. A repayment may be larger than what it pays back (issue #518): the
 * amounts linked are at most the incoming amount, and the rest of the row counts as it would without the link. Nothing here logs a name, an amount or a counterparty (hard rule 11); a refusal names its reason only.
 */
@Service
public class AdvanceService {

    private static final Logger LOG = LoggerFactory.getLogger(AdvanceService.class);

    private static final String ADVANCES = """
            select a.id, a.transaction_id, a.position, a.amount_cents, a.person, a.note, t.booking_date,
                   case when t.clean_description is not null then t.clean_counterparty else t.counterparty_name end as counterparty,
                   (t.status = 'booked' and t.is_transfer = 0 and t.no_longer_reported_at is null) as counted,
                   w.category_id as writeoff_category, k.name as writeoff_category_name, w.written_off_at
            from split_advance a join transactions t on t.id = a.transaction_id
                 left join advance_writeoff w on w.advance_id = a.id left join category k on k.id = w.category_id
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

    /** An incoming row that could pay an advance back, for the picker of the Advances page (issue #519). */
    public record Candidate(long transactionId, LocalDate booked, String counterparty, String description, long amountCents) {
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

    /** The advances that were paid back in full, oldest first (a written-off one is not among them). */
    public List<Advance> repaid() {
        return advances().stream().filter(a -> !a.hasOpenRest() && !a.hasWriteOff()).toList();
    }

    /** The advances the owner wrote off, oldest first (issue #517). */
    public List<Advance> writtenOff() {
        return advances().stream().filter(Advance::hasWriteOff).toList();
    }

    /** What is owed in all, in cents: the sum of the open rests of the advances that count. */
    public long totalOwedCents() {
        return totalOwed(advances());
    }

    /** The sum of the open rests of these advances, in cents: the one place that adds them up, for the page too. */
    public static long totalOwed(List<Advance> advances) {
        long total = 0;
        for (Advance advance : advances) {
            total = Math.addExact(total, advance.openCents());
        }
        return total;
    }

    /** What one person still owes: the sum of the open rests of their advances and how many advances that is (issue #520). */
    public record PersonTotal(String person, long openCents, int advances) {
    }

    /**
     * What each person owes in all (issue #520): the open rests of these advances added per person, the ones with nothing open left out. Names are
     * the same person when they differ only in case (the first, oldest spelling is shown). The largest first, then by name. The sums add up to
     * {@link #totalOwed}: this is the one place that adds them per person, a view adds nothing.
     */
    public static List<PersonTotal> totalsPerPerson(List<Advance> advances) {
        Map<String, String> shown = new java.util.LinkedHashMap<>();
        Map<String, long[]> sums = new HashMap<>();
        for (Advance advance : advances) {
            if (!advance.hasOpenRest()) {
                continue;
            }
            String key = advance.person().strip().toLowerCase(java.util.Locale.ROOT);
            shown.putIfAbsent(key, advance.person().strip());
            long[] sum = sums.computeIfAbsent(key, k -> new long[2]);
            sum[0] = Math.addExact(sum[0], advance.openCents());
            sum[1]++;
        }
        List<PersonTotal> totals = new ArrayList<>();
        shown.forEach((key, name) -> totals.add(new PersonTotal(name, sums.get(key)[0], (int) sums.get(key)[1])));
        totals.sort(java.util.Comparator.comparingLong(PersonTotal::openCents).reversed()
                .thenComparing(PersonTotal::person, String.CASE_INSENSITIVE_ORDER));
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

    /**
     * What is left of an incoming row after what it pays back, in cents: the whole amount when it is linked to nothing (issue #518). It counts as it
     * would without the link. The one place that works it out for a page; a view subtracts nothing.
     */
    public long restOf(long incomingTransaction) {
        return jdbc.sql("select t.amount_cents - " + TransactionService.PAID_BACK_CENTS + " from transactions t where t.id = ?")
                .param(incomingTransaction).query(Long.class).optional().orElse(0L);
    }

    /** The advance with this id when it counts and something is still owed on it; empty otherwise. */
    public Optional<Advance> openAdvance(long advanceId) {
        return open().stream().filter(a -> a.id() == advanceId).findFirst();
    }

    /**
     * The incoming rows the owner may pick to pay this advance back (issue #519): booked on or after the advance, not yet linked to any advance,
     * and passing the same checks as {@link #refusal} (a private account, not the bookkeeping account, not a transfer, no split, no link on the
     * Income page, not from an own IBAN). Newest first, at most {@code limit}. Empty when the advance is not open.
     */
    public List<Candidate> candidatesFor(long advanceId, int limit) {
        Optional<Advance> advance = openAdvance(advanceId);
        if (advance.isEmpty()) {
            return List.of();
        }
        Set<String> own = TransferService.ownIbans(jdbc);
        List<Candidate> found = new ArrayList<>();
        jdbc.sql("""
                        select t.id, t.booking_date, t.amount_cents,
                               case when t.clean_description is not null then t.clean_counterparty else t.counterparty_name end as counterparty,
                               case when t.clean_description is not null then t.clean_description else t.description end as description,
                               coalesce(t.clean_counterparty_iban, t.counterparty_iban) as iban
                        from transactions t join account a on a.id = t.account_id
                        where t.amount_cents > 0 and t.status = 'booked' and t.is_transfer = 0 and t.no_longer_reported_at is null
                          and a.scope = 'private' and a.source <> 'bookkeeping' and t.booking_date >= ?
                          and not exists (select 1 from advance_settlement s where s.transaction_id = t.id)
                          and not exists (select 1 from transaction_split sp where sp.transaction_id = t.id)
                          and not exists (select 1 from income_choice c where c.transaction_id = t.id)
                        order by t.booking_date desc, t.id desc
                        """)
                .param(advance.get().booked().toString())
                .query(rs -> {
                    if (found.size() >= limit) {
                        return;
                    }
                    String iban = FixedCostService.compactIban(rs.getString("iban"));
                    if (iban != null && !iban.isEmpty() && own.contains(iban)) {
                        return;
                    }
                    found.add(new Candidate(rs.getLong("id"), LocalDate.parse(rs.getString("booking_date")), rs.getString("counterparty"),
                            rs.getString("description"), rs.getLong("amount_cents")));
                });
        return List.copyOf(found);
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
                Long writeOffCategory, String writeOffCategoryName, String writtenOffAt) {
        }
        List<Head> heads = jdbc.sql(ADVANCES + where + " order by t.booking_date, a.transaction_id, a.position")
                .params(params)
                .query((rs, row) -> new Head(rs.getLong("id"), rs.getLong("transaction_id"), rs.getInt("position"), Math.abs(rs.getLong("amount_cents")),
                        rs.getString("person"), rs.getString("note"), LocalDate.parse(rs.getString("booking_date")), rs.getString("counterparty"),
                        rs.getInt("counted") == 1, rs.getObject("writeoff_category") == null ? null : rs.getLong("writeoff_category"),
                        rs.getString("writeoff_category_name"), rs.getString("written_off_at")))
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
            // A written-off advance owes nothing; what was left is what counts as spending (issue #517), worked out here as it is in SpendingService.
            Advance.WriteOff writeOff = head.writeOffCategory() == null ? null
                    : new Advance.WriteOff(head.writeOffCategory(), head.writeOffCategoryName(), Instant.parse(head.writtenOffAt()), open);
            advances.add(new Advance(head.id(), head.transactionId(), head.position(), head.booked(), head.person(), head.note(), head.counterparty(),
                    head.size(), writeOff == null ? open : 0, head.counted(), settlements.getOrDefault(head.id(), List.of()), writeOff));
        }
        return List.copyOf(advances);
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
     * amount. Income and spending leave out what is linked and count the rest of the row as they would without the link (issue #518). Refused with
     * nothing changed when anything is wrong.
     */
    public synchronized void link(long transactionId, List<Entry> entries) {
        long incoming = incomingAmount(transactionId);
        Map<Long, Long> wanted = new java.util.LinkedHashMap<>();
        for (Entry entry : entries) {
            if (entry.amount().isEmpty()) {
                continue;
            }
            long advance = advanceId(entry.advance());
            if (isWrittenOff(advance)) {
                throw new AdvanceException(Reason.WRITTEN_OFF);
            }
            if (wanted.putIfAbsent(advance, cents(entry.amount(), advance)) != null) {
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
                throw new AdvanceException(Reason.UNKNOWN_ADVANCE);
            }
            if (one.getValue() > rest) {
                throw new AdvanceException(Reason.MORE_THAN_OPEN, 0, one.getKey());
            }
            sum = Math.addExact(sum, one.getValue());
        }
        // What this row paid back of an advance that was written off since stays: the form does not offer that advance, and saving must not drop the
        // link (hard rule 10); the owner unlinks it on purpose or undoes the write-off.
        long kept = jdbc.sql("select coalesce(sum(amount_cents), 0) from advance_settlement where transaction_id = ?"
                + " and advance_id in (select advance_id from advance_writeoff)").param(transactionId).query(Long.class).single();
        // The money may be more than what it pays back (issue #518): what is left counts as it would without the link. It may not be less.
        if (Math.addExact(sum, kept) > incoming) {
            throw new AdvanceException(Reason.SUM_OVER, Math.addExact(sum, kept) - incoming);
        }
        String now = Instant.now(clock).toString();
        inTransaction.executeWithoutResult(status -> {
            jdbc.sql("delete from advance_settlement where transaction_id = ? and advance_id not in (select advance_id from advance_writeoff)")
                    .param(transactionId).update();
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

    // ----- writing off (issue #517)

    private boolean isWrittenOff(long advanceId) {
        return count("select count(*) from advance_writeoff where advance_id = ?", advanceId) > 0;
    }

    /**
     * Writes an open advance off: what is still owed on it counts as the owner's spending in the booking month of the advance, in {@code categoryId}.
     * The category must be one a private row can have (not archived, for private or both scopes). Nothing is deleted or changed besides the new
     * row; {@link #undoWriteOff} takes it away again. Refused with nothing changed when the advance is not open or already written off.
     */
    public synchronized void writeOff(long advanceId, long categoryId) {
        if (isWrittenOff(advanceId)) {
            throw new AdvanceException(Reason.ALREADY_WRITTEN_OFF);
        }
        if (openAdvance(advanceId).isEmpty()) {
            throw new AdvanceException(Reason.UNKNOWN_ADVANCE);
        }
        record Category(String scope, int archived) {
        }
        Category category = jdbc.sql("select scope, archived from category where id = ?").param(categoryId)
                .query((rs, n) -> new Category(rs.getString("scope"), rs.getInt("archived"))).optional()
                .orElseThrow(() -> new AdvanceException(Reason.CATEGORY_INVALID));
        if (category.archived() == 1 || category.scope() != null && !"private".equals(category.scope())) {
            throw new AdvanceException(Reason.CATEGORY_INVALID);
        }
        String now = Instant.now(clock).toString();
        inTransaction.executeWithoutResult(status -> jdbc
                .sql("insert into advance_writeoff (advance_id, category_id, written_off_at) values (?, ?, ?)").params(advanceId, categoryId, now).update());
        LOG.info("Wrote off an advance");
    }

    /** Takes a write-off away: the advance is open again and what it counted as spending is gone. Nothing happens when it was not written off. */
    public synchronized void undoWriteOff(long advanceId) {
        int removed = inTransaction.execute(status -> jdbc.sql("delete from advance_writeoff where advance_id = ?").param(advanceId).update());
        if (removed > 0) {
            LOG.info("Undid the write-off of an advance");
        }
    }

    /** The advance with this id when it was written off; empty otherwise. */
    public Optional<Advance> writtenOffAdvance(long advanceId) {
        return writtenOff().stream().filter(a -> a.id() == advanceId).findFirst();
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
    private static long cents(String text, long advance) {
        if (text.charAt(0) == '-' || text.charAt(0) == '+') {
            throw new AdvanceException(Reason.AMOUNT_INVALID, 0, advance);
        }
        long cents;
        try {
            cents = Money.parse(text).cents();
        } catch (AmountFormatException e) {
            throw new AdvanceException(Reason.AMOUNT_INVALID, 0, advance);
        }
        if (cents <= 0) {
            throw new AdvanceException(Reason.AMOUNT_INVALID, 0, advance);
        }
        return cents;
    }
}
