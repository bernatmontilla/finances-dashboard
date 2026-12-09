package finances.sync;

import finances.accounts.AccountService;
import finances.money.BuildUp;
import java.time.Clock;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * The history of Private free to spend (issue #601): one row per day in {@code private_free_day}, built the same way as
 * {@link BusinessAvailableHistory}; the figure is the headline's. All the rules are in {@link DailyHistory}.
 */
@Service
public class PrivateFreeToSpendHistory extends DailyHistory {

    private final HeadlineService headlines;

    PrivateFreeToSpendHistory(JdbcClient jdbc, HeadlineService headlines, AccountService accounts, Clock clock) {
        super(jdbc, accounts, clock, "private_free_day", "free_cents");
        this.headlines = headlines;
    }

    @Override
    BuildUp.Result figure() {
        return headlines.headlines().privateNumber().result();
    }
}
