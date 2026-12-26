package finances.sync;

import finances.money.BalanceSeries;
import finances.money.Freshness;
import finances.outbound.AfterTaxClient;
import finances.outbound.AfterTaxException;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The after-tax source (issue #18, {@code docs/contracts/after-tax-source.md}): fetches it, keeps what is valid and what
 * happened, and tells the pages what is stored and how fresh it is. The rules of a valid answer are
 * {@link AfterTaxMapping}, the rules of freshness are {@code Freshness.afterTax}.
 *
 * <p>A fetch runs on its own thread with its own flag: it never shares the bank sync's lock and never waits for it, and the
 * daily run and "Sync now" only start it and go on. A start while one runs is skipped. The request is made with no database
 * transaction open; one short transaction then stores the value (when valid and not already stored) and the record of
 * the fetch. Nothing here logs more than the short outcome code (hard rule 11).
 */
@Service
public class AfterTaxService {

    private static final Logger LOG = LoggerFactory.getLogger(AfterTaxService.class);

    /** What started a fetch. */
    public enum Trigger {
        SCHEDULED("scheduled"), USER("user"), TEST("test");

        private final String code;

        Trigger(String code) {
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    /** How a test ended. */
    public enum TestResult {
        NOT_CONFIGURED, OK, FAILED, BUSY
    }

    private final AfterTaxClient client;
    private final AfterTaxStore store;
    private final Supplier<Freshness.Limits> limits;
    private final Clock clock;
    private final TransactionTemplate inTransaction;
    private final AtomicBoolean busy = new AtomicBoolean();
    /**
     * The reason code of a fetch that ended badly and could not be recorded because the database stayed busy; kept in memory
     * (a restart drops it) until a fetch record is written, so the pages do not go on saying "fetched" (issue #19).
     */
    private volatile String unrecordedFailure;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "after-tax-fetch");
        thread.setDaemon(true);
        return thread;
    });

    AfterTaxService(AfterTaxClient client, AfterTaxStore store, Supplier<Freshness.Limits> limits, Clock clock,
            PlatformTransactionManager transactionManager) {
        this.client = client;
        this.store = store;
        this.limits = limits;
        this.clock = clock;
        this.inTransaction = new TransactionTemplate(transactionManager);
    }

    @PreDestroy
    void stop() {
        ExecutorStop.shutdownAndAwait(executor, "after-tax-fetch");
    }

    /** For tests: stops the thread and waits for it to end, so that nothing writes to the data folder once it is removed (#327). */
    boolean stopAndAwait(Duration timeout) throws InterruptedException {
        executor.shutdownNow();
        return executor.awaitTermination(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    // ----- fetching

    /** Starts a fetch and returns at once. Does nothing without a configured source, and when one is already running. */
    public void start(Trigger trigger) {
        if (!client.configured() || !busy.compareAndSet(false, true)) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    run(trigger);
                } catch (RuntimeException e) {
                    LOG.warn("An after-tax fetch failed unexpectedly ({}).", e.getClass().getSimpleName());
                } finally {
                    busy.set(false);
                }
            });
        } catch (RejectedExecutionException e) {
            busy.set(false);
        }
    }

    /** One fetch the owner asked for: waits for it (the exchange has a hard cap) and says how it ended. */
    public TestResult test() {
        if (!client.configured()) {
            return TestResult.NOT_CONFIGURED;
        }
        if (!busy.compareAndSet(false, true)) {
            return TestResult.BUSY;
        }
        Future<Boolean> fetch;
        try {
            fetch = executor.submit(() -> {
                try {
                    return run(Trigger.TEST);
                } finally {
                    busy.set(false);
                }
            });
        } catch (RejectedExecutionException e) {
            busy.set(false);
            return TestResult.FAILED;
        }
        try {
            return fetch.get(client.timeout().toMillis() + 5_000, TimeUnit.MILLISECONDS) ? TestResult.OK : TestResult.FAILED;
        } catch (TimeoutException e) {
            return TestResult.BUSY; // still running (it may be waiting for the database): the result shows in the list when it ends
        } catch (ExecutionException e) {
            return TestResult.FAILED;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return TestResult.FAILED;
        }
    }

    /** The most a whole fetch may take (the daily run waits this long at most, issue #319). */
    java.time.Duration timeout() {
        return client.timeout();
    }

    /** Whether no fetch is running (tests wait for it). */
    boolean idle() {
        return !busy.get();
    }

    private boolean run(Trigger trigger) {
        Instant started = Instant.now(clock);
        AfterTaxReason failure = null;
        Integer status = null;
        AfterTaxValue value = null;
        try {
            AfterTaxMapping.Result result = AfterTaxMapping.parse(client.fetch(), started);
            value = result.value();
            failure = result.refusal();
        } catch (AfterTaxException e) {
            failure = AfterTaxReason.of(e.reason());
            status = e.reason() == AfterTaxException.Reason.STATUS ? e.status() : null;
        } catch (RuntimeException e) {
            failure = AfterTaxReason.UNREACHABLE;
        }
        failure = record(trigger, started, value, failure, status);
        LOG.info("After-tax fetch finished: {}.", failure == null ? "ok" : failure.code());
        return failure == null;
    }

    /** Stores what the fetch brought and its record in one short transaction; returns the reason when storing failed too. */
    private AfterTaxReason record(Trigger trigger, Instant started, AfterTaxValue value, AfterTaxReason failure, Integer status) {
        try {
            inTransaction.executeWithoutResult(tx -> {
                // The first statement is a write, so the single SQLite writer is taken (and waited for) up front instead of
                // upgrading a read lock halfway, which fails at once when the bank sync committed in between.
                long fetchId = store.insertFetch(row(trigger, started, failure, status), fingerprint());
                if (value != null) {
                    Optional<AfterTaxValue> current = store.current(fingerprint());
                    // A valid answer calculated before the value shown is kept in the history but does not replace it. It is not a
                    // failure: the source answered, and the value shown keeps ageing from its own moment.
                    if (current.isPresent() && value.asOf().isBefore(current.get().asOf())) {
                        store.setReason(fetchId, AfterTaxReason.OLDER_THAN_KNOWN.code());
                    }
                    // Nothing is stored twice (hard rule 10): not the answer that is already the current one, and not an older
                    // answer that is already in the history. An answer for the current moment that the source went back to
                    // is stored again, because the one received last is the one shown.
                    boolean sameAsCurrent = current.isPresent() && current.get().sameAnswerAs(value);
                    boolean olderAndHeld = current.isPresent() && value.asOf().isBefore(current.get().asOf()) && store.holds(value, fingerprint());
                    if (!sameAsCurrent && !olderAndHeld) {
                        store.insertValue(value, fingerprint());
                    }
                }
            });
            unrecordedFailure = null;
            return failure;
        } catch (RuntimeException e) {
            try {
                inTransaction.executeWithoutResult(tx -> store.insertFetch(row(trigger, started, AfterTaxReason.STORE_FAILED, null), fingerprint()));
                unrecordedFailure = null;
            } catch (RuntimeException again) {
                unrecordedFailure = AfterTaxReason.STORE_FAILED.code();
                LOG.warn("An after-tax fetch could not be recorded ({}).", again.getClass().getSimpleName());
            }
            return AfterTaxReason.STORE_FAILED;
        }
    }

    private AfterTaxFetchRow row(Trigger trigger, Instant started, AfterTaxReason failure, Integer status) {
        return new AfterTaxFetchRow(started, Instant.now(clock), trigger.code(), failure == null,
                failure == null ? null : failure.code(), failure == AfterTaxReason.STATUS ? status : null);
    }

    // ----- what the pages show

    /** Whether a source is configured ({@code finances.outbound.after-tax.url}). */
    public boolean configured() {
        return client.configured();
    }

    public boolean https() {
        return client.https();
    }

    public boolean tokenPresent() {
        return client.tokenPresent();
    }

    /** A token that travels over plain http to a host that is not this machine: shown as a warning, never refused. */
    public boolean tokenOverPlainHttp() {
        return client.configured() && !client.https() && client.tokenPresent() && !client.loopbackHost();
    }

    /** The fingerprint of the configured source, or null when none is configured (nothing is set apart then). Never logged. */
    private String fingerprint() {
        return client.sourceFingerprint().orElse(null);
    }

    /** A stored value and whether it is set apart (issue #45): what the data export lists. */
    public record StoredValue(AfterTaxValue value, boolean setApart) {
    }

    /**
     * The values of an earlier source, set apart since the address changed (issue #45): how many and from when to when; empty when none, and
     * always empty with no source configured. They are not the current value, not in the history or the charts, and nothing deletes them but
     * {@link #removeOldHistory()}.
     */
    public Optional<AfterTaxSourceChange> sourceChange() {
        return store.setApart(fingerprint());
    }

    /** "Same source, keep the history": the set-apart values count again. Idempotent; returns how many changed. */
    public int keepOldHistory() {
        int kept = inTransaction.execute(tx -> store.keepOldHistory(fingerprint()));
        LOG.info("The after-tax source was kept as the same one.");
        return kept;
    }

    /**
     * "Remove the old history": deletes what is set apart at this moment (the reserved lines, then the values) in one transaction, and
     * nothing else; returns how many values went. Only the owner's confirmed request calls this, never a fetch, sync, restore or migration.
     */
    public int removeOldHistory() {
        int removed = inTransaction.execute(tx -> store.removeOldHistory(fingerprint()));
        LOG.info("The old after-tax history was removed.");
        return removed;
    }

    /**
     * Stamps the values that have no fingerprint yet with the current one, so they count as this source's (issue #45). Does nothing without a
     * configured source. At start, and after a restore or an undo in Settings; the result is the same whether it runs before or after the first
     * fetch, because an unstamped value counts as the current source's anyway.
     */
    public int claimUnmarked() {
        try {
            return inTransaction.execute(tx -> store.claimUnmarked(fingerprint()));
        } catch (RuntimeException e) {
            LOG.warn("Stamping the stored after-tax values failed ({}).", e.getClass().getSimpleName());
            return 0;
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    void claimAtStart() {
        claimUnmarked();
    }

    /** Every value stored, oldest first, with whether it is set apart: for the data export, which lists them all (issue #45). */
    public List<StoredValue> everyValue() {
        return store.everyValue(fingerprint());
    }

    /**
     * The value shown: the one with the latest moment ({@code as_of}), and when two share it the one received last, or empty
     * when there is none yet. An answer calculated before it is in the history but is never this value.
     */
    public Optional<AfterTaxValue> current() {
        return store.current(fingerprint());
    }

    /** Every distinct value received, oldest first (later milestones chart it). */
    public List<AfterTaxValue> history() {
        return store.history(fingerprint());
    }

    /** One value per local day in {@code zone}, oldest first: what the history chart of the business build-up draws (issue #42). */
    public List<BalanceSeries.DayValue> dailyHistory(ZoneId zone) {
        return days(store.history(fingerprint()), zone);
    }

    /** How many days an after-tax value counts as current in the chart: its freshness limit rounded up to whole days, at least 1. */
    public int limitDays() {
        long hours = limits.get().afterTax().toHours();
        return (int) Math.max(1, (hours + 23) / 24);
    }

    /**
     * The rule of {@link #dailyHistory}: for each local day the value with the latest {@code as_of} instant, and when two share it
     * the one received last (the higher id), the same pick as {@code AfterTaxStore.current()}. The order the values were received
     * in does not matter, and the amount is the one the source sent, mismatch or not.
     */
    static List<BalanceSeries.DayValue> days(List<AfterTaxValue> values, ZoneId zone) {
        return perDay(values, zone).entrySet().stream()
                .map(e -> new BalanceSeries.DayValue(e.getKey(), e.getValue().availableCents()))
                .toList();
    }

    /** The value that stands for each local day: the one of {@link #days}. */
    private static TreeMap<LocalDate, AfterTaxValue> perDay(List<AfterTaxValue> values, ZoneId zone) {
        Comparator<AfterTaxValue> newest = Comparator.comparing(AfterTaxValue::asOf).thenComparingLong(AfterTaxValue::id);
        TreeMap<LocalDate, AfterTaxValue> perDay = new TreeMap<>();
        for (AfterTaxValue value : values) {
            perDay.merge(value.asOf().atZone(zone).toLocalDate(), value, (a, b) -> newest.compare(a, b) >= 0 ? a : b);
        }
        return perDay;
    }

    /**
     * The gross balance of each local day that has one (issue #277), from the value that stands for the day (the rule of {@link #dailyHistory}).
     * A day whose value came without a gross balance is not in the list: it is a break in the chart, never zero.
     */
    public List<BalanceSeries.DayValue> dailyGross(ZoneId zone) {
        return runsOf(zone, AfterTaxService::grossCents).runs().stream().flatMap(List::stream).toList();
    }

    /**
     * What was held back on each local day that has reserved lines (issue #277): the sum of the lines of the value that stands for the day. A
     * day whose value came without any reserved line is not in the list (the source does not say "nothing reserved", it sends no lines), and
     * neither is a day whose sum does not fit a {@code long}.
     */
    public List<BalanceSeries.DayValue> dailyReserved(ZoneId zone) {
        return runsOf(zone, AfterTaxService::reservedTotal).runs().stream().flatMap(List::stream).toList();
    }

    /**
     * The gross balance as a line (issue #277, #597): {@link #dailyGross} cut into runs at every day that has a stored value but no gross
     * balance, each run drawn on its own. The last run is carried to {@code end}; a run before a gap stops on its own last day, so the
     * gap is a break and never the day before carried over it. A stretch with no stored value at all is carried for {@link #limitDays()}.
     */
    public List<BalanceSeries.Segment> grossSeries(ZoneId zone, LocalDate end) {
        return series(runsOf(zone, AfterTaxService::grossCents), end);
    }

    /** What was held back as a line: the rule of {@link #grossSeries} applied to {@link #dailyReserved}. */
    public List<BalanceSeries.Segment> reservedSeries(ZoneId zone, LocalDate end) {
        return series(runsOf(zone, AfterTaxService::reservedTotal), end);
    }

    private List<BalanceSeries.Segment> series(Runs found, LocalDate end) {
        List<List<BalanceSeries.DayValue>> runs = found.runs();
        List<BalanceSeries.Segment> segments = new java.util.ArrayList<>();
        for (int i = 0; i < runs.size(); i++) {
            List<BalanceSeries.DayValue> run = runs.get(i);
            // The last run is carried to the end, unless a stored day without the figure follows it: that day is a break too.
            boolean carried = i == runs.size() - 1 && !found.trailingGap();
            segments.addAll(BalanceSeries.of(run, carried ? end : run.getLast().day(), limitDays()));
        }
        return segments;
    }

    /** The days with an amount in runs, and whether a stored day without it comes after the last run. */
    private record Runs(List<List<BalanceSeries.DayValue>> runs, boolean trailingGap) {
    }

    /**
     * One amount per local day that has one, in runs: a day whose value has no such amount ends the run, so two days either side of it are never
     * in the same run.
     */
    private Runs runsOf(ZoneId zone, Function<AfterTaxValue, OptionalLong> amount) {
        List<List<BalanceSeries.DayValue>> runs = new java.util.ArrayList<>();
        List<BalanceSeries.DayValue> open = new java.util.ArrayList<>();
        boolean trailingGap = false;
        for (var entry : perDay(store.history(fingerprint()), zone).entrySet()) {
            OptionalLong cents = amount.apply(entry.getValue());
            if (cents.isPresent()) {
                open.add(new BalanceSeries.DayValue(entry.getKey(), cents.getAsLong()));
                trailingGap = false;
            } else {
                if (!open.isEmpty()) {
                    runs.add(open);
                    open = new java.util.ArrayList<>();
                }
                trailingGap = !runs.isEmpty();
            }
        }
        if (!open.isEmpty()) {
            runs.add(open);
        }
        return new Runs(runs, trailingGap);
    }

    private static OptionalLong grossCents(AfterTaxValue value) {
        return value.hasGross() ? OptionalLong.of(value.grossBalanceCents()) : OptionalLong.empty();
    }

    private static OptionalLong reservedTotal(AfterTaxValue value) {
        if (value.reserved().isEmpty()) {
            return OptionalLong.empty();
        }
        try {
            long total = 0;
            for (AfterTaxValue.Reserved line : value.reserved()) {
                total = Math.addExact(total, line.amountCents());
            }
            return OptionalLong.of(total);
        } catch (ArithmeticException e) {
            return OptionalLong.empty(); // not drawn: a break, never a wrapped figure
        }
    }

    /** The newest fetches, newest first. */
    public List<AfterTaxFetchRow> recentFetches(int limit) {
        return store.fetches(limit, fingerprint());
    }

    /** The reason code of the newest fetch when it failed, else null; a failure that could not be recorded counts as the newest. */
    public String lastFailure() {
        String unrecorded = unrecordedFailure;
        if (unrecorded != null) {
            return unrecorded;
        }
        return store.fetches(1).stream().filter(row -> !row.ok()).map(AfterTaxFetchRow::reason).findFirst().orElse(null);
    }

    /** Why the current value is stale, or empty when it is fresh or there is none. */
    public Optional<Freshness.Stale> standing() {
        return standing(current().orElse(null));
    }

    /** Why the given (current) value is stale, or empty when it is fresh or null. */
    public Optional<Freshness.Stale> standing(AfterTaxValue current) {
        return Freshness.afterTax(Instant.now(clock), current == null ? null : current.asOf(), lastFailure(), limits.get().afterTax());
    }
}
