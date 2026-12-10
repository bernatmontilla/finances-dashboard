package finances.backup;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.CleaningService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.DebtKind;
import finances.accounts.DebtService;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionFilter;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.accounts.TransferService;
import finances.money.Money;
import finances.categories.CategoryService;
import finances.categories.SplitParts;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** The transactions CSV (issue #103) on a real migrated SQLite file. Fictional data only. */
class TransactionExportTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-15T10:00:00Z"), ZoneOffset.UTC);
    private static final LocalDate DAY = LocalDate.of(2026, 10, 10);

    private AccountService accounts;
    private TransactionService transactions;
    private CategoryService categories;
    private TransferService transfers;
    private TransactionExport export;
    private JdbcClient jdbc;
    private SQLiteDataSource dataSource;
    private DataSourceTransactionManager manager;
    private Account everyday;
    private Account business;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        config.setJournalMode(SQLiteConfig.JournalMode.WAL);
        config.setBusyTimeout(1000);
        dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        manager = new DataSourceTransactionManager(dataSource);
        accounts = new AccountService(jdbc, CLOCK);
        transactions = new TransactionService(jdbc, CLOCK, manager);
        transfers = new TransferService(jdbc, CLOCK, manager);
        categories = new CategoryService(jdbc, CLOCK, manager, new CleaningService(jdbc, manager), transfers);
        debts = new DebtService(jdbc, CLOCK, accounts);
        export = new TransactionExport(transactions, categories, transfers, accounts, debts, manager);
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        business = accounts.addManual("Company", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003");
    }

    private static DeliveredTransaction booked(LocalDate date, long cents, String counterparty, String description, String reference) {
        return new DeliveredTransaction(date, null, cents, "EUR", counterparty, "NL10SHOP0000000101", description,
                TransactionStatus.BOOKED, reference, "raw");
    }

    private void deliver(Account account, DeliveredTransaction... batch) {
        transactions.deliver(account.id(), Source.CSV, List.of(batch));
    }

    private DebtService debts;

    /** The same row paid to another IBAN: a debt only suggests the rows that go to its lender. */
    private static DeliveredTransaction toIban(DeliveredTransaction t, String iban) {
        return new DeliveredTransaction(t.bookingDate(), t.valueDate(), t.amountCents(), t.currency(), t.counterpartyName(), iban, t.description(),
                t.status(), t.reference(), t.raw());
    }

    private long idOf(String reference) {
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    private long category(String name) {
        return categories.categories().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow().id();
    }

    private byte[] bytes(TransactionFilter filter) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        export.write(filter, out);
        return out.toByteArray();
    }

    /** The records after the header, each as column name to value. */
    private List<Map<String, String>> rows(TransactionFilter filter) throws IOException {
        List<List<String>> records = CsvWriterTest.parse(new String(bytes(filter), StandardCharsets.UTF_8).substring(1));
        List<String> header = records.getFirst();
        List<Map<String, String>> rows = new ArrayList<>();
        for (List<String> record : records.subList(1, records.size())) {
            Map<String, String> row = new java.util.LinkedHashMap<>();
            for (int i = 0; i < header.size(); i++) {
                row.put(header.get(i), record.get(i));
            }
            rows.add(row);
        }
        return rows;
    }

    @Test
    void theFileIsUtf8WithAByteOrderMarkAndTheHeaderIsExactlyTheDocumentedColumns() throws IOException {
        byte[] file = bytes(TransactionFilter.none());

        assertThat(file).startsWith(0xEF, 0xBB, 0xBF);
        assertThat(new String(file, StandardCharsets.UTF_8)).isEqualTo("﻿id,booking_date,value_date,account,scope,status,amount,"
                + "amount_cents,currency,counterparty,counterparty_iban,description,category,split_parts,transfer,note,"
                + "delivered_counterparty,delivered_description,advances,no_category_parts,removed,debt\r\n");
    }

    @Test
    void aRowHasTheTransactionsFieldsAsDecimalEurosAndCents() throws IOException {
        deliver(everyday, booked(DAY, -1234, "Corner Grocery", "Weekly groceries", "R1"));
        long id = idOf("R1");
        transactions.setNote(id, "line one, \"quoted\"\nline two");
        categories.setHand(id, category("Groceries"));

        List<Map<String, String>> rows = rows(TransactionFilter.none());

        assertThat(rows).hasSize(1);
        Map<String, String> row = rows.getFirst();
        assertThat(row).containsEntry("id", Long.toString(id)).containsEntry("booking_date", "2026-10-10").containsEntry("value_date", "")
                .containsEntry("account", "Everyday").containsEntry("scope", "private").containsEntry("status", "booked")
                .containsEntry("amount", "-12.34").containsEntry("amount_cents", "-1234").containsEntry("currency", "EUR")
                .containsEntry("counterparty_iban", "NL10SHOP0000000101").containsEntry("category", "Groceries")
                .containsEntry("split_parts", "").containsEntry("transfer", "no")
                .containsEntry("note", "line one, \"quoted\"\nline two")
                .containsEntry("delivered_counterparty", "Corner Grocery").containsEntry("delivered_description", "Weekly groceries");
        assertThat(row.get("counterparty")).isEqualToIgnoringCase("Corner Grocery");
    }

    @Test
    void anExpenseOfTheBookkeepingSourceIsListedWithTheScopePrivateAndTheColumnsAreUnchanged() throws IOException {
        Account bookkeeping = accounts.ensureBookkeepingAccount();
        transactions.deliverFromBookkeeping(bookkeeping.id(), List.of(new DeliveredTransaction(DAY, null, -1234, "EUR", "Corner Grocery", null,
                "Groceries", TransactionStatus.BOOKED, "exp-1", "{}")), DAY.minusDays(30), finances.accounts.Removal.GUARDED);

        List<Map<String, String>> rows = rows(new TransactionFilter(null, bookkeeping.id(), null, null, null, null, null, null));

        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst()).containsEntry("scope", "private").containsEntry("account", AccountService.BOOKKEEPING_ACCOUNT_NAME)
                .containsEntry("amount_cents", "-1234").containsEntry("status", "booked").containsEntry("delivered_counterparty", "Corner Grocery");
        assertThat(rows.getFirst().keySet()).containsExactlyElementsOf(TransactionExport.COLUMNS);
        assertThat(rows(new TransactionFilter(null, null, Scope.PRIVATE, null, null, null, null, null))).hasSize(1);
    }

    @Test
    void aTextFieldThatLooksLikeAFormulaIsGuardedButTheAmountIsNot() throws IOException {
        deliver(everyday, booked(DAY, -1234, "=HYPERLINK(\"x\")", "-minus start", "R1"));

        String file = new String(bytes(TransactionFilter.none()), StandardCharsets.UTF_8);

        assertThat(file).contains(",-12.34,-1234,EUR,").contains("'=HYPERLINK").contains("'-minus start").doesNotContain(",=HYPERLINK");
    }

    @Test
    void everyRowIsThereOnceInThePagesOrderEvenWhenManyShareOneBookingDay() throws IOException {
        List<DeliveredTransaction> batch = new ArrayList<>();
        for (int i = 0; i < 450; i++) {
            batch.add(booked(DAY, -100 - i, "Corner Grocery", "same day " + i, "S" + i));
        }
        batch.add(booked(DAY.plusDays(1), -500, "Corner Grocery", "newer", "N1"));
        batch.add(booked(DAY.minusDays(1), -600, "Corner Grocery", "older", "O1"));
        deliver(everyday, batch.toArray(new DeliveredTransaction[0]));

        List<String> exported = rows(TransactionFilter.none()).stream().map(r -> r.get("id")).toList();
        List<String> listed = new ArrayList<>();
        for (int page = 0; ; page++) {
            var found = transactions.search(TransactionFilter.none(), page);
            found.items().forEach(t -> listed.add(Long.toString(t.id())));
            if (!found.hasNext()) {
                break;
            }
        }

        assertThat(exported).hasSize(452).doesNotHaveDuplicates().isEqualTo(listed);
    }

    @Test
    void aSplitHasNoCategoryAndItsPartsInOrderAddingUpToTheAmount() throws IOException {
        deliver(everyday, booked(DAY, -10000, "Corner Grocery", "big shop", "X1"));
        long id = idOf("X1");
        categories.setSplit(id, List.of(new SplitParts.Row(Long.toString(category("Groceries")), "60.00", ""),
                new SplitParts.Row(Long.toString(category("Eating out")), "30.00", ""),
                new SplitParts.Row(Long.toString(category("Energy")), "10.00", "")));

        Map<String, String> row = rows(TransactionFilter.none()).getFirst();

        assertThat(row.get("category")).isEmpty();
        assertThat(row.get("split_parts")).isEqualTo("Groceries: -60.00; Eating out: -30.00; Energy: -10.00");
        assertThat(row.get("amount")).isEqualTo("-100.00");
    }

    @Test
    void theColumnsEndWithDebtAndTheEarlierOnesAreUnchanged() {
        assertThat(TransactionExport.COLUMNS).containsExactly("id", "booking_date", "value_date", "account", "scope", "status", "amount",
                "amount_cents", "currency", "counterparty", "counterparty_iban", "description", "category", "split_parts", "transfer", "note",
                "delivered_counterparty", "delivered_description", "advances", "no_category_parts", "removed", "debt");
    }

    @Test
    void theDebtColumnNamesTheDebtAConfirmedLinkPointsToAndIsEmptyForEveryOtherRow() throws IOException {
        Account loan = accounts.addManual("Car loan", Scope.PRIVATE, Kind.DEBT, "NL67XMPL0000000004");
        debts.addTerms(loan.id(), DebtKind.GENERAL, DAY.minusMonths(3), 6_000, Money.parse("200.00"));
        Account other = accounts.addManual("=Odd loan", Scope.PRIVATE, Kind.DEBT, "NL67XMPL0000000005");
        debts.addTerms(other.id(), DebtKind.GENERAL, DAY.minusMonths(3), 6_000, Money.parse("200.00"));
        accounts.addBalance(loan.id(), Money.parse("5000.00"), DAY.minusDays(40)); // a suggestion needs a balance to start from
        accounts.addBalance(other.id(), Money.parse("5000.00"), DAY.minusDays(40));
        deliver(everyday, toIban(booked(DAY, -20000, "Example Bank", "linked", "D1"), "NL67XMPL0000000004"),
                toIban(booked(DAY, -20000, "Example Bank", "proposed only", "D2"), "NL67XMPL0000000004"),
                toIban(booked(DAY, -20000, "Example Bank", "linked formula", "D3"), "NL67XMPL0000000005"), booked(DAY, 5000, "Example Bank", "money in", "D4"));
        debts.link(loan.id(), idOf("D1"));
        debts.link(other.id(), idOf("D3"));
        jdbc.sql("insert into debt_link_rejection (account_id, transaction_id, rejected_at) values (?, ?, '2026-11-01T00:00:00Z')")
                .params(loan.id(), idOf("D2")).update();

        Map<String, String> byDescription = new java.util.HashMap<>();
        rows(TransactionFilter.none()).forEach(r -> byDescription.put(r.get("description"), r.get("debt")));

        assertThat(byDescription).containsEntry("linked", "Car loan").containsEntry("proposed only", "").containsEntry("money in", "")
                .containsEntry("linked formula", "'=Odd loan");
        // The earlier columns of a linked row are what they were.
        assertThat(rows(TransactionFilter.none()).stream().filter(r -> r.get("description").equals("linked")).findFirst().orElseThrow())
                .containsEntry("amount_cents", "-20000").containsEntry("removed", "no");
    }

    @Test
    void aTransactionTheSourceStoppedReportingIsRemovedYesAndEveryOtherNo() throws IOException {
        deliver(everyday, booked(DAY, -1234, "Corner Grocery", "kept", "G1"), booked(DAY, -500, "Corner Grocery", "gone", "G2"));
        jdbc.sql("update transactions set no_longer_reported_at = '2026-11-14T08:00:00Z' where reference = 'G2'").update();

        List<Map<String, String>> rows = rows(TransactionFilter.none());

        assertThat(rows).extracting(r -> r.get("description") + "/" + r.get("removed")).containsExactlyInAnyOrder("kept/no", "gone/yes");
    }

    @Test
    void aDinnerHasItsCategoryPartInSplitPartsAndItsAdvancedPartsInAdvancesAndARowWithoutAdvancesHasNone() throws IOException {
        deliver(everyday, booked(DAY, -9000, "Corner Grocery", "dinner for three", "D1"), booked(DAY, -1000, "Corner Grocery", "bread", "D2"));
        long id = idOf("D1");
        categories.setSplit(id, List.of(new SplitParts.Row(Long.toString(category("Eating out")), "30.00", ""),
                new SplitParts.Row("", "Robin Example", "30.00", ""), new SplitParts.Row("", "Alex Sample", "", "")));

        List<Map<String, String>> rows = rows(TransactionFilter.none());

        assertThat(rows).filteredOn(r -> r.get("delivered_description").equals("dinner for three")).singleElement().satisfies(r -> assertThat(r)
                .containsEntry("category", "").containsEntry("split_parts", "Eating out: -30.00")
                .containsEntry("advances", "Robin Example: -30.00; Alex Sample: -30.00").containsEntry("amount", "-90.00"));
        assertThat(rows).filteredOn(r -> r.get("delivered_description").equals("bread")).singleElement()
                .satisfies(r -> assertThat(r).containsEntry("advances", "").containsEntry("split_parts", ""));
    }

    @Test
    void noCategoryPartsAreListedByAmountInTheirOwnColumnAndSplitPartsStayCategoryOnly() throws IOException {
        deliver(everyday, booked(DAY, -9000, "Corner Grocery", "mixed", "N1"), booked(DAY, -1000, "Corner Grocery", "bread", "N2"));
        categories.setSplit(idOf("N1"), List.of(new SplitParts.Row(Long.toString(category("Eating out")), "30.00", ""),
                new SplitParts.Row("none", "", "10.00", "cash"), new SplitParts.Row("none", "", "", "")));

        List<Map<String, String>> rows = rows(TransactionFilter.none());

        assertThat(rows).filteredOn(r -> r.get("delivered_description").equals("mixed")).singleElement().satisfies(r -> assertThat(r)
                .containsEntry("split_parts", "Eating out: -30.00").containsEntry("no_category_parts", "-10.00; -50.00").containsEntry("advances", ""));
        assertThat(rows).filteredOn(r -> r.get("delivered_description").equals("bread")).singleElement()
                .satisfies(r -> assertThat(r).containsEntry("no_category_parts", ""));
    }

    @Test
    void aPersonThatStartsLikeAFormulaIsGuardedInTheAdvancesColumn() throws IOException {
        deliver(everyday, booked(DAY, -6000, "Corner Grocery", "dinner", "D3"));
        categories.setSplit(idOf("D3"), List.of(new SplitParts.Row("", "=cmd", "30.00", ""), new SplitParts.Row(Long.toString(category("Eating out")), "", "")));

        assertThat(rows(TransactionFilter.none()).getFirst().get("advances")).isEqualTo("'=cmd: -30.00");
    }

    @Test
    void aTransferIsMarkedAndHasNoCategoryAndNotATransferIsNo() throws IOException {
        deliver(everyday, booked(DAY, -5000, "Sam Voorbeeld", "to savings", "T1"), booked(DAY, -700, "Corner Grocery", "shop", "T2"));
        // The owner's category stays underneath a transfer (hard rule 10) but a transfer has none to show.
        categories.setHand(idOf("T1"), category("Groceries"));
        transfers.markTransfer(idOf("T1"));
        transfers.markNotTransfer(idOf("T2"));

        List<Map<String, String>> rows = rows(TransactionFilter.none());

        assertThat(rows).filteredOn(r -> r.get("delivered_description").equals("to savings")).singleElement()
                .satisfies(r -> assertThat(r).containsEntry("transfer", "yes").containsEntry("category", ""));
        assertThat(rows).filteredOn(r -> r.get("delivered_description").equals("shop")).singleElement()
                .satisfies(r -> assertThat(r).containsEntry("transfer", "no"));
    }

    @Test
    void aPendingRowIsMarkedPendingAndAnUnderivedRowFallsBackToTheDeliveredFields() throws IOException {
        deliver(everyday, new DeliveredTransaction(DAY, null, -4500, "EUR", "Example Insurance", null, "Premium", TransactionStatus.PENDING,
                null, "raw"));
        jdbc.sql("update transactions set clean_description = null, clean_counterparty = null, clean_counterparty_iban = null").update();

        Map<String, String> row = rows(TransactionFilter.none()).getFirst();

        assertThat(row).containsEntry("status", "pending").containsEntry("counterparty", "Example Insurance")
                .containsEntry("description", "Premium").containsEntry("counterparty_iban", "");
    }

    @Test
    void theBookedNonTransferAmountsAddUpToThePagesTotalsForTheEmptyFilterAndForAnAccountAndMonth() throws IOException {
        deliver(everyday, booked(DAY, -1234, "Corner Grocery", "a", "A1"), booked(DAY, 123456, "Example Client BV", "b", "A2"),
                booked(DAY, -5000, "Sam Voorbeeld", "own", "A3"), booked(DAY.plusMonths(1), -999, "Example Gym", "next month", "A4"),
                new DeliveredTransaction(DAY, null, -4500, "EUR", "Example Insurance", null, "pending", TransactionStatus.PENDING, null, "raw"));
        deliver(business, booked(DAY, -2000, "Example Energy", "c", "B1"));
        transfers.markTransfer(idOf("A3"));

        for (TransactionFilter filter : List.of(TransactionFilter.none(),
                new TransactionFilter(null, everyday.id(), null, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), null, null, null))) {
            List<Map<String, String>> counted = rows(filter).stream()
                    .filter(r -> r.get("status").equals("booked") && r.get("transfer").equals("no")).toList();
            long incoming = counted.stream().mapToLong(r -> Long.parseLong(r.get("amount_cents"))).filter(c -> c > 0).sum();
            long outgoing = counted.stream().mapToLong(r -> Long.parseLong(r.get("amount_cents"))).filter(c -> c < 0).sum();

            assertThat(incoming).isEqualTo(transactions.totals(filter).incoming().cents());
            assertThat(outgoing).isEqualTo(transactions.totals(filter).outgoing().cents());
        }
    }

    @Test
    void aCategoryFilterExportsOnlyTheRowsThePageLists() throws IOException {
        deliver(everyday, booked(DAY, -1234, "Corner Grocery", "a", "A1"), booked(DAY, -2000, "Example Gym", "b", "A2"));
        categories.setHand(idOf("A1"), category("Groceries"));

        List<Map<String, String>> rows = rows(new TransactionFilter(null, null, null, null, null, null, null, null, category("Groceries")));

        assertThat(rows).extracting(r -> r.get("delivered_description")).containsExactly("a");
    }

    // ----- one snapshot (issue #522)

    private static SQLiteConfig walConfig() {
        SQLiteConfig config = new SQLiteConfig();
        config.setJournalMode(SQLiteConfig.JournalMode.WAL);
        config.setBusyTimeout(1000);
        return config;
    }

    /** A second data source on the same file: a writer that is not the export's own connection. */
    private JdbcClient viaTheOtherConnection() {
        SQLiteDataSource second = new SQLiteDataSource(walConfig());
        second.setUrl(dataSource.getUrl());
        return JdbcClient.create(second);
    }

    @Test
    void aChangeCommittedBetweenTwoBatchesDoesNotShowInALaterBatch() throws IOException {
        for (int i = 0; i < 450; i++) {
            deliver(everyday, booked(DAY.minusDays(i % 300), -100 - i, "Corner Grocery", "Row " + i, "R" + i));
        }
        TransactionService spied = org.mockito.Mockito.spy(transactions);
        int[] batches = {0};
        org.mockito.Mockito.doAnswer(call -> {
            Object batch = call.callRealMethod();
            if (++batches[0] == 1) {
                JdbcClient second = viaTheOtherConnection();
                second.sql("update transactions set amount_cents = -99999 where reference = 'R449'").update();
                second.sql("delete from transactions where reference = 'R0'").update();
            }
            return batch;
        }).when(spied).exportBatch(org.mockito.Mockito.any(), org.mockito.Mockito.any(), org.mockito.Mockito.anyInt());
        TransactionExport shared = new TransactionExport(spied, categories, transfers, accounts, debts, manager);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        shared.write(TransactionFilter.none(), out);
        List<List<String>> records = CsvWriterTest.parse(new String(out.toByteArray(), StandardCharsets.UTF_8).substring(1));
        List<String> cents = records.subList(1, records.size()).stream().map(r -> r.get(TransactionExport.COLUMNS.indexOf("amount_cents"))).toList();

        assertThat(batches[0]).isGreaterThan(2);
        assertThat(cents).hasSize(450).contains("-100").doesNotContain("-99999");
        // The commit did go through: the next file shows the new state.
        assertThat(rows(TransactionFilter.none())).hasSize(449);
    }

    @Test
    void theExportWritesNothingAndLeavesNoTransactionOpen() throws IOException {
        deliver(everyday, booked(DAY, -1234, "Corner Grocery", "Weekly groceries", "R1"));
        String count = "select (select count(*) from transactions) + (select count(*) from account) + (select count(*) from balance)";
        long rowsBefore = viaTheOtherConnection().sql(count).query(Long.class).single();
        long versionBefore = viaTheOtherConnection().sql("pragma data_version").query(Long.class).single();

        bytes(TransactionFilter.none());

        assertThat(viaTheOtherConnection().sql(count).query(Long.class).single()).isEqualTo(rowsBefore);
        assertThat(viaTheOtherConnection().sql("pragma data_version").query(Long.class).single()).isEqualTo(versionBefore);
        assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
    }

    @Test
    void aFailureWhileWritingThrowsTheIoExceptionAndLeavesNoTransactionOpen() {
        deliver(everyday, booked(DAY, -1234, "Corner Grocery", "Weekly groceries", "R1"));
        java.io.OutputStream failing = new java.io.OutputStream() {
            @Override
            public void write(int b) throws IOException {
                throw new IOException("the browser went away");
            }
        };

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> export.write(TransactionFilter.none(), failing))
                .isInstanceOf(IOException.class).hasMessage("the browser went away");
        assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        assertThat(jdbc.sql("select count(*) from transactions").query(Long.class).single()).isEqualTo(1L);
    }
}
