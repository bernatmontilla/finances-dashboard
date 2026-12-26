package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.Freshness;
import finances.settings.AutomationSettings;
import finances.outbound.AfterTaxClient;
import finances.outbound.AfterTaxToken;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The daily run and the data-problem check (issue #319): the run starts both fetches and the bank sync, waits (bounded) until the fetches have
 * ended, then checks; and nothing in the wait or the check can break the run. Fictional data only.
 */
class SyncSchedulerDataProblemsTest {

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

    @Test
    void aTimeSetInSettingsPlansTheNextRunAgainAndAnUnreadableOneFallsBackToTheConfiguration() {
        AutomationSettings settings = new AutomationSettings(h.jdbc, h.clock);
        SyncScheduler scheduler = h.own(new SyncScheduler(h.sync, afterTax(Duration.ofSeconds(1)), h.privateExpenses, null, h.clock, true, "04:30",
                Duration.ofSeconds(1), Duration.ofMillis(20)));
        scheduler.setSettings(settings);
        scheduler.reschedule();
        assertThat(scheduler.queuedRuns()).as("nothing is planned before the application is up").isZero();

        scheduler.start();
        assertThat(scheduler.untilQueued()).isCloseTo(SyncScheduler.untilNext(h.clock, LocalTime.of(4, 30)), Duration.ofSeconds(30));
        settings.setSyncTime(LocalTime.of(16, 45));
        scheduler.reschedule();
        assertThat(scheduler.untilQueued()).isCloseTo(SyncScheduler.untilNext(h.clock, LocalTime.of(16, 45)), Duration.ofSeconds(30));
        assertThat(events).as("planning again runs nothing").isEmpty();

        h.jdbc.sql("update automation_settings set sync_time = '29:00'").update();
        assertThat(scheduler.time()).isEqualTo(LocalTime.of(4, 30));
        settings.setSyncTime(null);
        assertThat(scheduler.time()).isEqualTo(LocalTime.of(4, 30));
    }

    @Test
    void theCheckComesAfterTheBankSyncAndAfterBothFetchesHaveEnded() {
        AfterTaxService service = afterTax(Duration.ofSeconds(1));
        source.hang();
        SyncScheduler scheduler = h.own(new SyncScheduler(h.sync, service, h.privateExpenses, recording(service), h.clock, true, "04:30",
                Duration.ofSeconds(20), Duration.ofMillis(20)));

        long started = System.nanoTime();
        scheduler.runOnce();
        Duration took = Duration.ofNanos(System.nanoTime() - started);

        assertThat(events).containsExactly("check, after-tax idle: true, private expenses idle: true");
        assertThat(took).as("it waited for the hanging source to time out").isGreaterThanOrEqualTo(Duration.ofMillis(800));
        assertThat(service.recentFetches(5)).singleElement().satisfies(row -> assertThat(row.ok()).isFalse());
    }

    @Test
    void aFetchThatIsStillRunningWhenTheWaitIsOverIsJudgedTheNextDay() {
        AfterTaxService service = afterTax(Duration.ofSeconds(5));
        source.hang();
        SyncScheduler scheduler = h.own(new SyncScheduler(h.sync, service, h.privateExpenses, recording(service), h.clock, true, "04:30",
                Duration.ofMillis(200), Duration.ofMillis(20)));

        scheduler.runOnce();

        assertThat(events).containsExactly("check, after-tax idle: false, private expenses idle: true");
    }

    @Test
    void whatComesLastRunsAfterTheChecksAlsoWithTheFetchingOffAndAlsoAfterAFailure() {
        AfterTaxService service = afterTax(Duration.ofSeconds(1));
        for (boolean enabled : new boolean[] {true, false}) {
            events.clear();
            SyncScheduler scheduler = h.own(new SyncScheduler(h.sync, service, h.privateExpenses, recording(service), h.clock, enabled, "04:30", Duration.ofSeconds(5),
                    Duration.ofMillis(20)));
            scheduler.setLast(List.of(() -> {
                events.add("first");
                throw new IllegalStateException("a failure of one");
            }, () -> events.add("last")));

            scheduler.runOnce();

            assertThat(events).as("fetching " + enabled).endsWith("first", "last");

            Thread.currentThread().interrupt();
            scheduler.runOnce();
            assertThat(Thread.interrupted()).isTrue();
            assertThat(events).as("not while the application stops").filteredOn("last"::equals).hasSize(1);
        }
    }

    @Test
    void aCheckThatThrowsNeverBreaksTheRun() {
        AfterTaxService service = afterTax(Duration.ofSeconds(1));
        DataProblemNotifier exploding = new DataProblemNotifier(null, null, Clock.systemUTC()) {
            @Override
            public void check() {
                events.add("check");
                throw new IllegalStateException("Everyday current account NL51XMPL0000000001");
            }
        };
        SyncScheduler scheduler = h.own(new SyncScheduler(h.sync, service, h.privateExpenses, exploding, h.clock, true, "04:30", Duration.ofSeconds(5),
                Duration.ofMillis(20)));

        scheduler.runOnce();

        assertThat(events).containsExactly("check");
    }

    private SyncScheduler started(BankSyncService bank, AfterTaxService service, DataProblemNotifier notifier) {
        SyncScheduler scheduler = h.own(new SyncScheduler(bank, service, h.privateExpenses, notifier, h.clock, true, "04:30", Duration.ofSeconds(5),
                Duration.ofMillis(20)));
        scheduler.start();
        return scheduler;
    }

    @Test
    void everyRunQueuesTheNextOneWhateverWentWrongInTheCheck() {
        AfterTaxService service = afterTax(Duration.ofSeconds(1));
        DataProblemNotifier exploding = new DataProblemNotifier(null, null, Clock.systemUTC()) {
            @Override
            public void check() {
                throw new IllegalStateException("x");
            }
        };
        SyncScheduler scheduler = started(h.sync, service, exploding);
        try {
            assertThat(scheduler.queuedRuns()).isEqualTo(1);

            scheduler.runOnce();

            assertThat(scheduler.queuedRuns()).as("the next run was queued after a check that threw").isEqualTo(2);
        } finally {
            scheduler.stop();
        }
    }

    @Test
    void everyRunQueuesTheNextOneEvenWhenTheBankSyncThrowsAnError() throws Exception {
        AfterTaxService service = afterTax(Duration.ofSeconds(1));
        BankSyncService failing = new BankSyncService(new finances.outbound.EnableBankingClient(new finances.outbound.ApplicationCredentials(h.dataFolder),
                h.clock, h.bank.baseUrl(), 10), h.store, h.sessions, h.accounts, h.transactions, h.fixedCosts, h.proposals,
                new finances.accounts.CleaningService(h.jdbc, h.manager), h.transfers, h.categories, h.clock, h.manager, h.incomeProposals, 7) {
            @Override
            public SyncSummary syncAll(SyncTrigger trigger, java.util.Map<String, String> userHeaders) {
                throw new NoClassDefFoundError("fictional");
            }
        };
        SyncScheduler scheduler = started(failing, service, recording(service));
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(scheduler::runOnce).isInstanceOf(NoClassDefFoundError.class);

            assertThat(scheduler.queuedRuns()).as("the daily chain does not die with the error").isEqualTo(2);
        } finally {
            scheduler.stop();
        }
    }

    // ----- the money-warning check (issue #320)

    private MoneyWarningNotifier moneyCheck(boolean throwing) {
        return new MoneyWarningNotifier(null, null) {
            @Override
            public void check() {
                events.add("money");
                if (throwing) {
                    throw new IllegalStateException("Everyday current account NL51XMPL0000000001");
                }
            }
        };
    }

    private DataProblemNotifier dataCheck(boolean throwing) {
        return new DataProblemNotifier(null, null, Clock.systemUTC()) {
            @Override
            public void check() {
                events.add("data");
                if (throwing) {
                    throw new IllegalStateException("x");
                }
            }
        };
    }

    @Test
    void theMoneyCheckRunsAfterTheDataProblemCheck() {
        AfterTaxService service = afterTax(Duration.ofSeconds(1));
        SyncScheduler scheduler = h.own(new SyncScheduler(h.sync, service, h.privateExpenses, dataCheck(false), moneyCheck(false), h.clock, true, "04:30",
                Duration.ofSeconds(5), Duration.ofMillis(20)));

        scheduler.runOnce();

        assertThat(events).containsExactly("data", "money");
    }

    @Test
    void aMoneyCheckThatThrowsStillQueuesTheNextRunAndTheDataProblemCheckStillRan() {
        AfterTaxService service = afterTax(Duration.ofSeconds(1));
        SyncScheduler scheduler = h.own(new SyncScheduler(h.sync, service, h.privateExpenses, dataCheck(false), moneyCheck(true), h.clock, true, "04:30",
                Duration.ofSeconds(5), Duration.ofMillis(20)));
        scheduler.start();
        try {
            assertThat(scheduler.queuedRuns()).isEqualTo(1);

            scheduler.runOnce();

            assertThat(events).containsExactly("data", "money");
            assertThat(scheduler.queuedRuns()).as("the next run was queued after a money check that threw").isEqualTo(2);
        } finally {
            scheduler.stop();
        }
    }

    @Test
    void aDataProblemCheckThatThrowsDoesNotStopTheMoneyCheck() {
        AfterTaxService service = afterTax(Duration.ofSeconds(1));
        SyncScheduler scheduler = h.own(new SyncScheduler(h.sync, service, h.privateExpenses, dataCheck(true), moneyCheck(false), h.clock, true, "04:30",
                Duration.ofSeconds(5), Duration.ofMillis(20)));

        scheduler.runOnce();

        assertThat(events).containsExactly("data", "money");
    }

    // ----- the fixed-cost and goal check (issue #321)

    private FixedCostGoalNotifier goalCheck(boolean throwing) {
        return new FixedCostGoalNotifier(null, null) {
            @Override
            public void check() {
                events.add("goals");
                if (throwing) {
                    throw new IllegalStateException("Example Gym NL51XMPL0000000001");
                }
            }
        };
    }

    @Test
    void theFixedCostAndGoalCheckRunsLastAndAThrowingOneStillQueuesTheNextRun() {
        AfterTaxService service = afterTax(Duration.ofSeconds(1));
        SyncScheduler scheduler = h.own(new SyncScheduler(h.sync, service, h.privateExpenses, dataCheck(false), moneyCheck(false), goalCheck(true), h.clock, true,
                "04:30", Duration.ofSeconds(5), Duration.ofMillis(20)));
        scheduler.start();
        try {
            scheduler.runOnce();

            assertThat(events).containsExactly("data", "money", "goals");
            assertThat(scheduler.queuedRuns()).isEqualTo(2);
        } finally {
            scheduler.stop();
        }
    }

    @Test
    void aMoneyCheckThatThrowsDoesNotStopTheFixedCostAndGoalCheck() {
        AfterTaxService service = afterTax(Duration.ofSeconds(1));
        SyncScheduler scheduler = h.own(new SyncScheduler(h.sync, service, h.privateExpenses, dataCheck(false), moneyCheck(true), goalCheck(false), h.clock, true,
                "04:30", Duration.ofSeconds(5), Duration.ofMillis(20)));

        scheduler.runOnce();

        assertThat(events).containsExactly("data", "money", "goals");
    }

    @Test
    void aSchedulerWithoutANotifierChecksNothingAndDoesNotWait() {
        AfterTaxService service = afterTax(Duration.ofSeconds(3));
        source.hang();
        SyncScheduler scheduler = h.own(new SyncScheduler(h.sync, service, h.privateExpenses, h.clock, true, "04:30"));

        long started = System.nanoTime();
        scheduler.runOnce();

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofMillis(2000));
        assertThat(events).isEmpty();
    }

    /** A history whose record only notes that it ran (and fails when asked to, with a message that must never reach a log). */
    private BusinessAvailableHistory history(boolean failing) {
        return new BusinessAvailableHistory(null, null, null, null) {
            @Override
            public boolean record() {
                events.add("record");
                if (failing) {
                    throw new IllegalStateException("Everyday NL51XMPL0000000001 EUR 12.34");
                }
                return true;
            }
        };
    }

    @Test
    void theDailyRunRecordsBusinessAvailableAfterTheFetchesAndBeforeTheChecksAndARecordThatThrowsStopsNothing() {
        AfterTaxService service = afterTax(Duration.ofSeconds(1));
        source.hang();
        SyncScheduler scheduler = h.own(new SyncScheduler(h.sync, service, h.privateExpenses, recording(service), h.clock, true, "04:30",
                Duration.ofSeconds(20), Duration.ofMillis(20)));
        scheduler.setHistory(history(true));

        scheduler.runOnce();

        assertThat(events).containsExactly("record", "check, after-tax idle: true, private expenses idle: true");
    }

    @Test
    void startUpRecordsOnlyWhenTheDailyRunIsOn() {
        AfterTaxService service = afterTax(Duration.ofSeconds(1));
        SyncScheduler on = h.own(new SyncScheduler(h.sync, service, h.privateExpenses, h.clock, true, "04:30"));
        on.setHistory(history(true));
        on.start();
        assertThat(events).as("a record that throws does not stop the start").containsExactly("record");
        assertThat(on.queuedRuns()).isEqualTo(1);

        events.clear();
        SyncScheduler off = h.own(new SyncScheduler(h.sync, service, h.privateExpenses, h.clock, false, "04:30"));
        off.setHistory(history(false));
        off.start();
        assertThat(events).isEmpty();
    }
}
