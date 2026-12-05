package finances.sync;

import finances.accounts.FixedCostBasis;
import finances.accounts.IncomeService;
import finances.money.Runway;
import java.time.YearMonth;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import org.springframework.stereotype.Service;

/**
 * Business runway (issue #292, owner decision of 4 Dec 2026, {@code docs/decisions/292-business-runway.md}): how many months
 * <i>Business available</i> (the after-tax amount minus the open business reservations) would last at the average monthly payment from the
 * business to the owner. The rules are {@link Runway#of}, the same as for the private runway: this class decides only which facts count.
 * The payments are the booked incoming rows of the private accounts whose counterparty IBAN is an own business IBAN
 * ({@link IncomeService#paidFromBusiness}); the average is over the full months before this month, at most twelve, never over a month
 * before the history starts, and a month without a payment counts as zero. Read only: it stores nothing, asks nobody for anything and logs
 * nothing (hard rule 11).
 */
@Service
public class BusinessRunwayService {

    private final HeadlineService headlines;
    private final IncomeService income;
    private final MonthlyReviewService reviews;

    BusinessRunwayService(HeadlineService headlines, IncomeService income, MonthlyReviewService reviews) {
        this.headlines = headlines;
        this.income = income;
        this.reviews = reviews;
    }

    /**
     * @param result the runway; its status says why there is no figure
     * @param business Business available as the headline has it: the number, its parts and why one is stale (hard rule 9)
     * @param basis what the payments rest on: the private accounts and the oldest of their latest deliveries
     */
    public record Estimate(Runway.Result result, HeadlineService.BusinessNumber business, Optional<FixedCostBasis> basis) {
    }

    /** Empty when no after-tax source is configured: there is no Business available to divide then, and the page has no business runway. */
    public Optional<Estimate> estimate() {
        if (!headlines.businessSourceConfigured()) {
            return Optional.empty();
        }
        HeadlineService.BusinessNumber business = headlines.headlines().business();
        YearMonth thisMonth = reviews.thisMonth();
        int n = finances.money.MonthlyReview.averageMonths(thisMonth, reviews.historyStart());
        OptionalLong available = business.result().shown() ? OptionalLong.of(business.result().total().cents()) : OptionalLong.empty();
        Runway.Result result;
        try {
            Map<YearMonth, Long> paid = n == 0 ? Map.of() : income.paidFromBusiness(thisMonth.minusMonths(n), thisMonth.minusMonths(1));
            result = Runway.of(available, paid, thisMonth, n);
        } catch (ArithmeticException e) {
            result = Runway.tooLarge(n);
        }
        return Optional.of(new Estimate(result, business, income.receivedBasis()));
    }
}
