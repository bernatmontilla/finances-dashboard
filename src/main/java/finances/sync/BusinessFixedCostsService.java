package finances.sync;

import finances.money.Freshness;
import finances.outbound.BusinessFixedCostsClient;
import finances.outbound.BusinessFixedCostsException;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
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
 * The business-fixed-costs source (issue #175, {@code docs/contracts/business-fixed-costs-source.md}): fetches it, stores the list of a valid
 * answer, keeps what happened, and tells the pages what is stored and how fresh it is. The rules of a valid answer are
 * {@link BusinessFixedCostsMapping}, the rules of freshness are {@code Freshness.afterTax} with this source's limit. The costs are shown
 * only: nothing here reads or writes the owner's own fixed costs, and no headline number reads this list.
 *
 * <p>A fetch runs on its own thread with its own flag: it never shares the bank sync's lock and never waits for it, and the daily run and
 * "Sync now" only start it and go on. A start while one runs is skipped. The request is made with no database transaction open; one short
 * transaction then replaces the list and records the fetch. Nothing here logs more than the trigger and the short outcome code (hard rule 11).
 */
@Service
public class BusinessFixedCostsService {

    private static final Logger LOG = LoggerFactory.getLogger(BusinessFixedCostsService.class);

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

    /** How a fetch the owner waited for ended. */
    public enum Result {
        NOT_CONFIGURED, OK, FAILED, BUSY
    }

    private final BusinessFixedCostsClient client;
    private final BusinessFixedCostsStore store;
    private final Supplier<Freshness.Limits> limits;
    private final Clock clock;
    private final TransactionTemplate inTransaction;
    private final AtomicBoolean busy = new AtomicBoolean();
    /** The reason code of a fetch that ended badly and could not be recorded because the database stayed busy (a restart drops it). */
    private volatile String unrecordedFailure;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "business-fixed-costs-fetch");
        thread.setDaemon(true);
        return thread;
    });

    BusinessFixedCostsService(BusinessFixedCostsClient client, BusinessFixedCostsStore store, Supplier<Freshness.Limits> limits, Clock clock,
            PlatformTransactionManager transactionManager) {
        this.client = client;
        this.store = store;
        this.limits = limits;
        this.clock = clock;
        this.inTransaction = new TransactionTemplate(transactionManager);
    }

    @PreDestroy
    void stop() {
        ExecutorStop.shutdownAndAwait(executor, "business-fixed-costs-fetch");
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
                    LOG.warn("A business-fixed-costs fetch failed unexpectedly ({}).", e.getClass().getSimpleName());
                } finally {
                    busy.set(false);
                }
            });
        } catch (RejectedExecutionException e) {
            busy.set(false);
        }
    }

    /** One fetch the owner asked for with the Test button: waits for it (the exchange has a hard cap) and says how it ended. */
    public Result test() {
        if (!client.configured()) {
            return Result.NOT_CONFIGURED;
        }
        if (!busy.compareAndSet(false, true)) {
            return Result.BUSY;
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
            return Result.FAILED;
        }
        try {
            return fetch.get(client.timeout().toMillis() + 5_000, TimeUnit.MILLISECONDS) ? Result.OK : Result.FAILED;
        } catch (TimeoutException e) {
            return Result.BUSY; // still running (it may be waiting for the database): the result shows in the list when it ends
        } catch (ExecutionException e) {
            return Result.FAILED;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.FAILED;
        }
    }

    /** The most a whole fetch may take (the daily run waits this long at most). */
    Duration timeout() {
        return client.timeout();
    }

    /** Whether no fetch is running (tests wait for it). */
    boolean idle() {
        return !busy.get();
    }

    private boolean run(Trigger trigger) {
        Instant started = Instant.now(clock);
        BusinessFixedCostsMapping.Answer answer = null;
        BusinessFixedCostsMapping.Refusal refusal = null;
        try {
            BusinessFixedCostsMapping.Result result = BusinessFixedCostsMapping.parse(client.fetch(), started);
            answer = result.answer();
            refusal = result.refusal();
        } catch (BusinessFixedCostsException e) {
            refusal = new BusinessFixedCostsMapping.Refusal(BusinessFixedCostsReason.of(e.reason()), null);
        } catch (RuntimeException e) {
            refusal = new BusinessFixedCostsMapping.Refusal(BusinessFixedCostsReason.UNREACHABLE, null);
        }
        String code = record(trigger, started, answer, refusal);
        LOG.info("Business-fixed-costs fetch ({}) finished: {}.", trigger.code(), code);
        return answer != null && !BusinessFixedCostsReason.STORE_FAILED.code().equals(code);
    }

    /**
     * Stores what the fetch brought and its record in one short transaction. The first statement is a write, so the single SQLite writer is
     * taken (and waited for) up front instead of upgrading a read lock halfway. Returns the short code that is logged.
     */
    private String record(Trigger trigger, Instant started, BusinessFixedCostsMapping.Answer answer, BusinessFixedCostsMapping.Refusal refusal) {
        String fingerprint = fingerprint();
        try {
            String code = inTransaction.execute(tx -> {
                store.takeWriter();
                if (answer == null) {
                    store.insertFetch(row(trigger, started, "failed", refusal.reason(), refusal.field(), null), fingerprint);
                    return refusal.reason().code();
                }
                // A list of an earlier source is set apart: nothing is older than it, the new source's first answer replaces it (issue #626).
                Optional<Instant> applied = store.appliedAsOf(fingerprint);
                if (applied.isPresent() && answer.asOf().isBefore(applied.get())) {
                    // A valid answer calculated before the newest one applied changes nothing: the source answered, it is not a failure.
                    store.insertFetch(row(trigger, started, "ok", null, null, answer.asOf()).withOlderNote(), fingerprint);
                    return "ok";
                }
                store.replaceAll(answer.costs());
                store.setAppliedAsOf(answer.asOf(), fingerprint);
                store.insertFetch(row(trigger, started, "ok", null, null, answer.asOf()).withStored(answer.costs().size()), fingerprint);
                return "ok";
            });
            unrecordedFailure = null;
            return code;
        } catch (RuntimeException e) {
            try {
                inTransaction.executeWithoutResult(tx -> store.insertFetch(row(trigger, started, "failed", BusinessFixedCostsReason.STORE_FAILED, null, null), fingerprint));
                unrecordedFailure = null;
            } catch (RuntimeException again) {
                unrecordedFailure = BusinessFixedCostsReason.STORE_FAILED.code();
                LOG.warn("A business-fixed-costs fetch could not be recorded ({}).", again.getClass().getSimpleName());
            }
            return BusinessFixedCostsReason.STORE_FAILED.code();
        }
    }

    private BusinessFixedCostsFetchRow row(Trigger trigger, Instant started, String outcome, BusinessFixedCostsReason reason, String field, Instant asOf) {
        return new BusinessFixedCostsFetchRow(started, Instant.now(clock), trigger.code(), outcome, reason == null ? null : reason.code(), field, asOf, 0, false, false);
    }

    // ----- what the pages show

    /** Whether a source is configured ({@code finances.outbound.business-fixed-costs.url}). */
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

    /** The stored list of the current source, in the order of the names; empty while nothing is stored, and while the list is set apart. */
    public List<BusinessFixedCost> costs() {
        return store.costs(fingerprint());
    }

    /**
     * The moment ({@code as_of}) of the newest answer applied, or empty while none has been: the age of what is stored. Empty too while the
     * list is set apart (issue #626): it is not the current source's, so it has no age to show.
     */
    public Optional<Instant> appliedAsOf() {
        return store.appliedAsOf(fingerprint());
    }

    /** The newest fetches, newest first; one made from an earlier address is marked (issue #626). */
    public List<BusinessFixedCostsFetchRow> recentFetches(int limit) {
        return store.fetches(limit, fingerprint());
    }

    /**
     * The list of an earlier source, set apart since the address changed (issue #626): how many costs and the moment of their answer; empty when
     * none is, and always empty with no source configured. It is not shown as the current list, and the next valid answer of the new source replaces it.
     */
    public Optional<BusinessFixedCostsSourceChange> sourceChange() {
        return store.setApartList(fingerprint());
    }

    /** "Same source, keep the list": the set-apart list counts again. Idempotent. */
    public void keepOldList() {
        inTransaction.executeWithoutResult(tx -> store.keepOldList(fingerprint()));
        LOG.info("The business-fixed-costs source was kept as the same one.");
    }

    /**
     * Stamps the list and the fetch records that have no fingerprint yet with the current one, so they count as this source's (issue #626). Does
     * nothing without a configured source. At start, and after a restore or an undo in Settings; the result is the same whether it runs before
     * or after the first fetch, because an unstamped list counts as the current source's anyway.
     */
    public void claimUnmarked() {
        try {
            inTransaction.executeWithoutResult(tx -> store.claimUnmarked(fingerprint()));
        } catch (RuntimeException e) {
            LOG.warn("Stamping the stored business fixed costs failed ({}).", e.getClass().getSimpleName());
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    void claimAtStart() {
        claimUnmarked();
    }

    /** The reason code of the newest fetch when it failed, else null; a failure that could not be recorded counts as the newest. */
    public String lastFailure() {
        String unrecorded = unrecordedFailure;
        if (unrecorded != null) {
            return unrecorded;
        }
        return store.newest().filter(row -> !row.ok()).map(BusinessFixedCostsFetchRow::reason).orElse(null);
    }

    /** Why what is stored is stale, or empty when it is fresh or nothing is stored: the one rule of a source with its own {@code as_of}. */
    public Optional<Freshness.Stale> standing() {
        return Freshness.afterTax(Instant.now(clock), appliedAsOf().orElse(null), lastFailure(), limits.get().businessFixedCosts());
    }
}
