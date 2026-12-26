package finances.web;

import finances.categories.CategoryColour;
import finances.money.Freshness;
import finances.money.Money;
import finances.money.YearlyReview;
import finances.sync.YearlyReviewService;
import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;

/**
 * What the yearly review page shows (issue #121): the figures come from {@code YearlyReviewService} and {@code YearlyReview}; this class only
 * formats them and picks message keys and links. It decides nothing about the review (which months are furthest from the average, whether
 * the year is incomplete, what is compared with what) and adds no amounts. The only arithmetic is the width of a bar: a whole number from 0
 * to 100 worked out in {@code long} (no floating point), drawn by the template. Nothing here logs.
 */
final class YearlyReviewViews {

    private YearlyReviewViews() {
    }

    /**
     * The year and its neighbours, for the links under the heading, as text: a year in a message must not get a thousands separator.
     * {@code next} is null on the last year that can be reviewed.
     */
    record Nav(String year, String previous, String next, String last, boolean showsLast) {

        public boolean hasNext() {
            return next != null;
        }
    }

    /**
     * One month of the table. {@code month} is the words of the month ({@code December 2026}) and {@code shortMonth} the same for a table cell
     * ({@code Dec 2026}), both through {@link DateText} (issue #826); the link is {@code href}. The bars are whole numbers from 0 to 100; a month before the history has none and no link. */
    record MonthView(String month, String shortMonth, String shortKey, boolean counted, String income, String spent, int incomeBar, int spentBar, String href) {

        public boolean hasIncomeBar() {
            return incomeBar > 0;
        }

        public boolean hasSpentBar() {
            return spentBar > 0;
        }
    }

    record FurthestView(String month, String amount, String href) {
    }

    /**
     * One small column of a category's months: {@code x} is its place on the 12-slot axis, {@code height} is 1 to 100 and {@code y} the top.
     * {@code monthKey} is the message key of the month's short name and {@code amount} what was spent in it, for the title on hover (issue #445).
     */
    record MonthBarView(int x, int y, int height, String monthKey, String amount) {
    }

    /**
     * One category: {@code previous}, {@code difference} are null without a comparison; {@code previousHref} is null then too.
     * {@code colourClass} is the category's colour class, null for "no category" (drawn grey); {@code monthBars} are the months above zero.
     */
    record LineView(String name, boolean archived, String spent, String previous, String difference, String differenceCode, String href,
            String previousHref, String colourClass, List<MonthBarView> monthBars) {

        public boolean hasPrevious() {
            return previous != null;
        }

        public String differenceKey() {
            return "yearlyReview.difference." + differenceCode;
        }
    }

    /** {@code href} lists the payments of the source on the transactions page, by booking date; null for the source the dashboard keeps itself (issue #576). */
    record SourceView(String name, String expected, String received, String href) {

        public boolean hasExpected() {
            return expected != null;
        }

        public boolean hasHref() {
            return href != null;
        }
    }

    record ReviewView(Nav nav, String year, boolean incomplete, List<MonthlyReviewViews.GapView> gaps, boolean hasCounted, int countedMonths,
            String firstCounted, String lastCounted, boolean yearOver, String startsIn, List<MonthView> months, String income, String spent,
            MonthlyReviewViews.SavingsView savings, String average, FurthestView above, FurthestView below, String beforeKey,
            String beforeFrom, boolean compared, List<MonthlyReviewViews.GapView> beforeGaps, List<LineView> lines, LineView noCategory, List<SourceView> sources, String sourcesIncome,
            String other, String otherHref, IncomeViews.Basis basis) {

        /** The link to the payments of other income (issue #671); null when the year has none. */
        public boolean hasOtherHref() {
            return otherHref != null;
        }

        public boolean hasBasis() {
            return basis != null;
        }

        public boolean hasBeforeGaps() {
            return !beforeGaps.isEmpty();
        }

        public boolean hasStartsIn() {
            return startsIn != null;
        }

        public boolean hasAbove() {
            return above != null;
        }

        public boolean hasBelow() {
            return below != null;
        }

        public boolean hasLines() {
            return !lines.isEmpty();
        }

        public boolean hasSources() {
            return !sources.isEmpty();
        }
    }

    /** A year as four digits, as the page reads it back: a year in a message must not get a thousands separator either. */
    static String text(int year) {
        return String.format("%04d", year);
    }

    static Nav nav(int year, int last) {
        return new Nav(text(year), text(year - 1), year < last ? text(year + 1) : null, text(last),
                year != last);
    }

    static ReviewView review(YearlyReviewService.Review review, int last, ZoneId zone, LocalDate today, Map<Long, Freshness.Stale> stale) {
        YearlyReview.Result result = review.result();
        long max = 0;
        for (YearlyReview.MonthRow row : result.months()) {
            max = Math.max(max, Math.max(row.incomeCents(), row.spentCents()));
        }
        long scale = max;
        List<MonthView> months = result.months().stream().map(row -> month(row, scale)).toList();
        String first = result.firstCounted().map(DateText::monthAndYear).orElse(null);
        String lastCounted = result.lastCounted().map(DateText::monthAndYear).orElse(null);
        String before = switch (result.before()) {
            case COMPARED -> null;
            case PARTLY -> "yearlyReview.before.partly";
            case NONE -> "yearlyReview.before.none";
        };
        return new ReviewView(nav(review.year(), last), text(review.year()), result.incomplete(),
                result.gaps().stream().map(gap -> MonthlyReviewViews.gap(gap, zone)).toList(), result.hasCounted(), result.countedMonths(), first,
                lastCounted, result.yearOver(), result.startsIn().map(DateText::monthAndYear).orElse(null), months,
                Money.ofCents(result.incomeCents()).format(), Money.ofCents(result.spentCents()).format(),
                new MonthlyReviewViews.SavingsView(Money.ofCents(result.incomeCents()).format(), Money.ofCents(result.spentCents()).format(),
                        Money.ofCents(result.savingsCents()).format(),
                        result.savingsPercent().isPresent() ? Long.valueOf(result.savingsPercent().getAsLong()) : null, result.savingsCents() < 0),
                result.averageSpentCents().isPresent() ? Money.ofCents(result.averageSpentCents().getAsLong()).format() : null,
                furthest(result.above()), furthest(result.below()), before, result.beforeFrom().map(DateText::monthAndYear).orElse(null),
                result.compared(), result.beforeGaps().stream().map(gap -> new MonthlyReviewViews.GapView("yearlyReview.beforeGap.startsLate", gap.accountName(),
                        DateText.longDate(gap.firstBooked().orElseThrow()), null)).toList(), result.categories().stream().map(line -> line(line, result)).toList(), line(result.noCategory(), result),
                result.sources().stream().map(source -> new SourceView(source.name(),
                        source.expectedCents().isPresent() ? Money.ofCents(source.expectedCents().getAsLong()).format() : null,
                        Money.ofCents(source.receivedCents()).format(), source.id() == 0 ? null : paymentsHref(String.valueOf(source.id()), result))).toList(),
                Money.ofCents(result.incomeCents()).format(), Money.ofCents(result.otherIncomeCents()).format(),
                result.otherIncomeCents() == 0 ? null : paymentsHref(TransactionViews.OTHER_INCOME, result),
                IncomeViews.basis(review.basis(), zone, today, stale));
    }

    private static MonthView month(YearlyReview.MonthRow row, long max) {
        return new MonthView(DateText.monthAndYear(row.month()), DateText.shortMonthAndYear(row.month()), "yearlyReview.month.short." + row.month().getMonthValue(), row.counted(), Money.ofCents(row.incomeCents()).format(), Money.ofCents(row.spentCents()).format(),
                bar(row.incomeCents(), max), bar(row.spentCents(), max), row.counted() ? "/monthly-review?month=" + row.month() : null);
    }

    /**
     * A bar's width from 0 to 100, whole numbers only: the amount's share of the largest amount of the year, cut off, and at least 1 for an
     * amount above zero. An amount of zero or below draws no bar.
     */
    static int bar(long cents, long max) {
        if (cents <= 0 || max <= 0) {
            return 0;
        }
        return (int) Math.max(1L, Math.multiplyExact(cents, 100L) / max);
    }

    private static FurthestView furthest(java.util.Optional<YearlyReview.Furthest> furthest) {
        return furthest.map(f -> new FurthestView(DateText.monthAndYear(f.month()), Money.ofCents(Math.abs(f.differenceCents())).format(),
                "/monthly-review?month=" + f.month())).orElse(null);
    }

    private static LineView line(YearlyReview.Line line, YearlyReview.Result result) {
        long difference = line.differenceCents().orElse(0);
        String category = line.categoryId() == null ? "none" : String.valueOf(line.categoryId());
        YearMonth from = result.firstCounted().orElse(YearMonth.of(result.year(), Month.JANUARY));
        YearMonth to = result.lastCounted().orElse(from);
        return new LineView(line.name(), line.archived(), Money.ofCents(line.spentCents()).format(),
                line.previousCents().isPresent() ? Money.ofCents(line.previousCents().getAsLong()).format() : null,
                line.differenceCents().isPresent() ? Money.ofCents(Math.abs(difference)).format() : null,
                difference > 0 ? "above" : difference < 0 ? "below" : "even", href(from, to, category),
                line.previousCents().isPresent() ? href(YearMonth.of(result.year() - 1, Month.JANUARY),
                        YearMonth.of(result.year() - 1, to.getMonth()), category) : null,
                line.categoryId() == null ? null : CategoryColour.cssClass(line.categoryId()), monthBars(line.monthsCents()));
    }

    /** The slots of the month axis: twelve, so every row of the table lines up (January first). */
    static final int SLOT = 4;

    /**
     * The small columns of one category: a month that is not counted, or has nothing spent (or a refund above the spending), draws nothing;
     * the tallest month of the row is 100 high, every other month in proportion (a row has its own scale: the year figure beside it gives the size).
     */
    static List<MonthBarView> monthBars(List<OptionalLong> months) {
        long max = 0;
        for (OptionalLong month : months) {
            max = Math.max(max, month.orElse(0));
        }
        List<MonthBarView> bars = new ArrayList<>();
        for (int i = 0; i < months.size(); i++) {
            int height = bar(months.get(i).orElse(0), max);
            if (height > 0) {
                bars.add(new MonthBarView(i * SLOT, 100 - height, height, "yearlyReview.month.short." + (i + 1), Money.ofCents(months.get(i).orElse(0)).format()));
            }
        }
        return List.copyOf(bars);
    }

    /**
     * The payments of an income source, or of other income ({@code income} is then {@link TransactionViews#OTHER_INCOME}, issue #671), over the
     * months the review counts (issue #576): the income filter of the transactions page and the booking
     * dates from the first day of the first counted month to the last day of the last. The year figure counts a payment for the month it is *meant
     * for*, the page lists by booking date, so a payment booked in another year may be missing from the list; the page says so.
     */
    private static String paymentsHref(String income, YearlyReview.Result result) {
        YearMonth from = result.firstCounted().orElse(YearMonth.of(result.year(), Month.JANUARY));
        YearMonth to = result.lastCounted().orElse(from);
        return TransactionViews.href("/transactions", new TransactionViews.FilterForm("", "", "", from.atDay(1).toString(), to.atEndOfMonth().toString(),
                "", "", "", "", income), 0);
    }

    /** The transactions page with the review's filters: the private scope, the first day of {@code from} to the last day of {@code to}, one category. */
    static String href(YearMonth from, YearMonth to, String category) {
        return TransactionViews.href("/transactions", new TransactionViews.FilterForm("", "", "private", from.atDay(1).toString(),
                to.atEndOfMonth().toString(), "", "", "", category), 0);
    }
}
