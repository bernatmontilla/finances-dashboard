package finances.accounts;

import finances.accounts.SavingsGoal.Status;
import finances.accounts.SavingsGoalException.Reason;
import finances.money.Money;
import finances.money.Regional;
import finances.money.Reserving;
import finances.money.Saving;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The savings goals of savings and investment accounts (issue #126): entered by hand and nothing else. This is the only writer of
 * {@code savings_goal}; no sync, import, restore or migration adds, changes or removes a row (hard rule 10). A goal never moves money
 * and never feeds a headline number. Progress, what is still needed and the monthly amount are worked out on read by
 * {@link Saving} from the account's newest balance and never stored. Nothing is logged: names and amounts are the owner's data
 * (hard rule 11).
 */
@Service
public class SavingsGoalService {

    private static final String COLUMNS = "id, account_id, name, target_cents, currency, target_date, share_cents, status, created_at, changed_at";

    private final JdbcClient jdbc;
    private final Clock clock;
    private final AccountService accounts;

    public SavingsGoalService(JdbcClient jdbc, Clock clock, AccountService accounts) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.accounts = accounts;
    }

    // ----- reading what the owner typed

    /** A target typed without a sign (the text is checked, because a leading {@code +} parses to the same amount), above zero. */
    public static Money parseTarget(String typed) {
        Money target = Money.parse(typed);
        char first = typed.strip().charAt(0); // parse refused an empty text
        if (first == '-' || first == '+') {
            throw new SavingsGoalException(Reason.TARGET_SIGNED);
        }
        if (target.isZero()) {
            throw new SavingsGoalException(Reason.TARGET_ZERO);
        }
        if (target.cents() > Reserving.MAX_AMOUNT_CENTS) {
            throw new SavingsGoalException(Reason.TARGET_TOO_LARGE);
        }
        return target;
    }

    /** A share typed without a sign; a blank one is no share (the goal takes the whole balance). Zero is a share. */
    public static Money parseShare(String typed) {
        if (typed == null || typed.isBlank()) {
            return null;
        }
        Money share = Money.parse(typed);
        char first = typed.strip().charAt(0);
        if (first == '-' || first == '+') {
            throw new SavingsGoalException(Reason.SHARE_SIGNED);
        }
        if (share.cents() > Reserving.MAX_AMOUNT_CENTS) {
            throw new SavingsGoalException(Reason.SHARE_TOO_LARGE);
        }
        return share;
    }

    /** Reads a typed date; a blank one is no date. */
    public static LocalDate parseDate(String typed) {
        if (typed == null || typed.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(typed.strip());
        } catch (DateTimeParseException e) {
            throw new SavingsGoalException(Reason.DATE_INVALID);
        }
    }

    // ----- reading goals

    public Optional<SavingsGoal> find(long id) {
        return jdbc.sql("select " + COLUMNS + " from savings_goal where id = ?").param(id).query(SavingsGoalService::goal).optional();
    }

    public SavingsGoal get(long id) {
        return find(id).orElseThrow(() -> new SavingsGoalException(Reason.NOT_FOUND));
    }

    /** Every goal in {@code id} order, {@code limit} at a time, the ones after {@code afterId} (null: from the start); for the export (issue #163). */
    public List<SavingsGoal> batch(Long afterId, int limit) {
        return jdbc.sql("select " + COLUMNS + " from savings_goal where id > ? order by id limit ?")
                .params(afterId == null ? 0L : afterId, limit)
                .query(SavingsGoalService::goal)
                .list();
    }

    /** The accounts a goal can be put on: savings and investment, not archived, not the bookkeeping account. */
    public List<Account> eligibleAccounts() {
        return accounts.list(false).stream()
                .map(AccountSummary::account)
                .filter(SavingsGoalService::eligibleKind)
                .toList();
    }

    /**
     * The goals of one account with where they stand today. Empty lists for an account that has none; the page of an account that is not
     * a savings or investment account does not ask.
     */
    public AccountGoals ofAccount(Account account) {
        return standings(account, goalsOf(account.id()));
    }

    /** The accounts that have goals, active ones and archived ones (their goals stay visible), by name. */
    public List<AccountGoals> everyAccountWithGoals() {
        List<AccountGoals> result = new ArrayList<>();
        for (Account account : accounts.everyAccount()) {
            if (account.source() == Source.BOOKKEEPING) {
                continue;
            }
            List<SavingsGoal> goals = goalsOf(account.id());
            if (!goals.isEmpty()) {
                result.add(standings(account, goals));
            }
        }
        result.sort(Comparator.comparing((AccountGoals g) -> g.account().name().toLowerCase(Locale.ROOT)).thenComparingLong(g -> g.account().id()));
        return result;
    }

    private List<SavingsGoal> goalsOf(long accountId) {
        return jdbc.sql("select " + COLUMNS + " from savings_goal where account_id = ? order by id")
                .param(accountId)
                .query(SavingsGoalService::goal)
                .list();
    }

    private AccountGoals standings(Account account, List<SavingsGoal> goals) {
        LocalDate today = accounts.today();
        Optional<BalanceEntry> newest = accounts.history(account.id()).stream().findFirst();
        Money balance = newest.map(BalanceEntry::amount).orElse(null);
        LocalDate balanceDate = newest.map(BalanceEntry::date).orElse(null);
        List<SavingsGoal> open = goals.stream().filter(SavingsGoal::isOpen).toList();
        long assigned = assignedCents(open, balance);
        boolean underWater = balance != null && Saving.underWater(balance.cents(), assigned);
        List<SavingsGoalStanding> openStandings = new ArrayList<>();
        List<SavingsGoalStanding> reachedStandings = new ArrayList<>();
        for (SavingsGoal goal : goals) {
            SavingsGoalStanding standing = standing(goal, balance, balanceDate, underWater, today);
            (goal.isOpen() ? openStandings : reachedStandings).add(standing);
        }
        return new AccountGoals(account, balance, balanceDate, openStandings, reachedStandings, Money.ofCents(assigned),
                balance == null ? null : Money.ofCents(Saving.unassigned(balance.cents(), assigned)),
                balance == null ? null : Money.ofCents(Saving.shortfall(balance.cents(), assigned)), underWater);
    }

    /** What open goals hold: their shares, and the whole balance for a goal without a share. Never wraps. */
    private static long assignedCents(List<SavingsGoal> open, Money balance) {
        try {
            long total = 0;
            for (SavingsGoal goal : open) {
                long held = goal.hasShare() ? goal.share().cents() : balance == null ? 0 : Saving.progress(balance.cents());
                total = Saving.assigned(total, held);
            }
            return total;
        } catch (ArithmeticException e) {
            return Long.MAX_VALUE;
        }
    }

    private static SavingsGoalStanding standing(SavingsGoal goal, Money balance, LocalDate balanceDate, boolean accountUnderWater, LocalDate today) {
        boolean open = goal.isOpen();
        if (balance == null) {
            return new SavingsGoalStanding(goal, null, null, null, null, false, null, open && Saving.pastDate(goal.targetDate(), today), false);
        }
        long held = Saving.progress(goal.hasShare() ? goal.share().cents() : balance.cents());
        long target = goal.target().cents();
        long needed = Saving.stillNeeded(target, held);
        boolean active = goal.status() == Status.ACTIVE;
        var monthly = active ? Saving.monthly(needed, today, goal.targetDate()) : java.util.OptionalLong.empty();
        return new SavingsGoalStanding(goal, Money.ofCents(held), balanceDate, Money.ofCents(needed), Saving.percent(target, held).stream().boxed().findFirst().orElse(null),
                held >= target, monthly.isPresent() ? Money.ofCents(monthly.getAsLong()) : null,
                open && Saving.pastDate(goal.targetDate(), today), open && goal.hasShare() && accountUnderWater);
    }

    // ----- writing goals

    @Transactional
    public SavingsGoal add(long accountId, String name, Money target, LocalDate targetDate, Money share) {
        Account account = requireEditable(accountId);
        String cleanName = cleanName(name);
        checkTarget(target);
        checkDate(targetDate, null);
        checkShare(share);
        checkShares(account, null, share, null);
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("""
                        insert into savings_goal (account_id, name, target_cents, currency, target_date, share_cents, status, created_at)
                        values (?, ?, ?, ?, ?, ?, 'active', ?)
                        """)
                .params(accountId, cleanName, target.cents(), Regional.currency(), targetDate == null ? null : targetDate.toString(),
                        share == null ? null : share.cents(), now())
                .update(key);
        return get(key.getKey().longValue());
    }

    /** Changes an open goal (active or paused); a reached goal is history and is reopened first. */
    @Transactional
    public SavingsGoal update(long id, String name, Money target, LocalDate targetDate, Money share) {
        SavingsGoal current = get(id);
        if (!current.isOpen()) {
            throw new SavingsGoalException(Reason.IS_REACHED);
        }
        Account account = requireEditable(current.accountId());
        String cleanName = cleanName(name);
        checkTarget(target);
        checkDate(targetDate, current.targetDate());
        checkShare(share);
        checkShares(account, id, share, current.share());
        jdbc.sql("update savings_goal set name = ?, target_cents = ?, target_date = ?, share_cents = ?, changed_at = ? where id = ?")
                .params(cleanName, target.cents(), targetDate == null ? null : targetDate.toString(), share == null ? null : share.cents(), now(), id)
                .update();
        return get(id);
    }

    /** Pausing keeps the share (the money is still set aside) and stops the monthly amount. */
    @Transactional
    public SavingsGoal pause(long id) {
        SavingsGoal current = get(id);
        requireEditable(current.accountId());
        if (current.status() == Status.PAUSED) {
            throw new SavingsGoalException(Reason.ALREADY_PAUSED);
        }
        if (current.status() != Status.ACTIVE) {
            throw new SavingsGoalException(Reason.IS_REACHED);
        }
        return setStatus(id, Status.PAUSED);
    }

    @Transactional
    public SavingsGoal resume(long id) {
        SavingsGoal current = get(id);
        requireEditable(current.accountId());
        if (current.status() != Status.PAUSED) {
            throw new SavingsGoalException(Reason.NOT_PAUSED);
        }
        return setStatus(id, Status.ACTIVE);
    }

    /** The owner's own action: reaching the target does not do it. The goal moves to the history and releases its share. */
    @Transactional
    public SavingsGoal markReached(long id) {
        SavingsGoal current = get(id);
        if (!current.isOpen()) {
            throw new SavingsGoalException(Reason.IS_REACHED);
        }
        return setStatus(id, Status.REACHED);
    }

    /** Makes a reached goal active again; its share has to fit again, as when it was saved. */
    @Transactional
    public SavingsGoal reopen(long id) {
        SavingsGoal current = get(id);
        if (current.status() != Status.REACHED) {
            throw new SavingsGoalException(Reason.NOT_REACHED);
        }
        Account account = requireEditable(current.accountId());
        checkShares(account, id, current.share(), null);
        return setStatus(id, Status.ACTIVE);
    }

    @Transactional
    public void remove(long id) {
        get(id);
        jdbc.sql("delete from savings_goal where id = ?").param(id).update();
    }

    private SavingsGoal setStatus(long id, Status status) {
        jdbc.sql("update savings_goal set status = ?, changed_at = ? where id = ?").params(status.code(), now(), id).update();
        return get(id);
    }

    // ----- rules

    private static boolean eligibleKind(Account account) {
        return account.source() != Source.BOOKKEEPING && (account.kind() == Kind.SAVINGS || account.kind() == Kind.INVESTMENT);
    }

    /** An account of kind savings or investment, of any source and scope, that is not archived and not the bookkeeping account. */
    private Account requireEditable(long accountId) {
        Account account;
        try {
            account = accounts.get(accountId);
        } catch (AccountException e) {
            throw new SavingsGoalException(Reason.NOT_FOUND);
        }
        if (account.source() == Source.BOOKKEEPING) {
            throw new SavingsGoalException(Reason.BOOKKEEPING);
        }
        if (account.kind() != Kind.SAVINGS && account.kind() != Kind.INVESTMENT) {
            throw new SavingsGoalException(Reason.NOT_SAVINGS_OR_INVESTMENT);
        }
        if (account.archived()) {
            throw new SavingsGoalException(Reason.ARCHIVED);
        }
        return account;
    }

    private static String cleanName(String name) {
        String clean = name == null ? "" : name.strip();
        if (clean.isEmpty()) {
            throw new SavingsGoalException(Reason.NAME_REQUIRED);
        }
        if (clean.length() > AccountService.MAX_NAME_LENGTH) {
            throw new SavingsGoalException(Reason.NAME_TOO_LONG);
        }
        return clean;
    }

    private static void checkTarget(Money target) {
        if (target.isNegative()) {
            throw new SavingsGoalException(Reason.TARGET_SIGNED);
        }
        if (target.isZero()) {
            throw new SavingsGoalException(Reason.TARGET_ZERO);
        }
        if (target.cents() > Reserving.MAX_AMOUNT_CENTS) {
            throw new SavingsGoalException(Reason.TARGET_TOO_LARGE);
        }
    }

    private static void checkShare(Money share) {
        if (share != null && share.isNegative()) {
            throw new SavingsGoalException(Reason.SHARE_SIGNED);
        }
    }

    /** A date before today is refused when it is set or changed; an unchanged one that has passed stays (the goal is flagged, never dropped). */
    private void checkDate(LocalDate date, LocalDate current) {
        if (date == null) {
            return;
        }
        LocalDate today = accounts.today();
        if (date.isAfter(today.plusYears(Reserving.MAX_YEARS_AHEAD))) {
            throw new SavingsGoalException(Reason.DATE_TOO_FAR);
        }
        if (date.isBefore(today) && !date.equals(current)) {
            throw new SavingsGoalException(Reason.DATE_IN_PAST);
        }
    }

    /**
     * The shares of the open goals of the account, with {@code share} for the goal being saved ({@code replacing} is that goal, null for a
     * new one), may not add up to more than the newest balance; a goal without a share takes the whole balance, so it can only be alone.
     * Later drops of the balance only flag the goals (under water), they never reduce a share. An edit of an open goal that does not raise its
     * share ({@code heldBefore}, null for a new or reopened goal) is never refused for the balance: on an account that is under water the owner can
     * still rename a goal or lower its share, one goal at a time.
     */
    private void checkShares(Account account, Long replacing, Money share, Money heldBefore) {
        List<SavingsGoal> others = goalsOf(account.id()).stream()
                .filter(SavingsGoal::isOpen)
                .filter(g -> replacing == null || g.id() != replacing)
                .toList();
        if (share == null) {
            if (!others.isEmpty()) {
                throw new SavingsGoalException(Reason.WHOLE_BALANCE_NOT_ALONE);
            }
            return;
        }
        if (others.stream().anyMatch(g -> !g.hasShare())) {
            throw new SavingsGoalException(Reason.OTHER_GOAL_HAS_WHOLE_BALANCE);
        }
        if (heldBefore != null && share.cents() <= heldBefore.cents()) {
            return;
        }
        long total;
        try {
            total = share.cents();
            for (SavingsGoal other : others) {
                total = Saving.assigned(total, other.share().cents());
            }
        } catch (ArithmeticException e) {
            throw new SavingsGoalException(Reason.SHARES_EXCEED_BALANCE);
        }
        long available = accounts.history(account.id()).stream().findFirst().map(b -> Math.max(0, b.amount().cents())).orElse(0L);
        if (total > available) {
            throw new SavingsGoalException(Reason.SHARES_EXCEED_BALANCE);
        }
    }

    private String now() {
        return Instant.now(clock).toString();
    }

    private static SavingsGoal goal(ResultSet rs, int row) throws SQLException {
        String date = rs.getString("target_date");
        long share = rs.getLong("share_cents");
        boolean noShare = rs.wasNull();
        String changed = rs.getString("changed_at");
        return new SavingsGoal(
                rs.getLong("id"),
                rs.getLong("account_id"),
                rs.getString("name"),
                Money.of(rs.getLong("target_cents"), rs.getString("currency")),
                date == null ? null : LocalDate.parse(date),
                noShare ? null : Money.of(share, rs.getString("currency")),
                Status.parse(rs.getString("status")),
                Instant.parse(rs.getString("created_at")),
                changed == null ? null : Instant.parse(changed));
    }
}
