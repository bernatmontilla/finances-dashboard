package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import finances.LogCapture;
import finances.accounts.Transaction;
import finances.money.Freshness;
import finances.outbound.PrivateExpensesClient;
import finances.outbound.PrivateExpensesToken;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A changed private-expenses source address (issue #681): fetching is held and the source shows as stale while the stored expenses stay counted,
 * "same source" lets fetching go on, "another source" marks the stored expenses no longer reported without deleting anything, and the next fetch
 * asks from the start of last year. Fake sources on this machine; fictional data only.
 */
class PrivateExpensesSourceChangeTest {

    private static final String OTHER_PATH = "/other-private-expenses.json";
    private static final Instant AS_OF = Instant.parse("2026-11-26T06:00:00Z");
    /** What the daily fetch asks from at the harness's clock: 90 days back. */
    private static final String DAILY_FROM = "2026-08-28";
    /** What the first fetch and "Fetch everything" ask from: the start of last year. */
    private static final String FULL_FROM = "2025-01-01";

    @TempDir
    Path folder;

    BankHarness h;
    FakePrivateExpensesSource source;
    PrivateExpensesStore store;
    /** The source as it was configured when the expenses were stored. */
    PrivateExpensesService before;
    /** The same installation after its address changed to another path. */
    PrivateExpensesService after;
    /** No address configured. */
    PrivateExpensesService none;

    @BeforeEach
    void open() throws Exception {
        h = new BankHarness(folder.resolve("data"), false);
        source = new FakePrivateExpensesSource();
        store = new PrivateExpensesStore(h.jdbc);
        before = serviceFor(source.url());
        after = serviceFor(source.alias(OTHER_PATH));
        none = serviceFor("");
    }

    @AfterEach
    void close() throws Exception {
        source.close();
        h.close();
    }

    private PrivateExpensesService serviceFor(String url) {
        PrivateExpensesClient client = new PrivateExpensesClient(new PrivateExpensesToken(h.dataFolder), url, Duration.ofSeconds(5));
        return new PrivateExpensesService(client, store, h.accounts, h.transactions, h.categories, h.income, h.transfers, Freshness.Limits.defaults(),
                h.clock, h.manager);
    }

    private static String groceries() {
        return FakePrivateExpensesSource.expense("exp-1", "2026-09-03", 1234, "Corner Grocery", "Things");
    }

    private static String gym() {
        return FakePrivateExpensesSource.expense("exp-2", "2026-09-04", 2000, "Example Gym", "Things");
    }

    private void fetch(PrivateExpensesService service, Instant asOf, String... expenses) {
        source.answerExpenses(asOf, expenses);
        assertThat(service.test()).isEqualTo(PrivateExpensesService.Result.OK);
    }

    private List<Transaction> stored() {
        return h.accounts.bookkeepingAccount().map(a -> h.transactions.forAccount(a.id(), 0).items()).orElse(List.of());
    }

    private Transaction stored(String reference) {
        return stored().stream().filter(t -> reference.equals(t.reference())).findFirst().orElseThrow();
    }

    private long count(String sql) {
        return h.jdbc.sql(sql).query(Long.class).single();
    }

    private void awaitIdle(PrivateExpensesService service) throws InterruptedException {
        for (int i = 0; i < 300 && !service.idle(); i++) {
            Thread.sleep(50);
        }
        assertThat(service.idle()).isTrue();
    }

    // ----- what is held

    @Test
    void theSameAddressHoldsNothing() {
        fetch(before, AS_OF, groceries(), gym());

        assertThat(before.sourceChange()).isEmpty();
        assertThat(before.standing()).isEmpty();
    }

    @Test
    void anotherPathHoldsFetchingAndSaysHowManyExpensesAreStoredAndTheirDate() {
        fetch(before, AS_OF, groceries(), gym());

        assertThat(after.sourceChange()).hasValueSatisfying(change -> {
            assertThat(change.count()).isEqualTo(2);
            assertThat(change.asOf()).isEqualTo(AS_OF);
        });
    }

    @Test
    void anotherHostSchemeOrTrailingSlashIsAnotherSourceButAnotherPortAloneIsNot() {
        fetch(before, AS_OF, groceries());

        assertThat(serviceFor(source.url().replace("127.0.0.1", "localhost")).sourceChange()).isPresent();
        assertThat(serviceFor(source.url().replace("http://", "https://")).sourceChange()).isPresent();
        assertThat(serviceFor(source.url() + "/").sourceChange()).isPresent();
        assertThat(serviceFor(source.url().replaceFirst(":\\d+", ":" + (source.url().length() + 10_000))).sourceChange()).as("the port is not part of it").isEmpty();
    }

    @Test
    void withNoAddressNothingIsHeldOrMarked() {
        fetch(before, AS_OF, groceries());

        assertThat(none.sourceChange()).isEmpty();
        assertThat(none.standing()).isEmpty();
        assertThat(none.recentFetches(10)).noneMatch(PrivateExpensesFetchRow::earlierSource);
        none.claimUnmarked();
        assertThat(count("select count(*) from private_expenses_state where source_fingerprint is null")).isZero();
        assertThat(none.anotherSource()).isEqualTo(-1);
        assertThat(stored()).noneMatch(Transaction::noLongerReported);
    }

    // ----- while it is held

    @Test
    void everyWayToFetchIsRefusedWithoutARequestOrAFetchRecord() throws Exception {
        fetch(before, AS_OF, groceries());
        int requests = source.requests().size();
        long fetches = count("select count(*) from private_expenses_fetch");

        assertThat(after.test()).isEqualTo(PrivateExpensesService.Result.SOURCE_CHANGED);
        assertThat(after.fetchEverything()).isEqualTo(PrivateExpensesService.Result.SOURCE_CHANGED);
        assertThat(after.confirm()).isEqualTo(PrivateExpensesService.Result.SOURCE_CHANGED);
        after.start(PrivateExpensesService.Trigger.SCHEDULED);
        after.start(PrivateExpensesService.Trigger.USER);
        awaitIdle(after);

        assertThat(source.requests()).hasSize(requests);
        assertThat(count("select count(*) from private_expenses_fetch")).isEqualTo(fetches);
    }

    @Test
    void theStoredExpensesStayCountedAndTheSourceShowsAsStaleWithItsOwnReason() {
        fetch(before, AS_OF, groceries(), gym());

        assertThat(stored()).hasSize(2).noneMatch(Transaction::noLongerReported);
        assertThat(after.hasStored()).isTrue();
        assertThat(after.appliedAsOf()).contains(AS_OF);
        assertThat(after.standing()).hasValueSatisfying(stale -> {
            assertThat(stale.reason()).isEqualTo(Freshness.Reason.SOURCE_FAILED);
            assertThat(stale.detail()).isEqualTo("source_changed");
        });
    }

    // ----- same source

    @Test
    void sameSourceStampsTheStateAndTheFetchesAndFetchingGoesOnWithTheDailyWindow() {
        fetch(before, AS_OF, groceries(), gym());

        assertThat(after.keepSameSource()).isTrue();
        assertThat(after.keepSameSource()).as("a second call changes nothing").isFalse();

        assertThat(after.sourceChange()).isEmpty();
        assertThat(after.standing()).isEmpty();
        assertThat(after.recentFetches(10)).noneMatch(PrivateExpensesFetchRow::earlierSource);
        fetch(after, AS_OF.plusSeconds(60), groceries(), gym());
        assertThat(source.requests().getLast().query()).isEqualTo("from=" + DAILY_FROM);
    }

    @Test
    void sameSourceStillGoesThroughTheRemovalGuard() {
        fetch(before, AS_OF, groceries(), gym());
        after.keepSameSource();
        source.answerExpenses(AS_OF.plusSeconds(60));

        assertThat(after.test()).isEqualTo(PrivateExpensesService.Result.FAILED);

        assertThat(after.recentFetches(1).getFirst().outcome()).isEqualTo("guarded");
        assertThat(stored()).noneMatch(Transaction::noLongerReported);
    }

    // ----- another source

    @Test
    void anotherSourceMarksEveryCountedExpenseKeepsWhatTheOwnerEnteredAndDeletesNothing() {
        fetch(before, AS_OF, groceries(), gym());
        // One dated before last year too: it is marked all the same, the answer's window plays no part.
        h.jdbc.sql("update transactions set booking_date = '2024-03-01' where reference = 'exp-2'").update();
        h.transactions.setNote(stored("exp-1").id(), "for the party");

        assertThat(after.anotherSource()).isEqualTo(2);

        assertThat(stored()).hasSize(2).allMatch(Transaction::noLongerReported);
        assertThat(stored("exp-1").note()).isEqualTo("for the party");
        assertThat(count("select count(*) from transactions")).isEqualTo(2);
        assertThat(count("select count(*) from private_expenses_state")).isZero();
        assertThat(after.sourceChange()).isEmpty();
        assertThat(after.standing()).isEmpty();
    }

    @Test
    void aSecondAnswerOrAnAnswerWithNothingHeldChangesNothing() {
        fetch(before, AS_OF, groceries());
        after.anotherSource();
        long marked = count("select count(*) from transactions where no_longer_reported_at is not null");

        assertThat(after.anotherSource()).isEqualTo(-1);
        assertThat(after.keepSameSource()).isFalse();

        assertThat(count("select count(*) from transactions where no_longer_reported_at is not null")).isEqualTo(marked);
        assertThat(after.recentFetches(10)).as("the fetches of the earlier address keep their mark").allMatch(PrivateExpensesFetchRow::earlierSource);
        assertThat(before.anotherSource()).as("the address that was never changed").isEqualTo(-1);
        assertThat(stored()).hasSize(1);
    }

    @Test
    void afterAnotherSourceTheNextFetchAsksFromTheStartOfLastYearAndAnOlderAnswerIsApplied() {
        fetch(before, AS_OF, groceries(), gym());
        after.anotherSource();

        fetch(after, AS_OF.minusSeconds(3600), FakePrivateExpensesSource.expense("exp-9", "2026-10-01", 500, "Example Telecom", "Things"));

        assertThat(source.requests().getLast().query()).isEqualTo("from=" + FULL_FROM);
        PrivateExpensesFetchRow row = after.recentFetches(1).getFirst();
        assertThat(row.olderNote()).isFalse();
        assertThat(row.added()).isEqualTo(1);
        assertThat(after.appliedAsOf()).contains(AS_OF.minusSeconds(3600));
        assertThat(stored("exp-9").noLongerReported()).isFalse();
        assertThat(stored("exp-1").noLongerReported()).as("not listed by the new source").isTrue();
        assertThat(stored("exp-2").noLongerReported()).isTrue();
    }

    @Test
    void aGuardedFetchFromTheEarlierAddressDrivesNeitherTheConfirmationNorItsWindowAfterAnotherSource() {
        fetch(before, AS_OF, groceries(), gym());
        // The old address answers with nothing: the removal guard holds that fetch back.
        source.answerExpenses(AS_OF.plusSeconds(60));
        assertThat(before.test()).isEqualTo(PrivateExpensesService.Result.FAILED);
        assertThat(before.wouldRemove()).isPresent();
        after.anotherSource();
        int requests = source.requests().size();

        assertThat(after.wouldRemove()).as("the old address's guarded fetch offers no confirmation").isEmpty();
        assertThat(after.window(PrivateExpensesService.Trigger.CONFIRM)).isEqualTo(after.window(PrivateExpensesService.Trigger.FULL));
        assertThat(after.confirm()).isEqualTo(PrivateExpensesService.Result.NOTHING_TO_CONFIRM);
        assertThat(source.requests()).hasSize(requests);
    }

    @Test
    void anIdTheNewSourceListsAgainBringsThatExpenseBackWithItsCategoryAndNote() {
        fetch(before, AS_OF, groceries(), gym());
        h.transactions.setNote(stored("exp-1").id(), "for the party");
        after.anotherSource();

        fetch(after, AS_OF.plusSeconds(60), groceries());

        assertThat(after.recentFetches(1).getFirst().restored()).isEqualTo(1);
        assertThat(stored("exp-1").noLongerReported()).isFalse();
        assertThat(stored("exp-1").note()).isEqualTo("for the party");
        assertThat(stored("exp-2").noLongerReported()).isTrue();
    }

    // ----- the fetch list

    @Test
    void fetchesMadeFromTheEarlierAddressAreMarkedAndTheCurrentOnesAndOldUnstampedOnesAreNot() {
        fetch(before, AS_OF, groceries());
        source.answer(500, "");
        before.test(); // a failed fetch is stamped too
        store.insertFetch(new PrivateExpensesFetchRow(AS_OF, AS_OF, "scheduled", "ok", null, null, java.time.LocalDate.parse(DAILY_FROM), AS_OF, 0, 0, 0, 0,
                0, false)); // from before V63: no stamp
        after.anotherSource();
        fetch(after, AS_OF.plusSeconds(60), groceries());

        List<PrivateExpensesFetchRow> fetches = after.recentFetches(10);

        assertThat(fetches).hasSize(4);
        assertThat(fetches.get(0).earlierSource()).as("the newest, from the current address").isFalse();
        assertThat(fetches.get(1).earlierSource()).as("an unstamped record reads as the current source").isFalse();
        assertThat(fetches.get(2).earlierSource()).as("the failed fetch of the earlier address").isTrue();
        assertThat(fetches.get(3).earlierSource()).isTrue();
    }

    // ----- the claim

    @Test
    void theClaimStampsWhatIsNotStampedYetSoNothingIsHeld() {
        fetch(before, AS_OF, groceries());
        h.jdbc.sql("update private_expenses_state set source_fingerprint = null").update();
        h.jdbc.sql("update private_expenses_fetch set source_fingerprint = null").update();

        assertThat(after.sourceChange()).as("unstamped counts as the current source").isEmpty();
        after.claimAtStart();

        assertThat(count("select count(*) from private_expenses_state where source_fingerprint is null")).isZero();
        assertThat(count("select count(*) from private_expenses_fetch where source_fingerprint is null")).isZero();
        assertThat(after.sourceChange()).isEmpty();
        assertThat(before.sourceChange()).as("the old address is another source now").isPresent();
    }

    // ----- logs

    @Test
    void neitherTheFingerprintNorTheHostReachesTheLog() throws Exception {
        String fingerprint = new PrivateExpensesClient(new PrivateExpensesToken(h.dataFolder), source.url(OTHER_PATH), Duration.ofSeconds(5))
                .sourceFingerprint().orElseThrow();
        String oldFingerprint = new PrivateExpensesClient(new PrivateExpensesToken(h.dataFolder), source.url(), Duration.ofSeconds(5))
                .sourceFingerprint().orElseThrow();
        LogCapture appender = LogCapture.open();
        try (appender) {
            fetch(before, AS_OF, groceries());
            after.claimAtStart();
            after.test();
            after.keepSameSource();
            fetch(after, AS_OF.plusSeconds(60), groceries());
            before.anotherSource();
            fetch(before, AS_OF.plusSeconds(120), groceries());
            after.anotherSource();
        }

        List<String> logged = new ArrayList<>();
        for (ILoggingEvent event : appender.list) {
            if (event.getLoggerName().startsWith("com.sun.net.httpserver")) {
                continue;
            }
            logged.add(event.getFormattedMessage());
            for (IThrowableProxy proxy = event.getThrowableProxy(); proxy != null; proxy = proxy.getCause()) {
                logged.add(proxy.getMessage());
            }
        }
        String all = String.join("\n", logged);
        assertThat(all).contains("Private-expenses fetch").contains("The private-expenses source was kept as the same one.");
        assertThat(all).doesNotContain(fingerprint).doesNotContain(oldFingerprint).doesNotContain(fingerprint.substring(0, 12))
                .doesNotContain("127.0.0.1").doesNotContain(OTHER_PATH).doesNotContain(FakePrivateExpensesSource.PATH);
    }
}
