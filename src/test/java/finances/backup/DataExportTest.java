package finances.backup;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.AsOfBasis;
import finances.accounts.CleaningService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.FixedCostProposalService;
import finances.accounts.FixedCostService;
import finances.accounts.Kind;
import finances.accounts.ReservationService;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionFilter;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.accounts.TransferService;
import finances.categories.CategoryService;
import finances.categories.CategoryService.RuleInput;
import finances.money.Money;
import finances.money.Rhythm;
import finances.sync.AfterTaxService;
import finances.sync.AfterTaxValue;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** The data export zip (issue #163) on a real migrated SQLite file. Fictional data only. */
class DataExportTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-15T10:00:00Z"), ZoneOffset.UTC);
    private static final LocalDate DAY = LocalDate.of(2026, 10, 10);

    private AccountService accounts;
    private TransactionService transactions;
    private CategoryService categories;
    private ReservationService reservations;
    private FixedCostService fixedCosts;
    private FixedCostProposalService proposals;
    private AfterTaxService afterTax;
    private DataExport export;
    private TransactionExport transactionExport;
    private JdbcClient jdbc;
    private Account everyday;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        DataSourceTransactionManager manager = new DataSourceTransactionManager(dataSource);
        accounts = new AccountService(jdbc, CLOCK);
        transactions = new TransactionService(jdbc, CLOCK, manager);
        TransferService transfers = new TransferService(jdbc, CLOCK, manager);
        categories = new CategoryService(jdbc, CLOCK, manager, new CleaningService(jdbc, manager), transfers);
        reservations = new ReservationService(jdbc, CLOCK, accounts, transactions);
        fixedCosts = new FixedCostService(jdbc, CLOCK, accounts, transactions);
        proposals = new FixedCostProposalService(jdbc, CLOCK, accounts, manager);
        afterTax = Mockito.mock(AfterTaxService.class);
        Mockito.when(afterTax.history()).thenReturn(List.of());
        transactionExport = new TransactionExport(transactions, categories, transfers, accounts);
        export = new DataExport(accounts, categories, reservations, fixedCosts, proposals, afterTax, transactionExport, CLOCK);
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
    }

    // ----- helpers

    private byte[] zip() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        export.write(out);
        return out.toByteArray();
    }

    private Map<String, byte[]> entries() throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip()))) {
            for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                entries.put(entry.getName(), in.readAllBytes());
            }
        }
        return entries;
    }

    /** The records of one file after the header, each as column name to value. */
    private List<Map<String, String>> rows(String entry) throws IOException {
        List<List<String>> records = CsvWriterTest.parse(new String(entries().get(entry), StandardCharsets.UTF_8).substring(1));
        List<String> header = records.getFirst();
        List<Map<String, String>> rows = new ArrayList<>();
        for (List<String> record : records.subList(1, records.size())) {
            Map<String, String> row = new LinkedHashMap<>();
            for (int i = 0; i < header.size(); i++) {
                row.put(header.get(i), record.get(i));
            }
            rows.add(row);
        }
        return rows;
    }

    private static DeliveredTransaction booked(long cents, String reference) {
        return new DeliveredTransaction(DAY, null, cents, "EUR", "Corner Grocery", "NL10SHOP0000000101", "Weekly groceries",
                TransactionStatus.BOOKED, reference, "raw");
    }

    private void insertBalance(long accountId, long cents, LocalDate date) {
        jdbc.sql("insert into balance (account_id, amount_cents, currency, balance_date, entered_at) values (?, ?, 'EUR', ?, ?)")
                .params(accountId, cents, date.toString(), "2026-11-01T08:00:00Z").update();
    }

    // ----- the zip as a whole

    @Test
    void theZipHoldsTheSeventeenEntriesInOrderEachWithAByteOrderMarkCrlfAndTheDocumentedHeader() throws IOException {
        Map<String, byte[]> entries = entries();

        assertThat(entries.keySet()).containsExactly("transactions.csv", "accounts.csv", "balances.csv", "categories.csv", "rules.csv",
                "reservations.csv", "fixed_costs.csv", "after_tax_values.csv", "after_tax_reserved.csv", "fixed_cost_paid.csv",
                "fixed_cost_unpaid.csv", "fixed_cost_skipped.csv", "fixed_cost_matches.csv", "fixed_cost_prices_kept.csv",
                "fixed_cost_proposals.csv", "fixed_cost_proposal_charges.csv", "fixed_cost_rejections.csv");
        for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
            String file = new String(entry.getValue(), StandardCharsets.UTF_8);
            assertThat(entry.getValue()).as(entry.getKey()).startsWith(0xEF, 0xBB, 0xBF);
            String header = file.substring(1, file.indexOf("\r\n"));
            assertThat(header).as(entry.getKey()).isEqualTo(String.join(",", DataExport.COLUMNS.get(entry.getKey())));
            assertThat(file.replace("\r\n", "")).as(entry.getKey() + " has no bare line ends").doesNotContain("\n");
        }
    }

    @Test
    void withoutOwnerDataOnlyTheAccountAndTheStarterCategoriesAreThereAndTheOtherFilesAreTheHeaderOnly() throws IOException {
        Map<String, byte[]> entries = entries();
        for (String name : List.of("transactions.csv", "balances.csv", "rules.csv", "reservations.csv", "fixed_costs.csv",
                "after_tax_values.csv", "after_tax_reserved.csv", "fixed_cost_paid.csv", "fixed_cost_unpaid.csv", "fixed_cost_skipped.csv",
                "fixed_cost_matches.csv", "fixed_cost_prices_kept.csv", "fixed_cost_proposals.csv", "fixed_cost_proposal_charges.csv",
                "fixed_cost_rejections.csv")) {
            String file = new String(entries.get(name), StandardCharsets.UTF_8);
            assertThat(file).as(name).isEqualTo("﻿" + String.join(",", DataExport.COLUMNS.get(name)) + "\r\n");
        }
        assertThat(rows("categories.csv")).isNotEmpty();
    }

    @Test
    void theTransactionsFileIsExactlyWhatTheTransactionsExportWritesForTheSameData() throws IOException {
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(-1234, "R1"), booked(500, "R2")));
        ByteArrayOutputStream alone = new ByteArrayOutputStream();
        transactionExport.write(TransactionFilter.none(), alone);

        assertThat(entries().get("transactions.csv")).isEqualTo(alone.toByteArray());
        assertThat(rows("transactions.csv")).hasSize(2);
    }

    // ----- per file

    @Test
    void accountsListActiveArchivedAndThePrivateExpensesAccount() throws IOException {
        Account old = accounts.addManual("Old Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        accounts.archive(old.id());
        Account bookkeeping = accounts.ensureBookkeepingAccount();

        List<Map<String, String>> rows = rows("accounts.csv");

        assertThat(rows).extracting(r -> r.get("id")).containsExactly(Long.toString(everyday.id()), Long.toString(old.id()),
                Long.toString(bookkeeping.id()));
        assertThat(rows.get(0)).containsEntry("name", "Everyday").containsEntry("scope", "private").containsEntry("kind", "current")
                .containsEntry("source", "manual").containsEntry("iban", "NL51XMPL0000000001").containsEntry("currency", "EUR")
                .containsEntry("archived", "no");
        assertThat(rows.get(1)).containsEntry("name", "Old Savings").containsEntry("archived", "yes");
        assertThat(rows.get(2)).containsEntry("source", "bookkeeping");
    }

    @Test
    void balancesTellATypedOneFromABankOneAndADebtIsThePositiveAmountOwed() throws IOException {
        accounts.addBalance(everyday.id(), Money.eur(123456), DAY);
        Account loan = accounts.addManual("Loan", Scope.PRIVATE, Kind.DEBT, "NL67XMPL0000000004");
        Instant asOf = Instant.parse("2026-11-14T07:30:00Z");
        accounts.addBankBalance(loan.id(), Money.eur(-500000), LocalDate.of(2026, 11, 14), "CLBD", asOf, AsOfBasis.BANK_TIME);

        List<Map<String, String>> rows = rows("balances.csv");

        assertThat(rows).hasSize(2);
        assertThat(rows.get(0)).containsEntry("account", "Everyday").containsEntry("balance_date", "2026-10-10")
                .containsEntry("amount", "1234.56").containsEntry("amount_cents", "123456").containsEntry("currency", "EUR")
                .containsEntry("balance_type", "").containsEntry("as_of", "").containsEntry("as_of_basis", "");
        assertThat(rows.get(0).get("entered_at")).isEqualTo("2026-11-15T10:00:00Z");
        assertThat(rows.get(1)).containsEntry("account", "Loan").containsEntry("amount", "5000.00").containsEntry("amount_cents", "500000")
                .containsEntry("balance_type", "CLBD").containsEntry("as_of", "2026-11-14T07:30:00Z")
                .containsEntry("as_of_basis", "bank_time");
    }

    @Test
    void aBankBalanceKnownOnlyByItsDateHasABasisButNoMoment() throws IOException {
        accounts.addBankBalance(everyday.id(), Money.eur(10000), DAY, "CLBD", Instant.parse("2026-10-10T00:00:00Z"), AsOfBasis.BANK_DATE);

        assertThat(rows("balances.csv").getFirst()).containsEntry("balance_type", "CLBD").containsEntry("as_of", "")
                .containsEntry("as_of_basis", "bank_date").containsEntry("balance_date", "2026-10-10");
    }

    @Test
    void balancesInBatchesOf200JoinUpAtBothEdges() throws IOException {
        for (int i = 0; i < 450; i++) {
            insertBalance(everyday.id(), 1000 + i, DAY.minusDays(i));
        }

        List<Map<String, String>> rows = rows("balances.csv");

        assertThat(rows).hasSize(450);
        assertThat(rows).extracting(r -> r.get("id")).doesNotHaveDuplicates();
        assertThat(rows).extracting(r -> Long.parseLong(r.get("id"))).isSorted();
    }

    @Test
    void exactlyAWholeNumberOfBatchesIsNotCutOrRepeated() throws IOException {
        for (int i = 0; i < 400; i++) {
            insertBalance(everyday.id(), 1000 + i, DAY.minusDays(i));
        }

        assertThat(rows("balances.csv")).hasSize(400);
    }

    @Test
    void categoriesShowTheScopeOnlyWhenThereIsOneAndWhetherTheyAreArchived() throws IOException {
        long both = categories.add("Both Scopes", null).id();
        long business = categories.add("Company Costs", Scope.BUSINESS).id();
        categories.archive(business);

        List<Map<String, String>> rows = rows("categories.csv");

        assertThat(rows.stream().filter(r -> r.get("id").equals(Long.toString(both))).findFirst().orElseThrow())
                .containsEntry("name", "Both Scopes").containsEntry("scope", "").containsEntry("archived", "no");
        assertThat(rows.stream().filter(r -> r.get("id").equals(Long.toString(business))).findFirst().orElseThrow())
                .containsEntry("scope", "business").containsEntry("archived", "yes");
        assertThat(rows).extracting(r -> Long.parseLong(r.get("id"))).isSorted();
    }

    @Test
    void rulesComeOutInPositionOrderNotIdOrder() throws IOException {
        long groceries = categories.add("Groceries Rule Target", Scope.PRIVATE).id();
        var first = categories.addRule(new RuleInput("Corner Grocery", null, null, null, null, null, groceries));
        var second = categories.addRule(new RuleInput(null, "NL80SHOP0000000102", "energy bill", everyday.id(), Scope.PRIVATE,
                TransactionFilter.Direction.OUT, groceries));
        categories.move(second.id(), true);

        List<Map<String, String>> rows = rows("rules.csv");

        assertThat(rows).extracting(r -> r.get("id")).containsExactly(Long.toString(second.id()), Long.toString(first.id()));
        assertThat(rows).extracting(r -> r.get("position")).containsExactly("1", "2");
        assertThat(rows.get(0)).containsEntry("direction", "out").containsEntry("account", "Everyday")
                .containsEntry("category", "Groceries Rule Target").containsEntry("counterparty_iban", "NL80SHOP0000000102")
                .containsEntry("description_words", "energy bill").containsEntry("scope", "private");
        assertThat(rows.get(1)).containsEntry("direction", "").containsEntry("account", "").containsEntry("counterparty", "Corner Grocery");
    }

    @Test
    void reservationsShowOpenAndClosedYearlyAndTheAnchor() throws IOException {
        var open = reservations.create("Insurance", Scope.PRIVATE, Money.eur(60000), LocalDate.of(2027, 3, 1), true, Money.eur(10000));
        var closed = reservations.create("Holiday", Scope.PRIVATE, Money.eur(20000), LocalDate.of(2027, 2, 1), false, Money.eur(0));
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(-20000, "R9")));
        long payment = jdbc.sql("select id from transactions where reference = 'R9'").query(Long.class).single();
        reservations.close(closed.id(), payment);

        List<Map<String, String>> rows = rows("reservations.csv");

        assertThat(rows).extracting(r -> r.get("id")).containsExactly(Long.toString(open.id()), Long.toString(closed.id()));
        assertThat(rows.get(0)).containsEntry("name", "Insurance").containsEntry("amount", "600.00").containsEntry("amount_cents", "60000")
                .containsEntry("due_date", "2027-03-01").containsEntry("yearly", "yes").containsEntry("status", "open")
                .containsEntry("closed_at", "").containsEntry("transaction_id", "").containsEntry("anchor_amount", "100.00")
                .containsEntry("anchor_cents", "10000").containsEntry("changed_at", "");
        assertThat(rows.get(0).get("created_at")).isEqualTo("2026-11-15T10:00:00Z");
        assertThat(rows.get(1)).containsEntry("yearly", "no").containsEntry("status", "closed")
                .containsEntry("closed_at", "2026-11-15T10:00:00Z").containsEntry("transaction_id", Long.toString(payment));
    }

    @Test
    void fixedCostsShowPausedEndedAndTheRhythmCode() throws IOException {
        var paused = fixedCosts.create("Example Insurance", Scope.PRIVATE, Money.eur(12000), Rhythm.HALF_YEARLY, LocalDate.of(2026, 11, 1),
                "Example Insurance", "NL53SHOP0000000103", everyday.id());
        fixedCosts.pause(paused.id());
        var ended = fixedCosts.create("Example Gym", Scope.PRIVATE, Money.eur(2500), Rhythm.MONTHLY, LocalDate.of(2026, 11, 1), null, null, null);
        fixedCosts.end(ended.id(), LocalDate.of(2026, 12, 31));

        List<Map<String, String>> rows = rows("fixed_costs.csv");

        assertThat(rows.get(0)).containsEntry("rhythm", "half_yearly").containsEntry("amount", "120.00").containsEntry("first_due", "2026-11-01")
                .containsEntry("counterparty", "Example Insurance").containsEntry("account", "Everyday")
                .containsEntry("paused_at", "2026-11-15T10:00:00Z").containsEntry("ended_on", "");
        assertThat(rows.get(1)).containsEntry("rhythm", "monthly").containsEntry("paused_at", "").containsEntry("ended_on", "2026-12-31")
                .containsEntry("account_id", "").containsEntry("account", "").containsEntry("counterparty", "");
    }

    private void insertMonthRow(String table, String momentColumn, long fixedCostId, String month, String moment) {
        jdbc.sql("insert into " + table + " (fixed_cost_id, month, " + momentColumn + ") values (?, ?, ?)")
                .params(fixedCostId, month, moment).update();
    }

    @Test
    void ticksUnticksAndSkipsOfAFixedCostEachHaveTheirOwnFileWithTheMonthAndTheMoment() throws IOException {
        long gym = fixedCosts.create("Example Gym", Scope.PRIVATE, Money.eur(2500), Rhythm.MONTHLY, LocalDate.of(2026, 9, 1), null, null, null).id();
        insertMonthRow("fixed_cost_paid", "ticked_at", gym, "2026-10", "2026-10-12T08:00:00Z");
        insertMonthRow("fixed_cost_unpaid", "unticked_at", gym, "2026-10", "2026-10-13T08:00:00Z");
        insertMonthRow("fixed_cost_skipped", "skipped_at", gym, "2026-10", "2026-10-14T08:00:00Z");

        assertThat(rows("fixed_cost_paid.csv")).containsExactly(Map.of("fixed_cost_id", Long.toString(gym), "fixed_cost", "Example Gym",
                "month", "2026-10", "ticked_at", "2026-10-12T08:00:00Z"));
        assertThat(rows("fixed_cost_unpaid.csv")).containsExactly(Map.of("fixed_cost_id", Long.toString(gym), "fixed_cost", "Example Gym",
                "month", "2026-10", "unticked_at", "2026-10-13T08:00:00Z"));
        assertThat(rows("fixed_cost_skipped.csv")).containsExactly(Map.of("fixed_cost_id", Long.toString(gym), "fixed_cost", "Example Gym",
                "month", "2026-10", "skipped_at", "2026-10-14T08:00:00Z"));
    }

    @Test
    void aTickMadeThroughTheServiceIsInThePaidFileWithTheClockMoment() throws IOException {
        long gym = fixedCosts.create("Example Gym", Scope.PRIVATE, Money.eur(2500), Rhythm.MONTHLY, LocalDate.of(2026, 11, 1), null, null, null).id();
        fixedCosts.tick(gym);

        assertThat(rows("fixed_cost_paid.csv")).singleElement().satisfies(row -> assertThat(row).containsEntry("month", "2026-11")
                .containsEntry("ticked_at", "2026-11-15T10:00:00Z"));
    }

    @Test
    void monthRowsComeOutByFixedCostThenMonthNotByWhenTheyWereStored() throws IOException {
        long gym = fixedCosts.create("Example Gym", Scope.PRIVATE, Money.eur(2500), Rhythm.MONTHLY, LocalDate.of(2026, 1, 1), null, null, null).id();
        long energy = fixedCosts.create("Example Energy", Scope.PRIVATE, Money.eur(9000), Rhythm.MONTHLY, LocalDate.of(2026, 1, 1), null, null, null).id();
        insertMonthRow("fixed_cost_paid", "ticked_at", energy, "2026-09", "2026-11-01T08:00:00Z");
        insertMonthRow("fixed_cost_paid", "ticked_at", gym, "2027-01", "2026-11-02T08:00:00Z");
        insertMonthRow("fixed_cost_paid", "ticked_at", gym, "2026-09", "2026-11-03T08:00:00Z");
        insertMonthRow("fixed_cost_paid", "ticked_at", gym, "2026-10", "2026-11-04T08:00:00Z");

        assertThat(rows("fixed_cost_paid.csv")).extracting(r -> r.get("fixed_cost_id") + " " + r.get("month")).containsExactly(
                gym + " 2026-09", gym + " 2026-10", gym + " 2027-01", energy + " 2026-09");
    }

    @Test
    void aMatchedTransactionIsInTheMatchesFileWithItsTransactionId() throws IOException {
        long gym = fixedCosts.create("Example Gym", Scope.PRIVATE, Money.eur(2500), Rhythm.MONTHLY, LocalDate.of(2026, 10, 1), null, null, null).id();
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(-2500, "R1")));
        long transactionId = jdbc.sql("select id from transactions").query(Long.class).single();
        jdbc.sql("insert into fixed_cost_match (fixed_cost_id, month, transaction_id, matched_at) values (?, ?, ?, ?)")
                .params(gym, "2026-10", transactionId, "2026-10-11T08:00:00Z").update();

        assertThat(rows("fixed_cost_matches.csv")).singleElement().satisfies(row -> assertThat(row)
                .containsEntry("fixed_cost_id", Long.toString(gym)).containsEntry("fixed_cost", "Example Gym").containsEntry("month", "2026-10")
                .containsEntry("transaction_id", Long.toString(transactionId)).containsEntry("matched_at", "2026-10-11T08:00:00Z"));
        assertThat(rows("transactions.csv")).extracting(r -> r.get("id")).contains(Long.toString(transactionId));
    }

    @Test
    void aKeptPriceShowsItsAmountAndOneWithoutAnAmountLeavesBothFieldsEmpty() throws IOException {
        long gym = fixedCosts.create("Example Gym", Scope.PRIVATE, Money.eur(1000), Rhythm.MONTHLY, LocalDate.of(2026, 10, 1), null, null, null).id();
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(-1234, "R1"), booked(-1300, "R2")));
        List<Long> ids = jdbc.sql("select id from transactions order by id").query(Long.class).list();
        jdbc.sql("insert into fixed_cost_price_kept (fixed_cost_id, transaction_id, kept_at, amount_cents) values (?, ?, ?, ?)")
                .params(gym, ids.get(0), "2026-10-12T08:00:00Z", 1234).update();
        jdbc.sql("insert into fixed_cost_price_kept (fixed_cost_id, transaction_id, kept_at, amount_cents) values (?, ?, ?, null)")
                .params(gym, ids.get(1), "2026-10-13T08:00:00Z").update();

        List<Map<String, String>> rows = rows("fixed_cost_prices_kept.csv");

        assertThat(rows.get(0)).containsEntry("amount", "12.34").containsEntry("amount_cents", "1234").containsEntry("currency", "EUR")
                .containsEntry("kept_at", "2026-10-12T08:00:00Z").containsEntry("fixed_cost", "Example Gym")
                .containsEntry("transaction_id", Long.toString(ids.get(0)));
        assertThat(rows.get(1)).containsEntry("amount", "").containsEntry("amount_cents", "").containsEntry("currency", "EUR");
    }

    private long insertProposal(String name, String iban, String scope) {
        jdbc.sql("""
                insert into fixed_cost_proposal (group_key, scope, name, counterparty_name, counterparty_iban, name_key, amount_cents, currency,
                    rhythm, first_due, latest_booked, detected_at) values (?, ?, ?, ?, ?, ?, 2500, 'EUR', 'monthly', '2026-10-05', '2026-10-05',
                    '2026-11-01T08:00:00Z')""").params("key " + name, scope, name, name, iban, name.toLowerCase()).update();
        return jdbc.sql("select id from fixed_cost_proposal where group_key = ?").param("key " + name).query(Long.class).single();
    }

    @Test
    void aProposalThatAFixedCostNowHidesIsStillExportedWithItsCharges() throws IOException {
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(-2500, "R1")));
        long transactionId = jdbc.sql("select id from transactions").query(Long.class).single();
        long hidden = insertProposal("Example Gym", "NL80SHOP0000000102", "private");
        jdbc.sql("insert into fixed_cost_proposal_charge (proposal_id, transaction_id) values (?, ?)").params(hidden, transactionId).update();
        fixedCosts.create("Example Gym", Scope.PRIVATE, Money.eur(2500), Rhythm.MONTHLY, LocalDate.of(2026, 10, 5), "Example Gym",
                "NL80SHOP0000000102", null);
        assertThat(proposals.proposals()).as("hidden on the page").isEmpty();

        assertThat(rows("fixed_cost_proposals.csv")).singleElement().satisfies(row -> assertThat(row).containsEntry("id", Long.toString(hidden))
                .containsEntry("name", "Example Gym").containsEntry("scope", "private").containsEntry("counterparty", "Example Gym")
                .containsEntry("counterparty_iban", "NL80SHOP0000000102").containsEntry("amount", "25.00").containsEntry("amount_cents", "2500")
                .containsEntry("currency", "EUR").containsEntry("rhythm", "monthly").containsEntry("first_due", "2026-10-05")
                .containsEntry("latest_booked", "2026-10-05").containsEntry("detected_at", "2026-11-01T08:00:00Z"));
        assertThat(rows("fixed_cost_proposal_charges.csv")).containsExactly(
                Map.of("proposal_id", Long.toString(hidden), "transaction_id", Long.toString(transactionId)));
    }

    @Test
    void rejectionsComeOutByIdWithAnEmptyIbanWhenThereIsNone() throws IOException {
        long zebra = insertProposal("Zebra Club", null, "private");
        long alpha = insertProposal("Alpha Club", "NL53SHOP0000000103", "business");
        proposals.reject(zebra);
        proposals.reject(alpha);

        List<Map<String, String>> rows = rows("fixed_cost_rejections.csv");

        assertThat(rows).extracting(r -> r.get("name")).containsExactly("Zebra Club", "Alpha Club");
        assertThat(rows.get(0)).containsEntry("counterparty_iban", "").containsEntry("scope", "private").containsEntry("amount", "25.00")
                .containsEntry("amount_cents", "2500").containsEntry("currency", "EUR").containsEntry("rejected_at", "2026-11-15T10:00:00Z");
        assertThat(rows.get(1)).containsEntry("counterparty_iban", "NL53SHOP0000000103").containsEntry("scope", "business");
    }

    @Test
    void namesOfFixedCostTablesAreGuardedButMonthsAndMomentsAreNot() throws IOException {
        long odd = fixedCosts.create("=Odd", Scope.PRIVATE, Money.eur(2500), Rhythm.MONTHLY, LocalDate.of(2026, 10, 1), null, null, null).id();
        insertMonthRow("fixed_cost_paid", "ticked_at", odd, "2026-10", "2026-10-12T08:00:00Z");
        insertProposal("=Other", null, "private");

        assertThat(rows("fixed_cost_paid.csv").getFirst()).containsEntry("fixed_cost", "'=Odd").containsEntry("month", "2026-10")
                .containsEntry("ticked_at", "2026-10-12T08:00:00Z");
        assertThat(rows("fixed_cost_proposals.csv").getFirst()).containsEntry("name", "'=Other").containsEntry("amount", "25.00");
    }

    @Test
    void removingAFixedCostTakesItsTicksAndLinksOutOfTheNextExport() throws IOException {
        long gym = fixedCosts.create("Example Gym", Scope.PRIVATE, Money.eur(2500), Rhythm.MONTHLY, LocalDate.of(2026, 11, 1), null, null, null).id();
        fixedCosts.tick(gym);
        assertThat(rows("fixed_cost_paid.csv")).hasSize(1);

        fixedCosts.remove(gym);

        assertThat(rows("fixed_cost_paid.csv")).isEmpty();
    }

    @Test
    void afterTaxValuesAndTheirReservedLinesKeepTheSourcesOrder() throws IOException {
        Instant received = Instant.parse("2026-11-14T08:00:00Z");
        Mockito.when(afterTax.history()).thenReturn(List.of(
                new AfterTaxValue(1, received, Instant.parse("2026-11-14T07:59:00Z"), 500000, 800000L, false,
                        List.of(new AfterTaxValue.Reserved("VAT", 200000), new AfterTaxValue.Reserved("-tax", 100000))),
                new AfterTaxValue(2, received.plusSeconds(3600), Instant.parse("2026-11-14T08:59:00Z"), 450000, null, true, List.of())));

        List<Map<String, String>> values = rows("after_tax_values.csv");
        List<Map<String, String>> reserved = rows("after_tax_reserved.csv");

        assertThat(values).hasSize(2);
        assertThat(values.get(0)).containsEntry("available", "5000.00").containsEntry("available_cents", "500000")
                .containsEntry("gross_balance", "8000.00").containsEntry("gross_balance_cents", "800000").containsEntry("mismatch", "no")
                .containsEntry("received_at", "2026-11-14T08:00:00Z").containsEntry("as_of", "2026-11-14T07:59:00Z");
        assertThat(values.get(1)).containsEntry("gross_balance", "").containsEntry("gross_balance_cents", "").containsEntry("mismatch", "yes");
        assertThat(reserved).extracting(r -> r.get("value_id") + "/" + r.get("position") + "/" + r.get("label"))
                .containsExactly("1/0/VAT", "1/1/'-tax");
        assertThat(reserved.get(1)).containsEntry("amount", "1000.00").containsEntry("amount_cents", "100000").containsEntry("currency", "EUR");
    }

    // ----- format edges

    @Test
    void aTextFieldThatLooksLikeAFormulaIsGuardedButANegativeAmountIsNot() throws IOException {
        reservations.create("=Holiday", Scope.PRIVATE, Money.eur(20000), LocalDate.of(2027, 2, 1), false, Money.eur(0));
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(-1234, "R1")));

        assertThat(rows("reservations.csv").getFirst()).containsEntry("name", "'=Holiday");
        assertThat(rows("transactions.csv").getFirst()).containsEntry("amount", "-12.34").containsEntry("amount_cents", "-1234");
    }

    @Test
    void aNameWithACommaAQuoteOrALineBreakIsQuotedAndReadsBack() throws IOException {
        accounts.addManual("Sam's \"joint\", account\nline two", Scope.PRIVATE, Kind.CURRENT, "");

        assertThat(rows("accounts.csv").get(1)).containsEntry("name", "Sam's \"joint\", account\nline two");
        assertThat(new String(entries().get("accounts.csv"), StandardCharsets.UTF_8)).contains("\"Sam's \"\"joint\"\", account\nline two\"");
    }

    @Test
    void momentsAreUtcWithAZ() throws IOException {
        reservations.create("Insurance", Scope.PRIVATE, Money.eur(60000), LocalDate.of(2027, 3, 1), false, Money.eur(0));

        assertThat(rows("reservations.csv").getFirst().get("created_at")).endsWith("Z");
    }

    @Test
    void theFileNameHasTheDay() {
        assertThat(export.fileName()).isEqualTo("finances-export-2026-11-15.zip");
    }

    // ----- what must not happen

    @Test
    void noNameIbanOrAmountOfTheDataIsWrittenToTheLog() throws IOException {
        accounts.addBalance(everyday.id(), Money.eur(123456), DAY);
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(-98765, "R1")));
        reservations.create("SecretReservation", Scope.PRIVATE, Money.eur(60000), LocalDate.of(2027, 3, 1), false, Money.eur(0));
        long secretCost = fixedCosts.create("SecretFixedCost", Scope.PRIVATE, Money.eur(77701), Rhythm.MONTHLY, LocalDate.of(2026, 10, 1),
                null, null, null).id();
        insertMonthRow("fixed_cost_paid", "ticked_at", secretCost, "2026-10", "2026-10-12T08:00:00Z");
        long secretProposal = insertProposal("SecretProposal", "NL80SHOP0000000102", "private");
        proposals.reject(secretProposal);
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        Level before = root.getLevel();
        ListAppender<ILoggingEvent> log = new ListAppender<>();
        log.start();
        root.addAppender(log);
        root.setLevel(Level.DEBUG);
        try {
            zip();
        } finally {
            root.detachAppender(log);
            root.setLevel(before);
        }

        String logged = log.list.stream().map(ILoggingEvent::getFormattedMessage).reduce("", (a, b) -> a + "\n" + b);
        assertThat(logged).doesNotContain("Everyday").doesNotContain("NL51XMPL").doesNotContain("SecretReservation")
                .doesNotContain("Corner Grocery").doesNotContain("SecretFixedCost").doesNotContain("SecretProposal")
                .doesNotContain("NL80SHOP").doesNotContain("777.01").doesNotContain("77701").doesNotContain("987.65").doesNotContain("98765").doesNotContain("1234.56");
    }
}
