package finances.sync;

import finances.accounts.AccountService;
import finances.money.BuildUp;
import java.time.Clock;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * The history of Business available (issue #276): one row per day in {@code business_available_day}, the figure being the headline's. All the
 * rules (only today's row is written, a hidden figure stores nothing, a stale reading never replaces a good one) are in {@link DailyHistory}.
 */
@Service
public class BusinessAvailableHistory extends DailyHistory {

    private final HeadlineService headlines;

    BusinessAvailableHistory(JdbcClient jdbc, HeadlineService headlines, AccountService accounts, Clock clock) {
        super(jdbc, accounts, clock, "business_available_day", "available_cents");
        this.headlines = headlines;
    }

    @Override
    BuildUp.Result figure() {
        return headlines.headlines().business().result();
    }
}
