package finances.web;

import finances.accounts.AccountGoals;
import finances.accounts.SavingsGoal;
import finances.accounts.SavingsGoalStanding;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/**
 * What the goals page and the account page show of savings goals (issue #126): the figures come from {@code SavingsGoalService} and
 * {@code finances.money.Saving}; this class only formats them. It adds, subtracts and compares no amounts, and nothing here logs.
 */
final class GoalViews {

    /** How many goals of one account Today shows. */
    static final int TODAY_ROWS = 2;

    private GoalViews() {
    }

    /**
     * One goal. {@code progress}, {@code stillNeeded} and {@code monthly} are null when there is nothing to show (no balance yet; no
     * monthly amount without a date after today, for a paused or reached goal, or with nothing still needed); {@code share} is null for
     * a goal without one: it takes the whole balance ({@code wholeBalance}) or is filled in turn. {@code bar} is the percent as a bar shows it, 0 to 100;
     * {@code paceKey} is the sentence about the pace of saving with its {@code pace}, {@code paceSince} and {@code paceReached}, null when nothing can be said.
     */
    record Row(long id, String name, String status, String target, String share, String progress, Integer percent, String stillNeeded,
            boolean targetMet, String monthly, String targetDate, boolean pastDate, boolean underWater, String reachedOn, boolean wholeBalance,
            int bar, String paceKey, String pace, String paceSince, String paceReached, boolean late) {

        public boolean hasPace() {
            return paceKey != null;
        }

        /** The month it is reached in at the pace so far, when one can be named. */
        public boolean hasPaceReached() {
            return paceReached != null;
        }

        public boolean hasProgress() {
            return progress != null;
        }

        public boolean hasPercent() {
            return percent != null;
        }

        public boolean hasMonthly() {
            return monthly != null;
        }

        public boolean hasShare() {
            return share != null;
        }

        public boolean hasTargetDate() {
            return targetDate != null;
        }

        public boolean paused() {
            return status.equals("paused");
        }

        public boolean reached() {
            return status.equals("reached");
        }
    }

    /** The goals of one account, with its balance and age (hard rule 9) and the totals. Amounts the account has no balance for are null. */
    record Block(long accountId, String name, boolean archived, String balance, String balanceDate, AccountViews.StaleView stale,
            String assigned, String unassigned, String shortfall, boolean underWater, List<Row> open, List<Row> reached) {

        /** The goals Today shows of an account: the first {@value #TODAY_ROWS} that are still being filled, or the first ones when every target is met. */
        public List<Row> today() {
            List<Row> toGo = open.stream().filter(row -> !row.targetMet()).toList();
            return (toGo.isEmpty() ? open : toGo).stream().limit(TODAY_ROWS).toList();
        }

        /** How many open goals Today does not show. */
        public int todayMore() {
            return open.size() - today().size();
        }

        public boolean hasBalance() {
            return balance != null;
        }

        public boolean hasUnassigned() {
            return unassigned != null && shortfall == null;
        }

        public boolean hasShortfall() {
            return shortfall != null;
        }

        public boolean hasGoals() {
            return !open.isEmpty() || !reached.isEmpty();
        }
    }

    static Block block(AccountGoals goals, AccountViews.StaleView stale, ZoneId zone) {
        boolean balance = goals.hasBalance();
        return new Block(goals.account().id(), goals.account().name(), goals.account().archived(),
                balance ? goals.balance().format() : null, goals.balanceDate() == null ? null : DateText.longDate(goals.balanceDate()), stale,
                goals.assigned().format(), balance && !goals.underWater() ? goals.unassigned().format() : null,
                balance && goals.underWater() ? goals.shortfall().format() : null, goals.underWater(),
                goals.open().stream().map(s -> row(s, zone)).toList(), goals.reached().stream().map(s -> row(s, zone)).toList());
    }

    static Row row(SavingsGoalStanding standing, ZoneId zone) {
        SavingsGoal goal = standing.goal();
        LocalDate reachedOn = goal.status() == SavingsGoal.Status.REACHED && goal.changedAt() != null
                ? LocalDate.ofInstant(goal.changedAt(), zone) : null;
        SavingsGoalStanding.Pace pace = standing.pace();
        boolean reachable = pace != null && pace.reached() != null;
        return new Row(goal.id(), goal.name(), goal.status().code(), goal.target().format(), goal.hasShare() ? goal.share().format() : null,
                standing.hasProgress() ? standing.progress().format() : null, standing.percent(),
                standing.stillNeeded() == null ? null : standing.stillNeeded().format(), standing.targetMet(),
                standing.hasMonthly() ? standing.monthly().format() : null, goal.targetDate() == null ? null : DateText.longDate(goal.targetDate()),
                standing.pastDate(), standing.underWater(), reachedOn == null ? null : DateText.longDate(reachedOn), standing.wholeBalance(),
                standing.targetMet() ? 100 : standing.percent() == null ? 0 : Math.max(0, Math.min(100, standing.percent())),
                pace == null ? null : !reachable ? "goals.pace.none" : pace.late() ? "goals.pace.late" : "goals.pace",
                pace == null ? null : pace.aMonth().format(), pace == null ? null : DateText.longDate(pace.since()),
                reachable ? DateText.monthAndYear(pace.reached()) : null, reachable && pace.late());
    }
}
