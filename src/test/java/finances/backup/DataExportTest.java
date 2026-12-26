package finances.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.spi.ILoggingEvent;
import finances.LogCapture;
import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.AsOfBasis;
import finances.accounts.DebtService;
import finances.accounts.InvestmentService;
import finances.accounts.SavingsGoalService;
import finances.accounts.CleaningService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.IncomeProposalService;
import finances.accounts.FixedCostProposalService;
import finances.accounts.FixedCostService;
import finances.accounts.IncomeKind;
import finances.accounts.IncomeService;
import finances.accounts.Kind;
import finances.accounts.ReservationService;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionFilter;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.accounts.TransferService;
import finances.categories.BudgetService;
import finances.categories.CategoryService;
import finances.categories.CategoryService.RuleInput;
import finances.categories.SplitParts;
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
import java.time.YearMonth;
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
    private finances.sync.BusinessFixedCostsService businessFixedCosts;
    private IncomeService income;
    private BudgetService budgets;
    private TransferService transfers;
    private DataExport export;
    private finances.sync.NotificationService notifications;
    private TransactionExport transactionExport;
    private JdbcClient jdbc;
    private DatabaseGate gate;
    private DataSourceTransactionManager manager;
    private GatedDataSource dataSource;
    /** A second, ungated route to the same file: what a sync or an import commits through while an export runs. */
    private SQLiteDataSource other;
    private Account everyday;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        config.setJournalMode(SQLiteConfig.JournalMode.WAL);
        config.setBusyTimeout(1000);
        SQLiteDataSource raw = new SQLiteDataSource(config);
        raw.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        other = raw;
        gate = new DatabaseGate();
        dataSource = new GatedDataSource(raw, gate);
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        manager = new DataSourceTransactionManager(dataSource);
        accounts = new AccountService(jdbc, CLOCK);
        transactions = new TransactionService(jdbc, CLOCK, manager);
        transfers = new TransferService(jdbc, CLOCK, manager);
        categories = new CategoryService(jdbc, CLOCK, manager, new CleaningService(jdbc, manager), transfers);
        reservations = new ReservationService(jdbc, CLOCK, accounts, transactions);
        fixedCosts = new FixedCostService(jdbc, CLOCK, accounts, transactions);
        proposals = new FixedCostProposalService(jdbc, CLOCK, accounts, manager);
        afterTax = Mockito.mock(AfterTaxService.class);
        Mockito.when(afterTax.history()).thenReturn(List.of());
        businessFixedCosts = Mockito.mock(finances.sync.BusinessFixedCostsService.class);
        Mockito.when(businessFixedCosts.costs()).thenReturn(List.of());
        Mockito.when(businessFixedCosts.appliedAsOf()).thenReturn(java.util.Optional.empty());
        transactionExport = new TransactionExport(transactions, categories, transfers, accounts, new DebtService(jdbc, CLOCK, accounts), manager);
        income = new IncomeService(jdbc, CLOCK, accounts, transactions);
        budgets = new BudgetService(jdbc, CLOCK, manager, accounts, transactions, BudgetService.DEFAULT_NEAR_PERCENT);
        notifications = new finances.sync.NotificationService(jdbc, new finances.outbound.NtfyClient(null, null, "", ""), CLOCK, manager);
        export = exportOver(accounts);
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
    }

    // ----- helpers

    private DataExport exportOver(AccountService over) {
        return new DataExport(over, new InvestmentService(jdbc, CLOCK, accounts), new SavingsGoalService(jdbc, CLOCK, accounts), new DebtService(jdbc, CLOCK, accounts), new finances.settings.ThemeService(jdbc, CLOCK), new finances.settings.OptionalPages(jdbc), new finances.settings.SetupListService(jdbc, CLOCK), new finances.settings.BusinessInNetWorth(jdbc), new finances.settings.TodayLayout(jdbc), new finances.settings.AutomationSettings(jdbc, CLOCK), new finances.categories.InboxStartService(jdbc, CLOCK), notifications, categories, reservations, fixedCosts, proposals, afterTax, income, budgets, transfers,
                new finances.accounts.OwnIbanService(jdbc, CLOCK, manager, transfers), transactionExport, new finances.accounts.IncomeProposalService(jdbc, CLOCK, accounts, manager), businessFixedCosts, CLOCK, manager);
    }

    private byte[] zip() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        export.write(out);
        return out.toByteArray();
    }

    private Map<String, byte[]> entries() throws IOException {
        return entriesOf(zip());
    }

    private static Map<String, byte[]> entriesOf(byte[] zip) throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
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
    void theZipHoldsTheFortyFiveEntriesInOrderEachWithAByteOrderMarkCrlfAndTheDocumentedHeader() throws IOException {
        Map<String, byte[]> entries = entries();

        assertThat(entries.keySet()).containsExactly("transactions.csv", "accounts.csv", "balances.csv", "categories.csv", "rules.csv",
                "reservations.csv", "fixed_costs.csv", "after_tax_values.csv", "after_tax_reserved.csv", "fixed_cost_paid.csv",
                "fixed_cost_unpaid.csv", "fixed_cost_skipped.csv", "fixed_cost_matches.csv", "fixed_cost_prices_kept.csv",
                "fixed_cost_proposals.csv", "fixed_cost_proposal_charges.csv", "fixed_cost_rejections.csv", "income_sources.csv",
                "income_expected.csv", "income_choices.csv", "budgets.csv", "transfer_choices.csv", "transfer_rejections.csv", "splits.csv",
                "split_parts.csv", "category_choices.csv", "review_skips.csv", "investment_flows.csv", "savings_goals.csv", "debts.csv", "debt_terms.csv", "appearance.csv", "inbox_start.csv",
                "notification_settings.csv", "notification_switches.csv", "advances.csv", "advance_settlements.csv",
                "fixed_cost_proposal_exclusions.csv", "debt_lenders.csv", "debt_links.csv", "debt_link_rejections.csv", "split_no_category_parts.csv", "debt_fixed_costs.csv", "own_ibans.csv", "no_category_marks.csv", "income_pauses.csv",
                "income_proposals.csv", "income_proposal_charges.csv", "income_rejections.csv", "business_fixed_costs.csv", "investment_flow_rejections.csv", "automation_settings.csv");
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
                "fixed_cost_rejections.csv", "income_sources.csv", "income_expected.csv", "income_choices.csv", "budgets.csv",
                "transfer_choices.csv", "transfer_rejections.csv", "splits.csv", "split_parts.csv",
                "category_choices.csv", "review_skips.csv", "investment_flows.csv", "savings_goals.csv", "debts.csv", "debt_terms.csv",
                "advances.csv", "advance_settlements.csv", "fixed_cost_proposal_exclusions.csv", "debt_lenders.csv", "debt_links.csv", "debt_link_rejections.csv", "split_no_category_parts.csv", "debt_fixed_costs.csv", "own_ibans.csv", "no_category_marks.csv", "income_pauses.csv",
                "income_proposals.csv", "income_proposal_charges.csv", "income_rejections.csv", "business_fixed_costs.csv", "investment_flow_rejections.csv")) {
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
    void savingsGoalsAreAFileWithStoredColumnsOnly() throws IOException {
        Account savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "");
        accounts.addBalance(savings.id(), Money.parse("1234.56"), DAY);
        SavingsGoalService goals = new SavingsGoalService(jdbc, CLOCK, accounts);
        goals.add(savings.id(), "=New bike", Money.parse("1000.00"), DAY.plusMonths(7), Money.parse("500.00"));
        goals.add(savings.id(), "Holiday", Money.parse("1200.00"), null, Money.parse("600.00"));

        List<Map<String, String>> rows = rows("savings_goals.csv");

        assertThat(DataExport.ENTRIES).contains("savings_goals.csv");
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0)).containsEntry("account", "Savings").containsEntry("name", "'=New bike").containsEntry("target", "1000.00")
                .containsEntry("target_cents", "100000").containsEntry("currency", "EUR").containsEntry("target_date", DAY.plusMonths(7).toString())
                .containsEntry("share", "500.00").containsEntry("share_cents", "50000").containsEntry("status", "active")
                .containsEntry("created_at", "2026-11-15T10:00:00Z").containsEntry("changed_at", "");
        assertThat(rows.get(1)).containsEntry("target_date", "");
    }

    @Test
    void depositsAndWithdrawalsAreAFileWithSignedDecimalEurosAndCents() throws IOException {
        Account fund = accounts.addManual("Fund", Scope.PRIVATE, Kind.INVESTMENT, "");
        InvestmentService investments = new InvestmentService(jdbc, CLOCK, accounts);
        investments.addFlow(fund.id(), finances.accounts.InvestmentFlow.Direction.DEPOSIT, Money.parse("1.000,00"), DAY);
        investments.addFlow(fund.id(), finances.accounts.InvestmentFlow.Direction.WITHDRAWAL, Money.parse("200,50"), DAY.plusDays(1));

        List<Map<String, String>> rows = rows("investment_flows.csv");

        assertThat(DataExport.ENTRIES).containsSubsequence("review_skips.csv", "investment_flows.csv", "debts.csv", "debt_terms.csv");
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0)).containsEntry("account", "Fund").containsEntry("flow_date", "2026-10-10").containsEntry("direction", "deposit")
                .containsEntry("amount", "1000.00").containsEntry("amount_cents", "100000").containsEntry("currency", "EUR");
        assertThat(rows.get(1)).containsEntry("direction", "withdrawal").containsEntry("amount", "-200.50").containsEntry("amount_cents", "-20050");
        assertThat(rows.get(1).get("entered_at")).isEqualTo("2026-11-15T10:00:00Z");
    }

    @Test
    void aFlowConfirmedFromATransferNamesItsTransactionAndARejectedTransferHasAFileOfItsOwn() throws IOException {
        Account fund = accounts.addManual("Fund", Scope.PRIVATE, Kind.INVESTMENT, "NL24XMPL0000000002");
        InvestmentService investments = new InvestmentService(jdbc, CLOCK, accounts);
        finances.accounts.InvestmentFlowProposals flowProposals = new finances.accounts.InvestmentFlowProposals(jdbc, CLOCK, investments);
        for (int id = 1; id <= 2; id++) {
            jdbc.sql("insert into transactions (id, account_id, booking_date, amount_cents, counterparty_iban, status, source, fingerprint, occurrence, "
                            + "raw, first_seen_at, last_seen_at) values (?, ?, '2026-10-05', -10000, 'NL24XMPL0000000002', 'booked', 'csv', ?, 1, "
                            + "'raw line', '2026-10-06T10:00:00Z', '2026-10-06T10:00:00Z')")
                    .params(id, everyday.id(), "f" + id).update();
        }
        transfers.recognise();
        investments.addFlow(fund.id(), finances.accounts.InvestmentFlow.Direction.DEPOSIT, Money.parse("5,00"), DAY);
        flowProposals.confirm(fund.id(), 1, true);
        flowProposals.reject(fund.id(), 2);

        List<Map<String, String>> flows = rows("investment_flows.csv");
        List<Map<String, String>> rejections = rows("investment_flow_rejections.csv");

        assertThat(DataExport.ENTRIES.get(50)).isEqualTo("investment_flow_rejections.csv");
        assertThat(DataExport.COLUMNS.get("investment_flows.csv")).startsWith("id", "account_id", "account", "flow_date", "direction", "amount",
                "amount_cents", "currency", "entered_at").endsWith("transaction_id");
        assertThat(flows).extracting(r -> r.get("transaction_id")).containsExactly("", "1");
        assertThat(DataExport.COLUMNS.get("investment_flow_rejections.csv")).containsExactly("transaction_id", "rejected_at");
        assertThat(rejections).hasSize(1);
        assertThat(rejections.getFirst()).containsEntry("transaction_id", "2").containsEntry("rejected_at", "2026-11-15T10:00:00Z");
    }

    @Test
    void debtKindsAndTermsAreTheFilesBeforeThemeAndInboxStartWithTheRateInPercentAndThousandthsAndAPauseFlag() throws IOException {
        Account loan = accounts.addManual("Student loan", Scope.PRIVATE, Kind.DEBT, "");
        DebtService debts = new DebtService(jdbc, CLOCK, accounts);
        debts.addTerms(loan.id(), finances.accounts.DebtKind.STUDENT, DAY, 2_565, Money.parse("100,00"));
        debts.addTerms(loan.id(), null, DAY.plusMonths(3), 3_000, Money.eur(0));

        assertThat(DataExport.ENTRIES.get(DataExport.ENTRIES.size() - 22)).isEqualTo("debt_terms.csv");
        assertThat(DataExport.ENTRIES.get(DataExport.ENTRIES.size() - 23)).isEqualTo("debts.csv");
        assertThat(rows("debts.csv")).hasSize(1);
        assertThat(rows("debts.csv").getFirst()).containsEntry("account", "Student loan").containsEntry("debt_kind", "student")
                .containsEntry("entered_at", "2026-11-15T10:00:00Z");
        List<Map<String, String>> rows = rows("debt_terms.csv");
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0)).containsEntry("account", "Student loan").containsEntry("applies_from", "2026-10-10")
                .containsEntry("rate_percent", "2.565").containsEntry("rate_thousandths", "2565").containsEntry("monthly_amount", "100.00")
                .containsEntry("monthly_amount_cents", "10000").containsEntry("currency", "EUR").containsEntry("pause", "no");
        assertThat(rows.get(1)).containsEntry("applies_from", "2027-01-10").containsEntry("rate_percent", "3.000")
                .containsEntry("monthly_amount", "0.00").containsEntry("pause", "yes");
    }

    @Test
    void theThemeIsTheNineteenthToLastFileWithOneRowSystemAndNoMomentUntilTheOwnerSaves() throws IOException {
        assertThat(DataExport.ENTRIES.get(DataExport.ENTRIES.size() - 21)).isEqualTo("appearance.csv");
        assertThat(rows("appearance.csv")).hasSize(1);
        assertThat(rows("appearance.csv").getFirst()).containsEntry("theme", "system").containsEntry("changed_at", "").containsEntry("menu_pages", "used").containsEntry("currency", "EUR").containsEntry("language", "en");
        assertThat(DataExport.APPEARANCE_COLUMNS).as("a new column is the last one (the contract)").containsExactly("theme", "changed_at", "menu_pages", "setup_hidden_at", "currency", "net_worth_business", "language", "today_blocks");

        new finances.settings.ThemeService(jdbc, CLOCK).set(finances.settings.Theme.DARK);
        new finances.settings.OptionalPages(jdbc).choose(finances.settings.OptionalPages.Choice.ALL);

        assertThat(rows("appearance.csv")).hasSize(1);
        assertThat(rows("appearance.csv").getFirst()).containsEntry("theme", "dark").containsEntry("changed_at", "2026-11-15T10:00:00Z").containsEntry("menu_pages", "all").containsEntry("setup_hidden_at", "");

        new finances.settings.SetupListService(jdbc, CLOCK).hide();
        assertThat(rows("appearance.csv").getFirst()).containsEntry("theme", "dark").containsEntry("setup_hidden_at", "2026-11-15T10:00:00Z").containsEntry("net_worth_business", "available");

        new finances.settings.BusinessInNetWorth(jdbc).choose(finances.settings.BusinessInNetWorth.Choice.NONE);
        assertThat(rows("appearance.csv").getFirst()).containsEntry("net_worth_business", "none");

        new finances.settings.TodayLayout(jdbc).save(List.of(finances.settings.TodayLayout.Block.NEEDS, finances.settings.TodayLayout.Block.SPENT),
                java.util.Set.of(finances.settings.TodayLayout.Block.SPENT));
        assertThat(rows("appearance.csv").getFirst()).containsEntry("today_blocks", "needs spent -number -coming -budgets -reserved -goals -accounts");
    }

    @Test
    void whatTheOwnerChoseToHappenByItselfIsTheLastFileWithOneRowEmptyForWhatFollowsTheInstallation() throws IOException {
        assertThat(DataExport.ENTRIES.getLast()).isEqualTo("automation_settings.csv");
        assertThat(rows("automation_settings.csv")).singleElement().satisfies(row -> assertThat(row.values())
                .containsExactly("", "", "", "", "", "", "normal", "2", "", "week", "4", ""));

        var settings = new finances.settings.AutomationSettings(jdbc, CLOCK);
        settings.setSyncTime(java.time.LocalTime.of(6, 5));
        settings.setAges(new finances.settings.AutomationSettings.Ages(7, null, 90, null, 48));
        settings.setSpendingWarning(finances.money.SpendingSignals.Sensitivity.FEWER);
        settings.setFileAfter(0);
        settings.setBackup(new finances.settings.AutomationSettings.BackupPlan(finances.settings.AutomationSettings.BackupEvery.DAY, 9, "/media/disk/finances"));
        assertThat(rows("automation_settings.csv")).singleElement().satisfies(row -> assertThat(row.values())
                .containsExactly("06:05", "7", "", "90", "", "48", "fewer", "0", "2026-11-15T10:00:00Z", "day", "9", "/media/disk/finances"));
    }

    @Test
    void theInboxStartIsTheEighteenthToLastFileWithOneRowAndNoMomentUntilTheOwnerSaves() throws IOException {
        assertThat(DataExport.ENTRIES.get(DataExport.ENTRIES.size() - 20)).isEqualTo("inbox_start.csv");
        assertThat(rows("inbox_start.csv")).hasSize(1);
        assertThat(rows("inbox_start.csv").getFirst()).containsEntry("start_date", jdbc.sql("select start_date from review_inbox_start").query(String.class).single())
                .containsEntry("changed_at", "");

        new finances.categories.InboxStartService(jdbc, CLOCK).set(LocalDate.of(2026, 1, 1));

        assertThat(rows("inbox_start.csv")).hasSize(1);
        assertThat(rows("inbox_start.csv").getFirst()).containsEntry("start_date", "2026-01-01").containsEntry("changed_at", "2026-11-15T10:00:00Z");
    }

    @Test
    void theNotificationFilesAreEntries34And35AndTheFirst33AreUnchangedAndTheAdvanceFilesFollow() throws IOException {
        assertThat(DataExport.ENTRIES).hasSize(52);
        assertThat(DataExport.ENTRIES.get(37)).isEqualTo("fixed_cost_proposal_exclusions.csv");
        assertThat(DataExport.ENTRIES.subList(38, 41)).containsExactly("debt_lenders.csv", "debt_links.csv", "debt_link_rejections.csv");
        assertThat(DataExport.ENTRIES.subList(43, 45)).containsExactly("own_ibans.csv", "no_category_marks.csv");
        assertThat(DataExport.ENTRIES.subList(33, 35)).containsExactly("notification_settings.csv", "notification_switches.csv");
        assertThat(DataExport.ENTRIES.subList(35, 37)).containsExactly("advances.csv", "advance_settlements.csv");
        assertThat(DataExport.ENTRIES.get(41)).isEqualTo("split_no_category_parts.csv");
        assertThat(DataExport.ENTRIES.get(42)).isEqualTo("debt_fixed_costs.csv");
        assertThat(DataExport.ENTRIES.get(45)).isEqualTo("income_pauses.csv");
        assertThat(DataExport.ENTRIES.subList(46, 49)).containsExactly("income_proposals.csv", "income_proposal_charges.csv", "income_rejections.csv");
        assertThat(DataExport.ENTRIES.get(49)).isEqualTo("business_fixed_costs.csv");
        assertThat(DataExport.ENTRIES.get(50)).isEqualTo("investment_flow_rejections.csv");
        assertThat(DataExport.ENTRIES.get(32)).isEqualTo("inbox_start.csv");
        assertThat(entries().keySet()).containsExactlyElementsOf(DataExport.ENTRIES);
    }

    @Test
    void theDebtLenderLinkAndRejectionFilesAreTheLastThreeAndEmptyOnesHoldTheHeaderOnly() throws IOException {
        assertThat(DataExport.ENTRIES.subList(38, 41)).containsExactly("debt_lenders.csv", "debt_links.csv", "debt_link_rejections.csv");
        assertThat(DataExport.COLUMNS.get("debt_lenders.csv")).containsExactly("account_id", "account", "counterparty_name", "counterparty_iban", "changed_at");
        assertThat(DataExport.COLUMNS.get("debt_links.csv")).containsExactly("transaction_id", "account_id", "account", "linked_at");
        assertThat(DataExport.COLUMNS.get("debt_link_rejections.csv")).containsExactly("account_id", "account", "transaction_id", "rejected_at");
        assertThat(entries().keySet()).containsExactlyElementsOf(DataExport.ENTRIES);
        assertThat(rows("debt_lenders.csv")).isEmpty();
        assertThat(rows("debt_links.csv")).isEmpty();
        assertThat(rows("debt_link_rejections.csv")).isEmpty();
    }

    @Test
    void theDebtLenderLinkAndRejectionFilesHoldWhatTheOwnerEntered() throws IOException {
        Account loan = accounts.addManual("Car loan", Scope.PRIVATE, Kind.DEBT, "");
        Account everyday = accounts.addManual("Own current", Scope.PRIVATE, Kind.CURRENT, "");
        DebtService debts = new DebtService(jdbc, CLOCK, accounts);
        debts.addTerms(loan.id(), finances.accounts.DebtKind.GENERAL, DAY.minusMonths(6), 6_000, Money.parse("200,00"));
        accounts.addBalance(loan.id(), Money.parse("10000,00"), DAY.minusMonths(5));
        transactions.deliver(everyday.id(), Source.CSV, List.of(
                new DeliveredTransaction(DAY, null, -20_000, "EUR", "Example Bank", null, "Fictional", TransactionStatus.BOOKED, "L1", "raw"),
                new DeliveredTransaction(DAY.minusMonths(1), null, -20_000, "EUR", "Example Bank", null, "Fictional", TransactionStatus.BOOKED, "L2", "raw")));
        debts.setLender(loan.id(), "Example Bank", "");
        long linked = jdbc.sql("select id from transactions where reference = 'L1'").query(Long.class).single();
        long dismissed = jdbc.sql("select id from transactions where reference = 'L2'").query(Long.class).single();
        debts.link(loan.id(), linked);
        debts.reject(loan.id(), dismissed);

        assertThat(rows("debt_lenders.csv")).singleElement().satisfies(r -> assertThat(r).containsEntry("account", "Car loan")
                .containsEntry("counterparty_name", "Example Bank").containsEntry("counterparty_iban", "").containsEntry("account_id", Long.toString(loan.id())));
        assertThat(rows("debt_links.csv")).singleElement().satisfies(r -> assertThat(r).containsEntry("transaction_id", Long.toString(linked))
                .containsEntry("account", "Car loan").containsEntry("linked_at", "2026-11-15T10:00:00Z"));
        assertThat(rows("debt_link_rejections.csv")).singleElement().satisfies(r -> assertThat(r).containsEntry("transaction_id", Long.toString(dismissed))
                .containsEntry("rejected_at", "2026-11-15T10:00:00Z"));
    }

    @Test
    void theNotificationSwitchIsOneRowNoAndNoMomentUntilTheOwnerSavesAndThenYesWithTheMoment() throws IOException {
        assertThat(rows("notification_settings.csv")).hasSize(1);
        assertThat(rows("notification_settings.csv").getFirst()).containsEntry("include_amounts_and_names", "no").containsEntry("changed_at", "");

        notifications.save(true, Map.of());

        assertThat(rows("notification_settings.csv")).hasSize(1);
        assertThat(rows("notification_settings.csv").getFirst()).containsEntry("include_amounts_and_names", "yes")
                .containsEntry("changed_at", "2026-11-15T10:00:00Z");
    }

    /** The weekly digest's day and time (issue #322) are the last two columns: Sunday 19:00 by default, and what the owner saved after. */
    @Test
    void theDigestDayAndTimeAreTheLastTwoColumnsOfTheNotificationSettingsSundayEveningByDefault() throws IOException {
        assertThat(DataExport.NOTIFICATION_SETTINGS_COLUMNS.subList(3, 5)).containsExactly("digest_day", "digest_time");
        assertThat(DataExport.NOTIFICATION_SETTINGS_COLUMNS).as("the Business available threshold (issue #439) comes before the forecast threshold (issue #210), which is last")
                .containsSequence("business_available_below_cents", "forecast_warn_below_cents").endsWith("forecast_warn_below_cents");
        assertThat(rows("notification_settings.csv").getFirst()).containsEntry("digest_day", "7").containsEntry("digest_time", "19:00");

        notifications.save(false, null, 3, "08:00", Map.of());

        assertThat(rows("notification_settings.csv")).hasSize(1);
        assertThat(rows("notification_settings.csv").getFirst()).containsEntry("digest_day", "3").containsEntry("digest_time", "08:00");
        assertThat(new String(entries().get("notification_settings.csv"), StandardCharsets.UTF_8))
                .contains("include_amounts_and_names,changed_at,free_to_spend_below_cents,digest_day,digest_time");
    }

    /** The forecast warning threshold (issue #210) is the last column: empty until the owner sets one, then the whole cents. */
    @Test
    void theForecastThresholdIsTheLastColumnOfTheNotificationSettingsEmptyUntilTheOwnerSetsOne() throws IOException {
        assertThat(rows("notification_settings.csv").getFirst()).containsEntry("forecast_warn_below_cents", "");

        notifications.saveForecastWarnBelow(25_000L);
        assertThat(rows("notification_settings.csv").getFirst()).containsEntry("forecast_warn_below_cents", "25000");

        notifications.saveForecastWarnBelow(0L);
        assertThat(rows("notification_settings.csv").getFirst()).as("zero is a value").containsEntry("forecast_warn_below_cents", "0");
    }

    @Test
    void theFreeToSpendThresholdIsTheThirdColumnOfTheNotificationSettingsZeroByDefaultAndTheWholeCentsAfterSaving() throws IOException {
        assertThat(DataExport.NOTIFICATION_SETTINGS_COLUMNS).containsExactly("include_amounts_and_names", "changed_at", "free_to_spend_below_cents", "digest_day",
                "digest_time", "business_available_below_cents", "forecast_warn_below_cents");
        assertThat(rows("notification_settings.csv").getFirst()).containsEntry("free_to_spend_below_cents", "0");

        notifications.save(false, 2500L, Map.of());

        assertThat(rows("notification_settings.csv")).hasSize(1);
        assertThat(rows("notification_settings.csv").getFirst()).containsEntry("free_to_spend_below_cents", "2500");
        assertThat(new String(entries().get("notification_settings.csv"), StandardCharsets.UTF_8)).contains("include_amounts_and_names,changed_at,free_to_spend_below_cents");
    }

    @Test
    void theBusinessAvailableThresholdIsTheLastColumnOfTheNotificationSettingsZeroByDefaultAndTheWholeCentsAfterSaving() throws IOException {
        assertThat(rows("notification_settings.csv").getFirst()).containsEntry("business_available_below_cents", "0");

        notifications.save(false, null, 7500L, null, null, Map.of());

        assertThat(rows("notification_settings.csv")).hasSize(1);
        assertThat(rows("notification_settings.csv").getFirst()).containsEntry("business_available_below_cents", "7500").containsEntry("free_to_spend_below_cents", "0");
        assertThat(new String(entries().get("notification_settings.csv"), StandardCharsets.UTF_8)).contains("digest_day,digest_time,business_available_below_cents");
    }

    @Test
    void theKindSwitchesAreOneRowPerSavedKindOrderedByKindAndTheFileIsThereWithTheHeaderOnlyWhenThereAreNone() throws IOException {
        assertThat(rows("notification_switches.csv")).isEmpty();
        assertThat(new String(entries().get("notification_switches.csv"), StandardCharsets.UTF_8)).contains("kind,enabled,changed_at");

        jdbc.sql("insert into notification_switches (kind, enabled, changed_at) values ('weekly_digest', 0, '2026-11-14T08:00:00Z')").update();
        jdbc.sql("insert into notification_switches (kind, enabled, changed_at) values ('budget_passed', 1, '2026-11-13T08:00:00Z')").update();

        assertThat(rows("notification_switches.csv")).extracting(row -> row.get("kind")).containsExactly("budget_passed", "weekly_digest");
        assertThat(rows("notification_switches.csv").get(0)).containsEntry("enabled", "yes").containsEntry("changed_at", "2026-11-13T08:00:00Z");
        assertThat(rows("notification_switches.csv").get(1)).containsEntry("enabled", "no").containsEntry("changed_at", "2026-11-14T08:00:00Z");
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
    void theCategoryHintOfARuleIsTheLastColumnAndEmptyForARuleWithoutOne() throws IOException {
        long groceries = categories.add("Groceries Hint Target", Scope.PRIVATE).id();
        var plain = categories.addRule(new RuleInput("Corner Grocery", null, null, null, null, null, groceries));
        var hinted = categories.addRule(new RuleInput("Example Energy", null, null, null, null, null, groceries, "Fresh Food"));

        List<Map<String, String>> rows = rows("rules.csv");

        assertThat(rows).extracting(r -> r.get("id")).containsExactly(Long.toString(plain.id()), Long.toString(hinted.id()));
        assertThat(rows.get(0)).containsEntry("category_hint", "").containsEntry("counterparty", "Corner Grocery");
        assertThat(rows.get(1)).containsEntry("category_hint", "fresh food").containsEntry("counterparty", "Example Energy");
        assertThat(DataExport.RULE_COLUMNS.getLast()).isEqualTo("category_hint");
        assertThat(DataExport.RULE_COLUMNS.subList(0, 11)).containsExactly("id", "position", "category_id", "category", "counterparty",
                "counterparty_iban", "description_words", "account_id", "account", "scope", "direction");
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

    @Test
    void fixedCostsEndWithTheCategoryIdAndNameAndEveryEarlierColumnKeepsItsPlace() throws IOException {
        long phone = categories.add("Phone", Scope.PRIVATE).id();
        fixedCosts.create("Example Telecom", Scope.PRIVATE, Money.eur(2500), Rhythm.MONTHLY, LocalDate.of(2026, 11, 1), null, null, null, phone);
        fixedCosts.create("Example Gym", Scope.PRIVATE, Money.eur(1234), Rhythm.MONTHLY, LocalDate.of(2026, 11, 1), null, null, null);

        assertThat(DataExport.FIXED_COST_COLUMNS).containsExactly("id", "name", "scope", "amount", "amount_cents", "currency", "rhythm", "first_due",
                "counterparty", "counterparty_iban", "account_id", "account", "paused_at", "ended_on", "created_at", "changed_at", "category_id",
                "category", "transfer_by_hand");
        List<Map<String, String>> rows = rows("fixed_costs.csv");
        assertThat(rows.get(0)).containsEntry("name", "Example Telecom").containsEntry("category_id", Long.toString(phone))
                .containsEntry("category", "Phone");
        assertThat(rows.get(1)).containsEntry("name", "Example Gym").containsEntry("category_id", "").containsEntry("category", "");
    }

    @Test
    void fixedCostsEndWithTheTransferMarkAsYesOrNo() throws IOException {
        fixedCosts.create("Move to my wallet", Scope.PRIVATE, Money.eur(2500), Rhythm.MONTHLY, LocalDate.of(2026, 11, 1), null, null, null, null, true);
        fixedCosts.create("Example Gym", Scope.PRIVATE, Money.eur(1234), Rhythm.MONTHLY, LocalDate.of(2026, 11, 1), null, null, null);

        List<Map<String, String>> rows = rows("fixed_costs.csv");

        assertThat(rows.get(0)).containsEntry("transfer_by_hand", "yes");
        assertThat(rows.get(1)).containsEntry("transfer_by_hand", "no");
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
    void theMatchesFileSaysWhetherTheOwnerChoseTheLinkByHand() throws IOException {
        long gym = fixedCosts.create("Example Gym", Scope.PRIVATE, Money.eur(2500), Rhythm.MONTHLY, LocalDate.of(2026, 10, 1), null, null, null).id();
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(-2500, "R1"), booked(-2400, "R2")));
        List<Long> ids = jdbc.sql("select id from transactions order by id").query(Long.class).list();
        jdbc.sql("insert into fixed_cost_match (fixed_cost_id, month, transaction_id, matched_at, chosen_by_hand) values (?, ?, ?, ?, 0), (?, ?, ?, ?, 1)")
                .params(gym, "2026-09", ids.get(0), "2026-10-11T08:00:00Z", gym, "2026-10", ids.get(1), "2026-10-12T08:00:00Z").update();

        assertThat(rows("fixed_cost_matches.csv")).extracting(r -> r.get("month") + " " + r.get("chosen_by_hand"))
                .containsExactly("2026-09 no", "2026-10 yes");
    }

    @Test
    void aChargeLeftOutOfProposalsIsInTheExclusionsFileWithItsTransactionId() throws IOException {
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(-2500, "R1"), booked(-2400, "R2")));
        List<Long> ids = jdbc.sql("select id from transactions order by id").query(Long.class).list();
        jdbc.sql("insert into fixed_cost_proposal_exclusion (transaction_id, excluded_at) values (?, ?), (?, ?)")
                .params(ids.get(1), "2026-10-12T08:00:00Z", ids.get(0), "2026-10-11T08:00:00Z").update();

        assertThat(rows("fixed_cost_proposal_exclusions.csv")).extracting(r -> r.get("transaction_id") + " " + r.get("excluded_at"))
                .containsExactly(ids.get(0) + " 2026-10-11T08:00:00Z", ids.get(1) + " 2026-10-12T08:00:00Z");
        assertThat(rows("transactions.csv")).extracting(r -> r.get("id")).contains(ids.get(0).toString(), ids.get(1).toString());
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
        Mockito.when(afterTax.everyValue()).thenReturn(List.of(
                new AfterTaxService.StoredValue(new AfterTaxValue(1, received, Instant.parse("2026-11-14T07:59:00Z"), 500000, 800000L, false,
                        List.of(new AfterTaxValue.Reserved("VAT", 200000), new AfterTaxValue.Reserved("-tax", 100000))), false),
                new AfterTaxService.StoredValue(new AfterTaxValue(2, received.plusSeconds(3600), Instant.parse("2026-11-14T08:59:00Z"), 450000, null, true,
                        List.of()), false)));

        List<Map<String, String>> values = rows("after_tax_values.csv");
        List<Map<String, String>> reserved = rows("after_tax_reserved.csv");

        assertThat(values).hasSize(2);
        assertThat(values.get(0)).containsEntry("available", "5000.00").containsEntry("available_cents", "500000")
                .containsEntry("gross_balance", "8000.00").containsEntry("gross_balance_cents", "800000").containsEntry("mismatch", "no").containsEntry("set_apart", "no")
                .containsEntry("received_at", "2026-11-14T08:00:00Z").containsEntry("as_of", "2026-11-14T07:59:00Z");
        assertThat(values.get(1)).containsEntry("gross_balance", "").containsEntry("gross_balance_cents", "").containsEntry("mismatch", "yes");
        assertThat(reserved).extracting(r -> r.get("value_id") + "/" + r.get("position") + "/" + r.get("label"))
                .containsExactly("1/0/VAT", "1/1/'-tax");
        assertThat(reserved.get(1)).containsEntry("amount", "1000.00").containsEntry("amount_cents", "100000").containsEntry("currency", "EUR");
    }

    /** Issue #45: set_apart is the last column, yes for a value of an earlier source, and that value and its lines are still in both files. */
    @Test
    void aSetApartAfterTaxValueIsMarkedYesAndStaysInBothFilesWithItsLines() throws IOException {
        Instant received = Instant.parse("2026-11-14T08:00:00Z");
        Mockito.when(afterTax.everyValue()).thenReturn(List.of(
                new AfterTaxService.StoredValue(new AfterTaxValue(1, received, Instant.parse("2026-11-14T07:59:00Z"), 500000, 800000L, false,
                        List.of(new AfterTaxValue.Reserved("VAT", 200000))), true),
                new AfterTaxService.StoredValue(new AfterTaxValue(2, received.plusSeconds(3600), Instant.parse("2026-11-14T08:59:00Z"), 450000, null,
                        false, List.of()), false)));

        List<Map<String, String>> values = rows("after_tax_values.csv");

        assertThat(DataExport.AFTER_TAX_VALUE_COLUMNS.getLast()).isEqualTo("set_apart");
        assertThat(values).extracting(v -> v.get("set_apart")).containsExactly("yes", "no");
        assertThat(rows("after_tax_reserved.csv")).extracting(r -> r.get("value_id") + "/" + r.get("label")).containsExactly("1/VAT");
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

    // ----- income, budgets, transfers and splits (issue #213)

    private long transactionId(String reference) {
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    private static DeliveredTransaction incoming(long cents, String reference, LocalDate day) {
        return new DeliveredTransaction(day, null, cents, "EUR", "Example Client BV", "NL10SHOP0000000101", "Invoice", TransactionStatus.BOOKED,
                reference, "raw");
    }

    private static DeliveredTransaction noIban(long cents, String reference) {
        return new DeliveredTransaction(DAY, null, cents, "EUR", null, null, "Own move", TransactionStatus.BOOKED, reference, "raw");
    }

    @Test
    void incomeSourcesComeOutInIdOrderEvenWhenTheNamesSortDifferentlyAndAnIrregularOneHasNoAmountOrRhythm() throws IOException {
        income.create("Zeta Irregular", IncomeKind.IRREGULAR, null, null, null, null, null, null);
        income.create("Example Client BV", IncomeKind.REPEATING, Money.eur(10000), Rhythm.MONTHLY, LocalDate.of(2026, 10, 28), null,
                "Example Client BV", "NL10SHOP0000000101");

        List<Map<String, String>> rows = rows("income_sources.csv");

        assertThat(rows).extracting(r -> r.get("name")).containsExactly("Zeta Irregular", "Example Client BV");
        assertThat(rows.get(0)).containsEntry("kind", "irregular").containsEntry("amount", "").containsEntry("amount_cents", "")
                .containsEntry("rhythm", "").containsEntry("first_due", "").containsEntry("ended_on", "").containsEntry("currency", "EUR")
                .containsEntry("changed_at", "").containsEntry("builtin", "no");
        assertThat(rows.get(1)).containsEntry("kind", "repeating").containsEntry("amount", "100.00").containsEntry("amount_cents", "10000")
                .containsEntry("rhythm", "monthly").containsEntry("first_due", "2026-10-28").containsEntry("counterparty", "Example Client BV")
                .containsEntry("counterparty_iban", "NL10SHOP0000000101").containsEntry("created_at", "2026-11-15T10:00:00Z");
    }

    @Test
    void theBuiltInPaidByTheBusinessSourceIsMarkedBuiltinYesAndTheOwnersAreNo() throws IOException {
        income.create("Example Client BV", IncomeKind.IRREGULAR, null, null, null, null, null, null);
        income.ensureBusinessPaidSource();

        List<Map<String, String>> rows = rows("income_sources.csv");

        assertThat(rows).extracting(r -> r.get("name") + "/" + r.get("builtin")).containsExactly("Example Client BV/no", IncomeService.BUSINESS_PAID_NAME + "/yes");
        assertThat(DataExport.INCOME_SOURCE_COLUMNS.getLast()).isEqualTo("builtin");
    }

    @Test
    void aRenamedBuiltInSourceCarriesItsNewNameAndStaysBuiltinYes() throws IOException {
        income.ensureBusinessPaidSource();
        long id = income.sources().stream().filter(finances.accounts.IncomeSource::builtIn).findFirst().orElseThrow().id();
        income.renameBuiltIn(id, "Company card");

        List<Map<String, String>> rows = rows("income_sources.csv");

        assertThat(rows).extracting(r -> r.get("name") + "/" + r.get("builtin")).containsExactly("Company card/yes");
    }

    @Test
    void anExpectedAmountShowsItsSourceTheMonthAndTheAmount() throws IOException {
        long source = income.create("Irregular Client", IncomeKind.IRREGULAR, null, null, null, null, null, null).id();
        income.setExpected(source, YearMonth.of(2026, 10), Money.eur(1234));

        assertThat(rows("income_expected.csv")).singleElement().satisfies(r -> assertThat(r).containsEntry("source_id", Long.toString(source))
                .containsEntry("source", "Irregular Client").containsEntry("month", "2026-10").containsEntry("amount", "12.34")
                .containsEntry("amount_cents", "1234").containsEntry("currency", "EUR").containsEntry("set_at", "2026-11-15T10:00:00Z"));
    }

    @Test
    void anIncomeChoiceNamesTheSourceAndANotIncomeChoiceLeavesSourceAndMonthEmpty() throws IOException {
        long source = income.create("Example Client BV", IncomeKind.REPEATING, Money.eur(10000), Rhythm.MONTHLY, LocalDate.of(2026, 10, 28),
                null, null, null).id();
        transactions.deliver(everyday.id(), Source.CSV, List.of(incoming(10000, "I1", LocalDate.of(2026, 9, 28)),
                incoming(2500, "I2", LocalDate.of(2026, 9, 29))));
        income.link(transactionId("I1"), source, YearMonth.of(2026, 9));
        income.unlink(transactionId("I2"));

        List<Map<String, String>> rows = rows("income_choices.csv");

        assertThat(rows).hasSize(2);
        assertThat(rows.get(0)).containsEntry("transaction_id", Long.toString(transactionId("I1"))).containsEntry("source_id", Long.toString(source))
                .containsEntry("source", "Example Client BV").containsEntry("month", "2026-09").containsEntry("chosen_at", "2026-11-15T10:00:00Z");
        assertThat(rows.get(1)).containsEntry("transaction_id", Long.toString(transactionId("I2"))).containsEntry("source_id", "")
                .containsEntry("source", "").containsEntry("month", "");
    }

    @Test
    void theIncomePausesAreTheFortySixthFileWithOneRowPerStretchAndAnEmptyEndWhileStillPaused() throws IOException {
        assertThat(DataExport.ENTRIES.get(45)).isEqualTo("income_pauses.csv");
        assertThat(rows("income_pauses.csv")).isEmpty();
        long source = income.create("Monthly allowance", IncomeKind.REPEATING, Money.eur(10000), Rhythm.MONTHLY, LocalDate.of(2026, 10, 28),
                null, null, null).id();

        income.pause(source);

        List<Map<String, String>> open = rows("income_pauses.csv");
        assertThat(open).hasSize(1);
        assertThat(open.getFirst()).containsEntry("source_id", Long.toString(source)).containsEntry("source", "Monthly allowance")
                .containsEntry("until_month", "").containsEntry("created_at", "2026-11-15T10:00:00Z");
        assertThat(open.getFirst().get("from_month")).matches("\\d{4}-\\d{2}");
        assertThat(DataExport.COLUMNS.get("income_pauses.csv")).containsExactly("id", "source_id", "source", "from_month", "until_month", "created_at");
    }

    @Test
    void theIncomeProposalFilesFollowThePausesAndHoldEveryStoredProposalItsChargesAndTheOwnersRejections() throws IOException {
        assertThat(DataExport.ENTRIES.subList(46, 49)).containsExactly("income_proposals.csv", "income_proposal_charges.csv", "income_rejections.csv");
        assertThat(rows("income_proposals.csv")).isEmpty();
        assertThat(rows("income_proposal_charges.csv")).isEmpty();
        assertThat(rows("income_rejections.csv")).isEmpty();
        long a = receive("Example Client BV", "NL10SHOP0000000101", "I1", "2026-09-02");
        long b = receive("Example Client BV", "NL10SHOP0000000101", "I2", "2026-10-02");
        long c = receive("Example Client BV", "NL10SHOP0000000101", "I3", "2026-11-02");
        receive("=Robin Example", null, "J1", "2026-09-05");
        receive("=Robin Example", null, "J2", "2026-10-05");
        receive("=Robin Example", null, "J3", "2026-11-05");
        IncomeProposalService incomeProposals = new IncomeProposalService(jdbc, CLOCK, accounts, manager);
        assertThat(incomeProposals.detect()).isEqualTo(2);
        long robin = incomeProposals.proposals().stream().filter(p -> p.name().contains("Robin")).findFirst().orElseThrow().id();
        incomeProposals.reject(robin);

        List<Map<String, String>> proposalRows = rows("income_proposals.csv");
        List<Map<String, String>> chargeRows = rows("income_proposal_charges.csv");
        List<Map<String, String>> rejectionRows = rows("income_rejections.csv");

        // A rejected proposal stays in the file (it is stored; the page hides it), as for the fixed costs.
        assertThat(proposalRows).hasSize(2);
        Map<String, String> client = proposalRows.stream().filter(r -> r.get("name").equals("Example Client BV")).findFirst().orElseThrow();
        assertThat(client).containsEntry("counterparty", "Example Client BV").containsEntry("counterparty_iban", "NL10SHOP0000000101")
                .containsEntry("amount", "100.00").containsEntry("amount_cents", "10000").containsEntry("currency", "EUR")
                .containsEntry("rhythm", "monthly").containsEntry("first_due", "2026-11-02").containsEntry("latest_booked", "2026-11-02")
                .containsEntry("detected_at", "2026-11-15T10:00:00Z");
        assertThat(proposalRows.stream().map(r -> r.get("name"))).contains("'=Robin Example");
        assertThat(chargeRows).hasSize(6);
        assertThat(chargeRows.stream().filter(r -> r.get("proposal_id").equals(client.get("id"))).map(r -> r.get("transaction_id")))
                .containsExactly(Long.toString(a), Long.toString(b), Long.toString(c));
        assertThat(rejectionRows).hasSize(1);
        assertThat(rejectionRows.getFirst()).containsEntry("name", "'=Robin Example").containsEntry("counterparty_iban", "")
                .containsEntry("amount", "100.00").containsEntry("amount_cents", "10000").containsEntry("currency", "EUR")
                .containsEntry("rejected_at", "2026-11-15T10:00:00Z");
        assertThat(DataExport.COLUMNS.get("income_proposals.csv")).containsExactly("id", "name", "counterparty", "counterparty_iban", "amount",
                "amount_cents", "currency", "rhythm", "first_due", "latest_booked", "detected_at");
        assertThat(DataExport.COLUMNS.get("income_rejections.csv")).containsExactly("id", "name", "counterparty_iban", "amount", "amount_cents",
                "currency", "rejected_at");
    }

    private long receive(String payer, String iban, String reference, String date) {
        transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.parse(date), null, 10000, "EUR", payer, iban,
                "Fictional payment", TransactionStatus.BOOKED, reference, "raw " + reference)));
        return transactionId(reference);
    }

    @Test
    void theBusinessFixedCostsFileIsTheLastWithTheToolsCostsEachWithTheMomentOfTheAnswerAndNothingWithoutOne() throws IOException {
        assertThat(DataExport.ENTRIES.get(DataExport.ENTRIES.size() - 3)).isEqualTo("business_fixed_costs.csv");
        assertThat(rows("business_fixed_costs.csv")).isEmpty();

        Mockito.when(businessFixedCosts.appliedAsOf()).thenReturn(java.util.Optional.of(Instant.parse("2026-11-14T06:00:00Z")));
        Mockito.when(businessFixedCosts.costs()).thenReturn(List.of(
                new finances.sync.BusinessFixedCost("fc-0009", "Example Insurance", 123456, finances.money.Rhythm.YEARLY, LocalDate.of(2027, 1, 15), null),
                new finances.sync.BusinessFixedCost("=fc-0007", "Office rent", 10000, finances.money.Rhythm.MONTHLY, LocalDate.of(2026, 12, 1),
                        "Example Landlord")));
        List<Map<String, String>> rows = rows("business_fixed_costs.csv");

        assertThat(rows).hasSize(2);
        assertThat(rows.get(0)).containsEntry("source_ref", "'=fc-0007").containsEntry("name", "Office rent").containsEntry("amount", "100.00")
                .containsEntry("amount_cents", "10000").containsEntry("currency", "EUR").containsEntry("rhythm", "monthly")
                .containsEntry("next_due", "2026-12-01").containsEntry("counterparty", "Example Landlord")
                .containsEntry("as_of", "2026-11-14T06:00:00Z");
        assertThat(rows.get(1)).containsEntry("source_ref", "fc-0009").containsEntry("amount", "1234.56").containsEntry("amount_cents", "123456")
                .containsEntry("rhythm", "yearly").containsEntry("counterparty", "").containsEntry("as_of", "2026-11-14T06:00:00Z");
        assertThat(DataExport.COLUMNS.get("business_fixed_costs.csv")).containsExactly("source_ref", "name", "amount", "amount_cents", "currency",
                "rhythm", "next_due", "counterparty", "as_of");
    }

    @Test
    void aBudgetSetAndThenRemovedInTheSameMonthIsOneRowWithAnEmptyLimitAndRowsComeOutByCategoryThenMonth() throws IOException {
        long groceries = categories.add("Groceries Budget", Scope.PRIVATE).id();
        long fun = categories.add("Fun Budget", null).id();
        budgets.set(fun, 5000, "EUR");
        budgets.set(groceries, 20000, "EUR");
        budgets.remove(groceries);
        jdbc.sql("insert into budget (category_id, from_month, limit_cents, currency, set_at) values (?, '2026-01', 15000, 'EUR', '2026-01-02T08:00:00Z')")
                .param(fun).update();

        List<Map<String, String>> rows = rows("budgets.csv");

        List<String> expected = new ArrayList<>(List.of(groceries + "/2026-11", fun + "/2026-01", fun + "/2026-11"));
        expected.sort(java.util.Comparator.comparingLong((String key) -> Long.parseLong(key.split("/")[0])).thenComparing(key -> key.split("/")[1]));
        assertThat(rows).extracting(r -> r.get("category_id") + "/" + r.get("from_month")).containsExactlyElementsOf(expected);
        Map<String, String> removed = rows.stream().filter(r -> r.get("category_id").equals(Long.toString(groceries))).findFirst().orElseThrow();
        assertThat(removed).containsEntry("category", "Groceries Budget").containsEntry("limit", "").containsEntry("limit_cents", "")
                .containsEntry("currency", "EUR").containsEntry("set_at", "2026-11-15T10:00:00Z");
        Map<String, String> kept = rows.stream().filter(r -> r.get("from_month").equals("2026-01")).findFirst().orElseThrow();
        assertThat(kept).containsEntry("limit", "150.00").containsEntry("limit_cents", "15000");
    }

    @Test
    void transferChoicesAndRejectionsAreExportedWithTheOtherSideOfABrokenPair() throws IOException {
        Account savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(-30000, "T1"), noIban(-1111, "T4")));
        transactions.deliver(savings.id(), Source.CSV, List.of(booked(30000, "T2"), noIban(1111, "T5"), booked(777, "T3")));
        long out = transactionId("T1");
        long in = transactionId("T2");
        transfers.pairByHand(out, in);
        transfers.markNotTransfer(out);
        transfers.markTransfer(transactionId("T3"));
        transfers.rejectProposal(transactionId("T4"), transactionId("T5"));

        List<Map<String, String>> choices = rows("transfer_choices.csv");

        assertThat(choices).hasSize(3);
        assertThat(choices).filteredOn(r -> r.get("transaction_id").equals(Long.toString(out))).singleElement()
                .satisfies(r -> assertThat(r).containsEntry("choice", "not_transfer").containsEntry("with_transaction_id", Long.toString(in)));
        assertThat(choices).filteredOn(r -> r.get("transaction_id").equals(Long.toString(in))).singleElement()
                .satisfies(r -> assertThat(r).containsEntry("choice", "not_transfer").containsEntry("with_transaction_id", Long.toString(out)));
        assertThat(choices).filteredOn(r -> r.get("transaction_id").equals(Long.toString(transactionId("T3")))).singleElement()
                .satisfies(r -> assertThat(r).containsEntry("choice", "transfer").containsEntry("with_transaction_id", "")
                        .containsEntry("set_at", "2026-11-15T10:00:00Z"));
        assertThat(rows("transfer_rejections.csv")).singleElement().satisfies(r -> assertThat(r)
                .containsEntry("out_transaction_id", Long.toString(transactionId("T4")))
                .containsEntry("in_transaction_id", Long.toString(transactionId("T5"))).containsEntry("set_at", "2026-11-15T10:00:00Z"));
    }

    private long splitOf(String reference, long cents, String groceriesNote) {
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(cents, reference)));
        long id = transactionId(reference);
        long groceries = categories.add("Groceries Split", Scope.PRIVATE).id();
        long household = categories.add("Household Split", Scope.PRIVATE).id();
        categories.setSplit(id, List.of(new SplitParts.Row(Long.toString(groceries), "60.00", groceriesNote),
                new SplitParts.Row(Long.toString(household), "40.00", "")));
        return id;
    }

    @Test
    void aSplitIsOneRowWithItsPartsInPositionOrderSignedWithTheCategoryIdAndAGuardedNote() throws IOException {
        long id = splitOf("S1", -10000, "=weekly");

        assertThat(rows("splits.csv")).singleElement().satisfies(r -> assertThat(r).containsEntry("transaction_id", Long.toString(id))
                .containsEntry("amount", "-100.00").containsEntry("amount_cents", "-10000").containsEntry("currency", "EUR")
                .containsEntry("set_at", "2026-11-15T10:00:00Z"));
        List<Map<String, String>> parts = rows("split_parts.csv");
        assertThat(parts).hasSize(2);
        assertThat(parts.get(0)).containsEntry("transaction_id", Long.toString(id)).containsEntry("position", "1")
                .containsEntry("category", "Groceries Split").containsEntry("amount", "-60.00").containsEntry("amount_cents", "-6000")
                .containsEntry("currency", "EUR").containsEntry("note", "'=weekly");
        assertThat(parts.get(0).get("category_id")).isNotEmpty();
        assertThat(parts.get(1)).containsEntry("position", "2").containsEntry("category", "Household Split").containsEntry("amount", "-40.00")
                .containsEntry("note", "");
    }

    @Test
    void aSplitStaysAsStoredWhenTheTransactionAmountChangedLater() throws IOException {
        long id = splitOf("S2", -10000, "");
        jdbc.sql("update transactions set amount_cents = -9000 where id = ?").param(id).update();

        assertThat(rows("splits.csv")).singleElement().satisfies(r -> assertThat(r).containsEntry("amount_cents", "-10000"));
    }

    @Test
    void aSplitNoteWithALineBreakStaysInOneQuotedFieldWithoutABareLineFeed() throws IOException {
        splitOf("S3", -10000, "first\nsecond");
        jdbc.sql("update transaction_split_part set note = 'first' || char(10) || 'second' where position = 1").update();

        assertThat(rows("split_parts.csv").getFirst()).containsEntry("note", "first\nsecond");
        assertThat(new String(entries().get("split_parts.csv"), StandardCharsets.UTF_8).replace("\r\n", "")).contains("\"first\nsecond\"");
    }

    // ----- advances (issue #156)

    /** A -90.00 dinner: Groceries Split 30.00, and 30.00 advanced for each of two people, the first with a note that starts like a formula. */
    private long dinner(String reference) {
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(-9000, reference)));
        long id = transactionId(reference);
        long groceries = categories.add("Groceries Split", Scope.PRIVATE).id();
        categories.setSplit(id, List.of(new SplitParts.Row(Long.toString(groceries), "", "30.00", ""), new SplitParts.Row("", "=Robin Example", "30.00", "+one"),
                new SplitParts.Row("", "Alex Sample", "", "")));
        return id;
    }

    @Test
    void theAdvanceFilesAreFollowedByTheFourDebtFilesThenTheOwnIbansAndTheNoCategoryMarksAndEveryEarlierEntryIsStillThere() throws IOException {
        List<String> names = new ArrayList<>(entries().keySet());

        assertThat(names.subList(names.size() - 18, names.size() - 14)).containsExactly("notification_switches.csv", "advances.csv", "advance_settlements.csv",
                "fixed_cost_proposal_exclusions.csv");
        assertThat(names.subList(names.size() - 11, names.size() - 6)).containsExactly("split_no_category_parts.csv", "debt_fixed_costs.csv", "own_ibans.csv", "no_category_marks.csv",
                "income_pauses.csv");
        assertThat(names).hasSize(DataExport.ENTRIES.size()).startsWith("transactions.csv", "accounts.csv");
        assertThat(DataExport.COLUMNS.get("advances.csv")).containsExactly("id", "transaction_id", "position", "person", "amount", "amount_cents",
                "currency", "note", "written_off_at", "written_off_category_id", "written_off_category");
        assertThat(DataExport.COLUMNS.get("advance_settlements.csv")).containsExactly("advance_id", "transaction_id", "amount", "amount_cents",
                "currency", "set_at");
    }

    @Test
    void anAdvancedPartIsOneRowOfAdvancesWithAGuardedPersonAndNoRowOfSplitParts() throws IOException {
        long id = dinner("A1");

        List<Map<String, String>> advances = rows("advances.csv");

        assertThat(advances).hasSize(2);
        assertThat(advances.get(0)).containsEntry("transaction_id", Long.toString(id)).containsEntry("position", "1").containsEntry("person", "'=Robin Example")
                .containsEntry("amount", "-30.00").containsEntry("amount_cents", "-3000").containsEntry("currency", "EUR").containsEntry("note", "'+one");
        assertThat(advances.get(1)).containsEntry("position", "2").containsEntry("person", "Alex Sample").containsEntry("amount_cents", "-3000")
                .containsEntry("note", "");
        assertThat(advances.get(0).get("id")).isNotEmpty();
        List<Map<String, String>> parts = rows("split_parts.csv");
        assertThat(parts).singleElement().satisfies(r -> assertThat(r).containsEntry("category", "Groceries Split").containsEntry("amount_cents", "-3000"));
        assertThat(rows("splits.csv")).singleElement().satisfies(r -> assertThat(r).containsEntry("amount_cents", "-9000"));
    }

    @Test
    void aWrittenOffAdvanceHasWhenAndTheCategoryInTheNewLastColumnsAndAnotherOneHasThemEmpty() throws IOException {
        long id = dinner("A3");
        long gifts = categories.add("=Gifts", Scope.PRIVATE).id();
        long first = jdbc.sql("select id from split_advance where transaction_id = ? and position = 1").param(id).query(Long.class).single();
        jdbc.sql("insert into advance_writeoff (advance_id, category_id, written_off_at) values (?, ?, '2026-11-25T10:00:00Z')").params(first, gifts).update();

        List<Map<String, String>> advances = rows("advances.csv");

        assertThat(advances.get(0)).containsEntry("written_off_at", "2026-11-25T10:00:00Z").containsEntry("written_off_category_id", Long.toString(gifts))
                .containsEntry("written_off_category", "'=Gifts").containsEntry("person", "'=Robin Example").containsEntry("note", "'+one");
        assertThat(advances.get(1)).containsEntry("written_off_at", "").containsEntry("written_off_category_id", "").containsEntry("written_off_category", "");
    }

    @Test
    void aNoCategoryPartIsOneRowOfSplitNoCategoryPartsWithAGuardedNoteAndNoRowOfSplitParts() throws IOException {
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(-9000, "NC1")));
        long id = transactionId("NC1");
        categories.setSplit(id, List.of(new SplitParts.Row("none", "", "30.00", "=cash"),
                new SplitParts.Row(Long.toString(categories.add("Groceries NC", Scope.PRIVATE).id()), "30.00", ""), new SplitParts.Row("none", "", "", "")));

        List<Map<String, String>> parts = rows("split_no_category_parts.csv");

        assertThat(DataExport.COLUMNS.get("split_no_category_parts.csv")).containsExactly("id", "transaction_id", "position", "amount", "amount_cents",
                "currency", "note");
        assertThat(parts).hasSize(2);
        assertThat(parts.get(0)).containsEntry("transaction_id", Long.toString(id)).containsEntry("position", "1").containsEntry("amount", "-30.00")
                .containsEntry("amount_cents", "-3000").containsEntry("currency", "EUR").containsEntry("note", "'=cash");
        assertThat(parts.get(1)).containsEntry("position", "2").containsEntry("amount_cents", "-3000").containsEntry("note", "");
        assertThat(rows("split_parts.csv")).hasSize(1);
        assertThat(rows("splits.csv")).singleElement().satisfies(r -> assertThat(r).containsEntry("amount_cents", "-9000"));
    }

    @Test
    void aSettlementIsOneRowWithTheAdvanceTheIncomingTransactionTheAmountAndWhen() throws IOException {
        long id = dinner("A2");
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(2000, "A2-back")));
        long back = transactionId("A2-back");
        long advance = jdbc.sql("select id from split_advance where transaction_id = ? and position = 1").param(id).query(Long.class).single();
        jdbc.sql("insert into advance_settlement (advance_id, transaction_id, amount_cents, set_at) values (?, ?, 2000, '2026-11-14T09:00:00Z')")
                .params(advance, back).update();

        assertThat(rows("advance_settlements.csv")).singleElement().satisfies(r -> assertThat(r).containsEntry("advance_id", Long.toString(advance))
                .containsEntry("transaction_id", Long.toString(back)).containsEntry("amount", "20.00").containsEntry("amount_cents", "2000")
                .containsEntry("currency", "EUR").containsEntry("set_at", "2026-11-14T09:00:00Z"));
    }

    @Test
    void theAdvanceFilesAreOrderedByTransactionAndPositionAndByAdvanceThenTransaction() throws IOException {
        long first = dinner("A3");
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(-6000, "A4")));
        long second = transactionId("A4");
        categories.setSplit(second, List.of(new SplitParts.Row("", "Alex Sample", "30.00", ""), new SplitParts.Row("", "Robin Example", "", "")));
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(1000, "A3-back"), booked(2000, "A4-back")));
        List<Long> ids = jdbc.sql("select id from split_advance order by id desc").query(Long.class).list();
        jdbc.sql("insert into advance_settlement (advance_id, transaction_id, amount_cents, set_at) values (?, ?, 1000, '2026-11-14T09:00:00Z')")
                .params(ids.get(0), transactionId("A4-back")).update();
        jdbc.sql("insert into advance_settlement (advance_id, transaction_id, amount_cents, set_at) values (?, ?, 1000, '2026-11-14T09:00:00Z')")
                .params(ids.get(1), transactionId("A3-back")).update();

        assertThat(rows("advances.csv")).extracting(r -> r.get("transaction_id") + "/" + r.get("position"))
                .containsExactly(first + "/1", first + "/2", second + "/1", second + "/2");
        assertThat(rows("advance_settlements.csv")).extracting(r -> Long.parseLong(r.get("advance_id"))).isSorted();
    }

    // ----- category choices and review skips (issue #214)

    @Test
    void aHandChoiceIsOneRowPerTransactionByTransactionIdWithTheCategoryNameAndWhenItWasMade() throws IOException {
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(-1234, "H1"), booked(-5000, "H2")));
        long groceries = categories.add("Groceries Choice", Scope.PRIVATE).id();
        long energy = categories.add("Energy Choice", Scope.PRIVATE).id();
        categories.setHand(transactionId("H2"), energy);
        categories.setHand(transactionId("H1"), groceries);

        List<Map<String, String>> choices = rows("category_choices.csv");
        assertThat(choices).hasSize(2);
        assertThat(choices.get(0)).containsEntry("transaction_id", Long.toString(transactionId("H1")))
                .containsEntry("category_id", Long.toString(groceries)).containsEntry("category", "Groceries Choice")
                .containsEntry("set_at", "2026-11-15T10:00:00Z");
        assertThat(choices.get(1)).containsEntry("transaction_id", Long.toString(transactionId("H2")))
                .containsEntry("category_id", Long.toString(energy)).containsEntry("category", "Energy Choice");
    }

    @Test
    void aChoiceOfACategoryArchivedLaterIsStillThereWithItsName() throws IOException {
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(-1234, "H3")));
        long old = categories.add("Old Choice", Scope.PRIVATE).id();
        categories.setHand(transactionId("H3"), old);
        categories.archive(old);

        assertThat(rows("category_choices.csv")).singleElement().satisfies(r -> assertThat(r)
                .containsEntry("category_id", Long.toString(old)).containsEntry("category", "Old Choice"));
    }

    @Test
    void aChoiceShowsTheTargetCategoryAfterAMerge() throws IOException {
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(-1234, "H4")));
        long from = categories.add("Merge From", Scope.PRIVATE).id();
        long to = categories.add("Merge To", Scope.PRIVATE).id();
        categories.setHand(transactionId("H4"), from);
        jdbc.sql("update transaction_category set category_id = ? where category_id = ?").params(to, from).update();

        assertThat(rows("category_choices.csv")).singleElement().satisfies(r -> assertThat(r)
                .containsEntry("category_id", Long.toString(to)).containsEntry("category", "Merge To"));
    }

    @Test
    void aCategoryGivenOnlyByARuleHasNoChoiceRow() throws IOException {
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(-1234, "H5")));
        long groceries = categories.add("Rule Only", Scope.PRIVATE).id();
        jdbc.sql("update transactions set rule_category_id = ?, rules_checked = 1 where id = ?").params(groceries, transactionId("H5")).update();

        assertThat(rows("category_choices.csv")).isEmpty();
    }

    @Test
    void aCategoryNameThatStartsWithAnEqualsSignIsGuardedButTheIdsAndTheMomentAreNot() throws IOException {
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(-1234, "H6")));
        long odd = categories.add("=Example", Scope.PRIVATE).id();
        categories.setHand(transactionId("H6"), odd);

        assertThat(rows("category_choices.csv")).singleElement().satisfies(r -> assertThat(r).containsEntry("category", "'=Example")
                .containsEntry("transaction_id", Long.toString(transactionId("H6"))).containsEntry("category_id", Long.toString(odd))
                .containsEntry("set_at", "2026-11-15T10:00:00Z"));
    }

    @Test
    void aSkipMarkIsOneRowAndIsGoneAfterUnskipOrAHandChoice() throws IOException {
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(-1234, "K1"), booked(-2000, "K2"), booked(-3000, "K3")));
        long chosen = categories.add("Skip Then Choose", Scope.PRIVATE).id();
        categories.skip(transactionId("K3"));
        categories.skip(transactionId("K1"));
        categories.skip(transactionId("K2"));

        List<Map<String, String>> skips = rows("review_skips.csv");
        assertThat(skips).hasSize(3);
        assertThat(skips.get(0)).containsEntry("transaction_id", Long.toString(transactionId("K1")))
                .containsEntry("set_at", "2026-11-15T10:00:00Z");

        categories.unskip(transactionId("K1"));
        categories.setHand(transactionId("K2"), chosen);

        assertThat(rows("review_skips.csv")).singleElement().satisfies(r -> assertThat(r)
                .containsEntry("transaction_id", Long.toString(transactionId("K3"))));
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
        income.create("SecretIncomeSource", IncomeKind.REPEATING, Money.eur(88802), Rhythm.MONTHLY,
                LocalDate.of(2026, 10, 1), null, "SecretPayer", "NL53SHOP0000000103");
        income.setExpected(income.create("SecretIrregular", IncomeKind.IRREGULAR, null, null, null, null, null, null).id(),
                YearMonth.of(2026, 10), Money.eur(99903));
        categories.setSplit(transactionId("R1"), List.of(new SplitParts.Row(Long.toString(categories.add("SecretSplitCategory", Scope.PRIVATE).id()),
                "900.00", "SecretSplitNote"),
                new SplitParts.Row(Long.toString(categories.add("SecretSplitOther", Scope.PRIVATE).id()), "", "")));
        budgets.set(categories.add("SecretBudgetCategory", Scope.PRIVATE).id(), 44404, "EUR");
        LogCapture log = LogCapture.open();
        try (log) {
            zip();
        }

        String logged = log.list.stream().map(ILoggingEvent::getFormattedMessage).reduce("", (a, b) -> a + "\n" + b);
        assertThat(logged).doesNotContain("Everyday").doesNotContain("NL51XMPL").doesNotContain("SecretReservation")
                .doesNotContain("Corner Grocery").doesNotContain("SecretFixedCost").doesNotContain("SecretProposal")
                .doesNotContain("NL80SHOP").doesNotContain("SecretIncomeSource").doesNotContain("SecretIrregular").doesNotContain("SecretPayer")
                .doesNotContain("SecretSplit").doesNotContain("SecretBudgetCategory").doesNotContain("888.02").doesNotContain("999.03")
                .doesNotContain("444.04").doesNotContain("777.01").doesNotContain("77701").doesNotContain("987.65").doesNotContain("98765").doesNotContain("1234.56");
    }

    // ----- one snapshot (issue #217)

    /** Collects the zip and runs a hook once, at the first write after the bytes seen so far satisfy a condition. */
    private static final class Watching extends java.io.OutputStream {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final java.util.function.Predicate<String> when;
        private final Runnable hook;
        boolean fired;
        String seenWhenFired = "";

        Watching(java.util.function.Predicate<String> when, Runnable hook) {
            this.when = when;
            this.hook = hook;
        }

        @Override
        public void write(int b) {
            bytes.write(b);
            check();
        }

        @Override
        public void write(byte[] b, int off, int len) {
            bytes.write(b, off, len);
            check();
        }

        private void check() {
            if (!fired) {
                String seen = new String(bytes.toByteArray(), StandardCharsets.ISO_8859_1);
                if (when.test(seen)) {
                    fired = true;
                    seenWhenFired = seen;
                    hook.run();
                }
            }
        }
    }

    /** The data descriptor that ends the first entry: after it the transactions file is whole and has been read. */
    private static boolean firstEntryIsWhole(String seen) {
        return seen.contains("PK\u0007\u0008");
    }

    private JdbcClient viaTheOtherConnection() {
        return JdbcClient.create(other);
    }

    @Test
    void aChangeCommittedWhileTheZipIsWrittenIsInEveryFileOrInNone() throws IOException {
        accounts.addBalance(everyday.id(), Money.eur(12345), DAY);
        long gym = fixedCosts.create("Example Gym", Scope.PRIVATE, Money.eur(2500), Rhythm.MONTHLY, LocalDate.of(2026, 11, 1), null, null, null).id();
        insertMonthRow("fixed_cost_paid", "ticked_at", gym, "2026-11", "2026-11-02T08:00:00Z");

        Watching out = new Watching(DataExportTest::firstEntryIsWhole, () -> {
            JdbcClient second = viaTheOtherConnection();
            long added = second.sql("insert into account (name, scope, kind, source, iban, created_at) values ('Sample Savings', 'private', 'savings', 'manual', 'NL24XMPL0000000002', '2026-11-01T08:00:00Z') returning id")
                    .query(Long.class).single();
            second.sql("insert into balance (account_id, amount_cents, currency, balance_date, entered_at) values (?, 777, 'EUR', '2026-11-01', '2026-11-01T08:00:00Z')")
                    .param(added).update();
            second.sql("delete from fixed_cost where id = ?").param(gym).update();
        });
        export.write(out);
        Map<String, byte[]> files = entriesOf(out.bytes.toByteArray());
        String accountsFile = new String(files.get("accounts.csv"), StandardCharsets.UTF_8);
        String balancesFile = new String(files.get("balances.csv"), StandardCharsets.UTF_8);

        assertThat(out.fired).isTrue();
        assertThat(accountsFile).contains("Everyday").doesNotContain("Sample Savings").doesNotContain("NL24XMPL");
        assertThat(balancesFile).contains("12345").doesNotContain("7.77");
        assertThat(new String(files.get("fixed_costs.csv"), StandardCharsets.UTF_8)).contains("Example Gym");
        assertThat(new String(files.get("fixed_cost_paid.csv"), StandardCharsets.UTF_8)).contains("Example Gym").contains("2026-11");
        // The commit did go through: the next export shows the new state, everywhere.
        Map<String, byte[]> next = entries();
        assertThat(new String(next.get("accounts.csv"), StandardCharsets.UTF_8)).contains("Sample Savings");
        assertThat(new String(next.get("fixed_costs.csv"), StandardCharsets.UTF_8)).doesNotContain("Example Gym");
        assertThat(new String(next.get("fixed_cost_paid.csv"), StandardCharsets.UTF_8)).doesNotContain("Example Gym");
    }

    @Test
    void aChangeCommittedBetweenTwoBatchesOfTheBalancesFileDoesNotShowInALaterBatch() throws IOException {
        for (int i = 0; i < 2000; i++) {
            insertBalance(everyday.id(), 100_00L + (i * 37L) % 9973, DAY.minusDays(i % 400));
        }

        AccountService spied = Mockito.spy(accounts);
        int[] batches = {0};
        Mockito.doAnswer(call -> {
            Object batch = call.callRealMethod();
            if (++batches[0] == 2) {
                JdbcClient second = viaTheOtherConnection();
                for (int i = 0; i < 50; i++) {
                    second.sql("insert into balance (account_id, amount_cents, currency, balance_date, entered_at) values (?, 424242, 'EUR', '2026-11-01', '2026-11-01T08:00:00Z')")
                            .param(everyday.id()).update();
                }
            }
            return batch;
        }).when(spied).balanceBatch(Mockito.any(), Mockito.anyInt());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        exportOver(spied).write(out);
        Map<String, byte[]> files = entriesOf(out.toByteArray());

        assertThat(batches[0]).isGreaterThan(2);
        List<List<String>> records = CsvWriterTest.parse(new String(files.get("balances.csv"), StandardCharsets.UTF_8).substring(1));
        assertThat(records).hasSize(1 + 2000);
        assertThat(records.stream().flatMap(List::stream)).doesNotContain("4242.42");
        assertThat(rows("balances.csv")).hasSize(2050);
    }

    @Test
    void theExportWritesNothingAndTakesNoWriteLock() throws Exception {
        accounts.addBalance(everyday.id(), Money.eur(12345), DAY);
        java.util.List<Long> changes = new ArrayList<>();
        Watching out = new Watching(DataExportTest::firstEntryIsWhole, () -> { });
        java.io.OutputStream observed = new java.io.FilterOutputStream(out) {
            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                out.write(b, off, len);
            }

            @Override
            public void flush() throws IOException {
                try {
                    changes.add(JdbcClient.create(dataSource).sql("select total_changes()").query(Long.class).single());
                } catch (RuntimeException e) {
                    throw new IOException(e);
                }
            }
        };
        long rowsBefore = viaTheOtherConnection().sql("select (select count(*) from balance) + (select count(*) from account) + (select count(*) from transactions)").query(Long.class).single();
        // total_changes() counts from the moment the connection was opened, and connections are kept: the export gets a new one.
        gate.exclusive(java.time.Duration.ofSeconds(1), () -> null);

        export.write(observed);

        assertThat(changes).isNotEmpty().containsOnly(0L);
        long rowsAfter = viaTheOtherConnection().sql("select (select count(*) from balance) + (select count(*) from account) + (select count(*) from transactions)").query(Long.class).single();
        assertThat(rowsAfter).isEqualTo(rowsBefore);
        assertThat(zip()).isEqualTo(zip());
    }

    @Test
    void aFailureWhileWritingThrowsAnIoExceptionAndLeavesNoTransactionOpen() throws Exception {
        accounts.addBalance(everyday.id(), Money.eur(12345), DAY);
        int[] writes = {0};
        java.io.OutputStream failing = new java.io.OutputStream() {
            @Override
            public void write(int b) throws IOException {
                if (++writes[0] == 10) {
                    throw new IOException("the browser went away");
                }
            }
        };

        assertThatThrownBy(() -> export.write(failing)).isInstanceOf(IOException.class).hasMessage("the browser went away");

        assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        // No reader is left holding the write-ahead log: it can be reset completely.
        assertThat(viaTheOtherConnection().sql("pragma wal_checkpoint(TRUNCATE)").query((rs, i) -> rs.getInt(1)).single()).isZero();
        assertThat(entries()).hasSize(DataExport.ENTRIES.size());
    }

    @Test
    void whileTheZipIsWrittenARestoreIsToldItIsBusyAndAfterwardsItMayRun() throws Exception {
        accounts.addBalance(everyday.id(), Money.eur(12345), DAY);
        java.util.concurrent.CountDownLatch blocked = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        Watching out = new Watching(DataExportTest::firstEntryIsWhole, () -> {
            blocked.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            java.util.concurrent.Future<?> running = pool.submit(() -> {
                export.write(out);
                return null;
            });
            assertThat(blocked.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            boolean[] ran = {false};

            assertThatThrownBy(() -> gate.exclusive(java.time.Duration.ofMillis(100), () -> ran[0] = true))
                    .isInstanceOfSatisfying(BackupException.class, e -> assertThat(e.reason()).isEqualTo(BackupException.Reason.BUSY));
            assertThat(ran[0]).isFalse();

            release.countDown();
            running.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(gate.exclusive(java.time.Duration.ofSeconds(5), () -> "ran")).isEqualTo("ran");
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    // ----- own IBANs (issue #234) and "no category" marks (issue #256)

    @Test
    void anOwnIbanIsOneRowWithItsNumberIbanGuardedNameScopeAndWhenItWasEntered() throws IOException {
        finances.accounts.OwnIbanService ownIbans = new finances.accounts.OwnIbanService(jdbc, CLOCK, manager, transfers);
        ownIbans.add("NL94XMPL0000000003", "=Business Current", Scope.BUSINESS);
        ownIbans.add("NL67XMPL0000000004", "Loan", Scope.PRIVATE);

        List<Map<String, String>> rows = rows("own_ibans.csv");

        assertThat(rows).hasSize(2);
        assertThat(rows.get(0)).containsEntry("iban", "NL94XMPL0000000003").containsEntry("name", "'=Business Current").containsEntry("scope", "business")
                .containsEntry("created_at", "2026-11-15T10:00:00Z");
        assertThat(rows.get(1)).containsEntry("name", "Loan").containsEntry("scope", "private");
        assertThat(rows).extracting(r -> Long.parseLong(r.get("id"))).isSorted();
    }

    @Test
    void anOwnIbanThatIsAnAccountNowIsStillExportedAsStored() throws IOException {
        finances.accounts.OwnIbanService ownIbans = new finances.accounts.OwnIbanService(jdbc, CLOCK, manager, transfers);
        ownIbans.add("NL94XMPL0000000003", "Business Current", Scope.BUSINESS);
        // The account form refuses an IBAN that is on the list since #236; a bank link or data stored before #236 can still give an
        // account that IBAN, so the account gets it here directly.
        long business = accounts.addManual("Business", Scope.BUSINESS, Kind.CURRENT, null).id();
        jdbc.sql("update account set iban = ? where id = ?").params("NL94XMPL0000000003", business).update();

        assertThat(rows("own_ibans.csv")).singleElement().satisfies(r -> assertThat(r).containsEntry("iban", "NL94XMPL0000000003"));
    }

    @Test
    void aNoCategoryMarkIsOneRowPerTransactionByTransactionIdWithWhenItWasSetAndTheCategoryColumnStaysEmpty() throws IOException {
        transactions.deliver(everyday.id(), Source.CSV, List.of(booked(-1234, "N1"), booked(-500, "N2"), booked(-700, "N3")));
        long first = transactionId("N1");
        long third = transactionId("N3");
        categories.setNone(third);
        categories.setNone(first);

        List<Map<String, String>> rows = rows("no_category_marks.csv");

        assertThat(rows).extracting(r -> Long.parseLong(r.get("transaction_id"))).containsExactly(first, third);
        assertThat(rows).allSatisfy(r -> assertThat(r.get("set_at")).isEqualTo("2026-11-15T10:00:00Z"));
        assertThat(rows("transactions.csv")).allSatisfy(r -> assertThat(r.get("category")).isEmpty());
    }

    @Test
    void accountsHaveTheDayTheyWereArchivedAtTheEnd() throws IOException {
        Account old = accounts.addManual("Old Savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        accounts.archive(old.id());

        List<Map<String, String>> rows = rows("accounts.csv");

        assertThat(DataExport.ACCOUNT_COLUMNS).endsWith("archived", "archived_on");
        assertThat(rows.get(0)).containsEntry("archived_on", "");
        assertThat(rows.get(1)).containsEntry("archived", "yes").containsEntry("archived_on", accounts.today().toString());
    }

    @Test
    void theDebtFixedCostFileIsEntry43AndHoldsTheLinkWithTheNamesOfBoth() throws IOException {
        assertThat(DataExport.ENTRIES.get(42)).isEqualTo("debt_fixed_costs.csv");
        assertThat(DataExport.COLUMNS.get("debt_fixed_costs.csv")).containsExactly("account_id", "account", "fixed_cost_id", "fixed_cost", "linked_at");
        assertThat(rows("debt_fixed_costs.csv")).isEmpty();
        Account loan = accounts.addManual("Car loan", Scope.PRIVATE, Kind.DEBT, null);
        DebtService debts = new DebtService(jdbc, CLOCK, accounts);
        debts.addTerms(loan.id(), finances.accounts.DebtKind.GENERAL, java.time.LocalDate.of(2026, 1, 1), 0, Money.parse("200.00"));
        var cost = fixedCosts.create("Car loan payment", Scope.PRIVATE, Money.parse("200.00"), finances.money.Rhythm.MONTHLY, java.time.LocalDate.of(2026, 6, 1),
                null, null, null);
        debts.linkFixedCost(loan.id(), cost.id());

        assertThat(rows("debt_fixed_costs.csv")).singleElement().satisfies(r -> assertThat(r).containsEntry("account_id", Long.toString(loan.id()))
                .containsEntry("account", "Car loan").containsEntry("fixed_cost_id", Long.toString(cost.id())).containsEntry("fixed_cost", "Car loan payment"));
        assertThat(entries().keySet()).containsExactlyElementsOf(DataExport.ENTRIES);
    }
}
