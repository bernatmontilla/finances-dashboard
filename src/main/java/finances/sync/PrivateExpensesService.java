package finances.sync;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.BookkeepingDeliveryReport;
import finances.accounts.DeliveredTransaction;
import finances.accounts.IncomeService;
import finances.accounts.Removal;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.accounts.TransferService;
import finances.categories.CategoryService;
import finances.money.Freshness;
import finances.money.Money;
import finances.money.Regional;
import finances.outbound.PrivateExpensesClient;
import finances.outbound.PrivateExpensesException;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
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
 * The private-expenses source (issue #117, {@code docs/contracts/private-expenses-source.md}): fetches it, stores what is valid as
 * transactions of the bookkeeping account, keeps what happened, and tells the pages what is stored and how fresh it is. The rules of a valid
 * answer are {@link PrivateExpensesMapping}, the rules of storing and removal are {@code TransactionService.deliverFromBookkeeping}, the
 * rules of freshness are {@code Freshness.afterTax} with this source's limit.
 *
 * <p>A fetch runs on its own thread with its own flag: it never shares the bank sync's lock and never waits for it, and the daily run and
 * "Sync now" only start it and go on. A start while one runs is skipped. The request is made with no database transaction open; one short
 * transaction then creates the account when it is the first answer, stores the expenses and records the fetch. Nothing here logs more than
 * the trigger and the short outcome code (hard rule 11).
 */
@Service
public class PrivateExpensesService {

    private static final Logger LOG = LoggerFactory.getLogger(PrivateExpensesService.class);

    /** How far back the daily fetch and "Sync now" ask, counted from today in the owner's time zone. */
    public static final int WINDOW_DAYS = 90;

    /** What started a fetch. */
    public enum Trigger {
        SCHEDULED("scheduled"), USER("user"), TEST("test"), FULL("full"), CONFIRM("confirm");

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
        NOT_CONFIGURED, OK, FAILED, BUSY, NOTHING_TO_CONFIRM,
        /** The address of the source changed and the owner has not answered yet: nothing was requested (issue #681). */
        SOURCE_CHANGED
    }

    private final PrivateExpensesClient client;
    private final PrivateExpensesStore store;
    private final AccountService accounts;
    private final TransactionService transactions;
    private final CategoryService categories;
    private final IncomeService income;
    private final TransferService transfers;
    private final Supplier<Freshness.Limits> limits;
    private final Clock clock;
    private final TransactionTemplate inTransaction;
    private final AtomicBoolean busy = new AtomicBoolean();
    /** The reason code of a fetch that ended badly and could not be recorded because the database stayed busy (a restart drops it). */
    private volatile String unrecordedFailure;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "private-expenses-fetch");
        thread.setDaemon(true);
        return thread;
    });

    PrivateExpensesService(PrivateExpensesClient client, PrivateExpensesStore store, AccountService accounts, TransactionService transactions,
            CategoryService categories, IncomeService income, TransferService transfers, Supplier<Freshness.Limits> limits, Clock clock,
            PlatformTransactionManager transactionManager) {
        this.client = client;
        this.store = store;
        this.accounts = accounts;
        this.transactions = transactions;
        this.categories = categories;
        this.income = income;
        this.transfers = transfers;
        this.limits = limits;
        this.clock = clock;
        this.inTransaction = new TransactionTemplate(transactionManager);
    }

    @PreDestroy
    void stop() {
        ExecutorStop.shutdownAndAwait(executor, "private-expenses-fetch");
    }

    /** For tests: stops the thread and waits for it to end, so that nothing writes to the data folder once it is removed (#327). */
    boolean stopAndAwait(Duration timeout) throws InterruptedException {
        executor.shutdownNow();
        return executor.awaitTermination(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    // ----- fetching

    /** Starts a fetch and returns at once. Does nothing without a configured source, and when one is already running. */
    public void start(Trigger trigger) {
        if (!client.configured() || held() || !busy.compareAndSet(false, true)) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    run(trigger);
                } catch (RuntimeException e) {
                    LOG.warn("A private-expenses fetch failed unexpectedly ({}).", e.getClass().getSimpleName());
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
        return fetchAndWait(Trigger.TEST);
    }

    /** "Fetch everything": asks from the start of last year, and waits. */
    public Result fetchEverything() {
        return fetchAndWait(Trigger.FULL);
    }

    /**
     * "Confirm removal": fetches again with the window of the guarded fetch and applies its removals whatever their number. Nothing to
     * do (and no request) unless the newest fetch is the guarded one.
     */
    public Result confirm() {
        if (!client.configured()) {
            return Result.NOT_CONFIGURED;
        }
        if (held()) {
            return Result.SOURCE_CHANGED;
        }
        if (wouldRemove().isEmpty()) {
            return Result.NOTHING_TO_CONFIRM;
        }
        return fetchAndWait(Trigger.CONFIRM);
    }

    private Result fetchAndWait(Trigger trigger) {
        if (!client.configured()) {
            return Result.NOT_CONFIGURED;
        }
        if (held()) {
            return Result.SOURCE_CHANGED;
        }
        if (!busy.compareAndSet(false, true)) {
            return Result.BUSY;
        }
        Future<Boolean> fetch;
        try {
            fetch = executor.submit(() -> {
                try {
                    return run(trigger);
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

    /** The most a whole fetch may take (the daily run waits this long at most, issue #319). */
    java.time.Duration timeout() {
        return client.timeout();
    }

    /** Whether no fetch is running (tests wait for it). */
    boolean idle() {
        return !busy.get();
    }

    /** The booking date a fetch asks from: the whole of last year for the first one and for "Fetch everything", the guarded window for a confirmation. */
    LocalDate window(Trigger trigger) {
        LocalDate today = LocalDate.now(clock);
        if (trigger == Trigger.CONFIRM) {
            Optional<PrivateExpensesFetchRow> newest = guardedNewest();
            if (newest.isPresent()) {
                return newest.get().requestedFrom();
            }
        }
        if (trigger == Trigger.FULL || store.appliedAsOf().isEmpty()) {
            return LocalDate.of(today.getYear() - 1, 1, 1);
        }
        return today.minusDays(WINDOW_DAYS);
    }

    private boolean run(Trigger trigger) {
        Instant started = Instant.now(clock);
        LocalDate from = window(trigger);
        PrivateExpensesMapping.Answer answer = null;
        PrivateExpensesMapping.Refusal refusal = null;
        try {
            PrivateExpensesMapping.Result result = PrivateExpensesMapping.parse(client.fetch(from), from, started);
            answer = result.answer();
            refusal = result.refusal();
        } catch (PrivateExpensesException e) {
            refusal = new PrivateExpensesMapping.Refusal(PrivateExpensesReason.of(e.reason()), null);
        } catch (RuntimeException e) {
            refusal = new PrivateExpensesMapping.Refusal(PrivateExpensesReason.UNREACHABLE, null);
        }
        Recorded recorded = record(trigger, started, from, answer, refusal);
        LOG.info("Private-expenses fetch ({}) finished: {}.", trigger.code(), recorded.code());
        if (recorded.stored()) {
            // An expense paid to one of the owner's own IBANs is money moved between own accounts (issue #296): recognised before the
            // categories, so a transfer is never offered a category. Its own try: a failure here never stops the categories.
            try {
                transfers.recogniseAfterChange();
            } catch (RuntimeException e) {
                LOG.warn("Recognising the private expenses' transfers failed ({}).", e.getClass().getSimpleName());
            }
            try {
                categories.categoriseNew();
            } catch (RuntimeException e) {
                LOG.warn("Categorising the private expenses failed ({}).", e.getClass().getSimpleName());
            }
        }
        return recorded.good();
    }

    /** How a fetch ended: whether it went well, whether expenses were written, and the short code that is logged. */
    private record Recorded(boolean good, boolean stored, String code) {
    }

    /**
     * Stores what the fetch brought and its record in one short transaction. The first statement is a write, so the single SQLite writer is
     * taken (and waited for) up front instead of upgrading a read lock halfway.
     */
    private Recorded record(Trigger trigger, Instant started, LocalDate from, PrivateExpensesMapping.Answer answer,
            PrivateExpensesMapping.Refusal refusal) {
        String fingerprint = fingerprint();
        try {
            Recorded recorded = inTransaction.execute(tx -> {
                store.takeWriter();
                if (answer == null) {
                    store.insertFetch(row(trigger, started, from, "failed", refusal.reason(), refusal.field(), null), fingerprint);
                    return new Recorded(false, false, refusal.reason().code());
                }
                Optional<Instant> applied = store.appliedAsOf();
                if (applied.isPresent() && answer.asOf().isBefore(applied.get())) {
                    // A valid answer calculated before the newest one applied changes nothing: the source answered, it is not a failure.
                    store.insertFetch(row(trigger, started, from, "ok", null, null, answer.asOf()).withOlderNote(), fingerprint);
                    return new Recorded(true, false, "ok");
                }
                Account account = accounts.ensureBookkeepingAccount();
                BookkeepingDeliveryReport report = transactions.deliverFromBookkeeping(account.id(), answer.expenses().stream().map(PrivateExpensesService::delivered)
                        .toList(), from, trigger == Trigger.CONFIRM ? Removal.CONFIRMED : Removal.GUARDED);
                if (!report.applied()) {
                    store.insertFetch(row(trigger, started, from, "guarded", PrivateExpensesReason.WOULD_REMOVE, null, answer.asOf())
                            .withCounts(0, 0, 0, 0, report.wouldRemove()), fingerprint);
                    return new Recorded(false, false, "guarded");
                }
                // The built-in income source "Paid by the business" exists as soon as an expense is stored (issue #296).
                if (transactions.storedCount(account.id()) > 0) {
                    income.ensureBusinessPaidSource();
                }
                store.setAppliedAsOf(answer.asOf(), fingerprint);
                store.insertFetch(row(trigger, started, from, "ok", null, null, answer.asOf())
                        .withCounts(report.delivery().added(), report.delivery().updated(), report.removed(), report.restored(), 0), fingerprint);
                return new Recorded(true, true, "ok");
            });
            unrecordedFailure = null;
            return recorded;
        } catch (RuntimeException e) {
            try {
                inTransaction.executeWithoutResult(tx -> store.insertFetch(row(trigger, started, from, "failed", PrivateExpensesReason.STORE_FAILED, null,
                        null), fingerprint));
                unrecordedFailure = null;
            } catch (RuntimeException again) {
                unrecordedFailure = PrivateExpensesReason.STORE_FAILED.code();
                LOG.warn("A private-expenses fetch could not be recorded ({}).", again.getClass().getSimpleName());
            }
            return new Recorded(false, false, PrivateExpensesReason.STORE_FAILED.code());
        }
    }

    /** What the dashboard stores of an expense: spending is negative, so the amount is the negation, and the id is the reference. */
    private static DeliveredTransaction delivered(PrivateExpense expense) {
        return new DeliveredTransaction(expense.bookingDate(), null, Math.negateExact(expense.amountCents()), Regional.currency(), expense.counterparty(),
                expense.counterpartyIban(), expense.description(), TransactionStatus.BOOKED, expense.id(), expense.raw());
    }

    private PrivateExpensesFetchRow row(Trigger trigger, Instant started, LocalDate from, String outcome, PrivateExpensesReason reason, String field,
            Instant asOf) {
        return new PrivateExpensesFetchRow(started, Instant.now(clock), trigger.code(), outcome, reason == null ? null : reason.code(), field, from, asOf, 0, 0,
                0, 0, 0, false);
    }

    // ----- what the pages show

    /** Whether a source is configured ({@code finances.outbound.private-expenses.url}). */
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

    /** The moment ({@code as_of}) of the newest answer applied, or empty while none has been: the age of what is stored. */
    public Optional<Instant> appliedAsOf() {
        return store.appliedAsOf();
    }

    /** The newest fetches, newest first; one made from an earlier address is marked (issue #681). */
    public List<PrivateExpensesFetchRow> recentFetches(int limit) {
        return store.fetches(limit, fingerprint());
    }

    /** The fingerprint of the configured source, or null when none is configured (nothing is held then). Never logged. */
    private String fingerprint() {
        return client.sourceFingerprint().orElse(null);
    }

    /** Whether fetching is held: the applied answer is from another address than the configured one and the owner has not answered (issue #681). */
    private boolean held() {
        return store.heldAsOf(fingerprint()).isPresent();
    }

    /**
     * The source changed its address and the owner has not answered (issue #681): how many counted expenses are stored and the moment of the answer
     * they came from; empty when not, and always empty with no source configured. Nothing is fetched meanwhile, the stored expenses stay counted, and
     * the source shows as stale.
     */
    public Optional<PrivateExpensesSourceChange> sourceChange() {
        return store.heldAsOf(fingerprint()).map(asOf -> new PrivateExpensesSourceChange(
                accounts.bookkeepingAccount().map(account -> (int) transactions.countedCount(account.id())).orElse(0), asOf));
    }

    /** "Same source": fetching goes on with the usual guard. Returns whether anything was held. Idempotent. */
    public boolean keepSameSource() {
        String fingerprint = fingerprint();
        boolean wasHeld = Boolean.TRUE.equals(inTransaction.execute(tx -> {
            store.takeWriter();
            boolean before = store.heldAsOf(fingerprint).isPresent();
            if (before) {
                // Only while held: with nothing held the fetch records of an earlier address keep their mark.
                store.keepSameSource(fingerprint);
            }
            return before;
        }));
        if (wasHeld) {
            LOG.info("The private-expenses source was kept as the same one.");
        }
        return wasHeld;
    }

    /**
     * "Another source": every counted expense is marked no longer reported (nothing is deleted, what the owner entered stays, and an expense the new
     * source lists again comes back) and the applied answer is forgotten, so the next fetch asks from the start of last year. One transaction.
     * Returns how many expenses were marked, or -1 when nothing was held (then nothing changed).
     */
    public int anotherSource() {
        String fingerprint = fingerprint();
        Integer marked = inTransaction.execute(tx -> {
            store.takeWriter();
            if (!store.forgetEarlierSource(fingerprint)) {
                return -1;
            }
            return accounts.bookkeepingAccount().map(account -> transactions.markAllNoLongerReported(account.id())).orElse(0);
        });
        if (marked != null && marked >= 0) {
            LOG.info("The private-expenses source was taken as another one.");
        }
        return marked == null ? -1 : marked;
    }

    /**
     * Stamps the applied answer and the fetch records that have no fingerprint yet with the current one, so they count as this source's (issue #681).
     * Does nothing without a configured source. At start, and after a restore or an undo in Settings; an unstamped answer counts as the current
     * source's anyway, so it does not matter whether this or the first fetch runs first.
     */
    public void claimUnmarked() {
        try {
            inTransaction.executeWithoutResult(tx -> store.claimUnmarked(fingerprint()));
        } catch (RuntimeException e) {
            LOG.warn("Stamping the stored private-expenses answer failed ({}).", e.getClass().getSimpleName());
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    void claimAtStart() {
        claimUnmarked();
    }

    /**
     * The newest fetch when it was held back by the guard and was made from the configured source; a guarded fetch from an earlier address
     * (before "Another source") never drives a confirmation or its window.
     */
    private Optional<PrivateExpensesFetchRow> guardedNewest() {
        return store.fetches(1, fingerprint()).stream().findFirst().filter(PrivateExpensesFetchRow::guarded).filter(row -> !row.earlierSource());
    }

    /** How many expenses the newest fetch, when it was held back, would have marked removed; empty when it was not held back. */
    public Optional<Integer> wouldRemove() {
        return guardedNewest().map(PrivateExpensesFetchRow::wouldRemove);
    }

    /** Whether any expense is stored (the transactions page shows the source's age line only then). */
    public boolean hasStored() {
        return accounts.bookkeepingAccount().map(account -> transactions.storedCount(account.id()) > 0).orElse(false);
    }

    /** How many counted expenses have a split that no longer adds up to the amount (the rule of issue #99), worked out when read. */
    public long splitMismatches() {
        return accounts.bookkeepingAccount().map(account -> transactions.splitMismatches(account.id())).orElse(0L);
    }

    /** The reason code of the newest fetch when it failed or was held back, else null; a failure that could not be recorded counts as the newest. */
    public String lastFailure() {
        String unrecorded = unrecordedFailure;
        if (unrecorded != null) {
            return unrecorded;
        }
        return store.newest().filter(row -> !row.ok()).map(PrivateExpensesFetchRow::reason).orElse(null);
    }

    /** Why what is stored is stale, or empty when it is fresh or nothing is stored: the one rule of a source with its own {@code as_of}. */
    public Optional<Freshness.Stale> standing() {
        if (held()) {
            // The expenses are still counted, so the stale mark is what tells the owner the source has to be answered for (issue #681).
            return Optional.of(new Freshness.Stale(Freshness.Reason.SOURCE_FAILED, Duration.ZERO, PrivateExpensesReason.SOURCE_CHANGED.code()));
        }
        return Freshness.afterTax(Instant.now(clock), appliedAsOf().orElse(null), lastFailure(), limits.get().privateExpenses());
    }
}
