package finances.sync;

import java.time.LocalDate;
import org.springframework.stereotype.Component;

/** The facts of {@link WeeklySpendingNotifier} from the services the spending pages use, so a message and a page cannot disagree. Read only; nothing here logs. */
@Component
class WeeklySpendingFacts implements WeeklySpendingNotifier.Source {

    private final MonthlyReviewService reviews;
    private final FreshnessService freshness;

    WeeklySpendingFacts(MonthlyReviewService reviews, FreshnessService freshness) {
        this.reviews = reviews;
        this.freshness = freshness;
    }

    @Override
    public WeeklySpendingNotifier.Facts week(LocalDate to) {
        MonthlyReviewService.NamedWeek week = reviews.week(to, freshness.staleOfBasis());
        return new WeeklySpendingNotifier.Facts(week.week(), week.category().orElse(null));
    }
}
