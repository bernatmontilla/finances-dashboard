package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import finances.accounts.FixedCostCatchUp;
import finances.money.Freshness;
import finances.outbound.AfterTaxClient;
import finances.outbound.AfterTaxToken;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/**
 * The daily run catches up the fixed costs even when the bank sync stored nothing (issue #378), before the checks, and nothing in it can
 * break the run. Fictional data only.
 */
class SyncSchedulerFixedCostsTest {

    @TempDir
    Path folder;

    BankHarness h;
    FakeAfterTaxSource source;
    BankSyncService bank;
    FixedCostCatchUp catchUp;
    List<String> events = Collections.synchronizedList(new ArrayList<>());

    @BeforeEach
    void open() throws Exception {
        h = new BankHarness(folder.resolve("data"), false);
        source = new FakeAfterTaxSource();
        bank = mock(BankSyncService.class);
        catchUp = mock(FixedCostCatchUp.class);
    }

    @AfterEach
    void close() throws Exception {
        source.close();
        h.close();
    }

    private AfterTaxService afterTax() {
        return h.own(new AfterTaxService(new AfterTaxClient(new AfterTaxToken(h.dataFolder), source.url(), Duration.ofSeconds(1)), new AfterTaxStore(h.jdbc),
                Freshness.Limits.defaults(), h.clock, h.manager));
    }

    private FixedCostGoalNotifier goalCheck() {
        return new FixedCostGoalNotifier(null, null) {
            @Override
            public void check() {
                events.add("goals");
            }
        };
    }

    private SyncScheduler scheduler(FixedCostCatchUp fixedCosts, FixedCostGoalNotifier goals) {
        return scheduler(fixedCosts, goals, true);
    }

    private SyncScheduler scheduler(FixedCostCatchUp fixedCosts, FixedCostGoalNotifier goals, boolean enabled) {
        return h.own(new SyncScheduler(bank, afterTax(), h.privateExpenses, null, null, goals, fixedCosts, h.clock, enabled, "04:30", Duration.ofSeconds(5),
                Duration.ofMillis(20)));
    }

    private void syncEnds(SyncSummary summary) {
        when(bank.syncAll(any(), anyMap())).thenReturn(summary);
    }

    @Test
    void withNothingConfiguredTheRunStillCatchesUpTheFixedCosts() {
        syncEnds(SyncSummary.notConfigured());

        scheduler(catchUp, null).runOnce();

        verify(catchUp, times(1)).afterChange();
    }

    @Test
    void aSyncThatSyncedNoAccountABusySyncAndAThrowingSyncAllCatchUp() {
        syncEnds(new SyncSummary(SyncSummary.State.DONE, 0, 1));
        scheduler(catchUp, null).runOnce();
        verify(catchUp, times(1)).afterChange();

        syncEnds(SyncSummary.busy());
        scheduler(catchUp, null).runOnce();
        verify(catchUp, times(2)).afterChange();

        when(bank.syncAll(any(), anyMap())).thenThrow(new IllegalStateException("Example Energy NL51XMPL0000000001"));
        scheduler(catchUp, null).runOnce();
        verify(catchUp, times(3)).afterChange();
    }

    @Test
    void aSyncThatStoredAccountsAlreadyDidBothStepsSoTheRunDoesNotRepeatThem() {
        syncEnds(new SyncSummary(SyncSummary.State.DONE, 2, 0));

        scheduler(catchUp, null).runOnce();

        verify(catchUp, never()).afterChange();
    }

    @Test
    void theCatchUpComesBeforeTheFixedCostAndGoalCheck() {
        syncEnds(SyncSummary.notConfigured());
        doAnswer(call -> events.add("catch-up")).when(catchUp).afterChange();

        scheduler(catchUp, goalCheck()).runOnce();

        assertThat(events).containsExactly("catch-up", "goals");
    }

    @Test
    void aCatchUpThatThrowsStillLetsTheChecksRunQueuesTheNextRunAndLogsOnlyTheClass() {
        syncEnds(SyncSummary.notConfigured());
        doThrow(new IllegalStateException("NL51XMPL0000000001 12.34 Example Energy")).when(catchUp).afterChange();
        Logger logger = (Logger) LoggerFactory.getLogger(SyncScheduler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        SyncScheduler scheduler = scheduler(catchUp, goalCheck());
        scheduler.start();
        try {
            assertThat(scheduler.queuedRuns()).isEqualTo(1);

            scheduler.runOnce();

            assertThat(events).containsExactly("goals");
            assertThat(scheduler.queuedRuns()).as("the next run was queued").isEqualTo(2);
            assertThat(appender.list).filteredOn(e -> e.getLevel() == Level.WARN).singleElement()
                    .satisfies(e -> assertThat(e.getFormattedMessage()).isEqualTo("The daily fixed-cost catch-up failed (IllegalStateException)."));
        } finally {
            scheduler.stop();
            logger.detachAppender(appender);
        }
    }

    @Test
    void withoutACatchUpTheRunBehavesAsBefore() {
        syncEnds(SyncSummary.notConfigured());

        scheduler(null, goalCheck()).runOnce();

        assertThat(events).containsExactly("goals");
    }

    @Test
    void withTheSyncSwitchedOffTheRunStillCatchesUpTheFixedCostsAndDoesNothingElse() {
        SyncScheduler off = scheduler(catchUp, goalCheck(), false);

        off.runOnce();

        verify(catchUp, times(1)).afterChange();
        verify(bank, never()).syncAll(any(), anyMap());
        assertThat(events).as("no fixed-cost and goal check either").isEmpty();
        assertThat(h.jdbc.sql("select count(*) from after_tax_fetch").query(Integer.class).single()).as("no source was asked").isZero();
    }

    @Test
    void withTheSyncSwitchedOffTheDailyThreadStartsAndEveryRunQueuesTheNextOne() throws Exception {
        SyncScheduler off = scheduler(catchUp, null, false);
        off.start();
        try {
            assertThat(off.queuedRuns()).as("a run is queued although the sync is off").isEqualTo(1);

            off.runOnce();

            assertThat(off.queuedRuns()).isEqualTo(2);
        } finally {
            assertThat(off.stopAndAwait(Duration.ofSeconds(5))).isTrue();
        }
    }

    @Test
    void withTheSyncSwitchedOffAndNoCatchUpNothingStarts() {
        SyncScheduler off = scheduler(null, null, false);

        off.start();

        assertThat(off.queuedRuns()).isZero();
    }

    @Test
    void aCatchUpThatThrowsWithTheSyncSwitchedOffStillQueuesTheNextRun() {
        doThrow(new IllegalStateException("Example Energy 12.34")).when(catchUp).afterChange();
        SyncScheduler off = scheduler(catchUp, null, false);
        off.start();
        try {
            off.runOnce();

            assertThat(off.queuedRuns()).isEqualTo(2);
        } finally {
            off.stop();
        }
    }
}
