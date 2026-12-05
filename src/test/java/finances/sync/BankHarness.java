package finances.sync;

import finances.accounts.AccountService;
import finances.accounts.CleaningService;
import finances.accounts.TransferService;
import finances.accounts.FixedCostProposalService;
import finances.accounts.FixedCostService;
import finances.accounts.IncomeProposalService;
import finances.accounts.IncomeService;
import finances.accounts.OwnIbanService;
import finances.accounts.TransactionService;
import finances.categories.CategoryService;
import finances.data.DataFolder;
import finances.outbound.ApplicationCredentials;
import finances.money.Freshness;
import finances.outbound.EnableBankingClient;
import finances.outbound.PrivateExpensesClient;
import finances.outbound.PrivateExpensesToken;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** The bank link wired by hand on a real, migrated SQLite file and a fake Enable Banking server. Fictional data only. */
final class BankHarness implements AutoCloseable {

    static final String REDIRECT = "http://localhost:8080/settings/bank/callback";

    final MovableClock clock = new MovableClock(Instant.parse("2026-11-26T12:00:00Z"));
    final FakeEnableBanking bank;
    final DataFolder dataFolder;
    final Path folder;
    final JdbcClient jdbc;
    final DataSourceTransactionManager manager;
    final AccountService accounts;
    final TransactionService transactions;
    final BankStore store;
    final SessionFiles sessions;
    final FixedCostService fixedCosts;
    final FixedCostProposalService proposals;
    final IncomeProposalService incomeProposals;
    final CategoryService categories;
    final TransferService transfers;
    final IncomeService income;
    final OwnIbanService ownIbans;
    final BankSyncService sync;
    final BankLinkService link;
    final BankStatus status;
    final PrivateExpensesService privateExpenses;

    BankHarness(Path folder, boolean pkcs1) throws Exception {
        this.folder = folder;
        this.bank = new FakeEnableBanking();
        bank.install(folder, pkcs1);
        this.dataFolder = DataFolder.open(folder.toString());
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        config.setBusyTimeout(5000);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + dataFolder.databaseFile());
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        this.jdbc = JdbcClient.create(dataSource);
        this.jdbc.sql("update review_inbox_start set start_date = '2000-01-01' where id = 1").update(); // fixed past booking dates (issue #309)
        this.manager = new DataSourceTransactionManager(dataSource);
        this.accounts = new AccountService(jdbc, clock);
        this.transactions = new TransactionService(jdbc, clock, manager);
        this.store = new BankStore(jdbc);
        this.sessions = new SessionFiles(dataFolder);
        EnableBankingClient client = new EnableBankingClient(new ApplicationCredentials(dataFolder), clock, bank.baseUrl(), 10);
        this.fixedCosts = new FixedCostService(jdbc, clock, accounts, transactions);
        this.proposals = new FixedCostProposalService(jdbc, clock, accounts, manager);
        this.incomeProposals = new IncomeProposalService(jdbc, clock, accounts, manager);
        this.transfers = new TransferService(jdbc, clock, manager);
        this.income = new IncomeService(jdbc, clock, accounts, transactions);
        this.ownIbans = new OwnIbanService(jdbc, clock, manager, transfers);
        this.categories = new CategoryService(jdbc, clock, manager, new CleaningService(jdbc, manager), transfers);
        this.sync = new BankSyncService(client, store, sessions, accounts, transactions, fixedCosts, proposals, new CleaningService(jdbc, manager), transfers, this.categories, clock, manager, incomeProposals, 7);
        this.link = new BankLinkService(client, store, sessions, accounts, sync, clock, manager, REDIRECT);
        this.status = new BankStatus(store, client, REDIRECT);
        // Without a configured address: the source is optional, and a test that needs one builds its own.
        this.privateExpenses = new PrivateExpensesService(new PrivateExpensesClient(new PrivateExpensesToken(dataFolder), "", Duration.ofSeconds(5)),
                new PrivateExpensesStore(jdbc), accounts, transactions, categories, income, transfers, Freshness.Limits.defaults(), clock, manager);
        owned.add(privateExpenses::stopAndAwait);
    }

    /** Link flow up to the callback: returns what coming back from the bank gave. */
    LinkOutcome linkBank(java.util.Map<String, String> userHeaders) {
        link.start("NL", "Example Bank", null);
        return link.complete(lastState(), "fictional-code", null, userHeaders);
    }

    /** The state the last authorisation was started with, as the fake bank saw it. */
    String lastState() {
        var auths = bank.requests("POST", "/auth");
        String body = auths.getLast().body();
        int at = body.indexOf("\"state\":\"") + "\"state\":\"".length();
        return body.substring(at, body.indexOf('"', at));
    }

    int count(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(Integer.class).single();
    }

    long accountIdByIban(String iban) {
        return jdbc.sql("select id from account where iban = ?").param(iban).query(Long.class).single();
    }

    /** A thread of a service that a test made: {@link #close()} stops it and waits for it to end before the data folder goes (#327). */
    private interface Stoppable {
        boolean stopAndAwait(Duration timeout) throws InterruptedException;
    }

    private final java.util.List<Stoppable> owned = new java.util.ArrayList<>();
    private boolean closed;

    /** Registers a service the test built itself, so that its fetch thread is ended before the data folder is removed. */
    AfterTaxService own(AfterTaxService service) {
        owned.add(service::stopAndAwait);
        return service;
    }

    BusinessFixedCostsService own(BusinessFixedCostsService service) {
        owned.add(service::stopAndAwait);
        return service;
    }

    SyncNowCheck own(SyncNowCheck check) {
        owned.add(check::stopAndAwait);
        return check;
    }

    SyncScheduler own(SyncScheduler scheduler) {
        owned.add(scheduler::stopAndAwait);
        return scheduler;
    }

    @Override
    public void close() throws Exception {
        if (closed) {
            return;
        }
        closed = true;
        // Whatever a run left behind may still be writing: end every thread, newest first, then remove the folder (#327).
        int stillRunning = 0;
        try {
            for (Stoppable service : owned.reversed()) {
                if (!service.stopAndAwait(Duration.ofSeconds(10))) {
                    stillRunning++;
                }
            }
        } finally {
            bank.close();
            dataFolder.close();
            try (var files = Files.walk(folder)) {
                files.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
        if (stillRunning > 0) {
            throw new IllegalStateException(stillRunning + " thread(s) of the services did not end within 10 seconds");
        }
    }

    /** A clock the test can move. */
    static final class MovableClock extends Clock {
        private volatile Instant now;

        MovableClock(Instant now) {
            this.now = now;
        }

        void set(Instant instant) {
            this.now = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
