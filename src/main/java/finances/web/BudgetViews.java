package finances.web;

import finances.accounts.AccountService;
import finances.categories.BudgetProgress;
import finances.categories.BudgetService;
import finances.categories.Category;
import finances.categories.CategoryColour;
import finances.money.Freshness;
import finances.money.Money;
import finances.sync.FreshnessService;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

/**
 * What the budgets page and the overview notice show (issue #119): the figures come from {@code BudgetService} and {@code BudgetProgress};
 * this class only formats them and picks message keys. It decides nothing about a limit and adds no amounts (it only reads the sign of a
 * difference that was worked out), and nothing here logs.
 */
final class BudgetViews {

    private BudgetViews() {
    }

    /**
     * One budgeted category in one month. {@code limitPlain} is the typed form of the limit for the change form; {@code amountKey} and
     * {@code amount} say what is left or by how much it is over; {@code stateKey} and {@code paceKey} are words, never only a colour.
     */
    record RowView(long id, String name, boolean archived, String spent, String limit, String limitPlain, int percent, int drawnPercent, String amountKey,
            String amount, String stateKey, String paceKey, boolean over, boolean near, String committed,
            String committedOverdue, String committedLater, List<CommittedView> committedCosts, String colourClass, int monthMark, String wordKey, String wordClass) {

        /** Where the month stands on the bar, as a whole percent; -1 for a month that is not the current one (no line is drawn). */
        public boolean hasMonthMark() {
            return monthMark >= 0;
        }

        /** Fixed costs still to come this month are counted against it (issue #194). */
        public boolean hasCommitted() {
            return !committedCosts.isEmpty();
        }

        /** Some of the committed fixed costs are overdue: the line then says how much of it is overdue and how much is due later (issue #388). */
        public boolean hasCommittedOverdue() {
            return committedOverdue != null;
        }

        public boolean hasState() {
            return stateKey != null;
        }

        public boolean hasPace() {
            return paceKey != null;
        }

        /** How much of the bar is filled, as a whole percent from 0 to 100: a budget over its limit shows a full bar and the word, never a longer one (issue #307). */
        public int bar() {
            return Math.max(0, Math.min(100, percent));
        }

        /** How much of the bar the committed fixed costs take after the spent part, as a whole percent; 0 when none show (issue #416). */
        public int committedBar() {
            return Math.max(0, Math.min(100, drawnPercent) - bar());
        }

        public boolean hasCommittedBar() {
            return committedBar() > 0;
        }

        /** Over the limit, near it, or spent ahead of the month: Today shows such a budget in view and folds the rest. */
        public boolean needsALook() {
            return over || near || "ahead".equals(wordClass);
        }

        /** The class of the row of Today: {@code over}, {@code near}, {@code ahead} or none. */
        public String stateClass() {
            return over ? "over" : near ? "near" : "ahead".equals(wordClass) ? "ahead" : "";
        }
    }

    /** One fixed cost counted as committed: its name, its amount and the date it is expected (shown folded). */
    record CommittedView(String name, String amount, String expected, boolean overdue) {
    }

    record Option(long id, String name) {
    }

    /** A limit planned for a month that has not begun (issue #199): {@code limit} is null when the budget ends then. */
    record PlannedView(long id, String name, String from, String limit) {

        /** The month the limit starts in, as the page shows it (issue #826); {@code from} stays the form value. */
        public String fromText() {
            return DateText.monthAndYear(YearMonth.parse(from));
        }

        public boolean isRemoval() {
            return limit == null;
        }
    }

    /** What the spent figures rest on (hard rule 9); the same shape as the income page's. */
    record MonthView(String month, String previous, String next, String current, boolean isCurrent, boolean future, List<RowView> rows,
            List<Option> available, IncomeViews.Basis basis, List<PlannedView> planned, List<String> fromMonths) {

        /** Some limit is planned for a later month (issue #199). */
        public boolean hasPlanned() {
            return !planned.isEmpty();
        }

        public boolean hasRows() {
            return !rows.isEmpty();
        }

        public boolean hasAvailable() {
            return !available.isEmpty();
        }

        public boolean hasBasis() {
            return basis != null;
        }

        public boolean showsCurrent() {
            return !isCurrent;
        }

        /** The month after this one can be looked at when it is not after the current one. */
        public boolean hasNext() {
            return YearMonth.parse(month).isBefore(YearMonth.parse(current));
        }

        /** {@code December 2026} for the heading; {@code month} stays the URL and form value (issue #826). */
        public String monthText() {
            return DateText.monthAndYear(YearMonth.parse(month));
        }

        public String previousText() {
            return DateText.monthAndYear(YearMonth.parse(previous));
        }

        public String nextText() {
            return DateText.monthAndYear(YearMonth.parse(next));
        }

        /** The months a limit may be planned from, each with its value and the words the page shows (issue #826). */
        public List<MonthChoice> fromChoices() {
            return fromMonths.stream().map(MonthChoice::of).toList();
        }
    }

    static MonthView month(BudgetService.BudgetMonth month, ZoneId zone, LocalDate today, Map<Long, Freshness.Stale> stale) {
        return month(month, zone, today, stale, List.of());
    }

    /** With the limits planned for later months, which the page of the current month lists (issue #199). */
    static MonthView month(BudgetService.BudgetMonth month, ZoneId zone, LocalDate today, Map<Long, Freshness.Stale> stale,
            List<BudgetService.PlannedLimit> planned) {
        boolean current = month.isCurrent();
        List<String> fromMonths = new java.util.ArrayList<>();
        for (int i = 1; current && i <= BudgetService.MAX_MONTHS_AHEAD; i++) {
            fromMonths.add(month.month().plusMonths(i).toString());
        }
        return new MonthView(month.month().toString(), month.month().minusMonths(1).toString(), month.month().plusMonths(1).toString(),
                month.current().toString(), current, month.isFuture(), month.rows().stream().map(row -> row(row, current, BudgetProgress.monthElapsedPercent(month.month(), today))).toList(),
                month.available().stream().map(BudgetViews::option).toList(), IncomeViews.basis(month.basis(), zone, today, stale),
                current ? planned.stream().map(p -> new PlannedView(p.category().id(), p.category().name(), p.from().toString(),
                        p.limitCents() == null ? null : Money.ofCents(p.limitCents()).format())).toList() : List.of(),
                fromMonths);
    }

    /** The budgets of the current month that are near or over, as the overview lists them. */
    static List<RowView> attention(BudgetService.BudgetMonth month) {
        return month.attention().stream().map(row -> row(row, true, -1)).toList();
    }

    /** How many budgets Today lists (issue #724). */
    static final int TODAY_ROWS = 3;

    /** The budgets on Today: {@code inView} asks for a look, {@code folded} opens with a tap. */
    record TodayBudgets(List<RowView> inView, List<RowView> folded) {
    }

    /**
     * The budgets of the current month for Today. In view are at most {@link #TODAY_ROWS}: the ones over their limit first, then the near ones, then
     * the ones ahead of the month. Folded are the others, in the order of the budgets page; one that is near or over and did not fit is not among
     * them, because the sentence above the rows counts it. Nothing is worked out here: the state is {@code BudgetProgress}'s.
     */
    static TodayBudgets today(BudgetService.BudgetMonth month) {
        List<RowView> all = month.rows().stream().map(row -> row(row, true, -1)).toList();
        List<RowView> ordered = new java.util.ArrayList<>();
        all.stream().filter(RowView::over).forEach(ordered::add);
        all.stream().filter(row -> !row.over() && row.near()).forEach(ordered::add);
        all.stream().filter(row -> !row.over() && !row.near() && row.needsALook()).forEach(ordered::add);
        List<RowView> inView = List.copyOf(ordered.subList(0, Math.min(TODAY_ROWS, ordered.size())));
        return new TodayBudgets(inView, all.stream().filter(row -> !row.over() && !row.near() && !inView.contains(row)).toList());
    }

    static RowView row(BudgetService.BudgetRow row, boolean current, int monthMark) {
        BudgetProgress progress = row.progress();
        Category category = row.category();
        long left = progress.leftCents();
        String stateKey = progress.over() ? (current ? "budgets.state.over" : "budgets.past.over")
                : current ? (progress.near() ? "budgets.state.near" : null) : "budgets.past.under";
        String paceKey = switch (progress.pace()) {
            case NONE -> null;
            case ON_TRACK -> "budgets.pace.on_track";
            case AHEAD -> "budgets.pace.ahead";
        };
        // The one word of a row on the budgets page (issue #312): over and near as before; otherwise on track, unless spending runs ahead of the month.
        String wordKey = stateKey;
        String wordClass = progress.over() ? "over" : progress.near() ? "near" : null;
        if (current && !progress.over() && !progress.near()) {
            boolean ahead = progress.pace() == BudgetProgress.Pace.AHEAD;
            wordKey = ahead ? "budgets.pace.ahead" : "budgets.state.onTrack";
            wordClass = ahead ? "ahead" : "on-track";
        }
        return new RowView(category.id(), category.name(), category.archived(), Money.ofCents(progress.spentCents()).format(),
                Money.ofCents(progress.limitCents()).format(), AccountsController.plainAmount(Money.ofCents(progress.limitCents())), progress.percent(), progress.drawnPercent(),
                left >= 0 ? "budgets.left" : "budgets.overBy", Money.ofCents(Math.abs(left)).format(), stateKey, paceKey, progress.over(),
                progress.near(), Money.ofCents(progress.committedCents()).format(),
                row.overdueCommittedCents() > 0 ? Money.ofCents(row.overdueCommittedCents()).format() : null,
                Money.ofCents(row.dueLaterCommittedCents()).format(),
                row.committed().stream().map(cost -> new CommittedView(cost.cost().name(), cost.amount().format(),
                        cost.expected().map(DateText::longDate).orElse(null), cost.overdue())).toList(),
                CategoryColour.cssClass(category.id()), monthMark, wordKey, wordClass);
    }

    private static Option option(Category category) {
        return new Option(category.id(), category.name());
    }

    /** The stale reason of every account the budgets rest on: {@link FreshnessService#staleOfBasis()}, which the notifications read too. */
    static Map<Long, Freshness.Stale> staleOf(AccountService accounts, FreshnessService freshness) {
        return freshness.staleOfBasis();
    }
}
