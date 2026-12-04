package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.Account;
import finances.accounts.DeliveredTransaction;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionStatus;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The real counts of the weekly digest (issue #322): the inbox count is the inbox's own, so it uses the inbox start date. Fictional data only. */
class WeeklyDigestFactsTest {

    @TempDir
    Path folder;

    BankHarness h;
    WeeklyDigestFacts facts;
    Account everyday;
    int references;

    @BeforeEach
    void open() throws Exception {
        h = new BankHarness(folder.resolve("data"), false);
        h.clock.set(Instant.parse("2026-11-29T19:00:00Z"));
        facts = new WeeklyDigestFacts(h.transactions, h.transfers, h.proposals);
        everyday = h.accounts.addManual("Example Bank current", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        h.jdbc.sql("update review_inbox_start set start_date = '2026-11-01' where id = 1").update();
    }

    @AfterEach
    void close() throws Exception {
        h.close();
    }

    private void deliver(String bookedOn) {
        String reference = "ref-" + (++references);
        h.transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.parse(bookedOn), null, -1234, "EUR", "Corner Grocery",
                "NL10SHOP0000000101", "Fictional payment", TransactionStatus.BOOKED, reference, "raw " + reference, false)));
    }

    @Test
    void withNothingWaitingEveryCountIsZero() {
        assertThat(facts.counts()).isEqualTo(new WeeklyDigestNotifier.Counts(0, 0, 0));
    }

    @Test
    void theInboxCountStartsAtTheInboxStartDate() {
        deliver("2026-10-31");
        deliver("2026-11-01");
        deliver("2026-11-20");

        assertThat(facts.counts().toSort()).as("a row booked before the start date is not counted, one on or after it is").isEqualTo(2);
        assertThat(facts.counts().toSort()).isEqualTo(h.transactions.reviewInboxCount());
    }
}
