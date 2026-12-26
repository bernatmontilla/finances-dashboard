package finances.web;

import finances.categories.SpendingService;
import finances.money.Freshness;
import finances.money.Money;
import finances.money.MonthlyReview;
import finances.money.Regional;
import finances.money.SpendingSignals;
import finances.sync.MonthlyReviewService;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * What Today says about the spending of the running month, and the pages below it: one category with its counterparties and payments, the
 * counterparties of all everyday spending, and one counterparty. The figures are {@code MonthlyReviewService}'s and {@code MonthlyReview}'s: this
 * class formats them and picks message keys and links, it adds no amounts (docs/decisions/spending-this-month.md and everyday-spending.md).
 * Nothing here logs.
 */
final class SpendingViews {

    /** How many categories Today lists; the others are one line. */
    static final int TODAY_ROWS = 5;

    /** How many counterparties are listed at once; the others are in a fold. */
    static final int TOP_PAYEES = 15;

    /** The width of one month of a chart; its column, 6 wide, stands in the middle, above the name of the month. */
    static final int SLOT = 10;
    static final int COLUMN_AT = 2;

    private SpendingViews() {
    }

    /**
     * The card on Today: everyday spending, and {@code bills} apart from it with {@code all} as the two together; both null when there are no bills, and
     * then everyday spending is all spending. {@code usual} is null without earlier months; {@code others} is how many categories are not listed and
     * {@code othersAmount} what they add up to; {@code noCategory} is null when every payment has a category. {@code week} is what the seven days up to
     * yesterday cost and {@code weekUsual} how that compares, null without a usual week and when that is not sure
     * ({@code weekUnsure}: an account's data does not reach the end of yesterday).
     */
    record Card(String total, String bills, String all, MonthlyReviewViews.UsualView usual, String through, int averageMonths, List<MonthlyReviewViews.LineView> lines,
            MonthlyReviewViews.LineView noCategory, int others, String othersAmount, String href, String payeesHref, IncomeViews.Basis basis,
            List<MonthlyReviewViews.GapView> gaps, String week, MonthlyReviewViews.UsualView weekUsual, boolean weekUnsure) {

        public boolean hasWeekUsual() {
            return weekUsual != null;
        }

        public boolean hasBills() {
            return bills != null;
        }

        public boolean hasUsual() {
            return usual != null;
        }

        public boolean hasThrough() {
            return through != null;
        }

        public boolean hasNoCategory() {
            return noCategory != null;
        }

        public boolean hasOthers() {
            return others > 0;
        }
    }

    /** The card, or null when no private account has a booked payment yet: then there is nothing to say. */
    static Card card(MonthlyReviewService.SoFar soFar, ZoneId zone, LocalDate today, Map<Long, Freshness.Stale> stale) {
        if (!soFar.any()) {
            return null;
        }
        MonthlyReview.Spending spending = soFar.everyday();
        Map<Long, String> high = soFar.high().stream().collect(Collectors.toMap(SpendingSignals.High::categoryId, one -> Money.ofCents(one.aboveCents()).format()));
        MonthlyReview.Largest largest = MonthlyReview.largest(spending, TODAY_ROWS, high.keySet());
        long scale = MonthlyReviewViews.scale(largest.lines(), spending.noCategory());
        return new Card(Money.ofCents(spending.totalCents()).format(), soFar.hasBills() ? Money.ofCents(soFar.bills().spentCents()).format() : null,
                soFar.hasBills() ? Money.ofCents(soFar.spending().totalCents()).format() : null,
                MonthlyReviewViews.usual(spending.totalDifferenceCents(), spending.totalAverageCents()),
                MonthlyReviewViews.through(soFar.month(), today), spending.averageMonths(),
                largest.lines().stream().map(line -> high.containsKey(line.categoryId()) ? MonthlyReviewViews.line(line, List.of(), soFar.month(), scale).asHigh(high.get(line.categoryId()))
                        : MonthlyReviewViews.line(line, List.of(), soFar.month(), scale)).toList(),
                spending.noCategory().spentCents() == 0 ? null : MonthlyReviewViews.line(spending.noCategory(), List.of(), soFar.month(), scale),
                largest.otherCount(), Money.ofCents(largest.otherCents()).format(), "/monthly-review?month=" + soFar.month(), payeesHref(soFar.month()),
                IncomeViews.basis(soFar.basis(), zone, today, stale), MonthlyReviewViews.gaps(soFar.gaps(), zone, true),
                Money.ofCents(soFar.week().spentCents()).format(), week(soFar.week()), !soFar.week().sure() && soFar.week().level().isPresent());
    }

    /** How the week compares, with the level the weekly message uses: a difference up to a tenth of the usual week is "as usual". */
    private static MonthlyReviewViews.UsualView week(SpendingSignals.Week week) {
        return week.level().filter(level -> week.sure()).map(level -> MonthlyReviewViews.usual(level == SpendingSignals.Level.USUAL ? OptionalLong.of(0) : week.differenceCents(), week.usualCents()))
                .orElse(null);
    }

    /** The bills in a figure: {@code spent} is null when none was paid in the month, and then {@code usual} is what they usually are. */
    record BillsView(String spent, String usual) {

        public boolean hasSpent() {
            return spent != null;
        }
    }

    /** Null when there are no bills in the month or in the usual one. */
    private static BillsView bills(MonthlyReview.PayeeLine line) {
        return line.any() ? new BillsView(line.spentCents() == 0 ? null : Money.ofCents(line.spentCents()).format(), Money.ofCents(line.averageCents().orElse(0)).format()) : null;
    }

    /** All counterparties of the everyday spending of a month. */
    static String payeesHref(YearMonth month) {
        return "/spending/payees?month=" + month;
    }

    /** One counterparty in a month, named by one of its transactions: a name never gets into an address, a browser history or a log. */
    static String payeeHref(YearMonth month, long transactionId) {
        return "/spending/payee?month=" + month + "&of=" + transactionId;
    }

    /**
     * How often something was bought and for how much each time; {@code each} is null when nothing was. {@code usualTenths} is the usual number of times in
     * tenths and {@code usualTimes} the same as text, both null together with {@code usualEach} when nothing was bought before.
     */
    record OftenView(int times, String each, Long usualTenths, String usualTimes, String usualEach) {

        public boolean hasEach() {
            return each != null;
        }

        /** The price of one time says something only when there were more of them. */
        public boolean several() {
            return times > 1;
        }

        public boolean hasUsual() {
            return usualTenths != null;
        }
    }

    static OftenView often(MonthlyReview.Often often) {
        boolean usual = often.usualTimesTenths().isPresent() && often.usualEachCents().isPresent();
        return new OftenView(often.times(), often.eachCents().isPresent() ? Money.ofCents(often.eachCents().getAsLong()).format() : null,
                usual ? Long.valueOf(often.usualTimesTenths().getAsLong()) : null, usual ? tenths(often.usualTimesTenths().getAsLong()) : null,
                usual ? Money.ofCents(often.usualEachCents().getAsLong()).format() : null);
    }

    /** 35 is 3.5 and 40 is 4. */
    private static String tenths(long tenths) {
        return tenths % 10 == 0 ? String.valueOf(tenths / 10) : Regional.language().decimalText(tenths / 10 + "." + tenths % 10);
    }

    /** One column of the chart: {@code x} is its place, {@code height} 0 to 100 and {@code y} its top; {@code month} and {@code amount} are for its title. */
    record ColumnView(int x, int y, int height, String month, String amount) {
    }

    /** The name under a column; {@code shown} for every third month, counted back from the newest, so that they never touch on a phone. */
    record TickView(String shortKey, boolean shown) {
    }

    /** One month of the table under the chart, the newest first; {@code amount} is null for a month before the first payment. */
    record MonthRowView(String month, String amount, String href) {

        public boolean hasAmount() {
            return amount != null;
        }
    }

    /**
     * What was spent per month as columns with a line at the usual month. {@code usualY} is the height of that line from the top; {@code usual} is null
     * without earlier months. {@code highest} names the month of the tallest column.
     */
    record ChartView(List<ColumnView> columns, List<TickView> ticks, int width, int usualY, String usual, String highestMonth, String highest,
            String runningMonth, List<MonthRowView> rows) {

        public boolean hasUsual() {
            return usual != null;
        }

        public boolean hasRunning() {
            return runningMonth != null;
        }
    }

    /** The chart, or null when there is nothing to compare: fewer than two months, or nothing spent in any of them. {@code href} gives the page of a month. */
    static ChartView chart(MonthlyReview.Months found, boolean soFar, Function<YearMonth, String> href) {
        List<MonthlyReview.MonthSpent> months = found.months();
        MonthlyReview.MonthSpent highest = months.stream().filter(month -> month.spentCents().isPresent())
                .max(Comparator.comparingLong((MonthlyReview.MonthSpent month) -> month.spentCents().getAsLong())
                        .thenComparing(MonthlyReview.MonthSpent::month)).orElse(null);
        if (found.usualCents().isEmpty() || highest == null || highest.spentCents().getAsLong() <= 0) {
            return null;
        }
        long usual = found.usualCents().getAsLong();
        long scale = Math.max(highest.spentCents().getAsLong(), usual);
        List<ColumnView> columns = new ArrayList<>();
        List<TickView> ticks = new ArrayList<>();
        List<MonthRowView> rows = new ArrayList<>();
        for (int i = 0; i < months.size(); i++) {
            MonthlyReview.MonthSpent month = months.get(i);
            String name = DateText.monthAndYear(month.month());
            String amount = month.spentCents().isPresent() ? Money.ofCents(month.spentCents().getAsLong()).format() : null;
            int height = YearlyReviewViews.bar(month.spentCents().orElse(0), scale);
            if (height > 0) {
                columns.add(new ColumnView(i * SLOT + COLUMN_AT, 100 - height, height, name, amount));
            }
            ticks.add(new TickView("yearlyReview.month.short." + month.month().getMonthValue(), (months.size() - 1 - i) % 3 == 0));
            rows.addFirst(new MonthRowView(DateText.shortMonthAndYear(month.month()), amount, href.apply(month.month())));
        }
        return new ChartView(List.copyOf(columns), List.copyOf(ticks), months.size() * SLOT, 100 - YearlyReviewViews.bar(usual, scale),
                Money.ofCents(usual).format(), DateText.monthAndYear(highest.month()), Money.ofCents(highest.spentCents().getAsLong()).format(),
                soFar ? DateText.monthAndYear(months.getLast().month()) : null, List.copyOf(rows));
    }

    /**
     * One payment under its counterparty; for money that counts as income {@code description} is who it came from. {@code category} is only given where
     * the page is not about one category: null then means the page says it, and an empty one means it has none.
     */
    record PaymentView(long id, String date, String description, String amount, String category) {

        public boolean hasCategory() {
            return category != null;
        }

        public boolean hasDescription() {
            return description != null && !description.isBlank();
        }
    }

    /**
     * One counterparty: what was spent there, how that compares, and its payments. {@code usual} is null without earlier months; {@code bill} when all
     * its payments are bills; {@code href} is its own page.
     */
    record PayeeView(String name, String spent, MonthlyReviewViews.UsualView usual, OftenView often, boolean bill, int bar, int averageMark,
            List<PaymentView> payments, String href) {

        public boolean hasName() {
            return !name.isEmpty();
        }

        public boolean hasUsual() {
            return usual != null;
        }

        public boolean hasBar() {
            return bar > 0;
        }

        public boolean hasAverageMark() {
            return averageMark > 0;
        }

        public boolean hasHref() {
            return href != null;
        }
    }

    /**
     * The page of one category in one month. {@code previous} and {@code next} are the same category a month earlier and later ({@code next} null on
     * the current month); {@code transactions} is the list of the same payments with its filters. {@code bills} is null when there are none; {@code chart} is null without earlier months.
     */
    record Page(MonthlyReviewViews.Nav nav, String category, MonthlyReviewViews.LineView line, MonthlyReviewViews.UsualView usual, String through,
            int averageMonths, BillsView bills, ChartView chart, List<PayeeView> payees, List<MonthlyReviewViews.PayeeChangeView> behind, String previous, String next,
            String transactions, IncomeViews.Basis basis, boolean soFar, List<MonthlyReviewViews.GapView> gaps,
            List<PaymentView> leftOut) {

        public boolean hasUsual() {
            return usual != null;
        }

        public boolean hasThrough() {
            return through != null;
        }

        public boolean hasNext() {
            return next != null;
        }

        public boolean hasBills() {
            return bills != null;
        }
    }

    static Page page(MonthlyReviewService.CategoryMonth found, YearMonth current, ZoneId zone, LocalDate today, Map<Long, Freshness.Stale> stale) {
        YearMonth month = found.month();
        MonthlyReview.Line line = found.line();
        long scale = scale(found.payees());
        MonthlyReviewViews.Nav nav = MonthlyReviewViews.nav(month, current);
        return new Page(nav, found.categoryId() == null ? "none" : String.valueOf(found.categoryId()),
                MonthlyReviewViews.line(line, found.leftOut(), month, scale), MonthlyReviewViews.usual(line.differenceCents(), line.averageCents()),
                MonthlyReviewViews.through(month, today), found.averageMonths(), bills(found.bills()),
                chart(found.months(), found.soFar(), of -> MonthlyReviewViews.categoryHref(of, found.categoryId())),
                found.payees().stream().map(payee -> payee(payee, month, scale, today, null)).toList(), behind(found),
                MonthlyReviewViews.categoryHref(month.minusMonths(1), found.categoryId()),
                nav.hasNext() ? MonthlyReviewViews.categoryHref(month.plusMonths(1), found.categoryId()) : null,
                MonthlyReviewViews.transactionsHref(month, found.categoryId() == null ? "none" : String.valueOf(found.categoryId())),
                IncomeViews.basis(found.basis(), zone, today, stale), found.soFar(),
                MonthlyReviewViews.gaps(found.gaps(), zone, found.soFar()),
                found.leftOut().stream().map(row -> new PaymentView(row.transactionId(), DateText.shortDate(row.booked(), today), row.counterparty(),
                        AmountText.signed(Money.ofCents(row.cents())), null)).toList());
    }

    /**
     * The counterparties of the everyday spending of a month: the largest ones, then the {@code others}. {@code bills} are the ones left out, null when
     * there are none.
     */
    record PayeesPage(MonthlyReviewViews.Nav nav, String total, MonthlyReviewViews.UsualView usual, String through, int averageMonths, BillsView bills,
            List<PayeeView> payees, List<PayeeView> others, IncomeViews.Basis basis, boolean soFar, List<MonthlyReviewViews.GapView> gaps) {

        public boolean hasBills() {
            return bills != null;
        }
    }

    static PayeesPage payees(MonthlyReviewService.PayeesMonth found, YearMonth current, ZoneId zone, LocalDate today, Map<Long, Freshness.Stale> stale) {
        YearMonth month = found.month();
        long scale = scale(found.payees());
        List<PayeeView> all = found.payees().stream().map(payee -> payee(payee, month, scale, today, null)).toList();
        // A single other one is listed: a fold with one line takes the same room and says less.
        int shown = all.size() == TOP_PAYEES + 1 ? all.size() : Math.min(TOP_PAYEES, all.size());
        return new PayeesPage(MonthlyReviewViews.nav(month, current), Money.ofCents(found.everyday().totalCents()).format(),
                MonthlyReviewViews.usual(found.everyday().totalDifferenceCents(), found.everyday().totalAverageCents()),
                MonthlyReviewViews.through(month, today), found.everyday().averageMonths(),
                bills(found.bills()), all.subList(0, shown), all.subList(shown, all.size()),
                IncomeViews.basis(found.basis(), zone, today, stale), found.soFar(), MonthlyReviewViews.gaps(found.gaps(), zone, found.soFar()));
    }

    /** One counterparty over all categories in one month; {@code previous} and {@code next} are it a month earlier and later. */
    record PayeePage(MonthlyReviewViews.Nav nav, PayeeView payee, BillsView bills, String through, int averageMonths, ChartView chart, String back, String previous,
            String next, IncomeViews.Basis basis, boolean soFar, List<MonthlyReviewViews.GapView> gaps) {

        public boolean hasNext() {
            return next != null;
        }

        public boolean hasThrough() {
            return through != null;
        }

        /** Said unless every payment is a bill: then the mark beside the amount says it. */
        public boolean hasBills() {
            return bills != null && !payee.bill();
        }
    }

    /** {@code of} is the transaction that names the counterparty. */
    static PayeePage payee(MonthlyReviewService.OnePayee found, long of, YearMonth current, ZoneId zone, LocalDate today, Map<Long, Freshness.Stale> stale) {
        YearMonth month = found.month();
        MonthlyReviewViews.Nav nav = MonthlyReviewViews.nav(month, current);
        return new PayeePage(nav, payee(found.payee(), month, scale(List.of(found.payee())), today, found.categories()), bills(found.bills()),
                MonthlyReviewViews.through(month, today),
                found.averageMonths(), chart(found.months(), found.soFar(), other -> payeeHref(other, of)), payeesHref(month),
                payeeHref(month.minusMonths(1), of), nav.hasNext() ? payeeHref(month.plusMonths(1), of) : null,
                IncomeViews.basis(found.basis(), zone, today, stale), found.soFar(), MonthlyReviewViews.gaps(found.gaps(), zone, found.soFar()));
    }

    /** The largest amount or usual amount of any of them: the one scale of their bars. */
    private static long scale(List<MonthlyReviewService.PayeeMonth> payees) {
        return payees.stream().mapToLong(payee -> Math.max(payee.line().spentCents(), payee.line().averageCents().orElse(0))).max().orElse(0);
    }

    /** What made the difference; nothing when a short list right below already shows every one of them with its own difference. */
    private static List<MonthlyReviewViews.PayeeChangeView> behind(MonthlyReviewService.CategoryMonth found) {
        boolean said = found.payees().size() <= MonthlyReview.MAX_BEHIND
                && found.payees().stream().map(MonthlyReviewService.PayeeMonth::line).toList().containsAll(found.behind());
        return said ? List.of() : MonthlyReviewViews.behind(found.behind());
    }

    /** {@code categories} are the names of the categories by id, for a page that is not about one; null leaves them out. */
    private static PayeeView payee(MonthlyReviewService.PayeeMonth payee, YearMonth month, long scale, LocalDate today, Map<Long, String> categories) {
        MonthlyReview.PayeeLine line = payee.line();
        String href = line.name().isEmpty() || payee.payments().isEmpty() ? null : payeeHref(month, payee.payments().getFirst().transactionId());
        return new PayeeView(line.name(), Money.ofCents(line.spentCents()).format(), MonthlyReviewViews.usual(line.differenceCents(), line.averageCents()),
                often(payee.often()), payee.bill(), YearlyReviewViews.bar(line.spentCents(), scale), YearlyReviewViews.bar(line.averageCents().orElse(0), scale),
                payee.payments().stream().map(payment -> payment(payment, today, categories)).toList(), href);
    }

    private static PaymentView payment(SpendingService.Payment payment, LocalDate today, Map<Long, String> categories) {
        Long categoryId = payment.categoryId();
        String category = categories == null ? null : categoryId == null ? "" : categories.getOrDefault(categoryId, "");
        return new PaymentView(payment.transactionId(), DateText.shortDate(payment.booked(), today), payment.description(),
                AmountText.signed(Money.ofCents(payment.cents())), category);
    }
}
