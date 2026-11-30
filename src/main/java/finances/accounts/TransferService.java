package finances.accounts;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Money moved between two of the owner's own accounts is neither spending nor income (issue #96,
 * docs/decisions/96-transfers.md). This is the one place that decides which transactions are transfers.
 *
 * <p>The result is derived data: {@code is_transfer} and {@code transfer_with} on {@code transactions}, written only here and recomputed
 * from scratch by {@link #recognise()}. What the owner decided is in {@code transfer_choice}, written only by the three hand actions
 * below, and recognition never touches a row that has one (hard rule 10). Every query that adds spending or income asks one thing:
 * {@code t.is_transfer = 0}.
 *
 * <p>Nothing here logs an amount, IBAN, account name or counterparty (hard rule 11).
 */
@Service
public class TransferService {

    private static final Logger LOG = LoggerFactory.getLogger(TransferService.class);

    /**
     * How many days apart the two sides of a pair may be booked, both ends included. Four days covers Friday to Tuesday, and is below
     * seven so that equal weekly transfers never pair across weeks.
     */
    public static final int PAIR_DAYS = 4;

    private final JdbcClient jdbc;
    private final Clock clock;
    private final TransactionTemplate inTransaction;

    public TransferService(JdbcClient jdbc, Clock clock, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.inTransaction = new TransactionTemplate(transactions);
    }

    // ----- recognition

    private record Own(long id, boolean business) {
    }

    /** A booked row without a hand choice, as plain values: what recognition looks at. {@code ownAccount} is the own account its IBAN names, or -1;
     * {@code foreign} is true when it has an IBAN that is not an own account's, so it is a payment to or from somebody else. */
    private record Row(long id, long account, long day, long cents, long ownAccount, boolean foreign, boolean isTransfer, Long with) {
    }

    /** What a row should be: a transfer or not, and the other side. */
    private record Want(boolean transfer, Long with) {
    }

    /**
     * Works out which booked transactions are transfers and writes only what differs from what is stored. Pending rows are never
     * transfers; a row with a hand choice is left as the owner decided. Safe to run again and again. Returns how many rows it changed.
     *
     * <p>Two rows form a pair when they are on different own accounts, have opposite amounts (exact cents), are booked at most
     * {@link #PAIR_DAYS} days apart, and the counterparty IBAN of at least one of them is the IBAN of the other's account. An amount that
     * merely matches is never enough. A move from a business account to a private one is never recognised: it is income of the private
     * account (docs/product/PRODUCT.md).
     */
    public synchronized int recognise() {
        Map<Long, Own> accounts = new HashMap<>();
        Map<String, Long> byIban = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        jdbc.sql("select id, iban, scope from account").query((RowCallbackHandler) rs -> {
            long id = rs.getLong("id");
            accounts.put(id, new Own(id, "business".equals(rs.getString("scope"))));
            String iban = FixedCostService.compactIban(rs.getString("iban"));
            if (iban != null && !iban.isEmpty() && byIban.putIfAbsent(iban, id) != null) {
                ambiguous.add(iban);
            }
        });
        ambiguous.forEach(byIban::remove);

        // First pass: the rows that have evidence (their IBAN names an own account) or that are transfers now. Second pass: the rows that
        // could be their other side. Both stream; neither keeps more than it needs.
        List<Row> rows = new ArrayList<>();
        Set<Long> amounts = new HashSet<>();
        Set<Long> seen = new HashSet<>();
        jdbc.sql(BOOKED).query((RowCallbackHandler) rs -> {
            Row row = row(rs, byIban);
            if (row.ownAccount() >= 0 || row.isTransfer() || row.with() != null) {
                rows.add(row);
                seen.add(row.id());
                if (row.ownAccount() >= 0 && row.cents() != 0 && row.cents() != Long.MIN_VALUE) {
                    amounts.add(Math.abs(row.cents()));
                }
            }
        });
        if (rows.isEmpty()) {
            return 0;
        }
        List<Row> others = new ArrayList<>();
        jdbc.sql(BOOKED).query((RowCallbackHandler) rs -> {
            long cents = rs.getLong("amount_cents");
            if (cents != Long.MIN_VALUE && amounts.contains(Math.abs(cents)) && !seen.contains(rs.getLong("id"))) {
                others.add(row(rs, byIban));
            }
        });
        rows.addAll(others);

        Map<Long, Want> wanted = decide(rows, accounts);
        List<Row> changed = new ArrayList<>();
        for (Row row : rows) {
            Want want = wanted.get(row.id());
            if (want.transfer() != row.isTransfer() || !java.util.Objects.equals(want.with(), row.with())) {
                changed.add(row);
            }
        }
        if (changed.isEmpty()) {
            return 0;
        }
        write(changed, wanted);
        LOG.info("Recognised transfers: {} transactions changed", changed.size());
        return changed.size();
    }

    private static final String BOOKED = """
            select t.id, t.account_id, t.booking_date, t.amount_cents, t.is_transfer, t.transfer_with,
                   coalesce(t.clean_counterparty_iban, t.counterparty_iban) as iban
            from transactions t join account a on a.id = t.account_id
            where t.status = 'booked' and a.source <> 'bookkeeping' and not exists (select 1 from transfer_choice c where c.transaction_id = t.id)
            order by t.booking_date, t.id""";

    private static Row row(ResultSet rs, Map<String, Long> byIban) throws SQLException {
        long account = rs.getLong("account_id");
        String iban = FixedCostService.compactIban(rs.getString("iban"));
        Long named = iban == null ? null : byIban.get(iban);
        // An IBAN that is the row's own account's says nothing about a move between two accounts.
        long own = named == null || named == account ? -1 : named;
        boolean foreign = iban != null && !iban.isEmpty() && named == null;
        long pointer = rs.getLong("transfer_with");
        Long with = rs.wasNull() ? null : pointer;
        return new Row(rs.getLong("id"), account, LocalDate.parse(rs.getString("booking_date")).toEpochDay(), rs.getLong("amount_cents"), own, foreign,
                rs.getInt("is_transfer") == 1, with);
    }

    /** Pure: what each of these rows should be. Existing pairs that are still valid stay; new ones form in date order of the outgoing side. */
    private Map<Long, Want> decide(List<Row> rows, Map<Long, Own> accounts) {
        Map<Long, Row> byId = new HashMap<>();
        for (Row row : rows) {
            byId.put(row.id(), row);
        }
        Map<Long, Long> paired = new HashMap<>();
        // 1. Pairs that are stored and still hold.
        for (Row out : rows) {
            if (out.with() != null && out.cents() < 0) {
                Row in = byId.get(out.with());
                if (in != null && !paired.containsKey(out.id()) && !paired.containsKey(in.id()) && pairable(out, in, accounts)
                        && java.util.Objects.equals(in.with(), out.id())) {
                    paired.put(out.id(), in.id());
                    paired.put(in.id(), out.id());
                }
            }
        }
        // 2. New pairs: for each outgoing row in date order, the unpaired incoming row closest in date, then the lowest id.
        Map<Long, List<Row>> insByAmount = new HashMap<>();
        for (Row row : rows) {
            if (row.cents() > 0 && !paired.containsKey(row.id())) {
                insByAmount.computeIfAbsent(row.cents(), c -> new ArrayList<>()).add(row);
            }
        }
        List<Row> outs = rows.stream().filter(r -> r.cents() < 0 && r.cents() != Long.MIN_VALUE && !paired.containsKey(r.id()))
                .sorted(Comparator.comparingLong(Row::day).thenComparingLong(Row::id)).toList();
        for (Row out : outs) {
            Row best = null;
            for (Row in : insByAmount.getOrDefault(-out.cents(), List.of())) {
                if (paired.containsKey(in.id()) || !pairable(out, in, accounts)) {
                    continue;
                }
                if (best == null || better(out, in, best)) {
                    best = in;
                }
            }
            if (best != null) {
                paired.put(out.id(), best.id());
                paired.put(best.id(), out.id());
            }
        }
        // 3. Everything else: a transfer without a pair when its IBAN names an own account (and not in the one direction that is income).
        Map<Long, Want> wanted = new LinkedHashMap<>();
        for (Row row : rows) {
            Long other = paired.get(row.id());
            if (other != null) {
                wanted.put(row.id(), new Want(true, other));
            } else {
                wanted.put(row.id(), new Want(evidence(row, accounts), null));
            }
        }
        return wanted;
    }

    /** A candidate whose IBAN names the outgoing account beats one that names nothing; then the closer date; then the lower id. */
    private static boolean better(Row out, Row in, Row best) {
        boolean inNames = in.ownAccount() == out.account();
        boolean bestNames = best.ownAccount() == out.account();
        if (inNames != bestNames) {
            return inNames;
        }
        long inGap = Math.abs(in.day() - out.day());
        long bestGap = Math.abs(best.day() - out.day());
        return inGap < bestGap || (inGap == bestGap && in.id() < best.id());
    }

    /** The IBAN names an own account and the move is not money the business pays to the private side. */
    private static boolean evidence(Row row, Map<Long, Own> accounts) {
        if (row.ownAccount() < 0 || row.cents() == 0 || row.cents() == Long.MIN_VALUE) {
            return false;
        }
        Own mine = accounts.get(row.account());
        Own named = accounts.get(row.ownAccount());
        if (mine == null || named == null) {
            return false;
        }
        Own from = row.cents() < 0 ? mine : named;
        Own to = row.cents() < 0 ? named : mine;
        return !(from.business() && !to.business());
    }

    private static boolean pairable(Row out, Row in, Map<Long, Own> accounts) {
        if (out.cents() >= 0 || out.cents() == Long.MIN_VALUE || in.cents() != -out.cents() || out.account() == in.account()
                || Math.abs(in.day() - out.day()) > PAIR_DAYS) {
            return false;
        }
        // Neither side's IBAN names a third own account or somebody else; at least one names the other's account.
        if (out.foreign() || in.foreign()) {
            return false;
        }
        boolean outNames = out.ownAccount() == in.account();
        boolean inNames = in.ownAccount() == out.account();
        if ((out.ownAccount() >= 0 && !outNames) || (in.ownAccount() >= 0 && !inNames) || !(outNames || inNames)) {
            return false;
        }
        Own from = accounts.get(out.account());
        Own to = accounts.get(in.account());
        return from != null && to != null && !(from.business() && !to.business());
    }

    /**
     * Writes the differences in one short transaction, so a pair is never seen half written (one side counted as income while the other is
     * left out) and the unique index never meets a pointer that moves between batches. The writes are plain updates by id. The first
     * statement is a write, so the single SQLite writer is taken up front.
     */
    private void write(List<Row> changed, Map<Long, Want> wanted) {
        inTransaction.executeWithoutResult(status -> {
            jdbc.sql("update transactions set is_transfer = is_transfer where 0").update();
            // First let go of every pointer that changes, so a pointer that moves never meets the unique index half done.
            for (Row row : changed) {
                jdbc.sql(SET + " set is_transfer = 0, transfer_with = null" + GUARD).param(row.id()).update();
            }
            for (Row row : changed) {
                Want want = wanted.get(row.id());
                if (want.transfer()) {
                    jdbc.sql(SET + " set is_transfer = 1, transfer_with = ?" + GUARD).params(want.with(), row.id()).update();
                }
            }
        });
    }

    private static final String SET = "update transactions";
    /** A row the owner decided about, or one that is no longer booked, is never written here. */
    private static final String GUARD = " where id = ? and status = 'booked' and not exists (select 1 from transfer_choice c where c.transaction_id = transactions.id)";

    // ----- what the owner decides

    private record Stored(boolean booked, boolean transfer, Long with) {
    }

    private record Lookup(Stored row, boolean bookkeeping) {
    }

    /** A private expense of the bookkeeping tool (issue #117) is no move between accounts: the three hand actions refuse it. */
    private Stored stored(long id) {
        Lookup found = jdbc.sql("select t.status, t.is_transfer, t.transfer_with, a.source from transactions t join account a on a.id = t.account_id "
                + "where t.id = ?").param(id).query((rs, n) -> {
            long pointer = rs.getLong("transfer_with");
            Long with = rs.wasNull() ? null : pointer;
            return new Lookup(new Stored("booked".equals(rs.getString("status")), rs.getInt("is_transfer") == 1, with),
                    "bookkeeping".equals(rs.getString("source")));
        }).optional().orElseThrow(() -> new TransferException(TransferException.Reason.NOT_FOUND));
        if (found.bookkeeping()) {
            throw new TransferException(TransferException.Reason.BOOKKEEPING);
        }
        return found.row();
    }

    /**
     * Marks a booked transaction that is not a transfer as one, by hand: it counts as a transfer without a pair, and recognition never
     * undoes it.
     *
     * @throws TransferException {@code NOT_FOUND}, {@code NOT_BOOKED} for a pending row, {@code ALREADY_TRANSFER}
     */
    public synchronized void markTransfer(long id) {
        Stored row = stored(id);
        if (!row.booked()) {
            throw new TransferException(TransferException.Reason.NOT_BOOKED);
        }
        if (row.transfer()) {
            throw new TransferException(TransferException.Reason.ALREADY_TRANSFER);
        }
        String now = Instant.now(clock).toString();
        inTransaction.executeWithoutResult(status -> {
            jdbc.sql("""
                            insert into transfer_choice (transaction_id, choice, with_transaction_id, set_at) values (?, 'transfer', null, ?)
                            on conflict (transaction_id) do update set choice = 'transfer', with_transaction_id = null, set_at = excluded.set_at
                            """)
                    .params(id, now)
                    .update();
            jdbc.sql("update transactions set is_transfer = 1, transfer_with = null where id = ?").param(id).update();
        });
    }

    /**
     * Says that a booked transaction is not a transfer, by hand. On a pair both sides are freed (each remembers the other), so they
     * count again and are not paired again.
     *
     * @throws TransferException {@code NOT_FOUND}, {@code NOT_BOOKED} for a pending row
     */
    public synchronized void markNotTransfer(long id) {
        Stored row = stored(id);
        if (!row.booked()) {
            throw new TransferException(TransferException.Reason.NOT_BOOKED);
        }
        String now = Instant.now(clock).toString();
        inTransaction.executeWithoutResult(status -> {
            // Release both pointers first: the unique index never sees a row point at a row that points elsewhere.
            jdbc.sql("update transactions set is_transfer = 0, transfer_with = null where id = ?").param(id).update();
            choose(id, row.with(), now);
            if (row.with() != null) {
                jdbc.sql("update transactions set is_transfer = 0, transfer_with = null where id = ?").param(row.with()).update();
                choose(row.with(), id, now);
            }
        });
    }

    private void choose(long id, Long with, String now) {
        jdbc.sql("""
                        insert into transfer_choice (transaction_id, choice, with_transaction_id, set_at) values (?, 'not_transfer', ?, ?)
                        on conflict (transaction_id) do update set choice = 'not_transfer', with_transaction_id = excluded.with_transaction_id,
                            set_at = excluded.set_at
                        """)
                .params(id, with, now)
                .update();
    }

    /**
     * Takes the owner's decision about a transaction away, and the one about the other side of a pair they broke, and lets the
     * recognition decide again.
     *
     * @throws TransferException {@code NOT_FOUND}, {@code NOT_BOOKED} for a pending row
     */
    public synchronized void undoChoice(long id) {
        Stored row = stored(id);
        if (!row.booked()) {
            throw new TransferException(TransferException.Reason.NOT_BOOKED);
        }
        inTransaction.executeWithoutResult(status -> {
            jdbc.sql("update transfer_choice set choice = choice where 0").update();
            Long partner = jdbc.sql("select with_transaction_id from transfer_choice where transaction_id = ?").param(id)
                    .query((rs, n) -> {
                        long with = rs.getLong(1);
                        return rs.wasNull() ? null : with;
                    }).optional().orElse(null);
            jdbc.sql("delete from transfer_choice where transaction_id = ?").param(id).update();
            if (partner != null) {
                jdbc.sql("delete from transfer_choice where transaction_id = ? and with_transaction_id = ?").params(partner, id).update();
            }
        });
        recognise();
    }

    // ----- what a page shows

    /**
     * For each of these transactions that is a transfer, or that the owner decided about, what it is (one query for the rows, one for
     * the other sides; pass a page's ids, not thousands). Other transactions are not in the result.
     */
    public Map<Long, Transfer> transfers(Collection<Long> ids) {
        Map<Long, Transfer> found = new HashMap<>();
        if (ids.isEmpty()) {
            return found;
        }
        String marks = String.join(",", ids.stream().map(i -> "?").toList());
        // The own account that the counterparty IBAN names, by the same rule as recognition.
        jdbc.sql("""
                        select t.id, t.amount_cents, t.is_transfer, t.transfer_with, c.choice, a.name as account_name, a.scope as account_scope,
                               o.name as other_account, o.scope as other_scope,
                               n.name as named_account, n.scope as named_scope
                        from transactions t
                        join account a on a.id = t.account_id
                        left join transactions p on p.id = t.transfer_with
                        left join account o on o.id = p.account_id
                        left join transfer_choice c on c.transaction_id = t.id
                        left join account n on n.id <> t.account_id
                            and n.iban = upper(replace(coalesce(t.clean_counterparty_iban, t.counterparty_iban), ' ', ''))
                        where t.id in (""" + marks + ")")
                .params(new ArrayList<Object>(ids))
                .query((RowCallbackHandler) rs -> {
                    long id = rs.getLong("id");
                    String choice = rs.getString("choice");
                    boolean transfer = rs.getInt("is_transfer") == 1;
                    Long with = rs.getObject("transfer_with") == null ? null : rs.getLong("transfer_with");
                    String named = rs.getString("named_account");
                    if (choice != null && choice.equals("not_transfer")) {
                        found.put(id, new Transfer(id, Transfer.Kind.NOT_TRANSFER, null, null, named, false));
                    } else if (transfer && with != null) {
                        String otherScope = rs.getString("other_scope");
                        found.put(id, new Transfer(id, Transfer.Kind.PAIRED, with, rs.getString("other_account"), named,
                                otherScope != null && !otherScope.equals(rs.getString("account_scope"))));
                    } else if (transfer) {
                        String namedScope = rs.getString("named_scope");
                        found.put(id, new Transfer(id, choice != null ? Transfer.Kind.HAND : Transfer.Kind.OWN_ACCOUNT, null, null, named,
                                namedScope != null && !namedScope.equals(rs.getString("account_scope"))));
                    }
                });
        return found;
    }

    /** One transaction's transfer view, or null when it is none and the owner decided nothing. */
    public Transfer transfer(long id) {
        return transfers(List.of(id)).get(id);
    }
}
