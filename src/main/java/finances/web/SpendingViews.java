package finances.web;

import finances.categories.SpendingService;
import finances.money.Freshness;
import finances.money.Money;
import finances.money.MonthlyReview;
import finances.sync.MonthlyReviewService;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

/**
 * What Today says about the spending of the running month, and the page of one category with its counterparties and payments. The figures are
 * {@code MonthlyReviewService}'s and {@code MonthlyReview}'s: this class formats them and picks message keys and links, it adds no amounts
 * (docs/decisions/spending-this-month.md). Nothing here logs.
 */
final class SpendingViews {

    /** How many categories Today lists; the others are one line. */
    static final int TODAY_ROWS = 5;

    private SpendingViews() {
    }

    /**
     * The card on Today. {@code usual} is null without earlier months; {@code others} is how many categories are not listed and
     * {@code othersAmount} what they add up to; {@code noCategory} is null when every payment has a category.
     */
    record Card(String total, MonthlyReviewViews.UsualView usual, String through, int averageMonths, List<MonthlyReviewViews.LineView> lines,
            MonthlyReviewViews.LineView noCategory, int others, String othersAmount, String href, IncomeViews.Basis basis,
            List<MonthlyReviewViews.GapView> gaps) {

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
        MonthlyReview.Spending spending = soFar.spending();
        MonthlyReview.Largest largest = MonthlyReview.largest(spending, TODAY_ROWS);
        long scale = MonthlyReviewViews.scale(largest.lines(), spending.noCategory());
        return new Card(Money.eur(spending.totalCents()).format(),
                MonthlyReviewViews.usual(spending.totalDifferenceCents(), spending.totalAverageCents()),
                MonthlyReviewViews.through(soFar.month(), today), spending.averageMonths(),
                largest.lines().stream().map(line -> MonthlyReviewViews.line(line, List.of(), soFar.month(), scale)).toList(),
                spending.noCategory().spentCents() == 0 ? null : MonthlyReviewViews.line(spending.noCategory(), List.of(), soFar.month(), scale),
                largest.otherCount(), Money.eur(largest.otherCents()).format(), "/monthly-review?month=" + soFar.month(),
                IncomeViews.basis(soFar.basis(), zone, today, stale), MonthlyReviewViews.gaps(soFar.gaps(), zone, true));
    }

    /** One payment under its counterparty; for money that counts as income {@code description} is who it came from. */
    record PaymentView(long id, String date, String description, String amount) {

        public boolean hasDescription() {
            return description != null && !description.isBlank();
        }
    }

    /** One counterparty: what was spent there, how that compares, and its payments. {@code usual} is null without earlier months. */
    record PayeeView(String name, String spent, MonthlyReviewViews.UsualView usual, int bar, int averageMark, List<PaymentView> payments) {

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
    }

    /**
     * The page of one category in one month. {@code previous} and {@code next} are the same category a month earlier and later ({@code next} null on
     * the current month); {@code transactions} is the list of the same payments with its filters.
     */
    record Page(MonthlyReviewViews.Nav nav, String category, MonthlyReviewViews.LineView line, MonthlyReviewViews.UsualView usual, String through,
            int averageMonths, List<PayeeView> payees, List<MonthlyReviewViews.PayeeChangeView> behind, String previous, String next,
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
    }

    static Page page(MonthlyReviewService.CategoryMonth found, YearMonth current, ZoneId zone, LocalDate today, Map<Long, Freshness.Stale> stale) {
        YearMonth month = found.month();
        MonthlyReview.Line line = found.line();
        long scale = found.payees().stream().mapToLong(payee -> Math.max(payee.line().spentCents(), payee.line().averageCents().orElse(0))).max().orElse(0);
        MonthlyReviewViews.Nav nav = MonthlyReviewViews.nav(month, current);
        return new Page(nav, found.categoryId() == null ? "none" : String.valueOf(found.categoryId()),
                MonthlyReviewViews.line(line, found.leftOut(), month, scale), MonthlyReviewViews.usual(line.differenceCents(), line.averageCents()),
                MonthlyReviewViews.through(month, today), found.averageMonths(),
                found.payees().stream().map(payee -> payee(payee, scale, today)).toList(), behind(found),
                MonthlyReviewViews.categoryHref(month.minusMonths(1), found.categoryId()),
                nav.hasNext() ? MonthlyReviewViews.categoryHref(month.plusMonths(1), found.categoryId()) : null,
                MonthlyReviewViews.transactionsHref(month, found.categoryId() == null ? "none" : String.valueOf(found.categoryId())),
                IncomeViews.basis(found.basis(), zone, today, stale), found.soFar(),
                MonthlyReviewViews.gaps(found.gaps(), zone, found.soFar()),
                found.leftOut().stream().map(row -> new PaymentView(row.transactionId(), DateText.shortDate(row.booked(), today), row.counterparty(),
                        AmountText.signed(Money.eur(row.cents())))).toList());
    }

    /** What made the difference; nothing when a short list right below already shows every one of them with its own difference. */
    private static List<MonthlyReviewViews.PayeeChangeView> behind(MonthlyReviewService.CategoryMonth found) {
        boolean said = found.payees().size() <= MonthlyReview.MAX_BEHIND
                && found.payees().stream().map(MonthlyReviewService.PayeeMonth::line).toList().containsAll(found.behind());
        return said ? List.of() : MonthlyReviewViews.behind(found.behind());
    }

    private static PayeeView payee(MonthlyReviewService.PayeeMonth payee, long scale, LocalDate today) {
        MonthlyReview.PayeeLine line = payee.line();
        return new PayeeView(line.name(), Money.eur(line.spentCents()).format(), MonthlyReviewViews.usual(line.differenceCents(), line.averageCents()),
                YearlyReviewViews.bar(line.spentCents(), scale), YearlyReviewViews.bar(line.averageCents().orElse(0), scale),
                payee.payments().stream().map(payment -> payment(payment, today)).toList());
    }

    private static PaymentView payment(SpendingService.Payment payment, LocalDate today) {
        return new PaymentView(payment.transactionId(), DateText.shortDate(payment.booked(), today), payment.description(),
                AmountText.signed(Money.eur(payment.cents())));
    }
}
