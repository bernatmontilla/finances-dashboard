package finances.accounts;

import finances.accounts.IncomeException.Reason;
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
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Income source proposals (issue #167): repeating incoming private money that looks like an income source, the way
 * {@link FixedCostProposalService} proposes fixed costs. {@link #detect()} reads the booked incoming rows of the private accounts as a
 * stream in date order, groups them by payer, asks {@link RepeatingCharges} (the same rule and thresholds as for fixed costs) whether a
 * group repeats and, when it has no rhythm, {@link IrregularIncome} (issue #530) whether it paid in several recent months, and keeps the
 * result in {@code income_proposal}. The first is a repeating proposal, the second an irregular one with the typical monthly total. A proposal changes no number: only the owner's confirmation, through the
 * add form and {@link IncomeService#create}, makes an income source.
 *
 * <p>The rows are the ones {@code IncomeService} reads as income (booked, private, not a transfer, not on a bookkeeping account), minus
 * those the owner already decided about ({@code income_choice}) and those with a split or a category, which rule 1 of issue #120 makes a
 * refund of that category and not income (issue #677; {@link IncomeService#CATEGORISED} is the one question). The payer is identified the way {@link IncomeAttribution} identifies it,
 * on the delivered fields: the IBAN when the row has one, else the normalised name. A payer that an income source already has is never
 * proposed, and neither is one the owner rejected at about the same amount; both are checked again when the proposals are read, so a source
 * created a moment ago hides its proposal at once.
 *
 * <p>This is the only code that writes {@code income_proposal}, {@code income_proposal_charge} and {@code income_rejection}. Proposals are
 * derived data and may be replaced; a rejection is the owner's and is deleted only by {@link #undoRejection}, never by a sync, an import,
 * detection or a migration (hard rule 10). Nothing here logs but the class of a failure: names, IBANs and amounts are the owner's data
 * (hard rule 11).
 */
@Service
public class IncomeProposalService {

    private static final Logger LOG = LoggerFactory.getLogger(IncomeProposalService.class);

    private final JdbcClient jdbc;
    private final Clock clock;
    private final AccountService accounts;
    private final TransactionTemplate inTransaction;

    public IncomeProposalService(JdbcClient jdbc, Clock clock, AccountService accounts, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.accounts = accounts;
        this.inTransaction = new TransactionTemplate(transactions);
    }

    // ----- reading

    /** The open proposals, by name: stored ones minus what has an income source or was rejected since. */
    public List<IncomeProposal> proposals() {
        List<Payer> owned = sourcePayers();
        List<IncomeRejection> rejections = rejections();
        List<IncomeProposal> result = new ArrayList<>();
        for (IncomeProposal proposal : stored()) {
            if (!blocked(proposal.counterpartyIban(), proposal.nameKey(), proposal.amount().cents(), owned, rejections)) {
                result.add(proposal);
            }
        }
        result.sort(Comparator.comparing((IncomeProposal p) -> p.name().toLowerCase(Locale.ROOT)).thenComparingLong(IncomeProposal::id));
        return result;
    }

    /** One open proposal; empty when there is none with this id or it is no longer open. */
    public Optional<IncomeProposal> open(long id) {
        return proposals().stream().filter(p -> p.id() == id).findFirst();
    }

    /** The payments of the open proposals, newest first, keyed by proposal id, as the transactions are now. Changes nothing. */
    public Map<Long, List<IncomeProposalCharge>> charges() {
        Set<Long> open = new HashSet<>();
        for (IncomeProposal proposal : proposals()) {
            open.add(proposal.id());
        }
        Map<Long, List<IncomeProposalCharge>> result = new HashMap<>();
        jdbc.sql("""
                select c.proposal_id, t.id, t.booking_date, t.amount_cents, a.name
                from income_proposal_charge c
                join transactions t on t.id = c.transaction_id
                join account a on a.id = t.account_id
                order by c.proposal_id, t.booking_date desc, t.id desc""").query((RowCallbackHandler) rs -> {
                    long proposalId = rs.getLong(1);
                    if (open.contains(proposalId)) {
                        result.computeIfAbsent(proposalId, k -> new ArrayList<>()).add(new IncomeProposalCharge(rs.getLong(2),
                                LocalDate.parse(rs.getString(3)), Money.ofCents(rs.getLong(4)), rs.getString(5)));
                    }
                });
        return result;
    }

    public List<IncomeRejection> rejections() {
        return jdbc.sql("select id, name, counterparty_iban, name_key, amount_cents, rejected_at from income_rejection "
                + "order by name collate nocase, id").query(IncomeProposalService::mapRejection).list();
    }

    /** Every stored proposal, also one that an income source or a rejection now hides, in {@code id} order (the CSV export, issue #528). */
    public List<StoredIncomeProposal> storedProposals() {
        return jdbc.sql("""
                select id, name, counterparty_name, counterparty_iban, amount_cents, rhythm, first_due, latest_booked, detected_at
                from income_proposal order by id""").query((rs, row) -> new StoredIncomeProposal(rs.getLong("id"), rs.getString("name"),
                        rs.getString("counterparty_name"), rs.getString("counterparty_iban"), Money.ofCents(rs.getLong("amount_cents")),
                        Rhythm.parse(rs.getString("rhythm")), LocalDate.parse(rs.getString("first_due")),
                        LocalDate.parse(rs.getString("latest_booked")), Instant.parse(rs.getString("detected_at")))).list();
    }

    /** Every stored charge of every stored proposal, by proposal then transaction (the CSV export, issue #528). */
    public List<StoredProposalCharge> storedCharges() {
        return jdbc.sql("select proposal_id, transaction_id from income_proposal_charge order by proposal_id, transaction_id")
                .query((rs, row) -> new StoredProposalCharge(rs.getLong(1), rs.getLong(2))).list();
    }

    // ----- the owner's answers

    /** "Not an income source": stores the rejection of an open proposal. Refused when the proposal is not open. */
    public void reject(long id) {
        IncomeProposal proposal = open(id).orElseThrow(() -> new IncomeException(Reason.PROPOSAL_NOT_OPEN));
        jdbc.sql("insert into income_rejection (counterparty_iban, name_key, name, amount_cents, rejected_at) values (?, ?, ?, ?, ?)")
                .params(proposal.counterpartyIban(), proposal.nameKey(), proposal.name(), proposal.amount().cents(),
                        Instant.now(clock).toString()).update();
    }

    /**
     * Takes a rejection back and looks for proposals again, so the payer shows up at once. The undo is done when the rejection is
     * deleted: a failure of the detection afterwards (a busy database) is logged by its class only and the next sync tries again.
     */
    public void undoRejection(long id) {
        if (jdbc.sql("delete from income_rejection where id = ?").param(id).update() == 0) {
            throw new IncomeException(Reason.REJECTION_NOT_FOUND);
        }
        try {
            detect();
        } catch (RuntimeException e) {
            LOG.warn("Proposing income sources failed: {}", e.getClass().getSimpleName());
        }
    }

    // ----- detection

    /** One payer as the stream is read. {@code name} is the newest row's delivered name with its whitespace collapsed, if it had one. */
    private static final class Group {
        final String iban;
        final String key;
        String name;
        String nameKey = "";
        final List<Charge> charges = new ArrayList<>();

        Group(String iban, String key) {
            this.iban = iban;
            this.key = key;
        }
    }

    /** What detection found for one payer: a rhythm ({@code rhythm} and {@code firstDue} set) or none (irregular). {@code cents} is the amount. */
    private record Found(Group group, IncomeKind kind, long cents, Rhythm rhythm, LocalDate firstDue, LocalDate latestBooked,
            List<Charge> charges) {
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
        List<Payer> owned = sourcePayers();
        List<IncomeRejection> rejections = rejections();
        List<Found> found = new ArrayList<>();
        for (Group group : groups.values()) {
            Optional<Run> run = RepeatingCharges.find(group.charges, today);
            if (run.isPresent()) {
                Run repeating = run.get();
                if (!blocked(group.iban, group.nameKey, repeating.newest().cents(), owned, rejections)) {
                    found.add(new Found(group, IncomeKind.REPEATING, repeating.newest().cents(), repeating.rhythm(),
                            repeating.newest().booked(), repeating.newest().booked(), repeating.charges()));
                }
                continue; // a payer with a rhythm is never proposed as an irregular one as well
            }
            Optional<IrregularIncome.Found> irregular = IrregularIncome.find(group.charges, today);
            if (irregular.isPresent() && !blocked(group.iban, group.nameKey, irregular.get().expectedCents(), owned, rejections)) {
                found.add(new Found(group, IncomeKind.IRREGULAR, irregular.get().expectedCents(), null, null,
                        irregular.get().newest().booked(), irregular.get().charges()));
            }
        }
        String at = Instant.now(clock).toString();
        inTransaction.executeWithoutResult(status -> store(found, at));
        return found.size();
    }

    /** The incoming rows of the look-back window, in date order, as groups of plain values: the filter of {@code IncomeService}. */
    private Map<String, Group> read(LocalDate today) {
        Map<String, Group> groups = new LinkedHashMap<>();
        jdbc.sql("""
                select t.id, t.booking_date, t.amount_cents, t.counterparty_name, t.counterparty_iban
                from transactions t
                join account a on a.id = t.account_id
                left join income_choice c on c.transaction_id = t.id
                where a.scope = 'private' and a.source <> 'bookkeeping' and t.status = 'booked' and t.amount_cents > 0
                  and t.is_transfer = 0 and c.transaction_id is null and t.booking_date >= ?
                  and %s = 0
                order by t.booking_date, t.id""".formatted(IncomeService.CATEGORISED)).param(today.minusMonths(FixedCostProposalService.LOOK_BACK_MONTHS).toString())
                .query((RowCallbackHandler) rs -> add(groups, rs));
        return groups;
    }

    private static void add(Map<String, Group> groups, ResultSet rs) throws SQLException {
        String iban = nonEmpty(FixedCostService.compactIban(rs.getString("counterparty_iban")));
        String delivered = rs.getString("counterparty_name");
        String nameKey = TransactionService.normalise(delivered);
        // One with neither an IBAN nor a name has no payer.
        if (iban == null && nameKey.isEmpty()) {
            return;
        }
        String key = iban != null ? "i|" + iban : "n|" + nameKey;
        Group group = groups.computeIfAbsent(key, k -> new Group(iban, k));
        if (!nameKey.isEmpty()) {
            group.name = delivered.strip().replaceAll("\\s+", " ");
            group.nameKey = nameKey;
        }
        group.charges.add(new Charge(rs.getLong("id"), LocalDate.parse(rs.getString("booking_date")), rs.getLong("amount_cents")));
    }

    private static String nonEmpty(String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    private void store(List<Found> found, String at) {
        // The first statement is a write that changes nothing, so the single SQLite writer is taken (and waited for) up front instead of
        // upgrading a read lock halfway (as FixedCostProposalService.store).
        jdbc.sql("update income_proposal set detected_at = detected_at where 0").update();
        Map<String, Long> existing = new HashMap<>();
        jdbc.sql("select group_key, id from income_proposal").query((rs, row) -> existing.put(rs.getString(1), rs.getLong(2))).list();
        Set<String> kept = new HashSet<>();
        for (Found item : found) {
            Group group = item.group();
            String name = group.name != null ? group.name : group.iban;
            kept.add(group.key);
            Long id = existing.get(group.key);
            if (id == null) {
                jdbc.sql("""
                        insert into income_proposal (group_key, name, counterparty_name, counterparty_iban, name_key, amount_cents,
                            kind, rhythm, first_due, latest_booked, detected_at, currency)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                        .params(group.key, name, group.name, group.iban, group.nameKey, item.cents(), item.kind().code(), rhythmCode(item),
                                text(item.firstDue()), item.latestBooked().toString(), at, Regional.currency())
                        .update();
                id = jdbc.sql("select id from income_proposal where group_key = ?").param(group.key).query(Long.class).single();
            } else {
                jdbc.sql("""
                        update income_proposal set name = ?, counterparty_name = ?, counterparty_iban = ?, name_key = ?, amount_cents = ?,
                            kind = ?, rhythm = ?, first_due = ?, latest_booked = ? where id = ?""")
                        .params(name, group.name, group.iban, group.nameKey, item.cents(), item.kind().code(), rhythmCode(item),
                                text(item.firstDue()), item.latestBooked().toString(), id).update();
                jdbc.sql("delete from income_proposal_charge where proposal_id = ?").param(id).update();
            }
            for (Charge charge : item.charges()) {
                jdbc.sql("insert into income_proposal_charge (proposal_id, transaction_id) values (?, ?)").params(id, charge.id()).update();
            }
        }
        for (Map.Entry<String, Long> old : existing.entrySet()) {
            if (!kept.contains(old.getKey())) {
                jdbc.sql("delete from income_proposal where id = ?").param(old.getValue()).update();
            }
        }
    }

    private static String rhythmCode(Found item) {
        return item.rhythm() == null ? null : item.rhythm().code();
    }

    private static String text(LocalDate date) {
        return date == null ? null : date.toString();
    }

    // ----- what hides a proposal

    /** What an income source says about its payer, as {@link IncomeAttribution} reads it: the IBAN when it has one, else the normalised name. */
    private record Payer(String iban, String nameKey) {
    }

    private List<Payer> sourcePayers() {
        List<Payer> payers = new ArrayList<>();
        jdbc.sql("select counterparty_iban, counterparty_name from income_source").query((RowCallbackHandler) rs -> {
            String iban = nonEmpty(FixedCostService.compactIban(rs.getString(1)));
            String name = TransactionService.normalise(rs.getString(2));
            if (iban != null) {
                payers.add(new Payer(iban, ""));
            } else if (!name.isEmpty()) {
                payers.add(new Payer(null, name));
            } // a source without a payer blocks nothing
        });
        return payers;
    }

    private static boolean blocked(String iban, String nameKey, long cents, List<Payer> owned, List<IncomeRejection> rejections) {
        for (Payer payer : owned) {
            if (payer.iban() != null ? payer.iban().equals(iban) : !nameKey.isEmpty() && payer.nameKey().equals(nameKey)) {
                return true;
            }
        }
        for (IncomeRejection rejection : rejections) {
            boolean same = rejection.counterpartyIban() != null ? rejection.counterpartyIban().equals(iban)
                    : !rejection.nameKey().isEmpty() && rejection.nameKey().equals(nameKey);
            long gap = ReservationService.amountGap(cents, rejection.amount().cents());
            if (same && ReservationService.amountClose(gap, rejection.amount().cents())) {
                return true;
            }
        }
        return false;
    }

    // ----- mapping

    private List<IncomeProposal> stored() {
        return jdbc.sql("""
                select p.id, p.name, p.counterparty_name, p.counterparty_iban, p.name_key, p.amount_cents, p.kind, p.rhythm, p.first_due,
                       p.latest_booked, (select count(*) from income_proposal_charge c where c.proposal_id = p.id) as charges
                from income_proposal p""").query((rs, row) -> new IncomeProposal(rs.getLong("id"), rs.getString("name"),
                        rs.getString("counterparty_name"), rs.getString("counterparty_iban"), rs.getString("name_key"),
                        IncomeKind.parse(rs.getString("kind")), Money.ofCents(rs.getLong("amount_cents")),
                        rs.getString("rhythm") == null ? null : Rhythm.parse(rs.getString("rhythm")),
                        rs.getString("first_due") == null ? null : LocalDate.parse(rs.getString("first_due")),
                        LocalDate.parse(rs.getString("latest_booked")), rs.getInt("charges"))).list();
    }

    private static IncomeRejection mapRejection(ResultSet rs, int row) throws SQLException {
        return new IncomeRejection(rs.getLong("id"), rs.getString("name"), rs.getString("counterparty_iban"), rs.getString("name_key"),
                Money.ofCents(rs.getLong("amount_cents")), Instant.parse(rs.getString("rejected_at")));
    }
}
