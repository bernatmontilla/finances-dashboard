package finances.web;

import finances.accounts.FixedCostHistoryEntry;
import finances.accounts.FixedCostReview;
import java.util.List;

/**
 * What the fixed costs section of the monthly review shows (issue #242): {@link FixedCostReview} formatted, with message keys and links. It
 * decides nothing (which charge was paid, missing or at another price is {@code FixedCostService}'s) and adds no amounts. Nothing here logs.
 */
final class MonthlyReviewFixedCostViews {

    private MonthlyReviewFixedCostViews() {
    }

    /** A fixed cost with its link to the fixed costs page; {@code expected} is the date of its charge in the month. */
    record LineView(String name, String href, String expected) {
    }

    /**
     * A paid charge: {@code amount} is what was paid, null when the owner ticked it (nobody recorded an amount, and the price the fixed cost has now
     * is not what was paid then); {@code detailKey} and {@code detailArg} say how it is known to be paid (the booking date, or the owner's tick);
     * {@code stored} is set only when it was paid at another price.
     */
    record PaidView(String name, String href, String amount, String detailKey, String detailArg, String stored) {

        public boolean hasStored() {
            return stored != null;
        }

        public boolean hasAmount() {
            return amount != null;
        }

        public boolean hasDetailArg() {
            return detailArg != null;
        }
    }

    record View(boolean covered, List<PaidView> paid, List<LineView> missing, List<LineView> open, List<PaidView> priceChanges,
            List<LineView> notMarked, List<LineView> skipped) {

        public boolean hasAny() {
            return !paid.isEmpty() || !missing.isEmpty() || !open.isEmpty() || !notMarked.isEmpty() || !skipped.isEmpty();
        }

        /** Fixed costs with a counterparty and no payment found yet: closed without one, or still inside the window (the *Still to do* block). */
        public int unmatched() {
            return missing.size() + open.size();
        }
    }

    static View view(FixedCostReview review) {
        if (!review.covered()) {
            return new View(false, List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        }
        return new View(true, review.paid().stream().map(MonthlyReviewFixedCostViews::paid).toList(),
                review.missing().stream().map(MonthlyReviewFixedCostViews::line).toList(),
                review.lines().stream().filter(line -> line.entry().kind() == FixedCostHistoryEntry.Kind.OPEN).map(MonthlyReviewFixedCostViews::line).toList(),
                review.priceChanges().stream().map(MonthlyReviewFixedCostViews::paid).toList(),
                review.notMarked().stream().map(MonthlyReviewFixedCostViews::line).toList(),
                review.skipped().stream().map(MonthlyReviewFixedCostViews::line).toList());
    }

    private static String href(FixedCostReview.Line line) {
        return "/fixed-costs/" + line.cost().id();
    }

    private static LineView line(FixedCostReview.Line line) {
        return new LineView(line.cost().name(), href(line), DateText.longDate(line.entry().expected()));
    }

    private static PaidView paid(FixedCostReview.Line line) {
        var payment = line.entry().payment();
        if (payment.isPresent()) {
            return new PaidView(line.cost().name(), href(line), payment.get().amount().format(), "monthlyReview.fixed.paidOn",
                    DateText.longDate(payment.get().booked()), line.priceChanged() ? line.cost().amount().format() : null);
        }
        return new PaidView(line.cost().name(), href(line), null, "monthlyReview.fixed.ticked", null, null);
    }
}
