package finances.accounts;

import static finances.data.VisitMemory.once;

import finances.money.Money;
import finances.money.Regional;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The one place transactions are stored (AGENTS.md hard rule 10; docs/decisions/8-transactions-store.md).
 * {@link #deliver} takes what a source delivered and is safe to call with the same data again and
 * again. It writes the fields a source owns and nothing else: the owner's note is set only by
 * {@link #setNote}. The one thing it logs is a count: how many rows it set back for the category rules
 * (issue #143, {@link #RULES_MAY_RESET_WHERE}); no amount, IBAN or counterparty reaches a log or a
 * message (hard rule 11).
 */
@Service
public class TransactionService {

    private static final Logger LOG = LoggerFactory.getLogger(TransactionService.class);

    public static final int PAGE_SIZE = 50;
    /**
     * How many days before a booked transaction's date a pending one may be dated and still be the same
     * purchase: banks book a day or more after the day of the purchase (docs/decisions/10-bank-sync.md).
     */
    public static final int PENDING_TAKEOVER_DAYS = 7;
    static final int MAX_NOTE_LENGTH = 1000;
    /** More expenses than this marked removed by one answer of the private-expenses source need the owner's confirmation (issue #117). */
    public static final int MAX_UNCONFIRMED_REMOVALS = 20;

    private static final String SELECT = """
            select t.id, t.account_id, a.name as account_name, t.booking_date, t.value_date, t.amount_cents, t.currency,
                   t.counterparty_name, t.counterparty_iban, t.description, t.status, t.source, t.reference,
                   t.first_seen_at, t.last_seen_at, t.no_longer_reported_at, n.note,
                   t.clean_counterparty, t.clean_counterparty_iban, t.clean_description
            from transactions t
            join account a on a.id = t.account_id
            left join transaction_note n on n.transaction_id = t.id
            """;

    private final JdbcClient jdbc;
    private final Clock clock;
    private final TransactionTemplate inTransaction;

    public TransactionService(JdbcClient jdbc, Clock clock, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.inTransaction = new TransactionTemplate(transactions);
    }

    /** The owner's time zone, for showing a moment (stored in UTC) as a calendar day. */
    public ZoneId zone() {
        return clock.getZone();
    }

    // ----- delivery

    public DeliveryReport deliver(long accountId, Source source, Collection<DeliveredTransaction> batch) {
        return deliver(accountId, source, batch.stream());
    }

    /**
     * Stores one batch for an account in a single database transaction: a failure halfway stores
     * nothing. The batch is read one element at a time and closed afterwards, so a large file never
     * sits in memory twice; only the count of identical fingerprints is kept.
     *
     * <p>Identity is the account plus the source's own reference; without one, the account plus a
     * fingerprint of booking date, amount, counterparty and normalised description, counting the
     * identical ones of a batch apart. A pending transaction that arrives as booked, with the same
     * reference or the same fingerprint, becomes that one booked transaction. A booked transaction
     * never goes back to pending. A transaction in another currency than the installation's is counted as refused.
     *
     * <p>The batch is read inside the write transaction: pass a file or memory, never a stream that waits
     * on the network (a sync collects its pages first; docs/gotchas.md, SQLite allows one writer).
     *
     * @throws TransactionException {@code NOT_FOUND} for an unknown account, {@code ARCHIVED} for an archived one
     */
    public DeliveryReport deliver(long accountId, Source source, Stream<DeliveredTransaction> batch) {
        Objects.requireNonNull(source);
        try (batch) {
            return inTransaction.execute(status -> store(accountId, source, batch).report());
        }
    }

    /**
     * The delivery of a bank sync after a fetch that went well: stores the batch like {@link #deliver}, and
     * then takes care of the pending transactions of this account that the bank did not mention this time,
     * which would otherwise stay pending and be counted as spending for ever. Of the pending ones dated on or
     * after {@code coveredFrom} (the start of the period the fetch covered; null when it reached back as far
     * as the bank allows) that neither arrived again nor became one of the booked ones just delivered, the
     * ones without a note, a category or a split of the owner are removed and the others are kept and marked as no longer reported
     * (hard rule 10). Call it only after a complete fetch: a failed or partial one removes nothing, so it
     * must not call this. This is the only place that deletes a transaction, and only a pending one of source
     * bank; {@link #deliver} never deletes.
     */
    public BankDeliveryReport deliverFromBank(long accountId, Collection<DeliveredTransaction> batch, LocalDate coveredFrom) {
        return deliverFromBank(accountId, batch, coveredFrom, true);
    }

    /**
     * Like {@link #deliverFromBank(long, Collection, LocalDate)}; with {@code complete} false the batch is stored but no pending
     * row is removed or marked: a fetch from which a transaction was refused is not a complete picture of what the bank reports
     * (the refused one may be the booked version of a pending row).
     */
    public BankDeliveryReport deliverFromBank(long accountId, Collection<DeliveredTransaction> batch, LocalDate coveredFrom,
            boolean complete) {
        Objects.requireNonNull(batch);
        return inTransaction.execute(status -> {
            Tally tally = store(accountId, Source.BANK, batch.stream(), coveredFrom);
            String now = Instant.now(clock).toString();
            int removed = 0;
            int kept = 0;
            if (!complete) {
                return new BankDeliveryReport(tally.report(), 0, 0);
            }
            List<PendingRow> pending = jdbc.sql("""
                            select t.id, t.no_longer_reported_at,
                                   (n.transaction_id is not null or h.transaction_id is not null or sp.transaction_id is not null
                                    or m.transaction_id is not null) as has_note
                            from transactions t left join transaction_note n on n.transaction_id = t.id
                                 left join transaction_category h on h.transaction_id = t.id
                                 left join transaction_no_category m on m.transaction_id = t.id
                                 left join transaction_split sp on sp.transaction_id = t.id
                            where t.account_id = ? and t.status = 'pending' and t.source = 'bank' and t.booking_date >= ?
                            """)
                    .params(accountId, coveredFrom == null ? "0000-01-01" : coveredFrom.toString())
                    .query((rs, row) -> new PendingRow(rs.getLong("id"), rs.getString("no_longer_reported_at") != null, rs.getInt("has_note") == 1))
                    .list();
            for (PendingRow row : pending) {
                if (tally.touched.contains(row.id())) {
                    continue;
                }
                if (!row.hasNote()) {
                    jdbc.sql("delete from transactions where id = ?").param(row.id()).update();
                    removed++;
                } else {
                    if (!row.flagged()) {
                        jdbc.sql("update transactions set no_longer_reported_at = ? where id = ?").params(now, row.id()).update();
                    }
                    kept++;
                }
            }
            return new BankDeliveryReport(tally.report(), removed, kept);
        });
    }

    /**
     * The delivery of the private-expenses source (issue #117) after an answer that was valid: stores the expenses on the account of
     * that source like {@link #deliver} (identity is the source's own id, kept as the reference, so a changed expense is updated in place
     * and what the owner entered on it stays), brings back the ones that had been marked removed, and marks removed the stored ones
     * dated on or after {@code from} that the answer no longer lists: {@code no_longer_reported_at} is set, nothing is ever deleted, and
     * the owner's note, category and split stay. All in one database transaction.
     *
     * <p>With {@link Removal#GUARDED} an answer that would mark every counted expense of its window removed, or more than
     * {@value #MAX_UNCONFIRMED_REMOVALS}, writes nothing at all and says so ({@link BookkeepingDeliveryReport#applied()} false).
     * An expense dated before {@code from} is never marked: the answer says nothing about it.
     *
     * @throws TransactionException {@code NOT_FOUND} for an unknown account, {@code ARCHIVED} for an archived one
     */
    public BookkeepingDeliveryReport deliverFromBookkeeping(long accountId, Collection<DeliveredTransaction> batch, LocalDate from,
            Removal removal) {
        Objects.requireNonNull(batch);
        Objects.requireNonNull(from);
        return inTransaction.execute(status -> {
            // The first statement is a write, so the single SQLite writer is taken (and waited for) up front; it changes nothing.
            jdbc.sql("update account set transactions_delivered_at = transactions_delivered_at where id = ?").param(accountId).update();
            Set<String> answered = new HashSet<>();
            for (DeliveredTransaction delivered : batch) {
                answered.add(delivered.reference() == null ? null : delivered.reference().strip());
            }
            record Listed(long id, String reference, boolean removed) {
            }
            List<Listed> window = jdbc.sql("select id, reference, no_longer_reported_at is not null as removed from transactions "
                            + "where account_id = ? and booking_date >= ?")
                    .params(accountId, from.toString())
                    .query((rs, row) -> new Listed(rs.getLong("id"), rs.getString("reference"), rs.getInt("removed") == 1))
                    .list();
            int counted = (int) window.stream().filter(row -> !row.removed()).count();
            int wouldRemove = (int) window.stream().filter(row -> !row.removed() && !answered.contains(row.reference())).count();
            if (removal == Removal.GUARDED && wouldRemove > 0 && (wouldRemove > MAX_UNCONFIRMED_REMOVALS || wouldRemove == counted)) {
                return BookkeepingDeliveryReport.held(wouldRemove);
            }
            Set<Long> removedBefore = new HashSet<>(jdbc.sql("select id from transactions where account_id = ? and no_longer_reported_at is not null")
                    .param(accountId).query(Long.class).list());
            Tally tally = store(accountId, Source.BOOKKEEPING, batch.stream());
            int restored = (int) removedBefore.stream().filter(tally.touched::contains).count();
            String now = Instant.now(clock).toString();
            int removed = 0;
            for (Listed row : window) {
                if (!row.removed() && !tally.touched.contains(row.id())) {
                    jdbc.sql("update transactions set no_longer_reported_at = ? where id = ?").params(now, row.id()).update();
                    removed++;
                }
            }
            return new BookkeepingDeliveryReport(tally.report(), removed, restored, wouldRemove, true);
        });
    }

    /** How many transactions the account holds, removed ones included (the private-expenses status). */
    public long storedCount(long accountId) {
        return once(() -> jdbc.sql("select count(*) from transactions where account_id = ?").param(accountId).query(Long.class).single(),
                this, "storedCount", accountId);
    }

    /** How many transactions of the account are counted, that is not marked as no longer reported (the private-expenses source change, issue #681). */
    public long countedCount(long accountId) {
        return jdbc.sql("select count(*) from transactions where account_id = ? and no_longer_reported_at is null").param(accountId).query(Long.class)
                .single();
    }

    /**
     * Marks every counted transaction of the account as no longer reported, as of now, and returns how many (issue #681: the owner says the
     * private-expenses source is another one). The same mark a delivery sets: nothing is deleted, and the note, category, split and advances stay;
     * a later delivery that lists the same reference brings the transaction back. Joins the caller's transaction when there is one.
     */
    public int markAllNoLongerReported(long accountId) {
        String now = Instant.now(clock).toString();
        return jdbc.sql("update transactions set no_longer_reported_at = ? where account_id = ? and no_longer_reported_at is null")
                .params(now, accountId)
                .update();
    }

    /**
     * How many counted transactions of the account have a split that was made for another amount (the rule of issue #99: the amounts
     * differ), worked out when read: the private-expenses status says so, a delivery rescales nothing.
     */
    public long splitMismatches(long accountId) {
        return jdbc.sql("select count(*) from transactions t join transaction_split s on s.transaction_id = t.id "
                        + "where t.account_id = ? and t.no_longer_reported_at is null and t.amount_cents <> s.amount_cents")
                .param(accountId).query(Long.class).single();
    }

    private record PendingRow(long id, boolean flagged, boolean hasNote) {
    }

    private Tally store(long accountId, Source source, Stream<DeliveredTransaction> batch) {
        return store(accountId, source, batch, null);
    }

    /** {@code coveredFrom} as in {@link #deliverFromBank}; only the bank's references are read with it. */
    private Tally store(long accountId, Source source, Stream<DeliveredTransaction> batch, LocalDate coveredFrom) {
        String now = Instant.now(clock).toString();
        // The first statement is a write, so the single SQLite writer is taken (and waited for) up front
        // instead of upgrading a read lock halfway, which could fail at once.
        int touched = jdbc.sql("update account set transactions_delivered_at = ? where id = ? and archived = 0")
                .params(now, accountId)
                .update();
        if (touched == 0) {
            boolean exists = jdbc.sql("select count(*) from account where id = ?").param(accountId).query(Integer.class).single() > 0;
            throw new TransactionException(exists ? TransactionException.Reason.ARCHIVED : TransactionException.Reason.NOT_FOUND);
        }
        Tally tally = new Tally();
        Map<String, Integer> identical = new HashMap<>();
        // Only a bank repeats a reference: a CSV import refuses such a row and the bookkeeping source's reference is its own id.
        List<DeliveredTransaction> items = source == Source.BANK ? batch.toList() : null;
        Shared shared = items == null ? new Shared(Set.of(), Set.of(), LocalDate.MIN) : new Shared(repeatedReferences(items),
                items.stream().map(t -> withoutItsDate(t.reference(), t.amountCents(), t.counterpartyName(), t.description())).collect(java.util.stream.Collectors.toSet()), coveredFrom != null ? coveredFrom
                : items.stream().map(DeliveredTransaction::bookingDate).min(LocalDate::compareTo).orElse(LocalDate.MIN));
        // Two passes, so the order of the batch decides nothing: first every item is matched to a stored row (by reference or
        // fingerprint) or inserted; only then does a booked item that is left take over a pending row nobody in this batch claimed.
        List<DeliveredTransaction> deferred = new ArrayList<>();
        (items == null ? batch : items.stream()).forEachOrdered(delivered -> {
            if (!storeOne(accountId, source, delivered, now, identical, shared, tally, false)) {
                deferred.add(delivered);
            }
        });
        deferred.forEach(delivered -> storeOne(accountId, source, delivered, now, identical, shared, tally, true));
        if (tally.rulesReset > 0) {
            LOG.info("Set {} transactions back for the category rules", tally.rulesReset);
        }
        return tally;
    }

    /** What a bank's batch says about its references: the ones it gives to transactions that differ, what it lists ({@link #withoutItsDate}), and its first day. */
    private record Shared(Set<String> repeated, Set<String> listed, LocalDate from) {
    }

    /** The references this batch gives to transactions that differ: they name no single transaction, so each of those is told apart by its fingerprint. */
    private static Set<String> repeatedReferences(List<DeliveredTransaction> batch) {
        Map<String, String> seen = new HashMap<>();
        Set<String> repeated = new HashSet<>();
        for (DeliveredTransaction t : batch) {
            String reference = blankToNull(t.reference());
            if (reference == null || !Regional.currency().equals(t.currency())) {
                continue;
            }
            // Per status: one transaction may be listed both as pending and as booked, under one reference and with another date.
            String fingerprint = fingerprint(t.bookingDate().toString(), t.amountCents(), t.counterpartyName(), t.description());
            String earlier = seen.putIfAbsent(t.status().code() + "\n" + reference, fingerprint);
            if (earlier != null && !earlier.equals(fingerprint)) {
                repeated.add(reference);
            }
        }
        return repeated;
    }

    /**
     * Whether the row stored under the reference of {@code delivered} is another transaction, because the bank used the reference twice
     * (docs/decisions/6-enable-banking.md: a reference is not guaranteed to be unique). In a batch that repeats it, only the same
     * fingerprint is the same transaction. Otherwise the bank may have corrected the one it names: the same day with the same amount or
     * counterparty, or the same amount and counterparty at most {@link #PENDING_TAKEOVER_DAYS} days apart. The latter only when the stored day is
     * one this batch lists: otherwise the stored one was not asked for, so that it is missing says nothing. A pending row may change its date and one of the two.
     */
    private static boolean isAnotherTransaction(Fields stored, Fields delivered, Shared shared) {
        if (fingerprint(stored).equals(fingerprint(delivered))) {
            return false;
        }
        boolean storedBooked = TransactionStatus.BOOKED.code().equals(stored.status());
        boolean deliveredBooked = TransactionStatus.BOOKED.code().equals(delivered.status());
        if (storedBooked && !deliveredBooked) {
            return false; // a late pending delivery changes nothing, see storeOne
        }
        if (shared.repeated().contains(delivered.reference())) {
            return true;
        }
        boolean sameAmount = stored.amountCents() == delivered.amountCents();
        boolean sameCounterparty = normalise(stored.counterpartyName()).equals(normalise(delivered.counterpartyName()));
        if (!storedBooked) {
            String pending = withoutItsDate(delivered.reference(), stored.amountCents(), stored.counterpartyName(), stored.description());
            if (shared.listed().contains(pending) && !pending.equals(withoutItsDate(delivered.reference(), delivered.amountCents(),
                    delivered.counterpartyName(), delivered.description()))) {
                return true; // the bank lists the pending one too, still pending or booked by now
            }
            return !sameAmount && !sameCounterparty;
        }
        long days = daysApart(stored, delivered);
        return !(days == 0 && (sameAmount || sameCounterparty) || days <= PENDING_TAKEOVER_DAYS && sameAmount && sameCounterparty
                && !LocalDate.parse(stored.bookingDate()).isBefore(shared.from()));
    }

    /** What stays the same when a pending transaction is booked under its reference. */
    private static String withoutItsDate(String reference, long amountCents, String counterparty, String description) {
        return blankToNull(reference) + "\n" + amountCents + "\n" + normalise(counterparty) + "\n" + normalise(description);
    }

    private static long daysApart(Fields a, Fields b) {
        return Math.abs(ChronoUnit.DAYS.between(LocalDate.parse(a.bookingDate()), LocalDate.parse(b.bookingDate())));
    }

    /** Stores one item; false (nothing done) when it is a booked item with an unknown reference and the take-over pass has not come yet. */
    private boolean storeOne(long accountId, Source source, DeliveredTransaction t, String now, Map<String, Integer> identical,
            Shared references, Tally tally, boolean takeOverPass) {
        if (!Regional.currency().equals(t.currency())) {
            tally.refused++;
            return true;
        }
        Fields fields = new Fields(
                t.bookingDate().toString(),
                t.valueDate() == null ? null : t.valueDate().toString(),
                t.amountCents(),
                blankToNull(t.counterpartyName()),
                compactIban(t.counterpartyIban()),
                t.description() == null ? "" : t.description().strip(),
                t.status().code(),
                source.code(),
                blankToNull(t.reference()),
                t.raw() == null ? "" : t.raw());
        String fingerprint = fingerprint(fields);

        Stored stored;
        boolean claimed = false;
        int occurrence = 1;
        boolean shared = false; // the reference belongs to another stored transaction, so this one is kept without it
        if (fields.reference() != null) {
            stored = byReference(accountId, fields.reference());
            if (source == Source.BANK && (stored == null || !fingerprint(stored.fields()).equals(fingerprint))) {
                List<Stored> sharing = sharingReference(accountId, fields.reference());
                Stored own = sameAmong(sharing, stored, fields, fingerprint, references, tally.touched);
                if (stored == null) {
                    // The one that held the reference let go of it (removed as no longer reported, or booked under another): this row takes it.
                    stored = own;
                } else if (own != null || isAnotherTransaction(stored.fields(), fields, references)
                        || isBookedNow(accountId, sharing, fields, tally.touched)) {
                    shared = true;
                    fields = fields.withReference(null);
                    stored = own != null ? own : withoutReference(accountId, fingerprint, t.reference().strip());
                }
            }
            if (stored == null && t.status() == TransactionStatus.BOOKED) {
                if (!takeOverPass) {
                    return false;
                }
                stored = pendingToTakeOver(accountId, fields, tally.touched);
                claimed = stored != null;
                if (shared && claimed && t.reference().strip().equals(stored.fields().reference())) {
                    shared = false; // it is the holder itself that is booked now, so it keeps the reference
                    fields = fields.withReference(stored.fields().reference());
                }
            }
        } else {
            occurrence = identical.merge(fingerprint, 1, Integer::sum);
            stored = byFingerprint(accountId, fingerprint, occurrence);
        }

        // Kept without a reference from now on, or under another fingerprint: it needs a place of its own among the identical rows without one.
        boolean newPlace = shared && (stored == null || stored.fields().reference() != null || !fingerprint(stored.fields()).equals(fingerprint));
        if (newPlace) {
            occurrence = freePlace(accountId, fingerprint);
        }

        // The clean layer of what is delivered now (issue #81); never part of the identity above.
        Cleaned clean = CleanText.derive(fields.counterpartyName(), fields.counterpartyIban(), fields.description());
        if (stored == null) {
            KeyHolder key = new GeneratedKeyHolder();
            jdbc.sql("""
                            insert into transactions (account_id, booking_date, value_date, amount_cents, counterparty_name,
                                counterparty_iban, description, status, source, reference, fingerprint, occurrence, raw,
                                first_seen_at, last_seen_at, dated_by_fetch,
                                clean_counterparty, clean_counterparty_iban, clean_description, clean_pattern, clean_version, currency)
                            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """)
                    .params(accountId, fields.bookingDate(), fields.valueDate(), fields.amountCents(), fields.counterpartyName(),
                            fields.counterpartyIban(), fields.description(), fields.status(), fields.source(), fields.reference(),
                            fingerprint, occurrence, fields.raw(), now, now, t.datedByFetch() && t.status() == TransactionStatus.PENDING ? 1 : 0,
                            clean.counterparty(), clean.counterpartyIban(), clean.description(), clean.pattern(), CleanText.VERSION, t.currency())
                    .update(key);
            tally.touched.add(key.getKey().longValue());
            tally.added++;
            return true;
        }
        tally.touched.add(stored.id());
        // Delivered again, so no longer "not reported".
        jdbc.sql("update transactions set no_longer_reported_at = null where id = ? and no_longer_reported_at is not null")
                .param(stored.id())
                .update();
        boolean wasBooked = TransactionStatus.BOOKED.code().equals(stored.fields().status());
        if (wasBooked && t.status() == TransactionStatus.PENDING) {
            // A booked transaction stays as it is, whatever a late or repeated pending delivery says.
            jdbc.sql("update transactions set last_seen_at = ? where id = ?").params(now, stored.id()).update();
            tally.known++;
            return true;
        }
        // A delivery without a reference never erases the reference a row already has.
        Fields wanted = fields.reference() == null && !shared ? fields.withReference(stored.fields().reference()) : fields;
        if (wanted.equals(stored.fields())) {
            jdbc.sql("update transactions set last_seen_at = ? where id = ?").params(now, stored.id()).update();
            tally.known++;
            return true;
        }
        // A field the category rules read changes (issue #143): the rule result of this row is out of date, so the rules look at it
        // again (CategoryService.categoriseNew). Only rules_checked is written (also under a hand choice or a split, #271), and never on a row marked "no category".
        String newShown = clean.description() != null ? clean.counterparty() : wanted.counterpartyName();
        String newDescription = clean.description() != null ? clean.description() : wanted.description();
        String newIban = clean.counterpartyIban() != null ? clean.counterpartyIban() : wanted.counterpartyIban();
        tally.rulesReset += jdbc.sql("update transactions as t set rules_checked = 0 where t.id = ? and t.rules_checked = 1 and "
                        + RULES_MAY_RESET_WHERE
                        + " and (" + SHOWN_NOW + " is not ? or coalesce(t.clean_description, t.description) is not ?"
                        + " or coalesce(t.clean_counterparty_iban, t.counterparty_iban) is not ? or " + DIRECTION_NOW + " <> ?"
                        // The bookkeeping hint (issue #171) is read from the new raw, the same way HINT_NOW reads the stored one.
                        + " or " + HINT_NOW + " is not (case when ? = 'bookkeeping' and json_valid(?) then json_extract(?, '$.category_hint') end))")
                .params(stored.id(), newShown, newDescription, newIban, Long.signum(wanted.amountCents()), wanted.source(), wanted.raw(), wanted.raw())
                .update();
        jdbc.sql("""
                        update transactions set booking_date = ?, value_date = ?, amount_cents = ?, counterparty_name = ?,
                            counterparty_iban = ?, description = ?, status = ?, source = ?, reference = ?, fingerprint = ?, occurrence = coalesce(?, occurrence),
                            raw = ?, last_seen_at = ?, claimed_pending = max(claimed_pending, ?),
                            dated_by_fetch = case when ? = 1 then dated_by_fetch else 0 end,
                            clean_counterparty = ?, clean_counterparty_iban = ?, clean_description = ?, clean_pattern = ?, clean_version = ?
                        where id = ?
                        """)
                .params(wanted.bookingDate(), wanted.valueDate(), wanted.amountCents(), wanted.counterpartyName(),
                        wanted.counterpartyIban(), wanted.description(), wanted.status(), wanted.source(), wanted.reference(),
                        fingerprint, newPlace ? occurrence : null, wanted.raw(), now, claimed ? 1 : 0, t.datedByFetch() && t.status() == TransactionStatus.PENDING ? 1 : 0,
                        clean.counterparty(), clean.counterpartyIban(), clean.description(), clean.pattern(), CleanText.VERSION, stored.id())
                .update();
        tally.updated++;
        return true;
    }

    private Stored byReference(long accountId, String reference) {
        return jdbc.sql(STORED + " where account_id = ? and reference = ?")
                .params(accountId, reference)
                .query(TransactionService::stored)
                .optional()
                .orElse(null);
    }

    /** The rows stored without this reference because another transaction held it: their {@code raw} still names it. */
    private List<Stored> sharingReference(long accountId, String reference) {
        return jdbc.sql(STORED + " where account_id = ? and source = 'bank' and reference is null"
                        + " and json_extract(case when json_valid(raw) then raw end, '$.entry_reference') = ? order by booking_date, id")
                .params(accountId, reference)
                .query(TransactionService::stored)
                .list();
    }

    /**
     * Which of the rows that share the reference with {@code holder} is the delivered transaction: the one with the same fingerprint, or the booked
     * one the bank corrected ({@link #isAnotherTransaction}) when that is closer in date than the holder ({@code null}: no row holds it now). Null when
     * it is none of them.
     */
    private static Stored sameAmong(List<Stored> sharing, Stored holder, Fields delivered, String fingerprint, Shared references, Set<Long> touched) {
        for (Stored row : sharing) {
            if (fingerprint(row.fields()).equals(fingerprint)) {
                return row;
            }
        }
        if (!TransactionStatus.BOOKED.code().equals(delivered.status())) {
            return null;
        }
        long holderDays = holder == null || isAnotherTransaction(holder.fields(), delivered, references) ? Long.MAX_VALUE : daysApart(holder.fields(), delivered);
        return sharing.stream()
                .filter(row -> TransactionStatus.BOOKED.code().equals(row.fields().status()) && !touched.contains(row.id()))
                .filter(row -> !isAnotherTransaction(row.fields(), delivered, references) && daysApart(row.fields(), delivered) < holderDays)
                .min(Comparator.comparingLong(row -> daysApart(row.fields(), delivered)))
                .orElse(null);
    }

    /** Whether the delivered booked transaction is a pending one of {@code sharing}; the take-over itself waits for the second pass, like every other. */
    private boolean isBookedNow(long accountId, List<Stored> sharing, Fields delivered, Set<Long> touched) {
        if (sharing.isEmpty() || !TransactionStatus.BOOKED.code().equals(delivered.status())) {
            return false;
        }
        Stored pending = pendingToTakeOver(accountId, delivered, touched);
        return pending != null && sharing.stream().anyMatch(row -> row.id() == pending.id());
    }

    /**
     * The row without a reference that has this fingerprint: identical deliveries of it are one transaction. Not one whose {@code raw} names another
     * reference: that is a second, equal payment.
     */
    private Stored withoutReference(long accountId, String fingerprint, String reference) {
        return jdbc.sql(STORED + " where account_id = ? and reference is null and fingerprint = ?"
                        + " and coalesce(json_extract(case when json_valid(raw) then raw end, '$.entry_reference'), ?) = ? order by occurrence limit 1")
                .params(accountId, fingerprint, reference, reference)
                .query(TransactionService::stored)
                .optional()
                .orElse(null);
    }

    /** The next free place among the identical rows without a reference: the unique index allows one row a place. */
    private int freePlace(long accountId, String fingerprint) {
        return jdbc.sql("select coalesce(max(occurrence), 0) + 1 from transactions where account_id = ? and fingerprint = ? and reference is null")
                .params(accountId, fingerprint)
                .query(Integer.class)
                .single();
    }

    private Stored byFingerprint(long accountId, String fingerprint, int occurrence) {
        // A row that was pending and became booked under a reference keeps its place, so that pending
        // deliveries of the identical ones still left over line up with the rows still pending.
        return jdbc.sql(STORED + " where account_id = ? and (reference is null or claimed_pending = 1) and fingerprint = ? and occurrence = ? limit 1")
                .params(accountId, fingerprint, occurrence)
                .query(TransactionService::stored)
                .optional()
                .orElse(null);
    }

    /**
     * The one rule for a pending transaction that arrives as booked under a new reference: it is the oldest
     * pending transaction of the same account with the same amount, the same counterparty and the same
     * description (normalised), dated on or before the booking date and at most
     * {@link #PENDING_TAKEOVER_DAYS} days before it. A pending row whose date is only the day it was fetched (the bank
     * gave it none: {@code dated_by_fetch}) may also be dated up to that many days <em>after</em> the booking date,
     * because the real date of the purchase can be before the day it was first seen. A row this batch already delivered
     * or matched is never taken over: the bank lists it as a transaction of its own, so an identical second purchase
     * stays a second row. The row keeps its identity, and with it the owner's note.
     */
    private Stored pendingToTakeOver(long accountId, Fields booked, Set<Long> touched) {
        LocalDate date = LocalDate.parse(booked.bookingDate());
        String counterparty = normalise(booked.counterpartyName());
        String description = normalise(booked.description());
        return jdbc.sql(STORED + " where account_id = ? and status = 'pending' and amount_cents = ? and booking_date >= ?"
                        + " and (booking_date <= ? or (dated_by_fetch = 1 and booking_date <= ?)) order by booking_date, occurrence, id")
                .params(accountId, booked.amountCents(), date.minusDays(PENDING_TAKEOVER_DAYS).toString(), date.toString(),
                        date.plusDays(PENDING_TAKEOVER_DAYS).toString())
                .query(TransactionService::stored)
                .list()
                .stream()
                .filter(row -> !touched.contains(row.id()))
                .filter(row -> normalise(row.fields().counterpartyName()).equals(counterparty)
                        && normalise(row.fields().description()).equals(description))
                .findFirst()
                .orElse(null);
    }

    /**
     * The date of the oldest pending bank transaction of the account with this amount, counterparty and description
     * (normalised): used for a pending item the bank gave no date at all, so that it keeps the day it was first seen
     * instead of becoming a new row every day, with the owner's note left behind on the old one.
     */
    public Optional<LocalDate> pendingBankDate(long accountId, long amountCents, String counterparty, String description) {
        String wantedCounterparty = normalise(counterparty);
        String wantedDescription = normalise(description);
        return jdbc.sql("select booking_date, counterparty_name, description from transactions where account_id = ? and status = 'pending'"
                        + " and source = 'bank' and amount_cents = ? order by booking_date, id")
                .params(accountId, amountCents)
                .query((rs, row) -> new String[] {rs.getString("booking_date"), rs.getString("counterparty_name"), rs.getString("description")})
                .list()
                .stream()
                .filter(r -> normalise(r[1]).equals(wantedCounterparty) && normalise(r[2]).equals(wantedDescription))
                .map(r -> LocalDate.parse(r[0]))
                .findFirst();
    }

    // ----- reading

    /** Newest booking date first, then the last stored first. {@code page} counts from 0. */
    public TransactionPage forAccount(long accountId, int page) {
        return forAccount(accountId, TransactionSort.DEFAULT, page);
    }

    /** The same in the order of {@code sort} (issue #488); ties end with the newest booking date and the highest id. */
    public TransactionPage forAccount(long accountId, TransactionSort sort, int page) {
        return page(" where t.account_id = ?", List.of(accountId), orderPage(sort), page);
    }

    /** The same, across all accounts, archived ones included: their history is kept. */
    public TransactionPage all(int page) {
        return search(TransactionFilter.none(), page);
    }

    /**
     * The transactions that match the filter, newest booking date first, one page. Everything runs in the database with the
     * values bound as parameters: nothing is loaded that is not on the page.
     */
    public TransactionPage search(TransactionFilter filter, int page) {
        return search(filter, TransactionSort.DEFAULT, page);
    }

    /** The same in the order of {@code sort} (issue #397); ties end with the newest booking date and the highest id. */
    public TransactionPage search(TransactionFilter filter, TransactionSort sort, int page) {
        Where where = where(filter);
        return page(where.sql(), where.params(), orderPage(sort), page);
    }

    /**
     * What the filtered set comes to, worked out by the database (issue #84). Only booked transactions are added. With a category filter, a
     * split row (issue #99) adds only the parts that have that category (the same category in two parts adds both); every other row adds its
     * amount. Each row is counted once. A row the source no longer reports (a private expense removed in the bookkeeping tool, issue #117)
     * adds nothing; a refund of a private expense is stored positive and lowers the outgoing total: it is never income.
     */
    public TransactionTotals totals(TransactionFilter filter) {
        Where where = where(filter);
        List<Object> params = new ArrayList<>();
        String amount = "t.amount_cents";
        if (filter.categoryId() != null && filter.categoryId() != TransactionFilter.NO_CATEGORY) {
            amount = "case when exists (select 1 from transaction_split sp where sp.transaction_id = t.id)"
                    + " then (select coalesce(sum(p.amount_cents), 0) from transaction_split_part p where p.transaction_id = t.id and p.category_id = ?)"
                    + " else t.amount_cents end";
            // The expression stands four times in the query, each with its own bound value.
            for (int i = 0; i < 4; i++) {
                params.add(filter.categoryId());
            }
        } else if (filter.categoryId() != null && filter.categoryId() == TransactionFilter.NO_CATEGORY) {
            // A split row adds only its parts without a category (issue #258); no value is bound.
            amount = "case when exists (select 1 from transaction_split sp where sp.transaction_id = t.id)"
                    + " then (select coalesce(sum(n.amount_cents), 0) from split_no_category_part n where n.transaction_id = t.id)"
                    + " else t.amount_cents end";
        }
        params.addAll(where.params());
        return jdbc.sql("""
                        select count(*) as n,
                               coalesce(sum(case when t.status = 'pending' then 1 else 0 end), 0) as pending,
                               coalesce(sum(case when t.status = 'booked' and t.is_transfer = 0 and t.no_longer_reported_at is null
                                                 and a.source <> 'bookkeeping' and AMOUNT > 0 then AMOUNT else 0 end), 0) as incoming,
                               coalesce(sum(case when t.status = 'booked' and t.is_transfer = 0 and t.no_longer_reported_at is null
                                                 and (AMOUNT < 0 or a.source = 'bookkeeping') then AMOUNT else 0 end), 0) as outgoing,
                               coalesce(sum(case when t.status = 'booked' and t.is_transfer = 1 then 1 else 0 end), 0) as transfers
                        from transactions t
                        join account a on a.id = t.account_id
                        """.replace("AMOUNT", "(" + amount + ")") + where.sql())
                .params(params)
                .query((rs, row) -> new TransactionTotals(rs.getLong("n"), rs.getLong("pending"), Money.ofCents(rs.getLong("incoming")),
                        Money.ofCents(rs.getLong("outgoing")), rs.getLong("transfers")))
                .single();
    }

    /**
     * What the advance repayments linked to an incoming row (alias {@code t}) add up to, in cents (issue #518): 0 when it is linked to none. The one
     * piece of SQL that says how much of a row was paid back; what is left of the row ({@code t.amount_cents - this}) counts as it would without the
     * link: as income, or as a refund when it has a category.
     */
    public static final String PAID_BACK_CENTS = "coalesce((select sum(r.amount_cents) from advance_settlement r where r.transaction_id = t.id), 0)";

    /**
     * What is in the review inbox (issue #92): booked, not removed in its source (issue #117), no category (and not "no category") chosen by the owner, none from a rule, no split (issue #99), not wholly linked as the repayment of
     * advances (issue #156, #518) and not left out by the owner. A
     * pending row is not in it (a bank sync may remove it). The one {@code where} of the inbox page, its count and the writes of a
     * remembered rule ({@code CategoryService}), on the alias {@code t}.
     */
    public static final String REVIEW_INBOX_WHERE = """
            t.status = 'booked' and t.no_longer_reported_at is null and t.rule_category_id is null
              and not exists (select 1 from transaction_category h where h.transaction_id = t.id)
              and not exists (select 1 from transaction_no_category m where m.transaction_id = t.id)
              and not exists (select 1 from transaction_split sp where sp.transaction_id = t.id)
              and (not exists (select 1 from advance_settlement r where r.transaction_id = t.id) or t.amount_cents > %s)
              and not exists (select 1 from transaction_review_skip s where s.transaction_id = t.id)""".formatted(PAID_BACK_CENTS);

    /**
     * What the review inbox lists and counts (issue #309): {@link #REVIEW_INBOX_WHERE} for a row booked on or after the inbox start date. The
     * date is read inside the query, so nothing is cached across a restore. The remembered-rule writes and "would also catch N" keep
     * {@link #REVIEW_INBOX_WHERE}: the rules apply to older rows too.
     */
    public static final String INBOX_LISTED_WHERE = REVIEW_INBOX_WHERE
            + " and t.booking_date >= (select start_date from review_inbox_start where id = 1)";

    /**
     * The older rows the inbox does not list (issue #309, #311, #420): {@link #REVIEW_INBOX_WHERE} for a row booked before the inbox start
     * date and not a transfer between own accounts (it has no category, issue #96), on the alias {@code t}. The count of the inbox line and
     * the history clean-up read it, so they never disagree about which rows are meant. The inbox itself still lists a transfer row.
     */
    public static final String OLDER_UNCATEGORISED_WHERE = REVIEW_INBOX_WHERE
            + " and t.is_transfer = 0 and t.booking_date < (select start_date from review_inbox_start where id = 1)";

    /**
     * The rows filed automatically because their payee is familiar (docs/decisions/file-familiar-payments.md), on the alias {@code t}: a category
     * in the rule columns without a rule, and nothing the owner set on top of it.
     */
    private static final String FILED_WHERE = """
            t.rule_category_id is not null and t.rule_id is null and t.is_transfer = 0 and t.no_longer_reported_at is null
              and not exists (select 1 from transaction_category h where h.transaction_id = t.id)
              and not exists (select 1 from transaction_split sp where sp.transaction_id = t.id)""";

    /**
     * Which rows the category rules may look at again when a field they read changes (issue #143, widened by #271), on the alias {@code t}:
     * every row except one with a "no category" mark (issue #144), which keeps its rule columns empty and its check flag. A row with a rule
     * category, with no category at all, with a category chosen by hand or with a split qualifies: the rule columns are derived data, also
     * under the owner's choice, and only {@code rules_checked} is written, so the choice itself is never touched (hard rule 10). A mark
     * "leave uncategorised" (issue #92) does not stop it; it only keeps the row out of the inbox.
     */
    static final String RULES_MAY_RESET_WHERE = """
            not exists (select 1 from transaction_no_category m where m.transaction_id = t.id)""";

    /** What the category rules read as the counterparty of a row ({@code CategoryService.ROW_SELECT}), on the alias {@code t}. */
    public static final String SHOWN_NOW = "(case when t.clean_description is not null then t.clean_counterparty else t.counterparty_name end)";

    /**
     * The {@code category_hint} the category rules read (issue #171): only a row from the bookkeeping tool has one, in its stored {@code raw}
     * (an expense object as JSON). The {@code case} keeps {@code json_extract} off the {@code raw} of every other row, which need not be JSON, and {@code json_valid} off a damaged one.
     * On the alias {@code t}.
     */
    public static final String HINT_NOW = "(case when t.source = 'bookkeeping' and json_valid(t.raw) then json_extract(t.raw, '$.category_hint') end)";

    /** The direction the category rules read: below zero, zero, above zero; on the alias {@code t}. */
    public static final String DIRECTION_NOW = "(case when t.amount_cents < 0 then -1 when t.amount_cents > 0 then 1 else 0 end)";

    /** The review inbox, newest booking date first, one page of {@link #PAGE_SIZE}. {@code page} counts from 0. */
    public TransactionPage reviewInbox(int page) {
        return page(" where " + INBOX_LISTED_WHERE, List.of(), page);
    }

    /**
     * The inbox row at one position of the order the page lists them in (issue #725: the one-at-a-time view): the same {@code where} and order as
     * {@link #reviewInbox}, one row. {@code position} counts from 0; a negative one is read as 0. Empty when the inbox is shorter than that.
     */
    public java.util.Optional<Transaction> reviewInboxAt(int position) {
        return jdbc.sql(SELECT + " where " + INBOX_LISTED_WHERE + " order by t.booking_date desc, t.id desc limit 1 offset ?")
                .param((long) Math.max(0, position))
                .query((rs, row) -> transaction(rs))
                .optional();
    }

    /**
     * Up to {@code limit} inbox rows from {@code position} on (issue #742: the "Up next" list of the card): the same {@code where} and order as
     * {@link #reviewInboxAt}. {@code position} counts from 0; a negative one is read as 0. Empty when the inbox is shorter than that.
     */
    public List<Transaction> reviewInboxFrom(int position, int limit) {
        return jdbc.sql(SELECT + " where " + INBOX_LISTED_WHERE + " order by t.booking_date desc, t.id desc limit ? offset ?")
                .param((long) Math.max(0, limit))
                .param((long) Math.max(0, position))
                .query((rs, row) -> transaction(rs))
                .list();
    }

    /**
     * How many transactions the owner answered on {@code day} (issue #742, "done today"): rows booked on or after the inbox start date with a hand
     * category, a hand "no category", a "leave uncategorised" mark or a split whose {@code set_at} falls on that day in the clock's zone. A row
     * counts once however many of those it has; a rule's category has no {@code set_at} and does not count. {@code set_at} is an {@code Instant}
     * text with a varying number of fraction digits, so the database only narrows it by a date prefix one day early and the day itself is decided
     * here, after parsing.
     */
    public long reviewAnsweredOn(LocalDate day) {
        String from = day.minusDays(1).toString();
        Set<Long> answered = new HashSet<>();
        for (String table : List.of("transaction_category", "transaction_no_category", "transaction_review_skip", "transaction_split")) {
            jdbc.sql("select a.transaction_id, a.set_at from " + table + " a join transactions t on t.id = a.transaction_id"
                    + " where a.set_at >= ? and t.booking_date >= (select start_date from review_inbox_start where id = 1)")
                    .param(from)
                    .query((rs, row) -> new Object[] {rs.getLong(1), rs.getString(2)})
                    .list()
                    .forEach(r -> {
                        if (Instant.parse((String) r[1]).atZone(zone()).toLocalDate().equals(day)) {
                            answered.add((Long) r[0]);
                        }
                    });
        }
        return answered.size();
    }

    /** How many transactions wait in the review inbox: the same {@code where} as the page, worked out by the database. */
    public long reviewInboxCount() {
        return jdbc.sql("select count(*) from transactions t where " + INBOX_LISTED_WHERE).query(Long.class).single();
    }

    /** The newest {@code limit} transactions that were filed automatically, newest booking date first. */
    public List<Transaction> filed(int limit) {
        return jdbc.sql(SELECT + " where " + FILED_WHERE + " order by t.booking_date desc, t.id desc limit ?")
                .param(limit)
                .query((rs, row) -> transaction(rs))
                .list();
    }

    /** The transactions {@link #filedCount} counts, each with the category it was filed under, so that a caller can tell which ones a step filed. */
    public Map<Long, Long> filed() {
        Map<Long, Long> filed = new HashMap<>();
        jdbc.sql("select t.id, t.rule_category_id from transactions t where " + FILED_WHERE)
                .query((org.springframework.jdbc.core.RowCallbackHandler) rs -> filed.put(rs.getLong("id"), rs.getLong("rule_category_id")));
        return filed;
    }

    /** How many transactions were filed automatically: what the transactions page lists with that filter. */
    public long filedCount() {
        return jdbc.sql("select count(*) from transactions t where " + FILED_WHERE).query(Long.class).single();
    }

    /**
     * How many rows the history clean-up lists: {@link #OLDER_UNCATEGORISED_WHERE}, booked before the inbox start date, still without a category
     * and not a transfer (issues #309, #420). They are not touched; the inbox shows this count in one line.
     */
    public long olderUncategorisedCount() {
        return jdbc.sql("select count(*) from transactions t where " + OLDER_UNCATEGORISED_WHERE)
                .query(Long.class)
                .single();
    }

    /**
     * How many transactions of the accounts of a scope wait in the review inbox among those booked from {@code from} to {@code to} (both
     * days included): {@link #INBOX_LISTED_WHERE} plus the scope of the account and the booking-date range, every value bound.
     */
    public long reviewInboxCount(Scope scope, LocalDate from, LocalDate to) {
        return jdbc.sql("select count(*) from transactions t join account a on a.id = t.account_id where a.scope = ?"
                        + " and t.booking_date >= ? and t.booking_date <= ? and " + INBOX_LISTED_WHERE)
                .params(scope.code(), from.toString(), to.toString())
                .query(Long.class)
                .single();
    }

    /**
     * The earliest booking date per account, for the accounts that have a booked row that is not a transfer and that its source still
     * reports: how far back the transactions of an account reach (an account without such a row is not in the map).
     */
    public Map<Long, LocalDate> firstBooked() {
        return new HashMap<>(once(this::readFirstBooked, this, "firstBooked"));
    }

    private Map<Long, LocalDate> readFirstBooked() {
        Map<Long, LocalDate> first = new HashMap<>();
        // One step into the index per account, up to its first such row; "min ... group by" reads every transaction there is.
        jdbc.sql("select a.id, (select t.booking_date from transactions t where t.account_id = a.id and t.status = 'booked' and t.is_transfer = 0"
                        + " and t.no_longer_reported_at is null order by t.booking_date, t.id limit 1) as first from account a")
                .query(rs -> {
                    String date = rs.getString("first");
                    if (date != null) {
                        first.put(rs.getLong("id"), LocalDate.parse(date));
                    }
                });
        return first;
    }

    /** The database's plan for the page query of a filter, for the test that says it uses an index and sorts nothing. */
    List<String> queryPlan(TransactionFilter filter) {
        return queryPlan(filter, TransactionSort.DEFAULT);
    }

    /** The same for a sort (issue #397). */
    List<String> queryPlan(TransactionFilter filter, TransactionSort sort) {
        Where where = where(filter);
        List<Object> params = new ArrayList<>(where.params());
        params.add(PAGE_SIZE + 1);
        params.add(0L);
        return jdbc.sql("explain query plan " + SELECT + where.sql() + orderPage(sort))
                .params(params)
                .query((rs, row) -> rs.getString("detail"))
                .list();
    }

    /** Where the last batch of an export stopped: the next one starts after this booking day and id, in the page's order. */
    public record ExportCursor(LocalDate bookingDate, long id) {
    }

    /**
     * The next {@code limit} transactions that match the filter, in the page's order (newest booking date first, then the highest id), after
     * {@code after} (null for the first batch). Keyset paging: the batches stay right when many rows share a booking day, and no offset is
     * counted. The same {@code where} as the page and the totals, with every value bound (the export of issue #103).
     */
    public List<Transaction> exportBatch(TransactionFilter filter, ExportCursor after, int limit) {
        Where where = batchWhere(filter, after, limit);
        return jdbc.sql(SELECT + where.sql() + BATCH_ORDER)
                .params(where.params())
                .query((rs, row) -> transaction(rs))
                .list();
    }

    /** The database's plan for {@link #exportBatch}, for the test that says it uses an index and sorts nothing. */
    List<String> exportBatchPlan(TransactionFilter filter, ExportCursor after, int limit) {
        Where where = batchWhere(filter, after, limit);
        return jdbc.sql("explain query plan " + SELECT + where.sql() + BATCH_ORDER)
                .params(where.params())
                .query((rs, row) -> rs.getString("detail"))
                .list();
    }

    private static final String BATCH_ORDER = " order by t.booking_date desc, t.id desc limit ?";

    /** The filter's {@code where} plus the keyset condition; the last parameter is the limit. */
    private Where batchWhere(TransactionFilter filter, ExportCursor after, int limit) {
        Where where = where(filter);
        List<Object> params = new ArrayList<>(where.params());
        String sql = where.sql();
        if (after != null) {
            sql += (sql.isEmpty() ? " where " : " and ") + "(t.booking_date < ? or (t.booking_date = ? and t.id < ?))";
            params.add(after.bookingDate().toString());
            params.add(after.bookingDate().toString());
            params.add(after.id());
        }
        params.add(limit);
        return new Where(sql, params);
    }

    private static final int SEARCH_TEXT_BATCH = 500;

    private record ToDerive(long id, String counterpartyName, String description, String cleanCounterparty, String cleanDescription) {
    }

    /**
     * Fills {@code transactions.search_text} (issue #135, migration V47) for every row that has none: new rows, rows whose text was written
     * again (a trigger sets it back to null) and everything after an upgrade or a restore of an older backup. In batches, each its own short write
     * transaction; the write is bound to the texts the row was read with, so a row that changed in between stays null and is read again. Nothing
     * the owner entered is touched, and it is safe to run again and again. The check when there is nothing to do reads one entry of a small index.
     */
    void deriveSearchText() {
        long lastId = 0;
        while (true) {
            List<ToDerive> batch = jdbc.sql("select id, counterparty_name, description, clean_counterparty, clean_description from transactions"
                            + " where search_text is null and id > ? order by id limit ?")
                    .params(lastId, SEARCH_TEXT_BATCH)
                    .query((rs, row) -> new ToDerive(rs.getLong("id"), rs.getString("counterparty_name"), rs.getString("description"),
                            rs.getString("clean_counterparty"), rs.getString("clean_description")))
                    .list();
            if (batch.isEmpty()) {
                return;
            }
            lastId = batch.get(batch.size() - 1).id();
            // A row that cannot be written back as read (a text the driver does not give back as stored) stays null and is searched by its
            // delivered texts, as before; the next batch goes on after the last id read, so such rows never block the ones after them.
            inTransaction.executeWithoutResult(status -> {
                for (ToDerive row : batch) {
                    jdbc.sql("update transactions set search_text = ? where id = ? and search_text is null and counterparty_name is ?"
                                    + " and description is ? and clean_counterparty is ? and clean_description is ?")
                            .params(SearchText.forRow(row.counterpartyName(), row.description(), row.cleanCounterparty(), row.cleanDescription()),
                                    row.id(), row.counterpartyName(), row.description(), row.cleanCounterparty(), row.cleanDescription())
                            .update();
                }
            });
        }
    }

    private record Where(String sql, List<Object> params) {
    }

    private static final String PAGE_ORDER = " order by t.booking_date desc, t.id desc limit ? offset ?";

    /** The {@code order by} of a page in the order of the sort; the default is {@link #PAGE_ORDER} as it always was. */
    private static String orderPage(TransactionSort sort) {
        return sort.isDefault() ? PAGE_ORDER : " order by " + sort.orderBy() + " limit ? offset ?";
    }

    /** The one {@code where} of the page and of the totals: every part of the filter bound as a parameter, never joined into the text. */
    private Where where(TransactionFilter filter) {
        if (filter.text() != null) {
            try {
                deriveSearchText();
            } catch (DataAccessException e) {
                // The database is busy (a long write, such as a sync): the rows not derived yet are found by their delivered texts below.
                LOG.warn("The search text could not be derived now ({}); searching the delivered texts", e.getClass().getSimpleName());
            }
        }
        List<String> conditions = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        if (filter.text() != null) {
            // Accents and any case of a letter do not matter (issue #135): the folded phrase is compared with the stored folded text. A row whose
            // folded text is not derived yet (written a moment ago) is still found by the delivered texts, the way it always was, in ASCII case.
            String like = "%" + SearchText.phrase(filter.text()).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            String plain = "%" + filter.text().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            String iban = filter.ibanPhrase();
            conditions.add("(t.search_text like ? escape '\\' or (t.search_text is null and (t.clean_counterparty like ? escape '\\'"
                    + " or t.clean_description like ? escape '\\' or t.counterparty_name like ? escape '\\' or t.description like ? escape '\\'))"
                    // The IBAN of the counterparty (issue #136), only for a phrase that reads as one; the delivered one may hold spaces.
                    + (iban == null ? "" : " or replace(t.counterparty_iban, ' ', '') like ? escape '\\' or t.clean_counterparty_iban like ? escape '\\'")
                    + ")");
            params.add(like);
            for (int i = 0; i < 4; i++) {
                params.add(plain);
            }
            if (iban != null) {
                params.add("%" + iban + "%");
                params.add("%" + iban + "%");
            }
        }
        if (filter.accountId() != null || !filter.accountIds().isEmpty()) {
            // One account or several (issue #136): a row of any of them matches.
            List<Long> wanted = new ArrayList<>(filter.accountIds());
            if (filter.accountId() != null) {
                wanted.add(filter.accountId());
            }
            if (wanted.size() == 1) {
                conditions.add("t.account_id = ?");
            } else {
                conditions.add("t.account_id in (" + String.join(", ", java.util.Collections.nCopies(wanted.size(), "?")) + ")");
            }
            params.addAll(wanted);
        }
        if (filter.scope() != null) {
            conditions.add("a.scope = ?");
            params.add(filter.scope().code());
        }
        if (filter.from() != null) {
            conditions.add("t.booking_date >= ?");
            params.add(filter.from().toString());
        }
        if (filter.to() != null) {
            conditions.add("t.booking_date <= ?");
            params.add(filter.to().toString());
        }
        if (filter.direction() == TransactionFilter.Direction.IN) {
            conditions.add("t.amount_cents > 0");
        } else if (filter.direction() == TransactionFilter.Direction.OUT) {
            conditions.add("t.amount_cents < 0");
        }
        if (filter.categoryId() != null && filter.categoryId() == TransactionFilter.TRANSFERS) {
            conditions.add("t.is_transfer = 1");
        } else if (filter.categoryId() != null && filter.categoryId() == TransactionFilter.FILED) {
            conditions.add(FILED_WHERE);
        } else if (filter.categoryId() != null) {
            // A transfer has no category (issue #96): a category filter never lists one.
            conditions.add("t.is_transfer = 0");
            // A split decides the category of its row (issue #99): the row matches when any part has it; "no category" matches a split row that has a
            // part without a category (issue #258), and then only that part counts in the total.
            String split = "exists (select 1 from transaction_split sp where sp.transaction_id = t.id)";
            String category = "coalesce((select h.category_id from transaction_category h where h.transaction_id = t.id), t.rule_category_id)";
            if (filter.categoryId() == TransactionFilter.NO_CATEGORY) {
                conditions.add("((not " + split + " and " + category + " is null)"
                        + " or exists (select 1 from split_no_category_part n where n.transaction_id = t.id))");
            } else {
                conditions.add("(exists (select 1 from transaction_split_part p where p.transaction_id = t.id and p.category_id = ?)"
                        + " or (not " + split + " and " + category + " = ?))");
                params.add(filter.categoryId());
                params.add(filter.categoryId());
            }
        }
        if (filter.incomeRows() != null) {
            // The rows an income source counts (issue #248): one bound JSON list, however many rows, never a list of marks joined into the text.
            conditions.add("t.id in (select value from json_each(?))");
            params.add(filter.incomeRows().rowIds().stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(",", "[", "]")));
        }
        if (filter.hint() != null) {
            // The bookkeeping hint (issue #590): the whole hint, ASCII case ignored (the same SQL lower() on both sides); a row without a hint never matches.
            conditions.add("lower(trim(" + HINT_NOW + ")) = lower(?)");
            params.add(filter.hint());
        }
        if (filter.minCents() != null) {
            conditions.add("abs(t.amount_cents) >= ?");
            params.add(filter.minCents());
        }
        if (filter.maxCents() != null) {
            conditions.add("abs(t.amount_cents) <= ?");
            params.add(filter.maxCents());
        }
        return new Where(conditions.isEmpty() ? "" : " where " + String.join(" and ", conditions), params);
    }

    private TransactionPage page(String where, List<Object> filter, int page) {
        return page(where, filter, PAGE_ORDER, page);
    }

    private TransactionPage page(String where, List<Object> filter, String orderAndLimit, int page) {
        int number = Math.max(0, page);
        List<Object> params = new ArrayList<>(filter);
        params.add(PAGE_SIZE + 1);
        params.add((long) number * PAGE_SIZE);
        List<Transaction> rows = jdbc.sql(SELECT + where + orderAndLimit)
                .params(params)
                .query((rs, row) -> transaction(rs))
                .list();
        boolean more = rows.size() > PAGE_SIZE;
        return new TransactionPage(more ? rows.subList(0, PAGE_SIZE) : rows, number, more);
    }

    /**
     * The booked spending (negative amounts) of the accounts of a scope, archived ones included, booked from {@code from} to
     * {@code to} (both days included), newest first, at most {@code limit} of them. What a fixed cost's payment is looked for among
     * (issue #51): pending rows are left out, because a bank sync may remove one, and so are transfers between own accounts (issue #96),
     * a private expense of the bookkeeping tool (issue #117: no private balance paid it) and a row its source no longer reports. A
     * reservation can be closed against a private expense too (issue #173):
     * {@link #bookedSpending(Scope, LocalDate, LocalDate, int, boolean)}.
     */
    public List<Transaction> bookedSpending(Scope scope, LocalDate from, LocalDate to, int limit) {
        return bookedSpending(scope, from, to, limit, false);
    }

    /**
     * As {@link #bookedSpending(Scope, LocalDate, LocalDate, int)}; with {@code withPrivateExpenses} the private expenses of the
     * bookkeeping tool that it still reports are listed too (issue #173: what a reservation can be closed against). They are of the
     * private scope, so a business scope lists none. A refund (positive) and an expense to an own IBAN (a transfer) are never listed.
     */
    public List<Transaction> bookedSpending(Scope scope, LocalDate from, LocalDate to, int limit, boolean withPrivateExpenses) {
        return jdbc.sql(SELECT + " where a.scope = ? " + (withPrivateExpenses ? "" : "and a.source <> 'bookkeeping' ") + """
                 and t.status = 'booked' and t.is_transfer = 0 and t.no_longer_reported_at is null
                   and t.amount_cents < 0 and t.booking_date >= ? and t.booking_date <= ?
                 order by t.booking_date desc, t.id desc limit ?""")
                .params(scope.code(), from.toString(), to.toString(), limit)
                .query((rs, row) -> transaction(rs))
                .list();
    }

    /**
     * One page of the booked spending of the accounts of a scope that match the phrase and the days of {@code filter}, newest first
     * (issue #54): the rows {@link #bookedSpending(Scope, LocalDate, LocalDate, int)} lists, found the way the transactions page finds them.
     * Only the text, {@code from} and {@code to} of the filter count; the scope is the one given, and the rest of what a reservation can be
     * closed against (booked, spending, no transfer, no bookkeeping row, still reported) is fixed here.
     */
    public TransactionPage bookedSpending(Scope scope, TransactionFilter filter, int page) {
        return bookedSpending(scope, filter, page, false);
    }

    /** As {@link #bookedSpending(Scope, TransactionFilter, int)}; with {@code withPrivateExpenses} the bookkeeping tool's expenses are found too (issue #173). */
    public TransactionPage bookedSpending(Scope scope, TransactionFilter filter, int page, boolean withPrivateExpenses) {
        Where where = where(new TransactionFilter(filter.text(), null, scope, filter.from(), filter.to(), TransactionFilter.Direction.OUT, null, null));
        return page(where.sql() + (withPrivateExpenses ? "" : " and a.source <> 'bookkeeping'")
                + " and t.status = 'booked' and t.is_transfer = 0 and t.no_longer_reported_at is null", where.params(), page);
    }

    public Transaction get(long id) {
        return once(() -> jdbc.sql(SELECT + " where t.id = ?")
                .param(id)
                .query((rs, row) -> transaction(rs))
                .optional(), this, "get", id)
                .orElseThrow(() -> new TransactionException(TransactionException.Reason.NOT_FOUND));
    }

    /** The record as the source delivered it. */
    public String raw(long id) {
        return jdbc.sql("select raw from transactions where id = ?")
                .param(id)
                .query(String.class)
                .optional()
                .orElseThrow(() -> new TransactionException(TransactionException.Reason.NOT_FOUND));
    }

    /**
     * The {@code category_hint} of a private expense from the bookkeeping tool (issue #590), as the tool delivered it: the same {@link #HINT_NOW} the
     * category rules and the hint filter read. Empty for every other row, for an expense without a hint and for a blank one.
     */
    public Optional<String> categoryHint(long id) {
        return jdbc.sql("select " + HINT_NOW + " from transactions t where t.id = ?")
                .param(id)
                .query((rs, row) -> rs.getString(1))
                .optional()
                .map(String::strip).filter(hint -> !hint.isEmpty());
    }

    /** When transactions were last delivered for the account, or empty when never. */
    public Optional<Instant> lastDelivered(long accountId) {
        return jdbc.sql("select transactions_delivered_at from account where id = ?")
                .param(accountId)
                .query(String.class)
                .optional()
                .map(Instant::parse);
    }

    /**
     * The accounts that can deliver transactions (issue #703): linked to a bank, fed by the private-expenses source, or holding at least one
     * transaction of any status. An account that only ever has typed balances is not one. One query.
     */
    public Set<Long> accountsThatDeliver() {
        return new HashSet<>(once(() -> jdbc.sql("select a.id from account a where a.source in ('bank', 'bookkeeping')"
                + " or exists (select 1 from transactions t where t.account_id = a.id)").query(Long.class).list(), this, "accountsThatDeliver"));
    }

    /** The same for every account that has had a delivery, keyed by account id. */
    public Map<Long, Instant> lastDelivered() {
        return new HashMap<>(once(this::readLastDelivered, this, "lastDelivered"));
    }

    private Map<Long, Instant> readLastDelivered() {
        Map<Long, Instant> delivered = new HashMap<>();
        jdbc.sql("select id, transactions_delivered_at from account where transactions_delivered_at is not null")
                .query((rs, row) -> {
                    delivered.put(rs.getLong("id"), Instant.parse(rs.getString("transactions_delivered_at")));
                    return null;
                })
                .list();
        return delivered;
    }

    // ----- what the owner enters (never written by a delivery)

    /** Sets the owner's note on a transaction; a blank note removes it. */
    public void setNote(long transactionId, String note) {
        String clean = note == null ? "" : note.strip();
        if (clean.length() > MAX_NOTE_LENGTH) {
            throw new TransactionException(TransactionException.Reason.NOTE_TOO_LONG);
        }
        inTransaction.executeWithoutResult(status -> {
            if (clean.isEmpty()) {
                jdbc.sql("delete from transaction_note where transaction_id = ?").param(transactionId).update();
                return;
            }
            // Upsert first, so the single SQLite writer is taken up front (see store); a missing transaction
            // changes nothing and is reported after.
            int written = jdbc.sql("""
                            insert into transaction_note (transaction_id, note, updated_at)
                            select id, ?, ? from transactions where id = ?
                            on conflict (transaction_id) do update set note = excluded.note, updated_at = excluded.updated_at
                            """)
                    .params(clean, Instant.now(clock).toString(), transactionId)
                    .update();
            if (written == 0) {
                throw new TransactionException(TransactionException.Reason.NOT_FOUND);
            }
        });
    }

    // ----- identity

    private static String blankToNull(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        return text.strip();
    }

    private static String compactIban(String iban) {
        if (iban == null || iban.isBlank()) {
            return null;
        }
        return WHITE_SPACE.matcher(iban).replaceAll("").toUpperCase(Locale.ROOT);
    }

    /** Compiled once: a page normalises thousands of names. */
    private static final Pattern WHITE_SPACE = Pattern.compile("\\s+");

    /** Lower case, white space collapsed and trimmed: the same text typed a little differently is the same. */
    static String normalise(String text) {
        return text == null ? "" : WHITE_SPACE.matcher(text.strip()).replaceAll(" ").toLowerCase(Locale.ROOT);
    }

    /** SHA-256 of booking date, amount, counterparty and description, after normalising the texts. */
    private static String fingerprint(Fields fields) {
        return fingerprint(fields.bookingDate(), fields.amountCents(), fields.counterpartyName(), fields.description());
    }

    private static String fingerprint(String bookingDate, long amountCents, String counterpartyName, String description) {
        String joined = bookingDate + "\n" + amountCents + "\n" + normalise(counterpartyName) + "\n" + normalise(description);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(joined.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every Java runtime", e);
        }
    }

    // ----- rows

    /** The source's fields of a transaction, as stored. Equality is what "changed" means. */
    private record Fields(String bookingDate, String valueDate, long amountCents, String counterpartyName,
            String counterpartyIban, String description, String status, String source, String reference, String raw) {

        Fields withReference(String newReference) {
            return new Fields(bookingDate, valueDate, amountCents, counterpartyName, counterpartyIban, description,
                    status, source, newReference, raw);
        }
    }

    private record Stored(long id, Fields fields) {
    }

    private static final class Tally {
        int added;
        int updated;
        int known;
        int refused;
        /** Rows set back for the category rules (issue #143): a count for the log, never part of the report. */
        int rulesReset;
        /** The rows this batch stored, matched or took over: what "delivered in this batch" means. */
        final Set<Long> touched = new HashSet<>();

        DeliveryReport report() {
            return new DeliveryReport(added, updated, known, refused);
        }
    }

    private static final String STORED = """
            select id, booking_date, value_date, amount_cents, counterparty_name, counterparty_iban, description,
                   status, source, reference, raw
            from transactions
            """;

    private static Stored stored(ResultSet rs, int row) throws SQLException {
        return new Stored(rs.getLong("id"), new Fields(
                rs.getString("booking_date"),
                rs.getString("value_date"),
                rs.getLong("amount_cents"),
                rs.getString("counterparty_name"),
                rs.getString("counterparty_iban"),
                rs.getString("description"),
                rs.getString("status"),
                rs.getString("source"),
                rs.getString("reference"),
                rs.getString("raw")));
    }

    private static Transaction transaction(ResultSet rs) throws SQLException {
        String valueDate = rs.getString("value_date");
        return new Transaction(
                rs.getLong("id"),
                rs.getLong("account_id"),
                rs.getString("account_name"),
                LocalDate.parse(rs.getString("booking_date")),
                valueDate == null ? null : LocalDate.parse(valueDate),
                Money.of(rs.getLong("amount_cents"), rs.getString("currency")),
                rs.getString("counterparty_name"),
                rs.getString("counterparty_iban"),
                rs.getString("description"),
                TransactionStatus.parse(rs.getString("status")),
                Source.parse(rs.getString("source")),
                rs.getString("reference"),
                Instant.parse(rs.getString("first_seen_at")),
                Instant.parse(rs.getString("last_seen_at")),
                rs.getString("no_longer_reported_at") != null,
                rs.getString("note"),
                rs.getString("clean_counterparty"),
                rs.getString("clean_counterparty_iban"),
                rs.getString("clean_description"));
    }
}
