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
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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

    /** A share typed without a sign; a blank one is no share (the goal is filled from what the balance leaves for it). Zero is a share. */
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
        List<BalanceEntry> history = accounts.history(account.id());
        BalanceEntry newest = history.isEmpty() ? null : history.getFirst();
        Money balance = newest == null ? null : newest.amount();
        List<SavingsGoal> open = goals.stream().filter(SavingsGoal::isOpen).toList();
        Map<Long, Long> held = held(open, balance);
        long assigned = assignedCents(held);
        boolean underWater = balance != null && Saving.underWater(balance.cents(), assigned);
        Growth growth = growth(account, history);
        List<SavingsGoalStanding> openStandings = new ArrayList<>();
        // What the balance is short of the fixed shares, or of zero, is made up for before a goal without a share gets anything.
        long before = balance == null ? 0 : missing(open, balance);
        for (long id : held.keySet()) {
            SavingsGoal goal = open.stream().filter(each -> each.id() == id).findFirst().orElseThrow();
            boolean alone = open.size() == 1 && !goal.hasShare();
            SavingsGoalStanding.Pace pace = null;
            if (balance != null && !goal.hasShare()) {
                // The goals filled before this one come first, so what they still need is waited for as well.
                before = Math.addExact(before, Saving.stillNeeded(goal.target().cents(), held.get(id)));
                pace = goal.status() == Status.ACTIVE && held.get(id) < goal.target().cents() ? pace(growth, before, newest.date(), today, goal.targetDate()) : null;
            }
            openStandings.add(standing(goal, newest, held.get(id), underWater, alone, pace, today));
        }
        List<SavingsGoalStanding> reachedStandings = goals.stream().filter(goal -> !goal.isOpen())
                .map(goal -> standing(goal, newest, goal.hasShare() ? goal.share().cents() : balance == null ? 0 : balance.cents(), underWater, false, null, today))
                .toList();
        return new AccountGoals(account, balance, newest == null ? null : newest.date(), openStandings, reachedStandings, Money.ofCents(assigned),
                balance == null ? null : Money.ofCents(Saving.unassigned(balance.cents(), assigned)),
                balance == null ? null : Money.ofCents(Saving.shortfall(balance.cents(), assigned)), underWater);
    }

    /**
     * What every open goal holds, by id: first the goals with a share, the oldest first, then the ones without in the order they are filled. A goal
     * without a share holds the whole balance when it is the only open goal, else what the others leave for it, up to its target.
     */
    private static Map<Long, Long> held(List<SavingsGoal> open, Money balance) {
        Map<Long, Long> held = new LinkedHashMap<>();
        open.stream().filter(SavingsGoal::hasShare).forEach(goal -> held.put(goal.id(), goal.share().cents()));
        long all = balance == null ? 0 : Saving.progress(balance.cents());
        if (open.size() == 1 && held.isEmpty()) {
            held.put(open.getFirst().id(), all);
            return held;
        }
        long shares = assignedCents(held);
        held.putAll(Saving.fill(shares >= all ? 0 : all - shares, open.stream().filter(goal -> !goal.hasShare())
                .map(goal -> new Saving.Unshared(goal.id(), goal.target().cents(), goal.targetDate(), goal.status() == Status.PAUSED)).toList()));
        return held;
    }

    /** How far the balance is below the fixed shares of the open goals together (or below zero); 0 when it covers them. */
    private static long missing(List<SavingsGoal> open, Money balance) {
        long shares = Saving.assigned(open.stream().filter(SavingsGoal::hasShare).mapToLong(goal -> goal.share().cents()).toArray());
        return Math.max(0, Math.subtractExact(shares, balance.cents()));
    }

    /** What the open goals hold together. Never wraps. */
    private static long assignedCents(Map<Long, Long> held) {
        try {
            return Saving.assigned(held.values().stream().mapToLong(Long::longValue).toArray());
        } catch (ArithmeticException e) {
            return Long.MAX_VALUE;
        }
    }

    /** How much the balance grew a month, and since when. */
    private record Growth(long aMonthCents, LocalDate since) {
    }

    /**
     * The growth of a savings account in use from the balance of {@link Saving#PACE_MONTHS} months before the newest one, or from the first one when it is
     * known for a shorter time. Null for an investment account (its value moves with the market, which is no pace of saving) and when it is too short.
     */
    private static Growth growth(Account account, List<BalanceEntry> history) {
        if (account.kind() != Kind.SAVINGS || account.archived() || history.isEmpty()) {
            return null;
        }
        BalanceEntry newest = history.getFirst();
        LocalDate start = newest.date().minusMonths(Saving.PACE_MONTHS);
        // The history is the newest first, so of two balances of one day the first one counts.
        BalanceEntry from = history.stream().filter(entry -> !entry.date().isAfter(start)).findFirst().orElse(history.getLast());
        var pace = Saving.pace(from.amount().cents(), from.date(), newest.amount().cents(), newest.date());
        return pace.isEmpty() ? null : new Growth(pace.getAsLong(), from.date());
    }

    private static SavingsGoalStanding.Pace pace(Growth growth, long toGo, LocalDate balanceDate, LocalDate today, LocalDate targetDate) {
        if (growth == null) {
            return null;
        }
        YearMonth reached = Saving.reachedIn(toGo, growth.aMonthCents(), balanceDate, today).orElse(null);
        return new SavingsGoalStanding.Pace(Money.ofCents(growth.aMonthCents()), growth.since(), reached,
                reached != null && targetDate != null && reached.isAfter(YearMonth.from(targetDate)));
    }

    private static SavingsGoalStanding standing(SavingsGoal goal, BalanceEntry newest, long heldCents, boolean accountUnderWater, boolean wholeBalance,
            SavingsGoalStanding.Pace pace, LocalDate today) {
        boolean open = goal.isOpen();
        boolean pastDate = open && Saving.pastDate(goal.targetDate(), today);
        if (newest == null) {
            return new SavingsGoalStanding(goal, null, null, null, null, false, null, pastDate, false, wholeBalance, null);
        }
        long held = Saving.progress(heldCents);
        long target = goal.target().cents();
        long needed = Saving.stillNeeded(target, held);
        boolean active = goal.status() == Status.ACTIVE;
        var monthly = active ? Saving.monthly(needed, today, goal.targetDate()) : java.util.OptionalLong.empty();
        return new SavingsGoalStanding(goal, Money.ofCents(held), newest.date(), Money.ofCents(needed), Saving.percent(target, held).stream().boxed().findFirst().orElse(null),
                held >= target, monthly.isPresent() ? Money.ofCents(monthly.getAsLong()) : null, pastDate, open && goal.hasShare() && accountUnderWater,
                wholeBalance, pace);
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

    /** Pausing keeps a share (the money is still set aside) and stops the monthly amount; a goal without a share is filled after the others from then on. */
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
     * new one), may not add up to more than the newest balance; a goal without a share takes what they leave, so it always fits.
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
            return;
        }
        if (heldBefore != null && share.cents() <= heldBefore.cents()) {
            return;
        }
        long total;
        try {
            total = share.cents();
            for (SavingsGoal other : others.stream().filter(SavingsGoal::hasShare).toList()) {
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
