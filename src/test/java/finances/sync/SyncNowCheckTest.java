package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import finances.LogCapture;
import finances.money.Freshness;
import finances.money.Money;
import finances.outbound.AfterTaxClient;
import finances.outbound.AfterTaxToken;
import finances.outbound.NtfyClient;
import finances.outbound.NtfyToken;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The checks after *Sync now* (issues #413 and #460): it returns at once, runs in the background after the two fetches have ended (or the
 * bounded wait is over), at most one is pending, a failure never reaches the caller and never leaves the flag set, and the messages stay once
 * per episode together with the daily check. Fictional data only.
 */
class SyncNowCheckTest {

    private static final Instant NOW = Instant.parse("2026-11-26T12:00:00Z");

    @TempDir
    Path folder;

    BankHarness h;
    FakeAfterTaxSource source;
    List<String> events = Collections.synchronizedList(new ArrayList<>());

    @BeforeEach
    void open() throws Exception {
        h = new BankHarness(folder.resolve("data"), false);
        source = new FakeAfterTaxSource();
    }

    @AfterEach
    void close() throws Exception {
        source.close();
        h.close();
    }

    private AfterTaxService afterTax(Duration timeout) {
        return h.own(new AfterTaxService(new AfterTaxClient(new AfterTaxToken(h.dataFolder), source.url(), timeout), new AfterTaxStore(h.jdbc),
                Freshness.Limits.defaults(), h.clock, h.manager));
    }

    /** A notifier whose check only records that it ran and whether the after-tax fetch had ended by then. */
    private DataProblemNotifier recording(AfterTaxService service) {
        return new DataProblemNotifier(null, null, Clock.systemUTC()) {
            @Override
            public void check() {
                events.add("check, after-tax idle: " + service.idle() + ", private expenses idle: " + h.privateExpenses.idle());
            }
        };
    }

    private void awaitEvents(int count) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (events.size() < count && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
    }

    @Test
    void itReturnsAtOnceAndChecksOnlyAfterBothFetchesHaveEnded() throws Exception {
        AfterTaxService service = afterTax(Duration.ofSeconds(1));
        source.hang();
        SyncNowCheck check = h.own(new SyncNowCheck(service, h.privateExpenses, recording(service), Duration.ofSeconds(20), Duration.ofMillis(20)));
        service.start(AfterTaxService.Trigger.USER);

        long started = System.nanoTime();
        check.afterSyncNow();
        Duration took = Duration.ofNanos(System.nanoTime() - started);
        assertThat(took).as("the caller is not held up by the hanging source").isLessThan(Duration.ofMillis(500));
        assertThat(events).isEmpty();

        awaitEvents(1);
        assertThat(events).containsExactly("check, after-tax idle: true, private expenses idle: true");
        check.stop();
    }

    @Test
    void aFetchStillRunningWhenTheWaitIsOverDoesNotStopTheCheck() throws Exception {
        AfterTaxService service = afterTax(Duration.ofSeconds(5));
        source.hang();
        SyncNowCheck check = h.own(new SyncNowCheck(service, h.privateExpenses, recording(service), Duration.ofMillis(200), Duration.ofMillis(20)));
        service.start(AfterTaxService.Trigger.USER);

        check.afterSyncNow();
        awaitEvents(1);

        assertThat(events).containsExactly("check, after-tax idle: false, private expenses idle: true");
        check.stop();
    }

    @Test
    void aSecondCallWhileOneCheckIsWaitingQueuesNothing() throws Exception {
        AfterTaxService service = afterTax(Duration.ofSeconds(1));
        source.hang();
        SyncNowCheck check = h.own(new SyncNowCheck(service, h.privateExpenses, recording(service), Duration.ofSeconds(20), Duration.ofMillis(20)));
        service.start(AfterTaxService.Trigger.USER);

        check.afterSyncNow();
        check.afterSyncNow();
        awaitEvents(1);
        Thread.sleep(300);

        assertThat(events).hasSize(1);
        check.stop();
    }

    @Test
    void aCallAfterTheEarlierCheckHasFinishedChecksAgain() throws Exception {
        AfterTaxService service = afterTax(Duration.ofSeconds(1));
        SyncNowCheck check = h.own(new SyncNowCheck(service, h.privateExpenses, recording(service), Duration.ofSeconds(20), Duration.ofMillis(20)));

        check.afterSyncNow();
        awaitEvents(1);
        waitUntilNotPending(check);
        check.afterSyncNow();
        awaitEvents(2);

        assertThat(events).hasSize(2);
        check.stop();
    }

    @Test
    void aCallWhileTheCheckItselfIsRunningQueuesTheNextCheck() throws Exception {
        CountDownLatch inCheck = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        DataProblemNotifier slow = new DataProblemNotifier(null, null, Clock.systemUTC()) {
            @Override
            public void check() {
                events.add("check");
                inCheck.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        SyncNowCheck check = h.own(new SyncNowCheck(afterTax(Duration.ofSeconds(1)), h.privateExpenses, slow, Duration.ofSeconds(5), Duration.ofMillis(20)));

        check.afterSyncNow();
        assertThat(inCheck.await(10, TimeUnit.SECONDS)).isTrue();
        check.afterSyncNow(); // a fetch started now would otherwise be judged only by the daily run
        release.countDown();
        awaitEvents(2);

        assertThat(events).hasSize(2);
        check.stop();
    }

    private static void waitUntilNotPending(SyncNowCheck check) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (check.pending() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
    }

    @Test
    void aCheckThatThrowsNeverReachesTheCallerAndALaterCallStillChecks() throws Exception {
        CountDownLatch ran = new CountDownLatch(1);
        DataProblemNotifier throwing = new DataProblemNotifier(null, null, Clock.systemUTC()) {
            @Override
            public void check() {
                events.add("check");
                ran.countDown();
                throw new IllegalStateException("Everyday current account NL51XMPL0000000001");
            }
        };
        SyncNowCheck check = h.own(new SyncNowCheck(afterTax(Duration.ofSeconds(1)), h.privateExpenses, throwing, Duration.ofSeconds(5), Duration.ofMillis(20)));

        LogCapture logs = LogCapture.open();
        try (logs) {
            check.afterSyncNow();
            assertThat(ran.await(10, TimeUnit.SECONDS)).isTrue();
            waitUntilNotPending(check);
            check.afterSyncNow();
            awaitEvents(2);

            assertThat(events).hasSize(2);
            assertThat(logs.list).extracting(ILoggingEvent::getFormattedMessage).isNotEmpty()
                    .allSatisfy(message -> assertThat(message).doesNotContain("NL51").doesNotContain("Everyday"));
            assertThat(logs.list).extracting(ILoggingEvent::getFormattedMessage).anyMatch(message -> message.contains("IllegalStateException"));
        }
        check.stop();
    }

    @Test
    void afterStopItDoesNothingAndDoesNotThrow() throws Exception {
        AfterTaxService service = afterTax(Duration.ofSeconds(1));
        SyncNowCheck check = h.own(new SyncNowCheck(service, h.privateExpenses, recording(service), Duration.ofSeconds(5), Duration.ofMillis(20)));
        check.stop();

        check.afterSyncNow();
        Thread.sleep(200);

        assertThat(events).isEmpty();
    }

    @Test
    void anInterruptWhileWaitingSkipsTheCheck() throws Exception {
        AfterTaxService service = afterTax(Duration.ofSeconds(5));
        source.hang();
        SyncNowCheck check = h.own(new SyncNowCheck(service, h.privateExpenses, recording(service), Duration.ofSeconds(20), Duration.ofMillis(20)));
        service.start(AfterTaxService.Trigger.USER);

        check.afterSyncNow();
        Thread.sleep(100);
        check.stop(); // shutdownNow interrupts the waiting thread
        Thread.sleep(300);

        assertThat(events).isEmpty();
    }

    // ----- once per episode, with the real notifier

    @Test
    void aCheckAfterSyncNowAndTheDailyCheckOnTheSameStreakSendOneMessage() throws Exception {
        try (FakeNtfy ntfy = new FakeNtfy()) {
            Clock clock = Clock.fixed(NOW, ZoneId.of("Europe/Amsterdam"));
            NotificationService notifications = new NotificationService(h.jdbc, new NtfyClient(new NtfyToken(h.dataFolder), ntfy.url(), "", Duration.ofSeconds(5)),
                    clock, h.manager);
            DataProblemNotifierTest.FakeFacts facts = new DataProblemNotifierTest.FakeFacts();
            facts.afterTax = List.of(new DataProblemNotifier.Attempt(Instant.parse("2026-11-26T04:30:00Z"), false),
                    new DataProblemNotifier.Attempt(Instant.parse("2026-11-25T04:30:00Z"), false));
            facts.consents = List.of(new DataProblemNotifier.ConsentFact(7, LocalDate.parse("2026-12-01"), 5, List.of("Everyday current account")));
            DataProblemNotifier notifier = new DataProblemNotifier(notifications, facts, clock);
            SyncNowCheck check = h.own(new SyncNowCheck(afterTax(Duration.ofSeconds(1)), h.privateExpenses, notifier, Duration.ofSeconds(5), Duration.ofMillis(20)));

            check.afterSyncNow();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (ntfy.requests().size() < 2 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            notifier.check(); // the daily run, same streak, same consent

            assertThat(ntfy.requests()).as("one source-failed and one consent-ending message, never repeated").hasSize(2);
            check.stop();
        }
    }

    @Test
    void withoutAChannelItSendsNothing() throws Exception {
        try (FakeNtfy ntfy = new FakeNtfy()) {
            Clock clock = Clock.fixed(NOW, ZoneId.of("Europe/Amsterdam"));
            NotificationService notifications = new NotificationService(h.jdbc, new NtfyClient(new NtfyToken(h.dataFolder), "", "", Duration.ofSeconds(5)),
                    clock, h.manager);
            DataProblemNotifierTest.FakeFacts facts = new DataProblemNotifierTest.FakeFacts();
            facts.consents = List.of(new DataProblemNotifier.ConsentFact(7, LocalDate.parse("2026-12-01"), 5, List.of("Everyday current account")));
            SyncNowCheck check = h.own(new SyncNowCheck(afterTax(Duration.ofSeconds(1)), h.privateExpenses, new DataProblemNotifier(notifications, facts, clock),
                    Duration.ofSeconds(5), Duration.ofMillis(20)));

            check.afterSyncNow();
            Thread.sleep(300);

            assertThat(ntfy.requests()).isEmpty();
            check.stop();
        }
    }

    // ----- the fixed-cost and goal check (issue #460)

    private FixedCostGoalNotifier recordingFixedCostGoal() {
        return new FixedCostGoalNotifier(null, null) {
            @Override
            public void check() {
                events.add("fixed-cost and goal check");
            }
        };
    }

    private DataProblemNotifier recordingDataProblems() {
        return new DataProblemNotifier(null, null, Clock.systemUTC()) {
            @Override
            public void check() {
                events.add("data-problem check");
            }
        };
    }

    @Test
    void theFixedCostAndGoalCheckRunsOnceAfterTheDataProblemCheckOnTheBackgroundThread() throws Exception {
        AfterTaxService service = afterTax(Duration.ofSeconds(1));
        source.hang();
        FixedCostGoalNotifier fixedCostGoal = new FixedCostGoalNotifier(null, null) {
            @Override
            public void check() {
                events.add("fixed-cost and goal check on " + Thread.currentThread().getName() + ", after-tax idle: " + service.idle());
            }
        };
        SyncNowCheck check = h.own(new SyncNowCheck(service, h.privateExpenses, recordingDataProblems(), fixedCostGoal, Duration.ofSeconds(20),
                Duration.ofMillis(20)));
        service.start(AfterTaxService.Trigger.USER);

        long started = System.nanoTime();
        check.afterSyncNow();
        assertThat(Duration.ofNanos(System.nanoTime() - started)).as("the caller is not held up by the hanging source").isLessThan(Duration.ofMillis(500));
        assertThat(events).isEmpty();

        awaitEvents(2);
        Thread.sleep(200);
        assertThat(events).containsExactly("data-problem check", "fixed-cost and goal check on sync-now-check, after-tax idle: true");
        check.stop();
    }

    @Test
    void aDataProblemCheckThatThrowsDoesNotStopTheFixedCostAndGoalCheck() throws Exception {
        DataProblemNotifier throwing = new DataProblemNotifier(null, null, Clock.systemUTC()) {
            @Override
            public void check() {
                events.add("data-problem check");
                throw new IllegalStateException("Everyday current account NL51XMPL0000000001");
            }
        };
        SyncNowCheck check = h.own(new SyncNowCheck(afterTax(Duration.ofSeconds(1)), h.privateExpenses, throwing, recordingFixedCostGoal(),
                Duration.ofSeconds(5), Duration.ofMillis(20)));

        check.afterSyncNow();
        awaitEvents(2);

        assertThat(events).containsExactly("data-problem check", "fixed-cost and goal check");
        check.stop();
    }

    @Test
    void aFixedCostAndGoalCheckThatThrowsNeverReachesTheCallerLogsOnlyTheClassAndALaterCallChecksAgain() throws Exception {
        FixedCostGoalNotifier throwing = new FixedCostGoalNotifier(null, null) {
            @Override
            public void check() {
                events.add("fixed-cost and goal check");
                throw new IllegalStateException("Holiday goal NL24XMPL0000000002");
            }
        };
        SyncNowCheck check = h.own(new SyncNowCheck(afterTax(Duration.ofSeconds(1)), h.privateExpenses, recordingDataProblems(), throwing,
                Duration.ofSeconds(5), Duration.ofMillis(20)));

        LogCapture logs = LogCapture.open();
        try (logs) {
            check.afterSyncNow();
            awaitEvents(2);
            waitUntilNotPending(check);
            check.afterSyncNow();
            awaitEvents(4);

            assertThat(events).containsExactly("data-problem check", "fixed-cost and goal check", "data-problem check", "fixed-cost and goal check");
            assertThat(logs.list).extracting(ILoggingEvent::getFormattedMessage)
                    .noneMatch(message -> message.contains("NL24") || message.contains("Holiday"))
                    .anyMatch(message -> message.contains("fixed-cost and goal check") && message.contains("IllegalStateException"));
        }
        check.stop();
    }

    @Test
    void anInterruptWhileWaitingSkipsBothChecks() throws Exception {
        AfterTaxService service = afterTax(Duration.ofSeconds(5));
        source.hang();
        SyncNowCheck check = h.own(new SyncNowCheck(service, h.privateExpenses, recordingDataProblems(), recordingFixedCostGoal(), Duration.ofSeconds(20),
                Duration.ofMillis(20)));
        service.start(AfterTaxService.Trigger.USER);

        check.afterSyncNow();
        Thread.sleep(100);
        check.stop();
        Thread.sleep(300);

        assertThat(events).isEmpty();
    }

    @Test
    void twoCallsWhileOneCheckIsWaitingRunEachCheckOnce() throws Exception {
        AfterTaxService service = afterTax(Duration.ofSeconds(1));
        source.hang();
        SyncNowCheck check = h.own(new SyncNowCheck(service, h.privateExpenses, recordingDataProblems(), recordingFixedCostGoal(), Duration.ofSeconds(20),
                Duration.ofMillis(20)));
        service.start(AfterTaxService.Trigger.USER);

        check.afterSyncNow();
        check.afterSyncNow();
        awaitEvents(2);
        Thread.sleep(300);

        assertThat(events).containsExactly("data-problem check", "fixed-cost and goal check");
        check.stop();
    }

    @Test
    void withoutAFixedCostAndGoalNotifierOnlyTheDataProblemCheckRuns() throws Exception {
        SyncNowCheck check = h.own(new SyncNowCheck(afterTax(Duration.ofSeconds(1)), h.privateExpenses, recordingDataProblems(), Duration.ofSeconds(5),
                Duration.ofMillis(20)));

        check.afterSyncNow();
        awaitEvents(1);
        Thread.sleep(200);

        assertThat(events).containsExactly("data-problem check");
        check.stop();
    }

    @Test
    void aFixedCostAndGoalCheckAfterSyncNowAndTheDailyCheckSendEachEventOnce() throws Exception {
        try (FakeNtfy ntfy = new FakeNtfy()) {
            Clock clock = Clock.fixed(NOW, ZoneId.of("Europe/Amsterdam"));
            NotificationService notifications = new NotificationService(h.jdbc, new NtfyClient(new NtfyToken(h.dataFolder), ntfy.url(), "", Duration.ofSeconds(5)),
                    clock, h.manager);
            FixedCostGoalNotifierTest.FakeFacts facts = new FixedCostGoalNotifierTest.FakeFacts();
            facts.prices = List.of(new FixedCostGoalNotifier.PriceChange(3, 77, "Example Gym", null, Money.eur(123456), Money.eur(1000)));
            facts.missing = List.of(new FixedCostGoalNotifier.MissingCharge(4, YearMonth.of(2026, 11), "Example Telecom", null, LocalDate.parse("2026-11-05"),
                    Money.eur(1000)));
            facts.goals = List.of(new FixedCostGoalNotifier.Goal(5, "Holiday goal", "Example Bank savings", FixedCostGoalNotifier.GoalState.UNDER_WATER, Money.eur(5000)));
            FixedCostGoalNotifier notifier = new FixedCostGoalNotifier(notifications, facts);
            SyncNowCheck check = h.own(new SyncNowCheck(afterTax(Duration.ofSeconds(1)), h.privateExpenses, recordingDataProblems(), notifier,
                    Duration.ofSeconds(5), Duration.ofMillis(20)));

            check.afterSyncNow();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (ntfy.requests().size() < 3 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            notifier.check(); // the daily run, same events

            assertThat(ntfy.requests()).as("a price change, a missing charge and a goal under water, never repeated").hasSize(3);
            check.stop();
        }
    }

    @Test
    void withoutAChannelAFixedCostAndGoalCheckAfterSyncNowSendsNothing() throws Exception {
        try (FakeNtfy ntfy = new FakeNtfy()) {
            Clock clock = Clock.fixed(NOW, ZoneId.of("Europe/Amsterdam"));
            NotificationService notifications = new NotificationService(h.jdbc, new NtfyClient(new NtfyToken(h.dataFolder), "", "", Duration.ofSeconds(5)),
                    clock, h.manager);
            FixedCostGoalNotifierTest.FakeFacts facts = new FixedCostGoalNotifierTest.FakeFacts();
            facts.prices = List.of(new FixedCostGoalNotifier.PriceChange(3, 77, "Example Gym", null, Money.eur(123456), Money.eur(1000)));
            SyncNowCheck check = h.own(new SyncNowCheck(afterTax(Duration.ofSeconds(1)), h.privateExpenses, recordingDataProblems(),
                    new FixedCostGoalNotifier(notifications, facts), Duration.ofSeconds(5), Duration.ofMillis(20)));

            check.afterSyncNow();
            awaitEvents(1);
            Thread.sleep(300);

            assertThat(ntfy.requests()).isEmpty();
            check.stop();
        }
    }

    @Test
    void itRecordsBusinessAvailableAfterTheFetchesAndBeforeTheCheckAndARecordThatThrowsStopsNothing() throws Exception {
        AfterTaxService service = afterTax(Duration.ofSeconds(1));
        SyncNowCheck check = h.own(new SyncNowCheck(service, h.privateExpenses, recording(service), Duration.ofSeconds(20), Duration.ofMillis(20)));
        check.setHistory(new BusinessAvailableHistory(null, null, null, null) {
            @Override
            public boolean record() {
                events.add("record");
                throw new IllegalStateException("Everyday NL51XMPL0000000001 EUR 12.34");
            }
        });

        check.afterSyncNow();
        awaitEvents(2);

        assertThat(events).containsExactly("record", "check, after-tax idle: true, private expenses idle: true");
        check.stop();
    }

    // ----- the money-warning check (issue #485) and the check after a link's first sync (issue #486)

    private MoneyWarningNotifier recordingMoneyWarnings() {
        return new MoneyWarningNotifier(null, null) {
            @Override
            public void check() {
                events.add("money-warning check");
            }
        };
    }

    @Test
    void theMoneyWarningCheckRunsBetweenTheDataProblemAndTheFixedCostAndGoalCheck() throws Exception {
        SyncNowCheck check = h.own(new SyncNowCheck(afterTax(Duration.ofSeconds(1)), h.privateExpenses, recordingDataProblems(), recordingMoneyWarnings(),
                recordingFixedCostGoal(), Duration.ofSeconds(5), Duration.ofMillis(20)));

        check.afterSyncNow();
        awaitEvents(3);

        assertThat(events).containsExactly("data-problem check", "money-warning check", "fixed-cost and goal check");
        check.stop();
    }

    @Test
    void aMoneyWarningCheckThatThrowsStopsNeitherTheOtherChecksNorTheNextCallAndLogsOnlyTheClass() throws Exception {
        MoneyWarningNotifier throwing = new MoneyWarningNotifier(null, null) {
            @Override
            public void check() {
                events.add("money-warning check");
                throw new IllegalStateException("Going out Corner Grocery NL51XMPL0000000001 1,234.56");
            }
        };
        SyncNowCheck check = h.own(new SyncNowCheck(afterTax(Duration.ofSeconds(1)), h.privateExpenses, recordingDataProblems(), throwing,
                recordingFixedCostGoal(), Duration.ofSeconds(5), Duration.ofMillis(20)));

        LogCapture logs = LogCapture.open();
        try (logs) {
            check.afterSyncNow();
            awaitEvents(3);
            waitUntilNotPending(check);
            check.afterSyncNow();
            awaitEvents(6);

            assertThat(events).containsExactly("data-problem check", "money-warning check", "fixed-cost and goal check", "data-problem check",
                    "money-warning check", "fixed-cost and goal check");
            assertThat(logs.list).extracting(ILoggingEvent::getFormattedMessage)
                    .noneMatch(message -> message.contains("NL51") || message.contains("Corner") || message.contains("1,234"))
                    .anyMatch(message -> message.contains("money-warning check after Sync now") && message.contains("IllegalStateException"));
        }
        check.stop();
    }

    @Test
    void aMoneyWarningAfterSyncNowAndTheDailyCheckSendTheEventOnce() throws Exception {
        try (FakeNtfy ntfy = new FakeNtfy()) {
            Clock clock = Clock.fixed(NOW, ZoneId.of("Europe/Amsterdam"));
            NotificationService notifications = new NotificationService(h.jdbc, new NtfyClient(new NtfyToken(h.dataFolder), ntfy.url(), "", Duration.ofSeconds(5)),
                    clock, h.manager);
            MoneyWarningNotifierTest.FakeFacts facts = new MoneyWarningNotifierTest.FakeFacts();
            facts.budgets = List.of(new MoneyWarningNotifier.PassedBudget(7, "Going out", Money.eur(1234), false));
            MoneyWarningNotifier notifier = new MoneyWarningNotifier(notifications, facts);
            SyncNowCheck check = h.own(new SyncNowCheck(afterTax(Duration.ofSeconds(1)), h.privateExpenses, recordingDataProblems(), notifier, null,
                    Duration.ofSeconds(5), Duration.ofMillis(20)));

            check.afterSyncNow();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (ntfy.requests().isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            waitUntilNotPending(check);
            check.afterSyncNow(); // a second Sync now, same episode
            waitUntilNotPending(check);
            notifier.check(); // the daily run, same event

            assertThat(ntfy.requests()).as("one budget passed its limit: one message, never repeated").hasSize(1);
            check.stop();
        }
    }

    @Test
    void afterALinksFirstSyncOnlyTheDataProblemCheckRuns() throws Exception {
        SyncNowCheck check = h.own(new SyncNowCheck(afterTax(Duration.ofSeconds(1)), h.privateExpenses, recordingDataProblems(), recordingMoneyWarnings(),
                recordingFixedCostGoal(), Duration.ofSeconds(5), Duration.ofMillis(20)));

        check.afterLinkSync();
        awaitEvents(1);
        waitUntilNotPending(check);
        Thread.sleep(200);

        assertThat(events).containsExactly("data-problem check");
        check.stop();
    }

    @Test
    void aLinkCheckAfterAPendingSyncNowCheckQueuesNothingAndASyncNowAfterALinkCheckStillRunsEverything() throws Exception {
        AfterTaxService service = afterTax(Duration.ofSeconds(1));
        source.hang();
        SyncNowCheck check = h.own(new SyncNowCheck(service, h.privateExpenses, recordingDataProblems(), recordingMoneyWarnings(), recordingFixedCostGoal(),
                Duration.ofSeconds(20), Duration.ofMillis(20)));
        service.start(AfterTaxService.Trigger.USER);

        check.afterSyncNow();
        check.afterLinkSync(); // covered by the pending Sync now check
        awaitEvents(3);
        Thread.sleep(300);
        assertThat(events).containsExactly("data-problem check", "money-warning check", "fixed-cost and goal check");

        events.clear();
        source.hang();
        service.start(AfterTaxService.Trigger.USER);
        check.afterLinkSync();
        check.afterSyncNow(); // the link check is waiting, but only checks the data problems: this one is queued as well
        awaitEvents(4);
        Thread.sleep(300);
        assertThat(events).containsExactlyInAnyOrder("data-problem check", "data-problem check", "money-warning check", "fixed-cost and goal check");
        check.stop();
    }

    // ----- the business-fixed-costs source (issue #491)

    @Test
    void theCheckAlsoWaitsForTheBusinessFixedCostsFetch() throws Exception {
        java.nio.file.Files.createDirectories(h.folder.resolve("secrets"));
        java.nio.file.Files.writeString(h.folder.resolve("secrets").resolve("business-fixed-costs-token"), "fictional-token-0123456789");
        try (FakeBusinessFixedCostsSource business = new FakeBusinessFixedCostsSource()) {
            business.hang();
            BusinessFixedCostsService service = h.own(new BusinessFixedCostsService(
                    new finances.outbound.BusinessFixedCostsClient(new finances.outbound.BusinessFixedCostsToken(h.dataFolder), business.url(), Duration.ofSeconds(1)),
                    new BusinessFixedCostsStore(h.jdbc), Freshness.Limits.defaults(), h.clock, h.manager));
            DataProblemNotifier notifier = new DataProblemNotifier(null, null, Clock.systemUTC()) {
                @Override
                public void check() {
                    events.add("check, business fixed costs idle: " + service.idle());
                }
            };
            SyncNowCheck check = h.own(new SyncNowCheck(afterTax(Duration.ofSeconds(1)), h.privateExpenses, service, notifier, null, null, Duration.ofSeconds(20),
                    Duration.ofMillis(20)));
            service.start(BusinessFixedCostsService.Trigger.USER);

            check.afterSyncNow();
            assertThat(events).isEmpty();
            awaitEvents(1);

            assertThat(events).containsExactly("check, business fixed costs idle: true");
            check.stop();
        }
    }
}
