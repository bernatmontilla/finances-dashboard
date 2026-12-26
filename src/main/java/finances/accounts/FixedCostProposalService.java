package finances.accounts;

import finances.accounts.FixedCostException.Reason;
import finances.accounts.RepeatingCharges.Charge;
import finances.accounts.RepeatingCharges.Run;
import finances.money.Money;
import finances.money.Regional;
import finances.money.Rhythm;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Service;

/**
 * Fixed cost proposals (issue #71): repeating booked spending that looks like a fixed cost. {@link #detect()} reads the booked spending
 * of every account (archived ones included) as a stream in date order, groups it by scope and counterparty (the clean IBAN when there
 * is one, else the clean name as {@link TransactionService#normalise}; a row not derived yet (issue #81) has its delivered values), asks {@link RepeatingCharges} whether a group repeats, and keeps the
 * result in {@code fixed_cost_proposal}. A proposal changes no number and no flag; only the owner's confirmation, through the add form
 * and {@link FixedCostService#create}, makes a fixed cost.
 *
 * <p>This is the only code that writes {@code fixed_cost_proposal}, {@code fixed_cost_proposal_charge},
 * {@code fixed_cost_rejection} and {@code fixed_cost_proposal_exclusion} (a charge the owner left out of every proposal, issue #133). Proposals are derived data and may be replaced; a rejection is the owner's and is deleted only by
 * {@link #undoRejection}, never by a sync, an import, detection or a migration (hard rule 10). A counterparty that already has a fixed
 * cost of the scope (running, paused or ended) is never proposed, and neither is one the owner rejected at about the same amount. What
 * the owner entered holds the names and IBANs as delivered, so a fixed cost or a rejection is the counterparty's when it matches the
 * clean or the delivered name of any charge of the group, or the group's IBAN (issue #112, hard rule 10); both are checked again when the proposals are read, so a fixed cost created a moment ago hides its proposal at once. Nothing here logs:
 * names, IBANs and amounts are the owner's data (hard rule 11).
 */
@Service
public class FixedCostProposalService {

    private static final Logger LOG = LoggerFactory.getLogger(FixedCostProposalService.class);

    /** How far back detection reads: enough for a yearly run of two charges that still runs, and it bounds the work. */
    static final int LOOK_BACK_MONTHS = 25;

    private final JdbcClient jdbc;
    private final Clock clock;
    private final AccountService accounts;
    private final TransactionTemplate inTransaction;

    public FixedCostProposalService(JdbcClient jdbc, Clock clock, AccountService accounts, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.accounts = accounts;
        this.inTransaction = new TransactionTemplate(transactions);
    }

    // ----- reading

    /** The open proposals, by scope and name: stored ones minus what has a fixed cost or was rejected since. */
    public List<FixedCostProposal> proposals() {
        List<Owned> owned = fixedCostCounterparties();
        List<FixedCostRejection> rejections = rejections();
        Map<Long, Set<String>> nameKeys = storedNameKeys();
        List<FixedCostProposal> result = new ArrayList<>();
        for (FixedCostProposal proposal : stored()) {
            if (!blocked(proposal, nameKeys.getOrDefault(proposal.id(), Set.of()), owned, rejections)) {
                result.add(proposal);
            }
        }
        result.sort(Comparator.comparing(FixedCostProposal::scope).thenComparing(p -> p.name().toLowerCase(Locale.ROOT))
                .thenComparingLong(FixedCostProposal::id));
        return result;
    }

    /** One open proposal; empty when there is none with this id or it is no longer open. */
    public Optional<FixedCostProposal> open(long id) {
        return proposals().stream().filter(p -> p.id() == id).findFirst();
    }

    /**
     * The charges of the open proposals (issue #74), newest first, keyed by proposal id: date, amount and account of each transaction
     * as it is now. One query for all proposals; a charge whose transaction is gone is not listed. Changes nothing.
     */
    public Map<Long, List<FixedCostProposalCharge>> charges() {
        Set<Long> open = new HashSet<>();
        for (FixedCostProposal proposal : proposals()) {
            open.add(proposal.id());
        }
        Map<Long, List<FixedCostProposalCharge>> result = new HashMap<>();
        jdbc.sql("""
                select c.proposal_id, t.id, t.booking_date, t.amount_cents, a.name
                from fixed_cost_proposal_charge c
                join transactions t on t.id = c.transaction_id
                join account a on a.id = t.account_id
                order by c.proposal_id, t.booking_date desc, t.id desc""").query((RowCallbackHandler) rs -> {
                    long proposalId = rs.getLong(1);
                    long cents = rs.getLong(4);
                    if (open.contains(proposalId) && cents != Long.MIN_VALUE) {
                        result.computeIfAbsent(proposalId, k -> new ArrayList<>()).add(new FixedCostProposalCharge(rs.getLong(2),
                                LocalDate.parse(rs.getString(3)), Money.ofCents(-cents), rs.getString(5)));
                    }
                });
        return result;
    }

    /**
     * The account an open proposal's charges were booked on (issue #73), to preselect in the add form: only when every charge of the run
     * whose transaction still exists is on one account and that account is in use (a fixed cost cannot leave from an archived one, and
     * one account would make the matching miss the charges booked on another). Empty when the proposal is not open, the charges are on
     * several accounts or on an archived one, or no transaction is left. Changes nothing and logs nothing.
     */
    public Optional<Long> proposedAccount(long proposalId) {
        return Optional.ofNullable(proposedAccounts().get(proposalId));
    }

    /**
     * {@link #proposedAccount} of every open proposal at once (issue #140, for the proposal rows): proposal id to account id, one query. A
     * proposal without a usable single account is not in the map. Changes nothing and logs nothing.
     */
    public Map<Long, Long> proposedAccounts() {
        Set<Long> open = new HashSet<>();
        for (FixedCostProposal proposal : proposals()) {
            open.add(proposal.id());
        }
        Map<Long, Set<Long>> perProposal = new HashMap<>();
        jdbc.sql("""
                select distinct c.proposal_id, t.account_id
                from fixed_cost_proposal_charge c
                join transactions t on t.id = c.transaction_id""").query((RowCallbackHandler) rs -> {
                    if (open.contains(rs.getLong(1))) {
                        perProposal.computeIfAbsent(rs.getLong(1), k -> new HashSet<>()).add(rs.getLong(2));
                    }
                });
        Map<Long, Long> result = new HashMap<>();
        perProposal.forEach((proposal, usable) -> {
            if (usable.size() == 1) {
                accounts.find(usable.iterator().next()).filter(account -> !account.archived()).ifPresent(account -> result.put(proposal, account.id()));
            }
        });
        return result;
    }

    /** Every stored proposal, also one that a fixed cost or a rejection now hides, in {@code id} order (the CSV export, issue #212). */
    public List<StoredProposal> storedProposals() {
        return jdbc.sql("""
                select id, scope, name, counterparty_name, counterparty_iban, amount_cents, rhythm, first_due, latest_booked, detected_at
                from fixed_cost_proposal order by id""").query((rs, row) -> new StoredProposal(rs.getLong("id"),
                        Scope.parse(rs.getString("scope")), rs.getString("name"), rs.getString("counterparty_name"),
                        rs.getString("counterparty_iban"), Money.ofCents(rs.getLong("amount_cents")), Rhythm.parse(rs.getString("rhythm")),
                        LocalDate.parse(rs.getString("first_due")), LocalDate.parse(rs.getString("latest_booked")),
                        Instant.parse(rs.getString("detected_at")))).list();
    }

    /** Every stored charge of every stored proposal, by proposal then transaction (the CSV export, issue #212). */
    public List<StoredProposalCharge> storedCharges() {
        return jdbc.sql("select proposal_id, transaction_id from fixed_cost_proposal_charge order by proposal_id, transaction_id")
                .query((rs, row) -> new StoredProposalCharge(rs.getLong(1), rs.getLong(2))).list();
    }

    public List<FixedCostRejection> rejections() {
        return jdbc.sql("select id, scope, name, counterparty_iban, name_key, amount_cents, rejected_at from fixed_cost_rejection "
                + "order by name collate nocase, id").query(FixedCostProposalService::mapRejection).list();
    }

    /** Every charge the owner excluded, by transaction (the CSV export, issue #133). */
    public List<StoredExclusion> storedExclusions() {
        return jdbc.sql("select transaction_id, excluded_at from fixed_cost_proposal_exclusion order by transaction_id")
                .query((rs, row) -> new StoredExclusion(rs.getLong(1), Instant.parse(rs.getString(2)))).list();
    }

    /**
     * The charges the owner excluded (issue #133), newest booking first, so each can be taken back: the transaction as it is now (date,
     * amount shown positive, counterparty, account). Changes nothing.
     */
    public List<ExcludedCharge> exclusions() {
        return jdbc.sql("""
                select t.id, t.booking_date, t.amount_cents, t.counterparty_name, t.clean_counterparty, t.clean_version, a.name
                from fixed_cost_proposal_exclusion e
                join transactions t on t.id = e.transaction_id
                join account a on a.id = t.account_id
                order by t.booking_date desc, t.id desc""").query((rs, row) -> {
                    long cents = rs.getLong(3);
                    String name = rs.getObject(6) != null && rs.getString(5) != null && !rs.getString(5).isBlank() ? rs.getString(5) : rs.getString(4);
                    return new ExcludedCharge(rs.getLong(1), LocalDate.parse(rs.getString(2)),
                            Money.ofCents(cents == Long.MIN_VALUE ? Long.MAX_VALUE : -cents), name, rs.getString(7));
                }).list();
    }

    // ----- the owner's answers

    /**
     * "This charge is not part of it" (issue #133): leaves one charge of an open proposal out of every proposal, and works the proposals out
     * again at once, so the run is found without it (or the proposal goes when too few charges are left). Refused when the proposal is not
     * open or the transaction is not one of its charges. The exclusion is the owner's: only {@link #includeAgain} deletes it. A failure of
     * the detection afterwards is logged by its class only; the next sync tries again.
     */
    public void exclude(long proposalId, long transactionId) {
        open(proposalId).orElseThrow(() -> new FixedCostException(Reason.PROPOSAL_NOT_OPEN));
        if (jdbc.sql("select count(*) from fixed_cost_proposal_charge where proposal_id = ? and transaction_id = ?")
                .params(proposalId, transactionId).query(Integer.class).single() == 0) {
            throw new FixedCostException(Reason.CHARGE_NOT_IN_PROPOSAL);
        }
        jdbc.sql("insert or ignore into fixed_cost_proposal_exclusion (transaction_id, excluded_at) values (?, ?)")
                .params(transactionId, Instant.now(clock).toString()).update();
        redetect();
    }

    /** Takes an exclusion back and looks for proposals again, so the charge counts at once. */
    public void includeAgain(long transactionId) {
        if (jdbc.sql("delete from fixed_cost_proposal_exclusion where transaction_id = ?").param(transactionId).update() == 0) {
            throw new FixedCostException(Reason.EXCLUSION_NOT_FOUND);
        }
        redetect();
    }

    private void redetect() {
        try {
            detect();
        } catch (RuntimeException e) {
            LOG.warn("Proposing fixed costs failed: {}", e.getClass().getSimpleName());
        }
    }

    /** "Not a fixed cost": stores the rejection of an open proposal. Refused when the proposal is not open. */
    public void reject(long id) {
        FixedCostProposal proposal = open(id).orElseThrow(() -> new FixedCostException(Reason.PROPOSAL_NOT_OPEN));
        jdbc.sql("insert into fixed_cost_rejection (scope, counterparty_iban, name_key, name, amount_cents, rejected_at) "
                + "values (?, ?, ?, ?, ?, ?)").params(proposal.scope().code(), proposal.counterpartyIban(), proposal.nameKey(), proposal.name(),
                        proposal.amount().cents(), Instant.now(clock).toString()).update();
    }

    /**
     * Takes a rejection back and looks for proposals again, so the counterparty shows up at once. The undo is done when the rejection is
     * deleted: a failure of the detection afterwards (a busy database) is logged by its class only and the next sync tries again.
     */
    public void undoRejection(long id) {
        if (jdbc.sql("delete from fixed_cost_rejection where id = ?").param(id).update() == 0) {
            throw new FixedCostException(Reason.REJECTION_NOT_FOUND);
        }
        try {
            detect();
        } catch (RuntimeException e) {
            LOG.warn("Proposing fixed costs failed: {}", e.getClass().getSimpleName());
        }
    }

    // ----- detection

    /** One counterparty of one scope as the stream is read. {@code name} is the newest charge's clean name (the delivered one while not derived), if it had one; {@code nameKeys} are the clean and the delivered names of all its charges. */
    private static final class Group {
        final Scope scope;
        final String iban;
        final String key;
        String name;
        String nameKey;
        final Set<String> nameKeys = new HashSet<>();
        final List<Charge> charges = new ArrayList<>();

        Group(Scope scope, String iban, String key) {
            this.scope = scope;
            this.iban = iban;
            this.key = key;
        }
    }

    /**
     * Works the proposals out and keeps them: reads outside any write transaction, then replaces the stored proposals in one short one.
     * A proposal that is still found keeps its id. Running it twice stores the same rows. It writes no table of the owner.
     *
     * @return how many proposals are stored afterwards
     */
    public int detect() {
        LocalDate today = accounts.today();
        Map<String, Group> groups = read(today);
        List<Owned> owned = fixedCostCounterparties();
        List<FixedCostRejection> rejections = rejections();
        List<Found> found = new ArrayList<>();
        for (Group group : groups.values()) {
            Optional<Run> run = RepeatingCharges.find(group.charges, today);
            if (run.isEmpty() || blocked(group, run.get(), owned, rejections)) {
                continue;
            }
            found.add(new Found(group, run.get()));
        }
        String at = Instant.now(clock).toString();
        inTransaction.executeWithoutResult(status -> store(found, at));
        return found.size();
    }

    private record Found(Group group, Run run) {
    }

    /** The booked spending of the look-back window, in date order, as groups of plain values. */
    private Map<String, Group> read(LocalDate today) {
        Map<String, Group> groups = new LinkedHashMap<>();
        jdbc.sql("""
                select t.id, t.booking_date, t.amount_cents, t.counterparty_name, t.counterparty_iban, a.scope,
                       t.clean_counterparty, t.clean_counterparty_iban, t.clean_version
                from transactions t join account a on a.id = t.account_id
                where t.status = 'booked' and a.source <> 'bookkeeping' and t.is_transfer = 0 and t.amount_cents < 0 and t.booking_date >= ?
                  and t.id not in (select transaction_id from fixed_cost_proposal_exclusion)
                order by t.booking_date, t.id""").param(today.minusMonths(LOOK_BACK_MONTHS).toString())
                .query((RowCallbackHandler) rs -> add(groups, rs));
        return groups;
    }

    private static void add(Map<String, Group> groups, ResultSet rs) throws SQLException {
        long cents = rs.getLong("amount_cents");
        // The clean values count only once the row is derived; they add to or tidy the delivered ones (issue #81), so a clean value that
        // is missing falls back to the delivered one.
        boolean derived = rs.getObject("clean_version") != null;
        String deliveredIban = nonEmpty(FixedCostService.compactIban(rs.getString("counterparty_iban")));
        String cleanIban = derived ? nonEmpty(FixedCostService.compactIban(rs.getString("clean_counterparty_iban"))) : null;
        String iban = cleanIban != null ? cleanIban : deliveredIban;
        String delivered = rs.getString("counterparty_name");
        String clean = derived ? rs.getString("clean_counterparty") : null;
        String deliveredKey = TransactionService.normalise(delivered);
        String cleanKey = TransactionService.normalise(clean);
        boolean useClean = !cleanKey.isEmpty();
        String nameKey = useClean ? cleanKey : deliveredKey;
        // A transfer between own accounts is left out by the select (issue #96); one with neither an IBAN nor a name has no counterparty.
        if (cents == Long.MIN_VALUE || (iban == null && nameKey.isEmpty())) {
            return;
        }
        Scope scope = Scope.parse(rs.getString("scope"));
        String key = scope.code() + (iban != null ? "|i|" + iban : "|n|" + nameKey);
        Group group = groups.computeIfAbsent(key, k -> new Group(scope, iban, k));
        if (!nameKey.isEmpty()) {
            group.name = (useClean ? clean : delivered).strip().replaceAll("\\s+", " ");
            group.nameKey = nameKey;
        }
        if (!deliveredKey.isEmpty()) {
            group.nameKeys.add(deliveredKey);
        }
        if (!cleanKey.isEmpty()) {
            group.nameKeys.add(cleanKey);
        }
        group.charges.add(new Charge(rs.getLong("id"), LocalDate.parse(rs.getString("booking_date")), -cents));
    }

    private static String nonEmpty(String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    private void store(List<Found> found, String at) {
        // The first statement is a write that changes nothing, so the single SQLite writer is taken (and waited for) up front instead of
        // upgrading a read lock halfway (as FixedCostService.matchPayments).
        jdbc.sql("update fixed_cost_proposal set detected_at = detected_at where 0").update();
        Map<String, Long> existing = new HashMap<>();
        jdbc.sql("select group_key, id from fixed_cost_proposal").query((rs, row) -> existing.put(rs.getString(1), rs.getLong(2))).list();
        Set<String> kept = new HashSet<>();
        for (Found item : found) {
            Group group = item.group();
            Charge newest = item.run().newest();
            // Issue #182: the first due date offered is the oldest charge of the run that the matching still accepts for every newer one,
            // so confirming back-fills as much of the run as it can and never leaves the newest charge unlinked.
            String firstDue = item.run().firstDue().toString();
            String name = group.name != null ? group.name : group.iban;
            kept.add(group.key);
            Long id = existing.get(group.key);
            if (id == null) {
                jdbc.sql("""
                        insert into fixed_cost_proposal (group_key, scope, name, counterparty_name, counterparty_iban, name_key, amount_cents,
                            rhythm, first_due, latest_booked, detected_at, currency)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                        .params(group.key, group.scope.code(), name, group.name, group.iban, group.nameKey == null ? "" : group.nameKey,
                                newest.cents(), item.run().rhythm().code(), firstDue, newest.booked().toString(), at, Regional.currency())
                        .update();
                id = jdbc.sql("select id from fixed_cost_proposal where group_key = ?").param(group.key).query(Long.class).single();
            } else {
                jdbc.sql("""
                        update fixed_cost_proposal set name = ?, counterparty_name = ?, counterparty_iban = ?, name_key = ?, amount_cents = ?,
                            rhythm = ?, first_due = ?, latest_booked = ? where id = ?""")
                        .params(name, group.name, group.iban, group.nameKey == null ? "" : group.nameKey, newest.cents(),
                                item.run().rhythm().code(), firstDue, newest.booked().toString(), id).update();
                jdbc.sql("delete from fixed_cost_proposal_charge where proposal_id = ?").param(id).update();
            }
            for (Charge charge : item.run().charges()) {
                jdbc.sql("insert into fixed_cost_proposal_charge (proposal_id, transaction_id) values (?, ?)").params(id, charge.id()).update();
            }
        }
        for (Map.Entry<String, Long> old : existing.entrySet()) {
            if (!kept.contains(old.getKey())) {
                jdbc.sql("delete from fixed_cost_proposal where id = ?").param(old.getValue()).update();
            }
        }
    }

    // ----- what hides a proposal

    /** What a fixed cost says about its counterparty: the IBAN when it has one, else the name, both as the matching reads them. */
    private record Owned(Scope scope, String iban, String nameKey) {
    }

    private List<Owned> fixedCostCounterparties() {
        return jdbc.sql("select scope, counterparty_iban, counterparty_name from fixed_cost").query((rs, row) -> {
            String iban = FixedCostService.compactIban(rs.getString(2));
            return new Owned(Scope.parse(rs.getString(1)), iban == null || iban.isEmpty() ? null : iban,
                    TransactionService.normalise(rs.getString(3)));
        }).list();
    }

    private static boolean hasFixedCost(Scope scope, String iban, Set<String> nameKeys, List<Owned> owned) {
        for (Owned cost : owned) {
            if (cost.scope() != scope) {
                continue;
            }
            if (cost.iban() != null ? cost.iban().equals(iban) : !cost.nameKey().isEmpty() && nameKeys.contains(cost.nameKey())) {
                return true;
            }
        }
        return false;
    }

    /**
     * An IBAN of a rejection is the group's IBAN; a rejection without one is the counterparty's when its name is one of the group's
     * names, clean or delivered, whether or not the group has an IBAN: a rejection made before the clean values (issue #112) holds the
     * delivered name and no IBAN, and the group may now be keyed on an IBAN found in the text.
     */
    private static boolean wasRejected(Scope scope, String iban, Set<String> nameKeys, long cents, List<FixedCostRejection> rejections) {
        for (FixedCostRejection rejection : rejections) {
            boolean same = rejection.scope() == scope
                    && (rejection.counterpartyIban() != null ? rejection.counterpartyIban().equals(iban)
                            : !rejection.nameKey().isEmpty() && nameKeys.contains(rejection.nameKey()));
            long gap = ReservationService.amountGap(cents, rejection.amount().cents());
            if (same && ReservationService.amountClose(gap, rejection.amount().cents())) {
                return true;
            }
        }
        return false;
    }

    private static boolean blocked(Group group, Run run, List<Owned> owned, List<FixedCostRejection> rejections) {
        return hasFixedCost(group.scope, group.iban, group.nameKeys, owned)
                || wasRejected(group.scope, group.iban, group.nameKeys, run.newest().cents(), rejections);
    }

    private static boolean blocked(FixedCostProposal proposal, Set<String> nameKeys, List<Owned> owned, List<FixedCostRejection> rejections) {
        return hasFixedCost(proposal.scope(), proposal.counterpartyIban(), nameKeys, owned)
                || wasRejected(proposal.scope(), proposal.counterpartyIban(), nameKeys, proposal.amount().cents(), rejections);
    }

    /**
     * The names a stored proposal answers to: its own name key and the clean and delivered names of the transactions of its run, read in
     * one query. So a fixed cost typed by hand with the delivered name hides a proposal stored under the clean name at once.
     */
    private Map<Long, Set<String>> storedNameKeys() {
        Map<Long, Set<String>> result = new HashMap<>();
        jdbc.sql("select id, name_key from fixed_cost_proposal").query((RowCallbackHandler) rs -> addKey(result, rs.getLong(1), rs.getString(2)));
        jdbc.sql("""
                select c.proposal_id, t.counterparty_name, t.clean_counterparty, t.clean_version
                from fixed_cost_proposal_charge c join transactions t on t.id = c.transaction_id""").query((RowCallbackHandler) rs -> {
                    long id = rs.getLong(1);
                    addKey(result, id, rs.getString(2));
                    if (rs.getObject(4) != null) {
                        addKey(result, id, rs.getString(3));
                    }
                });
        return result;
    }

    private static void addKey(Map<Long, Set<String>> keys, long proposalId, String name) {
        String key = TransactionService.normalise(name);
        if (!key.isEmpty()) {
            keys.computeIfAbsent(proposalId, k -> new HashSet<>()).add(key);
        }
    }

    // ----- mapping

    private List<FixedCostProposal> stored() {
        return jdbc.sql("""
                select p.id, p.scope, p.name, p.counterparty_name, p.counterparty_iban, p.name_key, p.amount_cents, p.rhythm, p.first_due,
                       p.latest_booked, (select count(*) from fixed_cost_proposal_charge c where c.proposal_id = p.id) as charges
                from fixed_cost_proposal p""").query((rs, row) -> new FixedCostProposal(rs.getLong("id"), Scope.parse(rs.getString("scope")),
                        rs.getString("name"), rs.getString("counterparty_name"), rs.getString("counterparty_iban"), rs.getString("name_key"),
                        Money.ofCents(rs.getLong("amount_cents")), Rhythm.parse(rs.getString("rhythm")), LocalDate.parse(rs.getString("first_due")),
                        LocalDate.parse(rs.getString("latest_booked")), rs.getInt("charges"))).list();
    }

    private static FixedCostRejection mapRejection(ResultSet rs, int row) throws SQLException {
        return new FixedCostRejection(rs.getLong("id"), Scope.parse(rs.getString("scope")), rs.getString("name"),
                rs.getString("counterparty_iban"), rs.getString("name_key"), Money.ofCents(rs.getLong("amount_cents")),
                Instant.parse(rs.getString("rejected_at")));
    }
}
