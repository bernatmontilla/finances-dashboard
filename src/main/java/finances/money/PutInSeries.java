package finances.money;

import finances.money.BalanceSeries.Segment;
import finances.money.BalanceSeries.Step;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The amount put in over time as one step line (issue #124): from the day of the first deposit or withdrawal to today, with no gaps,
 * because the amount put in is the owner's own record and never goes stale (the value does, see {@link BalanceSeries}). Each day with
 * flows adds them to the running total, which holds until the next such day. Pure, whole cents in {@code long}.
 */
public final class PutInSeries {

    private PutInSeries() {
    }

    /**
     * @param flows oldest day first (the same day may come more than once)
     * @return one segment, or empty when there are no flows or the running total does not fit a {@code long}
     */
    public static Optional<Segment> of(List<InvestmentResult.Flow> flows, LocalDate today) {
        if (flows.isEmpty()) {
            return Optional.empty();
        }
        List<LocalDate> days = new ArrayList<>();
        List<Long> totals = new ArrayList<>();
        long total = 0;
        try {
            for (int i = 0; i < flows.size(); i++) {
                InvestmentResult.Flow flow = flows.get(i);
                if (i > 0 && flow.day().isBefore(flows.get(i - 1).day())) {
                    throw new IllegalArgumentException("The days must be in order.");
                }
                total = Math.addExact(total, flow.cents());
                if (!days.isEmpty() && days.getLast().equals(flow.day())) {
                    totals.set(totals.size() - 1, total);
                } else {
                    days.add(flow.day());
                    totals.add(total);
                }
            }
        } catch (ArithmeticException e) {
            return Optional.empty();
        }
        List<Step> steps = new ArrayList<>();
        for (int i = 0; i < days.size(); i++) {
            LocalDate end = i + 1 < days.size() ? days.get(i + 1) : (today.isBefore(days.get(i)) ? days.get(i) : today);
            steps.add(new Step(days.get(i), end, totals.get(i)));
        }
        return Optional.of(new Segment(steps));
    }
}
