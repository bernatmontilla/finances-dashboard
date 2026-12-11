package finances.accounts;

import finances.accounts.InvestmentException.Reason;
import finances.money.Money;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Deposits and withdrawals of an investment account taken from transactions (issue #279, docs/decisions/279-investment-flows-from-transactions.md).
 * A transfer between an investment account and another own account is proposed as a flow; only the owner's answer makes one: confirm it
 * (a new flow linked to the transaction), link it to the flow the owner already typed for the same money, or reject it. Nothing is
 * stored for a proposal: it is worked out from the transfers as they are now, so a sync or an import never writes here (hard rule 10).
 * The one write of this class is the owner's rejection, deleted only by {@link #undoRejection}. Nothing is logged: amounts and names are
 * the owner's data (hard rule 11).
 *
 * <p>Which transactions: a booked transfer (as {@link TransferService} decides) that is either a row of the investment account itself,
 * its amount as it is; or an unpaired row of another account whose counterparty IBAN is the investment account's, its amount turned
 * round (the case of an investment account with no transactions of its own, or whose own row for the same money, within {@link #MATCH_DAYS}
 * days, is not paired with it: then the own row is the proposal and this one is not). When a transfer is paired, only the investment account's side
 * is proposed, and not at all when the other side already backs a flow. An unpaired own row is not proposed either when a flow made from
 * another account's row has the same amount within {@link #MATCH_DAYS} days (the other side was confirmed before this row arrived). A transfer between two investment accounts is proposed on each
 * account by that account's own row only.
 */
@Service
public class InvestmentFlowProposals {

    /** How many days apart a typed flow and a transaction may be to count as the same money (the owner types the date by hand). */
    public static final int MATCH_DAYS = 7;

    private final JdbcClient jdbc;
    private final Clock clock;
    private final InvestmentService investments;

    public InvestmentFlowProposals(JdbcClient jdbc, Clock clock, InvestmentService investments) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.investments = investments;
    }

    private static final String CANDIDATES = """
            select t.id, t.account_id, a.kind as account_kind, t.booking_date, t.amount_cents, t.transfer_with,
                   coalesce(t.clean_counterparty_iban, t.counterparty_iban) as iban, a.name as account_name,
                   (select p.account_id from transactions p where p.id = t.transfer_with) as partner_account,
                   (select pa.name from transactions p join account pa on pa.id = p.account_id where p.id = t.transfer_with) as partner_name,
                   exists (select 1 from investment_flow f where f.transaction_id = t.transfer_with) as partner_backs
            from transactions t join account a on a.id = t.account_id
            where t.status = 'booked' and t.is_transfer = 1 and a.source <> 'bookkeeping'
              and not exists (select 1 from investment_flow f where f.transaction_id = t.id)
              and not exists (select 1 from investment_flow_rejection r where r.transaction_id = t.id)
            order by t.booking_date desc, t.id desc""";

    private record Target(long id, String name) {
    }

    private record OwnRow(long cents, LocalDate date) {
    }

    /**
     * The booked transfers of the open investment accounts that no pairing explains (the account's own side of a transfer whose other side
     * is not paired with it), whatever the owner answered to them: the money a row of the other account that names this account's IBAN
     * may also be (see the comment in {@link #all()}).
     */
    private static final String OWN_UNPAIRED = """
            select t.account_id, t.booking_date, t.amount_cents
            from transactions t join account a on a.id = t.account_id
            where t.status = 'booked' and t.is_transfer = 1 and t.transfer_with is null
              and a.kind = 'investment' and a.source <> 'bookkeeping' and a.archived = 0""";

    /** The flows already made from a row of another account (not from a row of the investment account itself): the money an own row may be too. */
    private static final String FLOWS_FROM_OTHER_ACCOUNTS = """
            select f.account_id, f.flow_date, f.amount_cents
            from investment_flow f join transactions t on t.id = f.transaction_id
            where t.account_id <> f.account_id""";

    /** The open proposals of one investment account, newest first. Empty for an account that is not an open investment account. */
    public List<InvestmentFlowProposal> proposals(long accountId) {
        return all().stream().filter(p -> p.accountId() == accountId).toList();
    }

    /** One open proposal, by its transaction; empty when there is none. */
    public Optional<InvestmentFlowProposal> open(long accountId, long transactionId) {
        return proposals(accountId).stream().filter(p -> p.transactionId() == transactionId).findFirst();
    }

    /** Every open proposal of every investment account, newest first. */
    List<InvestmentFlowProposal> all() {
        Map<Long, Target> byAccount = new HashMap<>();
        Map<String, Target> byIban = new HashMap<>();
        jdbc.sql("select id, name, iban from account where kind = 'investment' and source <> 'bookkeeping' and archived = 0").query((RowCallbackHandler) rs -> {
            Target target = new Target(rs.getLong("id"), rs.getString("name"));
            byAccount.put(target.id(), target);
            String iban = FixedCostService.compactIban(rs.getString("iban"));
            if (iban != null && !iban.isEmpty()) {
                // An IBAN that two accounts share names neither.
                byIban.merge(iban, target, (a, b) -> new Target(-1, ""));
            }
        });
        byIban.values().removeIf(t -> t.id() < 0);
        if (byAccount.isEmpty()) {
            return List.of();
        }
        Map<Long, List<OwnRow>> ownRows = new HashMap<>();
        jdbc.sql(OWN_UNPAIRED).query((RowCallbackHandler) rs -> ownRows.computeIfAbsent(rs.getLong("account_id"), id -> new ArrayList<>())
                .add(new OwnRow(rs.getLong("amount_cents"), LocalDate.parse(rs.getString("booking_date")))));
        Map<Long, List<OwnRow>> fromOthers = new HashMap<>();
        jdbc.sql(FLOWS_FROM_OTHER_ACCOUNTS).query((RowCallbackHandler) rs -> fromOthers.computeIfAbsent(rs.getLong("account_id"), id -> new ArrayList<>())
                .add(new OwnRow(rs.getLong("amount_cents"), LocalDate.parse(rs.getString("flow_date")))));
        Map<Long, List<InvestmentFlow>> unlinked = new HashMap<>();
        List<InvestmentFlowProposal> found = new ArrayList<>();
        jdbc.sql(CANDIDATES).query((RowCallbackHandler) rs -> {
            long account = rs.getLong("account_id");
            long cents = rs.getLong("amount_cents");
            if (cents == 0 || cents == Long.MIN_VALUE) {
                return;
            }
            long partner = rs.getLong("partner_account");
            boolean paired = !rs.wasNull();
            Target mine = byAccount.get(account);
            Target target;
            long signed;
            String other;
            if (mine != null) {
                if (paired && !byAccount.containsKey(partner) && rs.getBoolean("partner_backs")) {
                    return; // the other side (not an investment account, which has its own proposal) was confirmed already: the same money
                }
                target = mine;
                signed = cents;
                other = rs.getString("partner_name");
                // An unpaired own row whose money the owner already confirmed from the other account's row (it arrived later than a pairing
                // allows) is that same money: not proposed, so it cannot be counted a second time.
                LocalDate ownDate = LocalDate.parse(rs.getString("booking_date"));
                if (!paired && fromOthers.getOrDefault(account, List.of()).stream()
                        .anyMatch(r -> r.cents() == cents && Math.abs(ChronoUnit.DAYS.between(r.date(), ownDate)) <= MATCH_DAYS)) {
                    return;
                }
            } else {
                String iban = FixedCostService.compactIban(rs.getString("iban"));
                target = paired || iban == null ? null : byIban.get(iban);
                if (target == null) {
                    return;
                }
                signed = -cents;
                other = rs.getString("account_name");
                LocalDate otherDate = LocalDate.parse(rs.getString("booking_date"));
                // When both sides are unpaired (dates too far apart for a pairing), the account's own row is the same money as this one:
                // only the own row is proposed, so confirming it cannot leave this one to be counted a second time.
                if (ownRows.getOrDefault(target.id(), List.of()).stream()
                        .anyMatch(r -> r.cents() == signed && Math.abs(ChronoUnit.DAYS.between(r.date(), otherDate)) <= MATCH_DAYS)) {
                    return;
                }
            }
            LocalDate date = LocalDate.parse(rs.getString("booking_date"));
            List<InvestmentFlow> flows = unlinked.computeIfAbsent(target.id(), id -> investments.flows(id).stream().filter(f -> !f.linked()).toList());
            List<InvestmentFlow> matches = flows.stream()
                    .filter(f -> f.amount().cents() == signed && Math.abs(ChronoUnit.DAYS.between(f.date(), date)) <= MATCH_DAYS)
                    .toList();
            found.add(new InvestmentFlowProposal(rs.getLong("id"), target.id(), Money.eur(signed), date, other, matches));
        });
        return found;
    }

    // ----- the owner's answers

    /**
     * Makes a deposit or withdrawal of an open proposal, dated the booking day and linked to its transaction. Refused when the proposal
     * is not open, and when the owner already typed a flow that looks like the same money, unless {@code separate} says it is another one.
     */
    @Transactional
    public InvestmentFlow confirm(long accountId, long transactionId, boolean separate) {
        InvestmentFlowProposal proposal = open(accountId, transactionId).orElseThrow(() -> new InvestmentException(Reason.PROPOSAL_NOT_OPEN));
        if (!proposal.matches().isEmpty() && !separate) {
            throw new InvestmentException(Reason.MATCHING_FLOW);
        }
        return investments.addLinkedFlow(accountId, proposal.amount().cents(), proposal.date(), transactionId);
    }

    /** Says that a flow the owner typed is the money of an open proposal: links them, and changes nothing else. */
    @Transactional
    public void link(long accountId, long transactionId, long flowId) {
        InvestmentFlowProposal proposal = open(accountId, transactionId).orElseThrow(() -> new InvestmentException(Reason.PROPOSAL_NOT_OPEN));
        if (proposal.matches().stream().noneMatch(f -> f.id() == flowId)) {
            throw new InvestmentException(Reason.FLOW_NOT_MATCHING);
        }
        investments.linkFlow(accountId, flowId, transactionId);
    }

    /** "Not a deposit or withdrawal": stores the rejection of an open proposal. */
    @Transactional
    public void reject(long accountId, long transactionId) {
        open(accountId, transactionId).orElseThrow(() -> new InvestmentException(Reason.PROPOSAL_NOT_OPEN));
        jdbc.sql("insert into investment_flow_rejection (transaction_id, rejected_at) values (?, ?) on conflict (transaction_id) do nothing")
                .params(transactionId, Instant.now(clock).toString()).update();
    }

    /** Takes a rejection of this account back, so the transfer is proposed again. */
    @Transactional
    public void undoRejection(long accountId, long transactionId) {
        investments.requireEditable(accountId);
        boolean ours = rejections(accountId).stream().anyMatch(r -> r.transactionId() == transactionId);
        if (!ours || jdbc.sql("delete from investment_flow_rejection where transaction_id = ?").param(transactionId).update() == 0) {
            throw new InvestmentException(Reason.REJECTION_NOT_FOUND);
        }
    }

    /** The rejected transfers of one investment account, newest first. */
    public List<InvestmentFlowRejection> rejections(long accountId) {
        return allRejections().stream().filter(r -> r.accountId() == accountId).toList();
    }

    /**
     * Every rejection, with the investment account it belongs to as the transfer is now (the one whose own row it is, or the one that the
     * row's counterparty IBAN names), newest first. A rejection whose transfer no longer points at an investment account has none to show
     * on, but stays stored.
     */
    private List<InvestmentFlowRejection> allRejections() {
        Map<String, Long> byIban = new HashMap<>();
        Map<Long, Boolean> investment = new HashMap<>();
        jdbc.sql("select id, iban, kind from account where source <> 'bookkeeping'").query((RowCallbackHandler) rs -> {
            boolean isInvestment = "investment".equals(rs.getString("kind"));
            investment.put(rs.getLong("id"), isInvestment);
            String iban = FixedCostService.compactIban(rs.getString("iban"));
            if (isInvestment && iban != null && !iban.isEmpty()) {
                byIban.merge(iban, rs.getLong("id"), (a, b) -> -1L);
            }
        });
        List<InvestmentFlowRejection> result = new ArrayList<>();
        jdbc.sql("""
                select r.transaction_id, r.rejected_at, t.account_id, t.booking_date, t.amount_cents, t.transfer_with,
                       coalesce(t.clean_counterparty_iban, t.counterparty_iban) as iban
                from investment_flow_rejection r join transactions t on t.id = r.transaction_id
                order by r.rejected_at desc, r.transaction_id desc""").query((RowCallbackHandler) rs -> {
            result.add(rejection(rs, byIban, investment));
        });
        result.removeIf(r -> r.accountId() < 0);
        result.sort(Comparator.comparing(InvestmentFlowRejection::rejectedAt).reversed());
        return result;
    }

    private static InvestmentFlowRejection rejection(ResultSet rs, Map<String, Long> byIban, Map<Long, Boolean> investment) throws SQLException {
        long own = rs.getLong("account_id");
        long cents = rs.getLong("amount_cents");
        rs.getLong("transfer_with");
        boolean paired = !rs.wasNull();
        long account = -1;
        long signed = cents;
        if (Boolean.TRUE.equals(investment.get(own))) {
            account = own;
        } else if (!paired) {
            String iban = FixedCostService.compactIban(rs.getString("iban"));
            Long named = iban == null ? null : byIban.get(iban);
            if (named != null && named > 0) {
                account = named;
                signed = -cents;
            }
        }
        return new InvestmentFlowRejection(rs.getLong("transaction_id"), account, Money.eur(signed), LocalDate.parse(rs.getString("booking_date")),
                Instant.parse(rs.getString("rejected_at")));
    }
}
