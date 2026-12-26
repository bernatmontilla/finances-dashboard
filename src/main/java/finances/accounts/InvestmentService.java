package finances.accounts;

import finances.money.AmountFormatException;
import finances.money.Money;
import finances.money.Regional;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The amount put into an investment account (issue #124): deposits and withdrawals the owner enters by hand, or confirms from a
 * transaction (issue #279, through {@link InvestmentFlowProposals}), and nothing else. This is the only writer of {@code investment_flow};
 * no sync, import, restore or migration adds, changes or removes a row (hard rule 10). The
 * value of the account stays what it was: a balance, entered through {@link AccountService}. Nothing is logged: amounts and names are
 * the owner's data (hard rule 11).
 */
@Service
public class InvestmentService {

    private final JdbcClient jdbc;
    private final Clock clock;
    private final AccountService accounts;

    public InvestmentService(JdbcClient jdbc, Clock clock, AccountService accounts) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.accounts = accounts;
    }

    /**
     * Reads what the owner typed in the amount field: no sign (the direction is chosen apart), and not zero. The sign check is on the
     * text, because a leading {@code +} parses to the same amount as none.
     */
    public static Money parseTyped(String typed) {
        Money amount = Money.parse(typed);
        char first = typed.strip().charAt(0); // parse refused an empty text
        if (first == '-' || first == '+') {
            throw new InvestmentException(InvestmentException.Reason.AMOUNT_SIGNED);
        }
        if (amount.isZero()) {
            throw new InvestmentException(InvestmentException.Reason.AMOUNT_ZERO);
        }
        return amount;
    }

    /** Reads a typed date; a blank one is no date. */
    public static LocalDate parseDate(String typed) {
        if (typed == null || typed.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(typed.strip());
        } catch (DateTimeParseException e) {
            throw new InvestmentException(InvestmentException.Reason.DATE_INVALID);
        }
    }

    /** Oldest day first; among the same day, the first typed first. */
    public List<InvestmentFlow> flows(long accountId) {
        accounts.get(accountId);
        return jdbc.sql("""
                        select id, account_id, amount_cents, currency, flow_date, entered_at, transaction_id
                        from investment_flow where account_id = ? order by flow_date, id
                        """)
                .param(accountId)
                .query(InvestmentService::flow)
                .list();
    }

    public InvestmentFlow getFlow(long accountId, long flowId) {
        return jdbc.sql("""
                        select id, account_id, amount_cents, currency, flow_date, entered_at, transaction_id
                        from investment_flow where id = ? and account_id = ?
                        """)
                .params(flowId, accountId)
                .query(InvestmentService::flow)
                .optional()
                .orElseThrow(() -> new InvestmentException(InvestmentException.Reason.NOT_FOUND));
    }

    @Transactional
    public InvestmentFlow addFlow(long accountId, InvestmentFlow.Direction direction, Money amount, LocalDate date) {
        Account account = requireEditable(accountId);
        long signed = signed(direction, amount);
        checkDate(date);
        checkTotal(account.id(), signed, null);
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("insert into investment_flow (account_id, flow_date, amount_cents, currency, entered_at) values (?, ?, ?, ?, ?)")
                .params(accountId, date.toString(), signed, Regional.currency(), Instant.now(clock).toString())
                .update(key);
        return getFlow(accountId, key.getKey().longValue());
    }

    /** The SQLite driver's error code for a violated constraint (a unique index here). */
    private static final int SQLITE_CONSTRAINT = 19;

    /**
     * A flow the owner confirmed from the transaction {@code transactionId} (issue #279): signed as the money moved for the account, dated
     * the booking day, and linked to that transaction so it counts once. Only {@link InvestmentFlowProposals} should be the one to call this, after it has
     * checked that the transaction is an open proposal of this account.
     */
    @Transactional
    public InvestmentFlow addLinkedFlow(long accountId, long signedCents, LocalDate date, long transactionId) {
        Account account = requireEditable(accountId);
        if (signedCents == 0 || signedCents == Long.MIN_VALUE) {
            throw new InvestmentException(InvestmentException.Reason.AMOUNT_ZERO);
        }
        checkDate(date);
        checkTotal(account.id(), signedCents, null);
        KeyHolder key = new GeneratedKeyHolder();
        try {
            jdbc.sql("insert into investment_flow (account_id, flow_date, amount_cents, currency, entered_at, transaction_id) values (?, ?, ?, ?, ?, ?)")
                    .params(accountId, date.toString(), signedCents, Regional.currency(), Instant.now(clock).toString(), transactionId)
                    .update(key);
        } catch (DataAccessException e) {
            // Two confirms of one transaction at once: the unique index let the first one in; the second finds the proposal no longer open.
            // The SQLite driver's constraint error (code 19) is not translated by Spring (state null), so it is told by its code.
            if (e instanceof DataIntegrityViolationException || e.getCause() instanceof SQLException sql && sql.getErrorCode() == SQLITE_CONSTRAINT) {
                throw new InvestmentException(InvestmentException.Reason.PROPOSAL_NOT_OPEN);
            }
            throw e;
        }
        return getFlow(accountId, key.getKey().longValue());
    }

    /** Links a flow the owner typed to the transaction that it is the same money as; nothing else about the flow changes. */
    @Transactional
    public void linkFlow(long accountId, long flowId, long transactionId) {
        requireEditable(accountId);
        getFlow(accountId, flowId);
        jdbc.sql("update investment_flow set transaction_id = ? where id = ? and account_id = ? and transaction_id is null")
                .params(transactionId, flowId, accountId)
                .update();
    }

    @Transactional
    public InvestmentFlow correctFlow(long accountId, long flowId, InvestmentFlow.Direction direction, Money amount, LocalDate date) {
        Account account = requireEditable(accountId);
        getFlow(accountId, flowId);
        long signed = signed(direction, amount);
        checkDate(date);
        checkTotal(account.id(), signed, flowId);
        jdbc.sql("update investment_flow set flow_date = ?, amount_cents = ? where id = ? and account_id = ?")
                .params(date.toString(), signed, flowId, accountId)
                .update();
        return getFlow(accountId, flowId);
    }

    @Transactional
    public void removeFlow(long accountId, long flowId) {
        requireEditable(accountId);
        getFlow(accountId, flowId);
        jdbc.sql("delete from investment_flow where id = ? and account_id = ?").params(flowId, accountId).update();
    }

    /**
     * Every flow in {@code id} order, {@code limit} at a time, the ones after {@code afterId} (null: from the start); for the export
     * (issue #163), which writes one batch before it reads the next.
     */
    public List<InvestmentFlow> flowBatch(Long afterId, int limit) {
        return jdbc.sql("""
                        select id, account_id, amount_cents, currency, flow_date, entered_at, transaction_id
                        from investment_flow where id > ? order by id limit ?
                        """)
                .params(afterId == null ? 0L : afterId, limit)
                .query(InvestmentService::flow)
                .list();
    }

    /** Every rejection of a proposed flow as stored (issue #279), by transaction; for the export, which has no use for the proposals. */
    public List<StoredFlowRejection> storedRejections() {
        return jdbc.sql("select transaction_id, rejected_at from investment_flow_rejection order by transaction_id")
                .query((rs, row) -> new StoredFlowRejection(rs.getLong(1), Instant.parse(rs.getString(2)))).list();
    }

    // ----- rules

    /** An account of kind investment, of any source (the amount put in is the owner's own record), that is not archived. */
    Account requireEditable(long accountId) {
        Account account;
        try {
            account = accounts.get(accountId);
        } catch (AccountException e) {
            throw new InvestmentException(InvestmentException.Reason.NOT_FOUND);
        }
        if (account.source() == Source.BOOKKEEPING) {
            throw new InvestmentException(InvestmentException.Reason.BOOKKEEPING);
        }
        if (account.kind() != Kind.INVESTMENT) {
            throw new InvestmentException(InvestmentException.Reason.NOT_INVESTMENT);
        }
        if (account.archived()) {
            throw new InvestmentException(InvestmentException.Reason.ARCHIVED);
        }
        return account;
    }

    private static long signed(InvestmentFlow.Direction direction, Money amount) {
        if (amount.isZero()) {
            throw new InvestmentException(InvestmentException.Reason.AMOUNT_ZERO);
        }
        if (amount.isNegative()) {
            throw new InvestmentException(InvestmentException.Reason.AMOUNT_SIGNED);
        }
        return direction == InvestmentFlow.Direction.WITHDRAWAL ? -amount.cents() : amount.cents();
    }

    private void checkDate(LocalDate date) {
        if (date == null) {
            throw new InvestmentException(InvestmentException.Reason.DATE_REQUIRED);
        }
        if (date.isAfter(accounts.today())) {
            throw new InvestmentException(InvestmentException.Reason.DATE_IN_FUTURE);
        }
    }

    /** The total put in must fit a {@code long}: refused, never wrapped. {@code replacing} is the flow that the new one takes the place of. */
    private void checkTotal(long accountId, long signed, Long replacing) {
        long total = 0;
        try {
            for (InvestmentFlow existing : flows(accountId)) {
                if (replacing == null || existing.id() != replacing) {
                    total = Math.addExact(total, existing.amount().cents());
                }
            }
            Money.ofCents(Math.addExact(total, signed)); // Money refuses Long.MIN_VALUE, which no page could show
        } catch (ArithmeticException | AmountFormatException e) {
            throw new InvestmentException(InvestmentException.Reason.TOTAL_TOO_LARGE);
        }
    }

    private static InvestmentFlow flow(ResultSet rs, int row) throws SQLException {
        long transaction = rs.getLong("transaction_id");
        Long linked = rs.wasNull() ? null : transaction; // wasNull answers for the last column read, so it is asked right here
        return new InvestmentFlow(
                rs.getLong("id"),
                rs.getLong("account_id"),
                Money.of(rs.getLong("amount_cents"), rs.getString("currency")),
                LocalDate.parse(rs.getString("flow_date")),
                Instant.parse(rs.getString("entered_at")),
                linked);
    }
}
