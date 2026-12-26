package finances.accounts;

import finances.money.Money;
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
import java.util.stream.Collectors;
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
     * {@code foreign} is true when it has an IBAN that is not an own account's, so it is a payment to or from somebody else. {@code listed} is
     * the scope of the entry on the list of own IBANs that its IBAN names (issue #149): {@link #NOT_LISTED}, {@link #LISTED_PRIVATE} or
     * {@link #LISTED_BUSINESS}. A listed row is {@code foreign} too: its other side is not a transaction here, so it is never paired.
     * {@code bookkeeping} is a private expense of the bookkeeping tool (issue #296): it is never paired and is a one-sided transfer when
     * {@code ownIban} (its IBAN is that of any account or an entry of the list of own IBANs). */
    private record Row(long id, long account, long day, long cents, long ownAccount, boolean foreign, int listed, boolean isTransfer, Long with,
            boolean bookkeeping, boolean ownIban) {
    }

    private static final int NOT_LISTED = -1;
    private static final int LISTED_PRIVATE = 0;
    private static final int LISTED_BUSINESS = 1;

    /** What a row should be: a transfer or not, and the other side. */
    private record Want(boolean transfer, Long with) {
    }

    /**
     * Recognises after the owner changed something it depends on (an account added or edited, a backup restored or undone, issue #150).
     * The change is already committed, so a failure here never undoes it: it is logged (the exception class only, never a value) and the
     * next sync, import or start-up catches up.
     */
    public void recogniseAfterChange() {
        try {
            recognise();
        } catch (RuntimeException e) {
            LOG.warn("Recognising transfers failed: {}", e.getClass().getSimpleName());
        }
    }

    /**
     * Works out which booked transactions are transfers and writes only what differs from what is stored. Pending rows are never
     * transfers; a row with a hand choice is left as the owner decided. Safe to run again and again. Returns how many rows it changed.
     *
     * <p>Two rows form a pair when they are on different own accounts, have opposite amounts (exact cents), are booked at most
     * {@link #PAIR_DAYS} days apart, and the counterparty IBAN of at least one of them is the IBAN of the other's account. An amount that
     * merely matches is never enough. A move from a business account to a private one is never recognised: it is income of the private
     * account (docs/product/PRODUCT.md).
     *
     * <p>A private expense of the bookkeeping tool (issue #296) is never one side of a pair. It is a transfer without a pair when its
     * counterparty IBAN is the IBAN of any account (archived ones too) or an entry of the list of own IBANs, whatever the sign and the
     * scope: it is money moved between own accounts, which counts where it arrives. Every other expense stays spending.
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
        // The list of own IBANs without an account (issue #149). An IBAN that an account has always wins, so it is not listed here.
        Set<String> accountIbans = new HashSet<>(byIban.keySet());
        accountIbans.addAll(ambiguous);
        Map<String, Integer> listed = new HashMap<>();
        jdbc.sql("select iban, scope from own_iban").query((RowCallbackHandler) rs -> {
            String iban = FixedCostService.compactIban(rs.getString("iban"));
            if (!accountIbans.contains(iban)) {
                listed.put(iban, "business".equals(rs.getString("scope")) ? LISTED_BUSINESS : LISTED_PRIVATE);
            }
        });
        ambiguous.forEach(byIban::remove);
        // Every IBAN that is the owner's, for the expenses of the bookkeeping tool (issue #296): an account's (archived ones and shared ones
        // included) or an entry of the list, in either scope.
        Set<String> ownIbans = new HashSet<>(accountIbans);
        ownIbans.addAll(listed.keySet());

        // First pass: the rows that have evidence (their IBAN names an own account) or that are transfers now. Second pass: the rows that
        // could be their other side. Both stream; neither keeps more than it needs.
        List<Row> rows = new ArrayList<>();
        Set<Long> amounts = new HashSet<>();
        Set<Long> seen = new HashSet<>();
        jdbc.sql(BOOKED).query((RowCallbackHandler) rs -> {
            Row row = row(rs, byIban, listed, ownIbans);
            if (row.ownAccount() >= 0 || row.listed() != NOT_LISTED || row.isTransfer() || row.with() != null || row.ownIban()) {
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
            // A bookkeeping row is never the other side of a pair (issue #296): a private incoming bank row stays income.
            if (cents != Long.MIN_VALUE && amounts.contains(Math.abs(cents)) && !seen.contains(rs.getLong("id"))
                    && !"bookkeeping".equals(rs.getString("source"))) {
                others.add(row(rs, byIban, listed, ownIbans));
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

    /**
     * Every IBAN that is the owner's, compact and upper case (issue #422): the IBAN of every account (archived and bookkeeping ones
     * included, either scope) and every entry of the list of own IBANs. The same set {@link #recognise()} builds as {@code ownIbans}.
     */
    public static Set<String> ownIbans(JdbcClient jdbc) {
        Set<String> ibans = new HashSet<>();
        for (String column : List.of("select iban from account", "select iban from own_iban")) {
            for (String iban : jdbc.sql(column).query(String.class).list()) {
                String compact = FixedCostService.compactIban(iban);
                if (compact != null && !compact.isEmpty()) {
                    ibans.add(compact);
                }
            }
        }
        return ibans;
    }

    private static final String BOOKED = """
            select t.id, t.account_id, t.booking_date, t.amount_cents, t.is_transfer, t.transfer_with, a.source,
                   coalesce(t.clean_counterparty_iban, t.counterparty_iban) as iban
            from transactions t join account a on a.id = t.account_id
            where t.status = 'booked' and not exists (select 1 from transfer_choice c where c.transaction_id = t.id)
            order by t.booking_date, t.id""";

    private static Row row(ResultSet rs, Map<String, Long> byIban, Map<String, Integer> listed, Set<String> ownIbans) throws SQLException {
        long account = rs.getLong("account_id");
        String iban = FixedCostService.compactIban(rs.getString("iban"));
        if ("bookkeeping".equals(rs.getString("source"))) {
            // A private expense of the bookkeeping tool (issue #296): never one side of a pair, a transfer when its IBAN is one of the owner's.
            long bookkeepingPointer = rs.getLong("transfer_with");
            Long bookkeepingWith = rs.wasNull() ? null : bookkeepingPointer;
            return new Row(rs.getLong("id"), account, LocalDate.parse(rs.getString("booking_date")).toEpochDay(), rs.getLong("amount_cents"), -1, true,
                    NOT_LISTED, rs.getInt("is_transfer") == 1, bookkeepingWith, true, iban != null && ownIbans.contains(iban));
        }
        Long named = iban == null ? null : byIban.get(iban);
        // An IBAN that is the row's own account's says nothing about a move between two accounts.
        long own = named == null || named == account ? -1 : named;
        boolean foreign = iban != null && !iban.isEmpty() && named == null;
        int onList = named == null && iban != null ? listed.getOrDefault(iban, NOT_LISTED) : NOT_LISTED;
        long pointer = rs.getLong("transfer_with");
        Long with = rs.wasNull() ? null : pointer;
        return new Row(rs.getLong("id"), account, LocalDate.parse(rs.getString("booking_date")).toEpochDay(), rs.getLong("amount_cents"), own, foreign,
                onList, rs.getInt("is_transfer") == 1, with, false, false);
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

    /** The IBAN names an own account or an entry of the list of own IBANs, and the move is not money the business pays to the private side. */
    private static boolean evidence(Row row, Map<Long, Own> accounts) {
        if (row.bookkeeping()) {
            // Whatever the sign and the scope: money paid to or received from an own IBAN is moved between own accounts (issue #296).
            return row.ownIban() && row.cents() != 0 && row.cents() != Long.MIN_VALUE;
        }
        if ((row.ownAccount() < 0 && row.listed() == NOT_LISTED) || row.cents() == 0 || row.cents() == Long.MIN_VALUE) {
            return false;
        }
        Own mine = accounts.get(row.account());
        Own named = row.ownAccount() >= 0 ? accounts.get(row.ownAccount()) : new Own(-1, row.listed() == LISTED_BUSINESS);
        if (mine == null || named == null) {
            return false;
        }
        Own from = row.cents() < 0 ? mine : named;
        Own to = row.cents() < 0 ? named : mine;
        return !(from.business() && !to.business());
    }

    private static boolean pairable(Row out, Row in, Map<Long, Own> accounts) {
        if (out.bookkeeping() || in.bookkeeping()) {
            return false;
        }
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
     * @throws TransferException {@code NOT_FOUND}, {@code NOT_BOOKED} for a pending row, {@code SCOPE_CHOICE} when a row it would free carries
     *     a hand choice or split part of another scope than its account's (issue #531)
     */
    public synchronized void markNotTransfer(long id) {
        Stored row = stored(id);
        if (!row.booked()) {
            throw new TransferException(TransferException.Reason.NOT_BOOKED);
        }
        String now = Instant.now(clock).toString();
        inTransaction.executeWithoutResult(status -> {
            // A transfer shows no category, so a choice of another scope than its account's may sit under it (issue #531). Freeing the row
            // would bring it back into the spending of that account: refused, nothing written, until the choice is removed or changed.
            List<Long> freed = new ArrayList<>();
            if (row.transfer()) {
                freed.add(id);
            }
            if (row.with() != null) {
                freed.add(row.with());
            }
            List<Long> blocking = withChoiceOfAnotherScope(freed);
            if (!blocking.isEmpty()) {
                throw new TransferException(TransferException.Reason.SCOPE_CHOICE, blocking);
            }
            // Release both pointers first: the unique index never sees a row point at a row that points elsewhere.
            jdbc.sql("update transactions set is_transfer = 0, transfer_with = null where id = ?").param(id).update();
            choose(id, row.with(), now);
            if (row.with() != null) {
                jdbc.sql("update transactions set is_transfer = 0, transfer_with = null where id = ?").param(row.with()).update();
                choose(row.with(), id, now);
            }
        });
    }

    /**
     * Of these transactions, those whose hand choice (when no split hides it) or split part holds a category with a scope that is set and
     * differs from the scope of the transaction's own account (issue #531). A category for both scopes, a rule result and a "no category" mark
     * never count. Read-only; used before a row that shows no category becomes one that does.
     */
    public List<Long> withChoiceOfAnotherScope(Collection<Long> ids) {
        List<Long> found = new ArrayList<>();
        List<Long> all = new ArrayList<>(ids);
        for (int from = 0; from < all.size(); from += 500) {
            List<Long> chunk = all.subList(from, Math.min(all.size(), from + 500));
            found.addAll(jdbc.sql("""
                            select t.id from transactions t join account a on a.id = t.account_id
                              join transaction_category tc on tc.transaction_id = t.id join category c on c.id = tc.category_id
                             where t.id in (:ids) and c.scope is not null and c.scope <> a.scope
                               and not exists (select 1 from transaction_split s where s.transaction_id = t.id)
                            union
                            select t.id from transactions t join account a on a.id = t.account_id
                              join transaction_split_part p on p.transaction_id = t.id join category c on c.id = p.category_id
                             where t.id in (:ids) and c.scope is not null and c.scope <> a.scope
                            """).param("ids", chunk).query(Long.class).list());
        }
        return found;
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
                               n.name as named_account, n.scope as named_scope, l.name as listed_name, l.scope as listed_scope
                        from transactions t
                        join account a on a.id = t.account_id
                        left join transactions p on p.id = t.transfer_with
                        left join account o on o.id = p.account_id
                        left join transfer_choice c on c.transaction_id = t.id
                        left join account n on n.id <> t.account_id
                            and n.iban = upper(replace(coalesce(t.clean_counterparty_iban, t.counterparty_iban), ' ', ''))
                        left join own_iban l on l.iban = upper(replace(coalesce(t.clean_counterparty_iban, t.counterparty_iban), ' ', ''))
                            and not exists (select 1 from account x where x.iban = l.iban)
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
                        found.put(id, new Transfer(id, "transfer".equals(choice) ? Transfer.Kind.HAND_PAIRED : Transfer.Kind.PAIRED, with,
                                rs.getString("other_account"), named, otherScope != null && !otherScope.equals(rs.getString("account_scope"))));
                    } else if (transfer && choice == null && named == null && rs.getString("listed_name") != null) {
                        String listedScope = rs.getString("listed_scope");
                        found.put(id, new Transfer(id, Transfer.Kind.OWN_IBAN, null, null, rs.getString("listed_name"), !listedScope.equals(rs.getString("account_scope"))));
                    } else if (transfer) {
                        String namedScope = rs.getString("named_scope");
                        found.put(id, new Transfer(id, choice != null ? Transfer.Kind.HAND : Transfer.Kind.OWN_ACCOUNT, null, null, named,
                                namedScope != null && !namedScope.equals(rs.getString("account_scope"))));
                    }
                });
        return found;
    }

    // ----- pairing by hand and proposals (issue #148, docs/decisions/148-hand-pairing-and-proposals.md)

    /** A booked row with what pairing looks at, as plain values. {@code paired}: it is on one side of a pair already. */
    private record Side(long id, long account, String accountName, boolean business, boolean booked, boolean bookkeeping, LocalDate day, long cents,
            boolean paired, boolean chosen) {

        /** In a pair the owner made: a recognised pair has no row in {@code transfer_choice}, a hand pair has one for each side. */
        boolean handPaired() {
            return paired && chosen;
        }

        boolean usableCents() {
            return cents != 0 && cents != Long.MIN_VALUE;
        }
    }

    private static final String SIDE = """
            select t.id, t.account_id, a.name, a.scope, a.source, t.status, t.booking_date, t.amount_cents,
                   (t.transfer_with is not null or exists (select 1 from transactions p where p.transfer_with = t.id)) as paired,
                   exists (select 1 from transfer_choice c where c.transaction_id = t.id) as chosen
            from transactions t join account a on a.id = t.account_id""";

    private static Side side(ResultSet rs) throws SQLException {
        return new Side(rs.getLong("id"), rs.getLong("account_id"), rs.getString("name"), "business".equals(rs.getString("scope")),
                "booked".equals(rs.getString("status")), "bookkeeping".equals(rs.getString("source")), LocalDate.parse(rs.getString("booking_date")),
                rs.getLong("amount_cents"), rs.getInt("paired") == 1, rs.getInt("chosen") == 1);
    }

    private java.util.Optional<Side> side(long id) {
        return jdbc.sql(SIDE + " where t.id = ?").param(id).query((rs, n) -> side(rs)).optional();
    }

    private static boolean near(Side a, Side b) {
        return Math.abs(a.day().toEpochDay() - b.day().toEpochDay()) <= PAIR_DAYS;
    }

    /**
     * The booked transactions that could be the other side of this one, to pair by hand: another own account (not the bookkeeping one), the
     * exact opposite amount, at most {@link #PAIR_DAYS} days apart, and not in a pair. A one-sided transfer, a row the owner said is no
     * transfer and a row with a foreign IBAN can be offered: the owner decides. Closest date first, then the lowest id. Empty for a row that
     * is pending, from the bookkeeping tool, in a pair the owner made, or unknown. A row in a pair the dashboard recognised has candidates
     * too (issue #227): pairing it with one of them ends the recognised pair.
     */
    public List<TransferCandidate> candidates(long id) {
        Side mine = side(id).orElse(null);
        if (mine == null || !mine.booked() || mine.bookkeeping() || mine.handPaired() || !mine.usableCents()
                || (mine.paired() && partnerHasChoice(id))) {
            return List.of();
        }
        List<Side> found = new ArrayList<>(jdbc.sql(SIDE + " " + """
                 where t.status = 'booked' and a.source <> 'bookkeeping' and t.account_id <> ? and t.amount_cents = ?
                   and t.booking_date between date(?, ?) and date(?, ?)
                   and t.transfer_with is null and not exists (select 1 from transactions p where p.transfer_with = t.id)""")
                .params(mine.account(), -mine.cents(), mine.day().toString(), "-" + PAIR_DAYS + " days", mine.day().toString(), "+" + PAIR_DAYS + " days")
                .query((rs, n) -> side(rs)).list());
        found.sort(Comparator.comparingLong((Side c) -> Math.abs(c.day().toEpochDay() - mine.day().toEpochDay())).thenComparingLong(Side::id));
        return found.stream().map(c -> new TransferCandidate(c.id(), c.accountName(), c.day(), Money.ofCents(c.cents()))).toList();
    }

    /**
     * Pairs two booked transactions by hand: each is a transfer, pointing at the other, and the owner's choice is stored so that neither a
     * sync, an import nor the recognition undoes it (hard rule 10). An earlier choice about either row is replaced: it is the owner's own newer
     * decision. Nothing is stored when it refuses.
     *
     * <p>The first row may sit in a pair the dashboard recognised itself (issue #227): that pair ends in the same step, its other row is
     * freed and recognised again, and the owner's own decisions are never touched. The second row must be free, and neither may sit in a
     * pair the owner made.
     *
     * @throws TransferException {@code NOT_FOUND}, {@code NOT_BOOKED}, {@code BOOKKEEPING}, {@code SAME_ACCOUNT}, {@code IN_PAIR},
     *         {@code NOT_A_CANDIDATE} (not the opposite amount, more than {@link #PAIR_DAYS} days apart, or the same row), {@code SCOPE_CHOICE}
     *         (the row freed from a recognised pair carries a hand choice of another scope than its account's, issue #531)
     */
    public synchronized void pairByHand(long id, long otherId) {
        pair(id, otherId, true);
    }

    /** Pairs a proposed pair (issue #148): the same as {@link #pairByHand}, but a row that sits in any pair now is refused, never taken out of it. */
    public synchronized void pairProposal(long outId, long inId) {
        pair(outId, inId, false);
    }

    private void pair(long id, long otherId, boolean replaceRecognised) {
        String now = Instant.now(clock).toString();
        boolean[] replaced = {false};
        inTransaction.executeWithoutResult(status -> {
            jdbc.sql("update transfer_choice set choice = choice where 0").update();
            Side first = side(id).orElseThrow(() -> new TransferException(TransferException.Reason.NOT_FOUND));
            Side second = side(otherId).orElseThrow(() -> new TransferException(TransferException.Reason.NOT_FOUND));
            if (first.bookkeeping() || second.bookkeeping()) {
                throw new TransferException(TransferException.Reason.BOOKKEEPING);
            }
            if (!first.booked() || !second.booked()) {
                throw new TransferException(TransferException.Reason.NOT_BOOKED);
            }
            if (id == otherId) {
                throw new TransferException(TransferException.Reason.NOT_A_CANDIDATE);
            }
            if (first.account() == second.account()) {
                throw new TransferException(TransferException.Reason.SAME_ACCOUNT);
            }
            if (second.paired() || first.handPaired() || (first.paired() && !replaceRecognised)
                    || (first.paired() && partnerHasChoice(id))) {
                throw new TransferException(TransferException.Reason.IN_PAIR);
            }
            if (!first.usableCents() || second.cents() != -first.cents() || !near(first, second)) {
                throw new TransferException(TransferException.Reason.NOT_A_CANDIDATE);
            }
            if (first.paired()) {
                // The recognised pair ends: its other row is no transfer until the recognition decides about it again. Freed like "Not a
                // transfer" frees a row, so it is refused when it would show a choice of another scope (issue #531).
                long partner = partnerOf(id);
                List<Long> blocking = withChoiceOfAnotherScope(List.of(partner));
                if (!blocking.isEmpty()) {
                    throw new TransferException(TransferException.Reason.SCOPE_CHOICE, blocking);
                }
                // Release the pointers first: the unique index on transfer_with never sees two rows point at one row.
                jdbc.sql("update transactions set is_transfer = 0, transfer_with = null where id in (?, ?)").params(partner, id).update();
                replaced[0] = true;
            }
            for (long[] pair : new long[][] {{id, otherId}, {otherId, id}}) {
                jdbc.sql("""
                                insert into transfer_choice (transaction_id, choice, with_transaction_id, set_at) values (?, 'transfer', ?, ?)
                                on conflict (transaction_id) do update set choice = 'transfer', with_transaction_id = excluded.with_transaction_id,
                                    set_at = excluded.set_at
                                """).params(pair[0], pair[1], now).update();
                jdbc.sql("update transactions set is_transfer = 1, transfer_with = null where id = ?").param(pair[0]).update();
            }
            jdbc.sql("update transactions set transfer_with = ? where id = ?").params(otherId, id).update();
            jdbc.sql("update transactions set transfer_with = ? where id = ?").params(id, otherId).update();
        });
        if (replaced[0]) {
            LOG.info("Paired two transactions by hand, in place of a recognised pair");
            // The pair is committed: a failure here must not undo it or report the pairing as failed (the next run recognises the freed row).
            recogniseAfterChange();
        } else {
            LOG.info("Paired two transactions by hand");
        }
    }

    /**
     * The other row of the pair this row sits in has a decision of the owner. Restored data can hold a half-made pair (a choice on one row
     * only); such a pair is the owner's and is never taken apart in passing (issue #608).
     */
    private boolean partnerHasChoice(long id) {
        return jdbc.sql("select exists (select 1 from transfer_choice where transaction_id = ?)").param(partnerOf(id)).query(Integer.class).single() == 1;
    }

    /** The other row of the pair this row sits in (it points at the row, or the row points at it). */
    private long partnerOf(long id) {
        return jdbc.sql("""
                        select coalesce(t.transfer_with, (select p.id from transactions p where p.transfer_with = t.id))
                        from transactions t where t.id = ?""")
                .param(id).query(Long.class).single();
    }

    /** What a proposal candidate names (issue #229): nothing (no IBAN, issue #148), an own account by the counterparty name, or an own account by IBAN. */
    private enum Kind { NONE, NAME, IBAN }

    /**
     * One row that may be proposed, with the own account it names ({@code names}, -1 when it names none). A {@link Kind#NONE} row names an account
     * only when its counterparty name is the whole name of an own account other than its own (issue #609): then it is proposed only with that one.
     */
    private record Cand(Side side, Kind kind, long names) {
    }

    /** The own accounts as proposals read them, once per call: by folded name (a shared name names none), by IBAN, and which have no IBAN. */
    private record Naming(Map<String, Long> byName, Map<String, Long> byIban, Set<String> ownIbans, Set<Long> withoutIban) {
    }

    private Naming naming() {
        Map<String, Long> byName = new HashMap<>();
        Set<String> sharedNames = new HashSet<>();
        Map<String, Long> byIban = new HashMap<>();
        Set<String> ownIbans = new HashSet<>();
        Set<Long> withoutIban = new HashSet<>();
        Set<String> sharedIbans = new HashSet<>();
        jdbc.sql("select id, name, iban from account").query((RowCallbackHandler) rs -> {
            long id = rs.getLong("id");
            String key = nameKey(rs.getString("name"));
            if (key != null && byName.putIfAbsent(key, id) != null) {
                sharedNames.add(key);
            }
            String iban = FixedCostService.compactIban(rs.getString("iban"));
            if (iban == null || iban.isEmpty()) {
                withoutIban.add(id);
            } else {
                ownIbans.add(iban);
                if (byIban.putIfAbsent(iban, id) != null) {
                    sharedIbans.add(iban);
                }
            }
        });
        sharedNames.forEach(byName::remove);
        sharedIbans.forEach(byIban::remove);
        jdbc.sql("select iban from own_iban").query((RowCallbackHandler) rs -> ownIbans.add(FixedCostService.compactIban(rs.getString("iban"))));
        return new Naming(byName, byIban, ownIbans, withoutIban);
    }

    private static final java.util.regex.Pattern WHITE_SPACE = java.util.regex.Pattern.compile("[\\s\\u00a0]+");

    /** A name as proposals compare it: folded, trimmed, inner white space as one space; null when nothing is left. */
    private static String nameKey(String name) {
        if (name == null) {
            return null;
        }
        String key = WHITE_SPACE.matcher(SearchText.fold(name)).replaceAll(" ").trim();
        return key.isEmpty() ? null : key;
    }

    /**
     * What this row is as a proposal candidate, or null. (a) No counterparty IBAN and no transfer: names nothing (issue #148), unless its name is
     * the whole name of another own account, which it then names (issue #609, kind stays {@link Kind#NONE}). (b) An IBAN
     * that is none of the owner's and a name that is the whole name of exactly one account that has no IBAN: names that account (issue #229).
     * (c) A recognised one-sided transfer whose IBAN is another account's: names that account.
     */
    private static Cand candidate(ResultSet rs, Naming naming) throws SQLException {
        Side side = side(rs);
        boolean transfer = rs.getInt("is_transfer") == 1;
        String iban = FixedCostService.compactIban(rs.getString("iban"));
        if (iban == null || iban.isEmpty()) {
            if (transfer) {
                return null;
            }
            // The #148 rule looked at no name. A name that is the whole name of another own account says where the money went (issue #609): the
            // row is proposed with a row of that account only, never with any matching row. The name of the row's own account says nothing.
            String key = nameKey(rs.getString("cp_name"));
            Long named = key == null ? null : naming.byName().get(key);
            return new Cand(side, Kind.NONE, named == null || named == side.account() ? -1 : named);
        }
        if (transfer) {
            Long account = naming.byIban().get(iban);
            return account != null && account != side.account() ? new Cand(side, Kind.IBAN, account) : null;
        }
        if (naming.ownIbans().contains(iban)) {
            return null;
        }
        String key = nameKey(rs.getString("cp_name"));
        Long account = key == null ? null : naming.byName().get(key);
        return account != null && naming.withoutIban().contains(account) ? new Cand(side, Kind.NAME, account) : null;
    }

    /**
     * What looks like a transfer but has no IBAN to prove it: a booked outgoing and a booked incoming row on two different own accounts
     * (not the bookkeeping one), exact opposite amount, at most {@link #PAIR_DAYS} days apart, not decided about by the owner, not from a
     * business account to a private one (that is income), and not rejected. Both rows have no counterparty IBAN (issue #148); or one
     * names the other's account by its counterparty name (issue #229, see {@link #candidate}). Worked out when read. Newest outgoing first.
     * An outgoing row with two possible incoming rows is proposed twice.
     */
    public List<TransferProposal> proposals() {
        Set<String> rejected = new HashSet<>();
        jdbc.sql("select out_transaction_id, in_transaction_id from transfer_rejection")
                .query((RowCallbackHandler) rs -> rejected.add(rs.getLong(1) + ":" + rs.getLong(2)));
        Naming naming = naming();
        // First pass: the incoming rows that qualify, by amount. Second pass: the outgoing rows whose amount is among them.
        Map<Long, List<Cand>> ins = new HashMap<>();
        jdbc.sql(NO_EVIDENCE + " and t.amount_cents > 0").query((RowCallbackHandler) rs -> {
            Cand in = candidate(rs, naming);
            if (in != null) {
                ins.computeIfAbsent(in.side().cents(), c -> new ArrayList<>()).add(in);
            }
        });
        if (ins.isEmpty()) {
            return List.of();
        }
        List<TransferProposal> found = new ArrayList<>();
        String amounts = ins.keySet().stream().map(String::valueOf).collect(Collectors.joining(",", "[", "]"));
        jdbc.sql(NO_EVIDENCE + " and t.amount_cents < 0 and t.amount_cents <> ? and -t.amount_cents in (select value from json_each(?))")
                .params(Long.MIN_VALUE, amounts).query((RowCallbackHandler) rs -> {
            long cents = rs.getLong("amount_cents");
            List<Cand> matches = ins.get(-cents);
            if (matches == null) {
                return;
            }
            Cand out = candidate(rs, naming);
            if (out == null) {
                return;
            }
            for (Cand in : matches) {
                if (proposable(out, in, rejected)) {
                    found.add(new TransferProposal(out.side().id(), in.side().id(), out.side().accountName(), in.side().accountName(), out.side().day(),
                            in.side().day(), Money.ofCents(-cents), basis(out, in)));
                }
            }
        });
        found.sort(Comparator.comparing(TransferProposal::outDate).reversed().thenComparingLong(TransferProposal::outId)
                .thenComparingLong(TransferProposal::inId));
        return found;
    }

    /**
     * The rule every proposal follows once both rows qualify alone: two accounts, close in time, not business to private, not rejected, a
     * side that names an account names the other side's (a no-IBAN row too when its name names an account, issue #609), and either neither names
     * anything by IBAN or name (issue #148) or one names by counterparty name
     * (issue #229: a pair of an (a) row with a recognised one-sided transfer is {@link #recognise()}'s to decide).
     */
    private static boolean proposable(Cand out, Cand in, Set<String> rejected) {
        Side o = out.side();
        Side i = in.side();
        if (i.account() == o.account() || !near(o, i) || (o.business() && !i.business()) || rejected.contains(o.id() + ":" + i.id())) {
            return false;
        }
        if ((out.names() >= 0 && out.names() != i.account()) || (in.names() >= 0 && in.names() != o.account())) {
            return false;
        }
        return (out.kind() == Kind.NONE && in.kind() == Kind.NONE) || out.kind() == Kind.NAME || in.kind() == Kind.NAME;
    }

    /** What each side of a pair that {@link #proposable} accepted says about the other's account (issue #611): a name, an IBAN, or nothing. */
    private static TransferProposal.Basis basis(Cand out, Cand in) {
        return new TransferProposal.Basis(evidence(out), evidence(in));
    }

    private static TransferProposal.Evidence evidence(Cand row) {
        if (row.kind() == Kind.IBAN) {
            return TransferProposal.Evidence.IBAN;
        }
        // A row without an IBAN names an account only by its name (issue #609), and one with an unknown IBAN only by its name (issue #229).
        return row.names() >= 0 ? TransferProposal.Evidence.NAME : TransferProposal.Evidence.NOTHING;
    }

    /**
     * Which of these transactions are one side of a current proposal (issue #228): the same answer as {@link #proposals()} for those rows,
     * worked out from the rows asked for and the few rows near each one in time, never from all transactions, so a page of a list can ask
     * for its own ids. Rows that are not proposed are not in the result.
     */
    public Set<Long> inProposals(Collection<Long> ids) {
        Set<Long> found = new HashSet<>();
        List<Long> wanted = ids.stream().distinct().toList();
        if (wanted.isEmpty()) {
            return found;
        }
        Set<String> rejected = new HashSet<>();
        jdbc.sql("select out_transaction_id, in_transaction_id from transfer_rejection")
                .query((RowCallbackHandler) rs -> rejected.add(rs.getLong(1) + ":" + rs.getLong(2)));
        Naming naming = naming();
        for (int from = 0; from < wanted.size(); from += 500) {
            List<Long> chunk = wanted.subList(from, Math.min(wanted.size(), from + 500));
            List<Cand> mine = new ArrayList<>();
            jdbc.sql(NO_EVIDENCE + " and t.id in (:ids)").param("ids", chunk).query((RowCallbackHandler) rs -> {
                Cand row = candidate(rs, naming);
                if (row != null) {
                    mine.add(row);
                }
            });
            for (Cand row : mine) {
                Side side = row.side();
                if (side.cents() == 0 || side.cents() == Long.MIN_VALUE) {
                    continue;
                }
                List<Cand> others = new ArrayList<>();
                jdbc.sql(NO_EVIDENCE + " and t.amount_cents = :cents and t.account_id <> :account and t.booking_date between :from and :to")
                        .param("cents", -side.cents()).param("account", side.account())
                        .param("from", side.day().minusDays(PAIR_DAYS).toString()).param("to", side.day().plusDays(PAIR_DAYS).toString())
                        .query((RowCallbackHandler) rs -> {
                            Cand other = candidate(rs, naming);
                            if (other != null) {
                                others.add(other);
                            }
                        });
                boolean outgoing = side.cents() < 0;
                for (Cand other : others) {
                    if (outgoing ? proposable(row, other, rejected) : proposable(other, row, rejected)) {
                        found.add(side.id());
                        break;
                    }
                }
            }
        }
        return found;
    }

    /**
     * Booked rows that are not on the bookkeeping account, that the owner decided nothing about and that are in no pair. A row that is a
     * transfer is kept (issue #229): {@link #candidate} only accepts a one-sided one, whose IBAN is another account's.
     */
    private static final String NO_EVIDENCE = SIDE.replace("as paired", "as paired, t.is_transfer, coalesce(t.clean_counterparty_iban, t.counterparty_iban) as iban, "
            + "coalesce(t.clean_counterparty, t.counterparty_name) as cp_name")
            + " " + """
             where t.status = 'booked' and a.source <> 'bookkeeping' and t.transfer_with is null
               and not exists (select 1 from transfer_choice c where c.transaction_id = t.id)
               and not exists (select 1 from transactions p where p.transfer_with = t.id)""";

    /** How many transfers the dashboard proposes. */
    public int proposalCount() {
        return proposals().size();
    }

    /**
     * Says that a proposed pair is no pair. Stores one row for the pair, and repeating it stores nothing more. Only a current proposal can be
     * rejected.
     *
     * @throws TransferException {@code NOT_A_CANDIDATE} when the pair is not a current proposal and not rejected already
     */
    public synchronized void rejectProposal(long outId, long inId) {
        boolean already = jdbc.sql("select count(*) from transfer_rejection where out_transaction_id = ? and in_transaction_id = ?")
                .params(outId, inId).query(Integer.class).single() > 0;
        if (already) {
            return;
        }
        if (proposals().stream().noneMatch(p -> p.outId() == outId && p.inId() == inId)) {
            throw new TransferException(TransferException.Reason.NOT_A_CANDIDATE);
        }
        String now = Instant.now(clock).toString();
        inTransaction.executeWithoutResult(status -> jdbc.sql(
                "insert or ignore into transfer_rejection (out_transaction_id, in_transaction_id, set_at) values (?, ?, ?)")
                .params(outId, inId, now).update());
        LOG.info("Rejected a proposed transfer");
    }

    /** Takes a rejection away: the pair is proposed again when it still looks like one. Nothing happens when there is none. */
    public synchronized void undoRejection(long outId, long inId) {
        int removed = inTransaction.execute(status -> jdbc.sql("delete from transfer_rejection where out_transaction_id = ? and in_transaction_id = ?")
                .params(outId, inId).update());
        if (removed > 0) {
            LOG.info("Took back a rejected transfer");
        }
    }

    /** Every stored word of the owner about a transaction being a transfer or not, by transaction (the CSV export, issue #213). */
    public List<StoredTransferChoice> storedChoices() {
        return jdbc.sql("select transaction_id, choice, with_transaction_id, set_at from transfer_choice order by transaction_id")
                .query((rs, row) -> new StoredTransferChoice(rs.getLong("transaction_id"), rs.getString("choice"),
                        rs.getObject("with_transaction_id") == null ? null : rs.getLong("with_transaction_id"),
                        Instant.parse(rs.getString("set_at"))))
                .list();
    }

    /** Every stored rejection of a proposed pair, by out then in transaction (the CSV export, issue #213). */
    public List<StoredTransferRejection> storedRejections() {
        return jdbc.sql("select out_transaction_id, in_transaction_id, set_at from transfer_rejection order by out_transaction_id, in_transaction_id")
                .query((rs, row) -> new StoredTransferRejection(rs.getLong("out_transaction_id"), rs.getLong("in_transaction_id"),
                        Instant.parse(rs.getString("set_at"))))
                .list();
    }

    /** The pairs the owner rejected, newest first. */
    public List<TransferProposal> rejections() {
        return jdbc.sql("""
                select r.out_transaction_id, r.in_transaction_id, o.booking_date as out_date, i.booking_date as in_date, o.amount_cents,
                       oa.name as out_account, ia.name as in_account
                from transfer_rejection r
                join transactions o on o.id = r.out_transaction_id join account oa on oa.id = o.account_id
                join transactions i on i.id = r.in_transaction_id join account ia on ia.id = i.account_id
                order by r.set_at desc, r.out_transaction_id, r.in_transaction_id""")
                .query((rs, n) -> new TransferProposal(rs.getLong("out_transaction_id"), rs.getLong("in_transaction_id"), rs.getString("out_account"),
                        rs.getString("in_account"), LocalDate.parse(rs.getString("out_date")), LocalDate.parse(rs.getString("in_date")),
                        Money.ofCents(-rs.getLong("amount_cents"))))
                .list();
    }

    /** One transaction's transfer view, or null when it is none and the owner decided nothing. */
    public Transfer transfer(long id) {
        return transfers(List.of(id)).get(id);
    }
}
