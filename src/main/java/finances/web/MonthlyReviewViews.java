package finances.web;

import finances.accounts.IncomeMonth;
import finances.categories.CategoryColour;
import finances.categories.SpendingService;
import finances.money.Freshness;
import finances.money.Money;
import finances.money.MonthlyReview;
import finances.sync.MonthlyReviewService;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.stream.Stream;

/**
 * What the monthly review page shows (issue #120): the figures come from {@code MonthlyReviewService} and {@code MonthlyReview}; this class
 * only formats them and picks message keys and links. It decides nothing: which categories are "biggest changes", whether the month is
 * incomplete and how the average is rounded are {@code MonthlyReview}'s, and it adds no amounts (it only reads the sign of a difference
 * that was worked out). Nothing here logs.
 */
final class MonthlyReviewViews {

    private MonthlyReviewViews() {
    }

    /** The month and its neighbours, for the links under the heading. {@code next} is null on the current month; {@code last} is the last full month. */
    record Nav(String month, String previous, String next, String last, boolean showsCurrent, String year) {

        public boolean hasNext() {
            return next != null;
        }

        /** {@code December 2026} for the heading; {@code month} stays the URL and form value (issue #826). */
        public String monthText() {
            return DateText.monthAndYear(YearMonth.parse(month));
        }

        public String previousText() {
            return DateText.monthAndYear(YearMonth.parse(previous));
        }

        public String nextText() {
            return next == null ? null : DateText.monthAndYear(YearMonth.parse(next));
        }

        public String lastText() {
            return DateText.monthAndYear(YearMonth.parse(last));
        }
    }

    /** One transaction listed under a figure, with the link to it. {@code counterparty} is null when it has none. */
    record RowView(long id, String date, String counterparty, String accountName, String amount, String counted) {

        public boolean hasCounterparty() {
            return counterparty != null && !counterparty.isBlank();
        }

        public boolean hasCounted() {
            return counted != null;
        }
    }

    record SourceView(String name, String expected, String received, String difference, String differenceCode, List<RowView> rows) {

        public boolean hasExpected() {
            return expected != null;
        }

        public boolean showsDifference() {
            return hasExpected() || !differenceCode.equals("even");
        }

        public String differenceKey() {
            return "income.difference." + differenceCode;
        }
    }

    record IncomeView(List<SourceView> sources, String expected, String received, String other, List<RowView> otherRows, String all,
            String href, List<RowView> bookedElsewhere, List<RowView> countsElsewhere, String otherHref) {

        /** The link to the payments of other income (issue #671); null when the month has none. */
        public boolean hasOtherHref() {
            return otherHref != null;
        }

        public boolean hasOther() {
            return !otherRows.isEmpty();
        }

        public boolean hasSources() {
            return !sources.isEmpty();
        }

        public boolean hasBookedElsewhere() {
            return !bookedElsewhere.isEmpty();
        }

        public boolean hasCountsElsewhere() {
            return !countsElsewhere.isEmpty();
        }
    }

    /**
     * One line of the spending bars; {@code average}, {@code difference} are null without months to compare with. {@code colourClass} is the
     * category's colour class ({@code cat-N}), null for "no category", which is drawn grey. {@code bar} and {@code averageMark} are whole
     * numbers from 0 to 100 on the one scale of the page; {@code averageMark} is 0 when there is no average to mark.
     */
    record LineView(String name, boolean archived, String spent, String average, String difference, String differenceCode, String href,
            String leftOutAmount, List<RowView> leftOut, String colourClass, int bar, int averageMark) {

        /** The line of "no category": it has no name of its own, the page says it. */
        public boolean hasName() {
            return !name.isEmpty();
        }

        public boolean hasBar() {
            return bar > 0;
        }

        public boolean hasAverageMark() {
            return averageMark > 0;
        }

        public boolean hasAverage() {
            return average != null;
        }

        public boolean hasLeftOut() {
            return !leftOut.isEmpty();
        }

        /** The same line for a category that runs well above its usual ({@code SpendingSignals.high}): it gets words of its own. */
        LineView asHigh(String above) {
            return new LineView(name, archived, spent, average, above, "high", href, leftOutAmount, leftOut, colourClass, bar, averageMark);
        }

        public boolean high() {
            return "high".equals(differenceCode);
        }

        public String differenceKey() {
            return "monthlyReview.difference." + differenceCode;
        }
    }

    /**
     * The spending of a month. {@code usual} says how the total compares; {@code through} is the day the months before are counted to
     * ({@code 23 December}), null when whole months are compared.
     */
    record SpendingView(int averageMonths, List<LineView> lines, LineView noCategory, String total, UsualView usual, String through) {

        /** The month is still running and is compared with the same part of the months before it. */
        public boolean hasThrough() {
            return through != null;
        }

        public boolean hasAverage() {
            return averageMonths > 0;
        }

        public boolean hasLines() {
            return !lines.isEmpty();
        }

        /** The one-month average is worded in the singular. */
        public String averageKey() {
            return averageMonths == 1 ? "monthlyReview.average.one" : "monthlyReview.average.many";
        }
    }

    /** How an amount compares with the usual one: {@code key} is the sentence, {@code usual} the average it is compared with. */
    record UsualView(String key, String difference, String usual) {
    }

    /** A category that changed, with the counterparties behind it, each with its own sentence. */
    record ChangeView(String key, String name, String amount, String href, List<PayeeChangeView> behind) {
    }

    /** One counterparty behind a change; {@code name} is empty for payments without one. */
    record PayeeChangeView(String key, String name, String amount) {

        public boolean hasName() {
            return !name.isEmpty();
        }
    }

    /** The figures of the month or year; {@code negative} is true when more went out than came in (the amount keeps its minus sign too). */
    record SavingsView(String income, String spending, String amount, Long percent, boolean negative) {

        public boolean hasPercent() {
            return percent != null;
        }
    }

    /** One reason an account makes the month incomplete: a message key with its arguments, and the stale mark when that is the reason. */
    record GapView(String key, String account, String date, AccountViews.StaleView stale) {

        public boolean hasStale() {
            return stale != null;
        }

        public boolean hasDate() {
            return date != null;
        }
    }

    record TodoView(long inbox, String noCategoryHref, int otherIncome) {
    }

    record ReviewView(Nav nav, List<GapView> gaps, IncomeView income, SpendingView spending, List<BudgetViews.RowView> budgets,
            IncomeViews.Basis basis, SavingsView savings, List<ChangeView> changes, boolean hasAverage, TodoView todo, boolean soFar) {

        public boolean hasBasis() {
            return basis != null;
        }

        public boolean hasBudgets() {
            return !budgets.isEmpty();
        }

        public boolean hasChanges() {
            return !changes.isEmpty();
        }
    }

    static Nav nav(YearMonth month, YearMonth current) {
        return new Nav(month.toString(), month.minusMonths(1).toString(), month.isBefore(current) ? month.plusMonths(1).toString() : null,
                current.minusMonths(1).toString(), month.isBefore(current.minusMonths(1)), String.format("%04d", month.getYear()));
    }

    static ReviewView review(MonthlyReviewService.Review review, YearMonth current, ZoneId zone, LocalDate today,
            Map<Long, Freshness.Stale> stale) {
        MonthlyReview.Result result = review.result();
        YearMonth month = review.month();
        return new ReviewView(nav(month, current), gaps(result.gaps(), zone, review.soFar()),
                income(review.income(), review), spending(review, result, today),
                review.budgets().rows().stream().map(row -> BudgetViews.row(row, false, -1)).toList(),
                IncomeViews.basis(review.basis(), zone, today, stale), savings(result),
                result.changes().stream().map(change -> change(change, review)).toList(), result.hasAverage(),
                new TodoView(review.reviewInbox(), transactionsHref(month, "none"), review.otherIncomeCount()), review.soFar());
    }

    private static IncomeView income(IncomeMonth income, MonthlyReviewService.Review review) {
        List<SourceView> sources = income.sources().stream().map(source -> {
            long difference = source.difference().cents();
            return new SourceView(source.source().name(), source.expected().map(Money::format).orElse(null), source.received().format(),
                    Money.ofCents(Math.abs(difference)).format(), difference > 0 ? "above" : difference < 0 ? "below" : "even",
                    source.rows().stream().map(row -> row(row, false)).toList());
        }).toList();
        return new IncomeView(sources, income.expectedTotal().format(), income.receivedFromSources().format(), income.otherTotal().format(),
                income.other().stream().map(row -> row(row, false)).toList(), income.allIncome().format(),
                TransactionViews.href("/transactions", new TransactionViews.FilterForm("", "", "private", income.month().atDay(1).toString(),
                        income.month().atEndOfMonth().toString(), "in", "", "", ""), 0),
                review.bookedInOtherMonth().stream().map(row -> row(row, true)).toList(),
                review.countsForOtherMonth().stream().map(row -> row(row, true)).toList(),
                income.otherTotal().cents() == 0 ? null : TransactionViews.href("/transactions", new TransactionViews.FilterForm("", "", "", income.month().atDay(1).toString(),
                        income.month().atEndOfMonth().toString(), "", "", "", "", TransactionViews.OTHER_INCOME), 0));
    }

    static RowView row(IncomeMonth.Received received, boolean withCounted) {
        return new RowView(received.transactionId(), DateText.longDate(received.booked()), received.counterparty(), received.accountName(),
                AmountText.signed(received.amount()), withCounted ? DateText.monthAndYear(received.counted()) : null);
    }

    private static SpendingView spending(MonthlyReviewService.Review review, MonthlyReview.Result result, LocalDate today) {
        long scale = scale(result.lines(), result.noCategory());
        List<LineView> lines = result.lines().stream().map(line -> line(line, review.leftOut(line.categoryId()), review.month(), scale)).toList();
        return new SpendingView(result.averageMonths(), lines, line(result.noCategory(), review.leftOut(null), review.month(), scale),
                Money.ofCents(result.totalSpentCents()).format(), usual(result.totalDifferenceCents(), result.totalAverageCents()),
                through(review.month(), today));
    }

    /** {@code 23 December} when the month is still running, else null. */
    static String through(YearMonth month, LocalDate today) {
        return MonthlyReview.comparedThrough(month, today) == MonthlyReview.WHOLE_MONTH ? null : DateText.dayAndMonth(today);
    }

    /** The words for a difference, or null when there is nothing to compare with. */
    static UsualView usual(OptionalLong difference, OptionalLong average) {
        if (difference.isEmpty() || average.isEmpty()) {
            return null;
        }
        long cents = difference.getAsLong();
        return new UsualView("monthlyReview.difference." + code(cents), Money.ofCents(Math.abs(cents)).format(), Money.ofCents(average.getAsLong()).format());
    }

    /** {@code above}, {@code below} or {@code even}: the sign of a difference as the end of a message key. */
    static String code(long difference) {
        return difference > 0 ? "above" : difference < 0 ? "below" : "even";
    }

    /**
     * The one scale of the page: the largest amount of any bar or average mark, "no category" included, so bars compare between categories.
     * Zero when nothing was spent and there is no average above zero.
     */
    static long scale(List<MonthlyReview.Line> lines, MonthlyReview.Line noCategory) {
        long max = 0;
        for (MonthlyReview.Line line : Stream.concat(lines.stream(), Stream.of(noCategory)).toList()) {
            max = Math.max(max, Math.max(line.spentCents(), line.averageCents().orElse(0)));
        }
        return max;
    }

    static LineView line(MonthlyReview.Line line, List<SpendingService.LeftOut> left, YearMonth month, long scale) {
        long leftTotal = left.stream().mapToLong(SpendingService.LeftOut::cents).reduce(0L, Math::addExact);
        long difference = line.differenceCents().orElse(0);
        return new LineView(line.name(), line.archived(), Money.ofCents(line.spentCents()).format(),
                line.averageCents().isPresent() ? Money.ofCents(line.averageCents().getAsLong()).format() : null,
                line.differenceCents().isPresent() ? Money.ofCents(Math.abs(difference)).format() : null, code(difference),
                categoryHref(month, line.categoryId()),
                Money.ofCents(leftTotal).format(), left.stream().map(row -> new RowView(row.transactionId(), DateText.longDate(row.booked()),
                        row.counterparty(), null, AmountText.signed(Money.ofCents(row.cents())), null)).toList(),
                line.categoryId() == null ? null : CategoryColour.cssClass(line.categoryId()), YearlyReviewViews.bar(line.spentCents(), scale),
                YearlyReviewViews.bar(line.averageCents().orElse(0), scale));
    }

    private static ChangeView change(MonthlyReview.Change change, MonthlyReviewService.Review review) {
        return new ChangeView(change.above() ? "monthlyReview.change.above" : "monthlyReview.change.below", change.name(),
                Money.ofCents(Math.abs(change.differenceCents())).format(), categoryHref(review.month(), change.categoryId()),
                behind(review.behind(change.categoryId())));
    }

    static List<PayeeChangeView> behind(List<MonthlyReview.PayeeLine> payees) {
        return payees.stream().map(payee -> new PayeeChangeView("monthlyReview.behind." + code(payee.differenceCents().orElse(0)), payee.name(),
                Money.ofCents(Math.abs(payee.differenceCents().orElse(0))).format())).toList();
    }

    /** The page of one category in one month (its counterparties, then their payments); {@code none} for no category. */
    static String categoryHref(YearMonth month, Long categoryId) {
        return "/spending?month=" + month + "&category=" + (categoryId == null ? "none" : categoryId);
    }

    private static SavingsView savings(MonthlyReview.Result result) {
        return new SavingsView(Money.ofCents(result.incomeCents()).format(), Money.ofCents(result.totalSpentCents()).format(),
                Money.ofCents(result.savingsCents()).format(),
                result.savingsPercent().isPresent() ? Long.valueOf(result.savingsPercent().getAsLong()) : null, result.savingsCents() < 0);
    }

    /** The reasons a month may be incomplete; the running month has not ended, so a late delivery there is only told with its day. */
    static List<GapView> gaps(List<MonthlyReview.Gap> gaps, ZoneId zone, boolean soFar) {
        return gaps.stream().map(gap -> soFar && gap.why() == MonthlyReview.Why.DELIVERED_BEFORE_END
                ? gap.delivered().map(at -> new GapView("monthlyReview.gap.deliveredSoFar", gap.accountName(), day(at, zone), null))
                        .orElseGet(() -> new GapView("monthlyReview.gap.neverDeliveredSoFar", gap.accountName(), null, null))
                : gap(gap, zone)).toList();
    }

    static GapView gap(MonthlyReview.Gap gap, ZoneId zone) {
        return switch (gap.why()) {
            case STALE -> new GapView("monthlyReview.gap.stale", gap.accountName(), null, AccountViews.stale(gap.stale().orElse(null)));
            case DELIVERED_BEFORE_END -> gap.delivered().isPresent()
                    ? new GapView("monthlyReview.gap.deliveredBefore", gap.accountName(), day(gap.delivered().get(), zone), null)
                    : new GapView("monthlyReview.gap.neverDelivered", gap.accountName(), null, null);
            case STARTS_LATE -> new GapView("monthlyReview.gap.startsLate", gap.accountName(), DateText.longDate(gap.firstBooked().orElseThrow()), null);
        };
    }

    private static String day(Instant at, ZoneId zone) {
        return DateText.longDate(LocalDate.ofInstant(at, zone));
    }

    /** The transactions page with the review's filters: the private scope, the whole month and one category ({@code none} for no category). */
    static String transactionsHref(YearMonth month, String category) {
        return TransactionViews.href("/transactions", new TransactionViews.FilterForm("", "", "private", month.atDay(1).toString(),
                month.atEndOfMonth().toString(), "", "", "", category), 0);
    }
}
