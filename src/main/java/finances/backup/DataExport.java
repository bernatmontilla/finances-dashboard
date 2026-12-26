package finances.backup;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.DebtLender;
import finances.accounts.DebtService;
import finances.accounts.DebtTerms;
import finances.accounts.FixedCost;
import finances.accounts.FixedCostProposalService;
import finances.accounts.FixedCostRejection;
import finances.accounts.FixedCostService;
import finances.accounts.FixedCostTick;
import finances.accounts.IncomeProposalService;
import finances.accounts.IncomeRejection;
import finances.accounts.IncomeService;
import finances.accounts.IncomeSource;
import finances.accounts.InvestmentFlow;
import finances.accounts.OwnIbanService;
import finances.accounts.StoredOwnIban;
import finances.accounts.InvestmentService;
import finances.accounts.StoredFlowRejection;
import finances.accounts.SavingsGoal;
import finances.accounts.SavingsGoalService;
import finances.accounts.KeptPrice;
import finances.accounts.Reservation;
import finances.accounts.ReservationService;
import finances.accounts.StoredBalance;
import finances.accounts.StoredDebt;
import finances.accounts.StoredExclusion;
import finances.accounts.StoredDebtFixedCost;
import finances.accounts.StoredDebtLink;
import finances.accounts.StoredDebtRejection;
import finances.accounts.StoredFixedCostMatch;
import finances.accounts.StoredIncomeChoice;
import finances.accounts.StoredIncomeExpected;
import finances.accounts.StoredIncomeProposal;
import finances.accounts.StoredProposal;
import finances.accounts.StoredProposalCharge;
import finances.accounts.StoredTransferChoice;
import finances.accounts.StoredTransferRejection;
import finances.accounts.TransactionFilter;
import finances.accounts.TransferService;
import finances.categories.BudgetService;
import finances.categories.Category;
import finances.categories.CategoryRule;
import finances.categories.CategoryService;
import finances.categories.StoredAdvance;
import finances.categories.StoredAdvanceSettlement;
import finances.categories.StoredBudget;
import finances.categories.StoredNoCategoryPart;
import finances.categories.StoredCategoryChoice;
import finances.categories.StoredNoCategoryMark;
import finances.categories.StoredReviewSkip;
import finances.categories.StoredSplit;
import finances.categories.StoredSplitPart;
import finances.categories.InboxStartService;
import finances.money.Money;
import finances.money.Regional;
import finances.settings.AutomationSettings;
import finances.settings.BusinessInNetWorth;
import finances.settings.OptionalPages;
import finances.settings.SetupListService;
import finances.settings.ThemeService;
import finances.settings.TodayLayout;
import finances.sync.AfterTaxService;
import finances.sync.AfterTaxValue;
import finances.sync.BusinessFixedCost;
import finances.sync.BusinessFixedCostsService;
import finances.sync.NotificationService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Everything the owner can see as CSV, one file per table, in one zip (issue #163, {@code docs/contracts/data-export-csv.md}). It is for
 * reading elsewhere, never for restoring: the backup does that. Each file follows the rules of the transactions CSV (#103). The zip only
 * ever goes to the stream it is given: nothing is written to disk or to the log (hard rules 10 and 11). The big table (balances) is read in
 * batches, one written before the next is read; the others are small and are read whole.
 */
@Service
public class DataExport {

    public static final String TRANSACTIONS_ENTRY = "transactions.csv";
    public static final String ACCOUNTS_ENTRY = "accounts.csv";
    public static final String BALANCES_ENTRY = "balances.csv";
    public static final String CATEGORIES_ENTRY = "categories.csv";
    public static final String RULES_ENTRY = "rules.csv";
    public static final String RESERVATIONS_ENTRY = "reservations.csv";
    public static final String FIXED_COSTS_ENTRY = "fixed_costs.csv";
    public static final String AFTER_TAX_VALUES_ENTRY = "after_tax_values.csv";
    public static final String AFTER_TAX_RESERVED_ENTRY = "after_tax_reserved.csv";
    public static final String FIXED_COST_PAID_ENTRY = "fixed_cost_paid.csv";
    public static final String FIXED_COST_UNPAID_ENTRY = "fixed_cost_unpaid.csv";
    public static final String FIXED_COST_SKIPPED_ENTRY = "fixed_cost_skipped.csv";
    public static final String FIXED_COST_MATCHES_ENTRY = "fixed_cost_matches.csv";
    public static final String FIXED_COST_PRICES_KEPT_ENTRY = "fixed_cost_prices_kept.csv";
    public static final String FIXED_COST_PROPOSALS_ENTRY = "fixed_cost_proposals.csv";
    public static final String FIXED_COST_PROPOSAL_CHARGES_ENTRY = "fixed_cost_proposal_charges.csv";
    public static final String FIXED_COST_REJECTIONS_ENTRY = "fixed_cost_rejections.csv";
    public static final String INCOME_SOURCES_ENTRY = "income_sources.csv";
    public static final String INCOME_EXPECTED_ENTRY = "income_expected.csv";
    public static final String INCOME_CHOICES_ENTRY = "income_choices.csv";
    public static final String BUDGETS_ENTRY = "budgets.csv";
    public static final String TRANSFER_CHOICES_ENTRY = "transfer_choices.csv";
    public static final String TRANSFER_REJECTIONS_ENTRY = "transfer_rejections.csv";
    public static final String SPLITS_ENTRY = "splits.csv";
    public static final String SPLIT_PARTS_ENTRY = "split_parts.csv";
    public static final String CATEGORY_CHOICES_ENTRY = "category_choices.csv";
    public static final String REVIEW_SKIPS_ENTRY = "review_skips.csv";
    public static final String INVESTMENT_FLOWS_ENTRY = "investment_flows.csv";
    public static final String SAVINGS_GOALS_ENTRY = "savings_goals.csv";
    public static final String DEBTS_ENTRY = "debts.csv";
    public static final String DEBT_TERMS_ENTRY = "debt_terms.csv";
    public static final String APPEARANCE_ENTRY = "appearance.csv";
    public static final String INBOX_START_ENTRY = "inbox_start.csv";
    public static final String NOTIFICATION_SETTINGS_ENTRY = "notification_settings.csv";
    public static final String NOTIFICATION_SWITCHES_ENTRY = "notification_switches.csv";
    public static final String ADVANCES_ENTRY = "advances.csv";
    public static final String ADVANCE_SETTLEMENTS_ENTRY = "advance_settlements.csv";
    public static final String FIXED_COST_PROPOSAL_EXCLUSIONS_ENTRY = "fixed_cost_proposal_exclusions.csv";
    public static final String DEBT_LENDERS_ENTRY = "debt_lenders.csv";
    public static final String DEBT_LINKS_ENTRY = "debt_links.csv";
    public static final String DEBT_LINK_REJECTIONS_ENTRY = "debt_link_rejections.csv";
    public static final String SPLIT_NO_CATEGORY_PARTS_ENTRY = "split_no_category_parts.csv";
    public static final String DEBT_FIXED_COSTS_ENTRY = "debt_fixed_costs.csv";
    public static final String OWN_IBANS_ENTRY = "own_ibans.csv";
    public static final String NO_CATEGORY_MARKS_ENTRY = "no_category_marks.csv";
    public static final String INCOME_PAUSES_ENTRY = "income_pauses.csv";
    public static final String INCOME_PROPOSALS_ENTRY = "income_proposals.csv";
    public static final String INCOME_PROPOSAL_CHARGES_ENTRY = "income_proposal_charges.csv";
    public static final String INCOME_REJECTIONS_ENTRY = "income_rejections.csv";
    public static final String BUSINESS_FIXED_COSTS_ENTRY = "business_fixed_costs.csv";
    public static final String INVESTMENT_FLOW_REJECTIONS_ENTRY = "investment_flow_rejections.csv";
    public static final String AUTOMATION_SETTINGS_ENTRY = "automation_settings.csv";

    /** The entries, in the order they are written. */
    public static final List<String> ENTRIES = List.of(TRANSACTIONS_ENTRY, ACCOUNTS_ENTRY, BALANCES_ENTRY, CATEGORIES_ENTRY, RULES_ENTRY,
            RESERVATIONS_ENTRY, FIXED_COSTS_ENTRY, AFTER_TAX_VALUES_ENTRY, AFTER_TAX_RESERVED_ENTRY, FIXED_COST_PAID_ENTRY,
            FIXED_COST_UNPAID_ENTRY, FIXED_COST_SKIPPED_ENTRY, FIXED_COST_MATCHES_ENTRY, FIXED_COST_PRICES_KEPT_ENTRY,
            FIXED_COST_PROPOSALS_ENTRY, FIXED_COST_PROPOSAL_CHARGES_ENTRY, FIXED_COST_REJECTIONS_ENTRY, INCOME_SOURCES_ENTRY,
            INCOME_EXPECTED_ENTRY, INCOME_CHOICES_ENTRY, BUDGETS_ENTRY, TRANSFER_CHOICES_ENTRY, TRANSFER_REJECTIONS_ENTRY, SPLITS_ENTRY,
            SPLIT_PARTS_ENTRY, CATEGORY_CHOICES_ENTRY, REVIEW_SKIPS_ENTRY, INVESTMENT_FLOWS_ENTRY, SAVINGS_GOALS_ENTRY, DEBTS_ENTRY, DEBT_TERMS_ENTRY, APPEARANCE_ENTRY, INBOX_START_ENTRY,
            NOTIFICATION_SETTINGS_ENTRY, NOTIFICATION_SWITCHES_ENTRY, ADVANCES_ENTRY, ADVANCE_SETTLEMENTS_ENTRY,
            FIXED_COST_PROPOSAL_EXCLUSIONS_ENTRY, DEBT_LENDERS_ENTRY, DEBT_LINKS_ENTRY, DEBT_LINK_REJECTIONS_ENTRY, SPLIT_NO_CATEGORY_PARTS_ENTRY,
            DEBT_FIXED_COSTS_ENTRY, OWN_IBANS_ENTRY, NO_CATEGORY_MARKS_ENTRY,
            INCOME_PAUSES_ENTRY, INCOME_PROPOSALS_ENTRY, INCOME_PROPOSAL_CHARGES_ENTRY, INCOME_REJECTIONS_ENTRY,
            BUSINESS_FIXED_COSTS_ENTRY, INVESTMENT_FLOW_REJECTIONS_ENTRY, AUTOMATION_SETTINGS_ENTRY);

    // The column names are a public interface: columns are only ever added at the end.
    public static final List<String> ACCOUNT_COLUMNS = List.of("id", "name", "scope", "kind", "source", "iban", "currency", "archived", "archived_on");
    public static final List<String> BALANCE_COLUMNS = List.of("id", "account_id", "account", "balance_date", "amount", "amount_cents",
            "currency", "entered_at", "balance_type", "as_of", "as_of_basis");
    public static final List<String> CATEGORY_COLUMNS = List.of("id", "name", "scope", "archived");
    public static final List<String> RULE_COLUMNS = List.of("id", "position", "category_id", "category", "counterparty", "counterparty_iban",
            "description_words", "account_id", "account", "scope", "direction", "category_hint");
    public static final List<String> RESERVATION_COLUMNS = List.of("id", "name", "scope", "amount", "amount_cents", "currency", "due_date",
            "yearly", "status", "closed_at", "transaction_id", "follows_id", "created_at", "changed_at", "anchor_date", "anchor_amount",
            "anchor_cents");
    public static final List<String> FIXED_COST_COLUMNS = List.of("id", "name", "scope", "amount", "amount_cents", "currency", "rhythm",
            "first_due", "counterparty", "counterparty_iban", "account_id", "account", "paused_at", "ended_on", "created_at", "changed_at", "category_id",
            "category", "transfer_by_hand");
    public static final List<String> AFTER_TAX_VALUE_COLUMNS = List.of("id", "received_at", "as_of", "available", "available_cents",
            "gross_balance", "gross_balance_cents", "currency", "mismatch", "set_apart");
    public static final List<String> AFTER_TAX_RESERVED_COLUMNS = List.of("value_id", "position", "label", "amount", "amount_cents",
            "currency");
    public static final List<String> FIXED_COST_PAID_COLUMNS = List.of("fixed_cost_id", "fixed_cost", "month", "ticked_at");
    public static final List<String> FIXED_COST_UNPAID_COLUMNS = List.of("fixed_cost_id", "fixed_cost", "month", "unticked_at");
    public static final List<String> FIXED_COST_SKIPPED_COLUMNS = List.of("fixed_cost_id", "fixed_cost", "month", "skipped_at");
    public static final List<String> FIXED_COST_MATCH_COLUMNS = List.of("fixed_cost_id", "fixed_cost", "month", "transaction_id",
            "matched_at", "chosen_by_hand");
    public static final List<String> FIXED_COST_PRICE_KEPT_COLUMNS = List.of("fixed_cost_id", "fixed_cost", "transaction_id", "amount",
            "amount_cents", "currency", "kept_at");
    public static final List<String> FIXED_COST_PROPOSAL_COLUMNS = List.of("id", "name", "scope", "counterparty", "counterparty_iban",
            "amount", "amount_cents", "currency", "rhythm", "first_due", "latest_booked", "detected_at");
    public static final List<String> FIXED_COST_PROPOSAL_CHARGE_COLUMNS = List.of("proposal_id", "transaction_id");
    public static final List<String> FIXED_COST_REJECTION_COLUMNS = List.of("id", "scope", "name", "counterparty_iban", "amount",
            "amount_cents", "currency", "rejected_at");
    public static final List<String> INCOME_SOURCE_COLUMNS = List.of("id", "name", "kind", "amount", "amount_cents", "currency", "rhythm",
            "first_due", "ended_on", "counterparty", "counterparty_iban", "created_at", "changed_at", "builtin");
    public static final List<String> INCOME_EXPECTED_COLUMNS = List.of("source_id", "source", "month", "amount", "amount_cents", "currency",
            "set_at");
    public static final List<String> INCOME_CHOICE_COLUMNS = List.of("transaction_id", "source_id", "source", "month", "chosen_at");
    public static final List<String> BUDGET_COLUMNS = List.of("category_id", "category", "from_month", "limit", "limit_cents", "currency",
            "set_at");
    public static final List<String> TRANSFER_CHOICE_COLUMNS = List.of("transaction_id", "choice", "with_transaction_id", "set_at");
    public static final List<String> TRANSFER_REJECTION_COLUMNS = List.of("out_transaction_id", "in_transaction_id", "set_at");
    public static final List<String> SPLIT_COLUMNS = List.of("transaction_id", "amount", "amount_cents", "currency", "set_at");
    public static final List<String> SPLIT_PART_COLUMNS = List.of("id", "transaction_id", "position", "category_id", "category", "amount",
            "amount_cents", "currency", "note");
    public static final List<String> CATEGORY_CHOICE_COLUMNS = List.of("transaction_id", "category_id", "category", "set_at");
    public static final List<String> REVIEW_SKIP_COLUMNS = List.of("transaction_id", "set_at");
    public static final List<String> INVESTMENT_FLOW_COLUMNS = List.of("id", "account_id", "account", "flow_date", "direction", "amount",
            "amount_cents", "currency", "entered_at", "transaction_id");
    public static final List<String> INVESTMENT_FLOW_REJECTION_COLUMNS = List.of("transaction_id", "rejected_at");
    public static final List<String> SAVINGS_GOAL_COLUMNS = List.of("id", "account_id", "account", "name", "target", "target_cents", "currency",
            "target_date", "share", "share_cents", "status", "created_at", "changed_at");
    public static final List<String> DEBT_COLUMNS = List.of("account_id", "account", "debt_kind", "entered_at");
    public static final List<String> APPEARANCE_COLUMNS = List.of("theme", "changed_at", "menu_pages", "setup_hidden_at", "currency", "net_worth_business", "language", "today_blocks");
    public static final List<String> AUTOMATION_SETTINGS_COLUMNS = List.of("sync_time", "current_days", "savings_days", "investment_days", "debt_days",
            "bank_sync_hours", "spending_warning", "file_after", "changed_at", "backup_every", "backup_keep", "backup_folder");
    public static final List<String> INBOX_START_COLUMNS = List.of("start_date", "changed_at");
    public static final List<String> NOTIFICATION_SETTINGS_COLUMNS = List.of("include_amounts_and_names", "changed_at", "free_to_spend_below_cents", "digest_day", "digest_time",
            "business_available_below_cents", "forecast_warn_below_cents");
    public static final List<String> NOTIFICATION_SWITCHES_COLUMNS = List.of("kind", "enabled", "changed_at");
    public static final List<String> ADVANCE_COLUMNS = List.of("id", "transaction_id", "position", "person", "amount", "amount_cents", "currency", "note",
            "written_off_at", "written_off_category_id", "written_off_category");
    public static final List<String> INCOME_PAUSE_COLUMNS = List.of("id", "source_id", "source", "from_month", "until_month", "created_at");
    public static final List<String> INCOME_PROPOSAL_COLUMNS = List.of("id", "name", "counterparty", "counterparty_iban", "amount", "amount_cents",
            "currency", "rhythm", "first_due", "latest_booked", "detected_at");
    public static final List<String> INCOME_PROPOSAL_CHARGE_COLUMNS = List.of("proposal_id", "transaction_id");
    public static final List<String> INCOME_REJECTION_COLUMNS = List.of("id", "name", "counterparty_iban", "amount", "amount_cents", "currency",
            "rejected_at");
    /** {@code source_ref}, not {@code id}: it is the tool's own text identifier and must be guarded as text. */
    public static final List<String> BUSINESS_FIXED_COST_COLUMNS = List.of("source_ref", "name", "amount", "amount_cents", "currency", "rhythm",
            "next_due", "counterparty", "as_of");
    public static final List<String> SPLIT_NO_CATEGORY_PART_COLUMNS = List.of("id", "transaction_id", "position", "amount", "amount_cents", "currency", "note");
    public static final List<String> ADVANCE_SETTLEMENT_COLUMNS = List.of("advance_id", "transaction_id", "amount", "amount_cents", "currency", "set_at");
    public static final List<String> FIXED_COST_PROPOSAL_EXCLUSION_COLUMNS = List.of("transaction_id", "excluded_at");
    public static final List<String> DEBT_LENDER_COLUMNS = List.of("account_id", "account", "counterparty_name", "counterparty_iban", "changed_at");
    public static final List<String> DEBT_LINK_COLUMNS = List.of("transaction_id", "account_id", "account", "linked_at");
    public static final List<String> DEBT_LINK_REJECTION_COLUMNS = List.of("account_id", "account", "transaction_id", "rejected_at");
    public static final List<String> DEBT_FIXED_COST_COLUMNS = List.of("account_id", "account", "fixed_cost_id", "fixed_cost", "linked_at");
    public static final List<String> OWN_IBAN_COLUMNS = List.of("id", "iban", "name", "scope", "created_at");
    public static final List<String> NO_CATEGORY_MARK_COLUMNS = List.of("transaction_id", "set_at");
    public static final List<String> DEBT_TERMS_COLUMNS = List.of("id", "account_id", "account", "applies_from", "rate_percent",
            "rate_thousandths", "monthly_amount", "monthly_amount_cents", "currency", "pause", "entered_at");

    /** The columns of each file, by entry name. */
    public static final Map<String, List<String>> COLUMNS = Map.ofEntries(
            Map.entry(TRANSACTIONS_ENTRY, TransactionExport.COLUMNS),
            Map.entry(ACCOUNTS_ENTRY, ACCOUNT_COLUMNS),
            Map.entry(BALANCES_ENTRY, BALANCE_COLUMNS),
            Map.entry(CATEGORIES_ENTRY, CATEGORY_COLUMNS),
            Map.entry(RULES_ENTRY, RULE_COLUMNS),
            Map.entry(RESERVATIONS_ENTRY, RESERVATION_COLUMNS),
            Map.entry(FIXED_COSTS_ENTRY, FIXED_COST_COLUMNS),
            Map.entry(AFTER_TAX_VALUES_ENTRY, AFTER_TAX_VALUE_COLUMNS),
            Map.entry(AFTER_TAX_RESERVED_ENTRY, AFTER_TAX_RESERVED_COLUMNS),
            Map.entry(FIXED_COST_PAID_ENTRY, FIXED_COST_PAID_COLUMNS),
            Map.entry(FIXED_COST_UNPAID_ENTRY, FIXED_COST_UNPAID_COLUMNS),
            Map.entry(FIXED_COST_SKIPPED_ENTRY, FIXED_COST_SKIPPED_COLUMNS),
            Map.entry(FIXED_COST_MATCHES_ENTRY, FIXED_COST_MATCH_COLUMNS),
            Map.entry(FIXED_COST_PRICES_KEPT_ENTRY, FIXED_COST_PRICE_KEPT_COLUMNS),
            Map.entry(FIXED_COST_PROPOSALS_ENTRY, FIXED_COST_PROPOSAL_COLUMNS),
            Map.entry(FIXED_COST_PROPOSAL_CHARGES_ENTRY, FIXED_COST_PROPOSAL_CHARGE_COLUMNS),
            Map.entry(FIXED_COST_REJECTIONS_ENTRY, FIXED_COST_REJECTION_COLUMNS),
            Map.entry(INCOME_SOURCES_ENTRY, INCOME_SOURCE_COLUMNS),
            Map.entry(INCOME_EXPECTED_ENTRY, INCOME_EXPECTED_COLUMNS),
            Map.entry(INCOME_CHOICES_ENTRY, INCOME_CHOICE_COLUMNS),
            Map.entry(BUDGETS_ENTRY, BUDGET_COLUMNS),
            Map.entry(TRANSFER_CHOICES_ENTRY, TRANSFER_CHOICE_COLUMNS),
            Map.entry(TRANSFER_REJECTIONS_ENTRY, TRANSFER_REJECTION_COLUMNS),
            Map.entry(SPLITS_ENTRY, SPLIT_COLUMNS),
            Map.entry(SPLIT_PARTS_ENTRY, SPLIT_PART_COLUMNS),
            Map.entry(CATEGORY_CHOICES_ENTRY, CATEGORY_CHOICE_COLUMNS),
            Map.entry(REVIEW_SKIPS_ENTRY, REVIEW_SKIP_COLUMNS),
            Map.entry(INVESTMENT_FLOWS_ENTRY, INVESTMENT_FLOW_COLUMNS),
            Map.entry(INVESTMENT_FLOW_REJECTIONS_ENTRY, INVESTMENT_FLOW_REJECTION_COLUMNS),
            Map.entry(SAVINGS_GOALS_ENTRY, SAVINGS_GOAL_COLUMNS),
            Map.entry(DEBTS_ENTRY, DEBT_COLUMNS),
            Map.entry(DEBT_TERMS_ENTRY, DEBT_TERMS_COLUMNS),
            Map.entry(APPEARANCE_ENTRY, APPEARANCE_COLUMNS),
            Map.entry(INBOX_START_ENTRY, INBOX_START_COLUMNS),
            Map.entry(AUTOMATION_SETTINGS_ENTRY, AUTOMATION_SETTINGS_COLUMNS),
            Map.entry(NOTIFICATION_SETTINGS_ENTRY, NOTIFICATION_SETTINGS_COLUMNS),
            Map.entry(NOTIFICATION_SWITCHES_ENTRY, NOTIFICATION_SWITCHES_COLUMNS),
            Map.entry(ADVANCES_ENTRY, ADVANCE_COLUMNS),
            Map.entry(ADVANCE_SETTLEMENTS_ENTRY, ADVANCE_SETTLEMENT_COLUMNS),
            Map.entry(FIXED_COST_PROPOSAL_EXCLUSIONS_ENTRY, FIXED_COST_PROPOSAL_EXCLUSION_COLUMNS),
            Map.entry(DEBT_LENDERS_ENTRY, DEBT_LENDER_COLUMNS),
            Map.entry(DEBT_LINKS_ENTRY, DEBT_LINK_COLUMNS),
            Map.entry(DEBT_LINK_REJECTIONS_ENTRY, DEBT_LINK_REJECTION_COLUMNS),
            Map.entry(SPLIT_NO_CATEGORY_PARTS_ENTRY, SPLIT_NO_CATEGORY_PART_COLUMNS),
            Map.entry(DEBT_FIXED_COSTS_ENTRY, DEBT_FIXED_COST_COLUMNS),
            Map.entry(OWN_IBANS_ENTRY, OWN_IBAN_COLUMNS),
            Map.entry(NO_CATEGORY_MARKS_ENTRY, NO_CATEGORY_MARK_COLUMNS),
            Map.entry(INCOME_PAUSES_ENTRY, INCOME_PAUSE_COLUMNS),
            Map.entry(INCOME_PROPOSALS_ENTRY, INCOME_PROPOSAL_COLUMNS),
            Map.entry(INCOME_PROPOSAL_CHARGES_ENTRY, INCOME_PROPOSAL_CHARGE_COLUMNS),
            Map.entry(INCOME_REJECTIONS_ENTRY, INCOME_REJECTION_COLUMNS),
            Map.entry(BUSINESS_FIXED_COSTS_ENTRY, BUSINESS_FIXED_COST_COLUMNS));

    /** Balance rows per read. */
    static final int BATCH = 200;

    private static final List<String> NUMERIC_NAMES = List.of("id", "position", "balance_date", "amount", "amount_cents", "entered_at",
            "as_of", "due_date", "closed_at", "created_at", "changed_at", "anchor_date", "anchor_amount", "anchor_cents", "first_due",
            "paused_at", "ended_on", "received_at", "available", "available_cents", "gross_balance", "gross_balance_cents", "month", "ticked_at", "unticked_at",
            "skipped_at", "matched_at", "kept_at", "latest_booked", "detected_at", "rejected_at", "from_month", "limit", "limit_cents", "set_at",
            "chosen_at", "flow_date", "target", "target_cents", "target_date", "share", "share_cents", "applies_from", "rate_percent",
            "rate_thousandths", "monthly_amount", "monthly_amount_cents", "excluded_at", "linked_at", "next_due");

    private final AccountService accounts;
    private final InvestmentService investments;
    private final SavingsGoalService savingsGoals;
    private final DebtService debts;
    private final ThemeService themes;
    private final OptionalPages pages;
    private final SetupListService setupList;
    private final TodayLayout todayLayout;
    private final AutomationSettings automation;
    private final BusinessInNetWorth businessInNetWorth;
    private final InboxStartService inboxStart;
    private final NotificationService notifications;
    private final CategoryService categories;
    private final ReservationService reservations;
    private final FixedCostService fixedCosts;
    private final FixedCostProposalService proposals;
    private final AfterTaxService afterTax;
    private final IncomeService income;
    private final IncomeProposalService incomeProposals;
    private final BusinessFixedCostsService businessFixedCosts;
    private final BudgetService budgets;
    private final TransferService transfers;
    private final OwnIbanService ownIbans;
    private final TransactionExport transactions;
    private final Clock clock;
    private final TransactionTemplate snapshot;

    public DataExport(AccountService accounts, InvestmentService investments, SavingsGoalService savingsGoals, DebtService debts, ThemeService themes, OptionalPages pages, SetupListService setupList, BusinessInNetWorth businessInNetWorth, TodayLayout todayLayout, AutomationSettings automation, InboxStartService inboxStart, NotificationService notifications, CategoryService categories, ReservationService reservations, FixedCostService fixedCosts,
            FixedCostProposalService proposals, AfterTaxService afterTax, IncomeService income, BudgetService budgets,
            TransferService transfers, OwnIbanService ownIbans, TransactionExport transactions, IncomeProposalService incomeProposals,
            BusinessFixedCostsService businessFixedCosts, Clock clock, PlatformTransactionManager manager) {
        this.accounts = accounts;
        this.investments = investments;
        this.savingsGoals = savingsGoals;
        this.debts = debts;
        this.themes = themes;
        this.pages = pages;
        this.setupList = setupList;
        this.todayLayout = todayLayout;
        this.automation = automation;
        this.businessInNetWorth = businessInNetWorth;
        this.inboxStart = inboxStart;
        this.notifications = notifications;
        this.categories = categories;
        this.reservations = reservations;
        this.fixedCosts = fixedCosts;
        this.proposals = proposals;
        this.afterTax = afterTax;
        this.income = income;
        this.incomeProposals = incomeProposals;
        this.businessFixedCosts = businessFixedCosts;
        this.budgets = budgets;
        this.transfers = transfers;
        this.ownIbans = ownIbans;
        this.transactions = transactions;
        this.clock = clock;
        this.snapshot = new TransactionTemplate(manager);
    }

    public String fileName() {
        return "finances-export-" + accounts.today() + ".zip";
    }

    /**
     * Writes the zip to {@code out} and flushes it; does not close {@code out}. All files are read inside one transaction, so they show one
     * committed state of the database (WAL: a reader never blocks a writer). A failure half way leaves a broken zip, never a whole one. */
    public void write(OutputStream out) throws IOException {
        try {
            snapshot.executeWithoutResult(status -> {
                try {
                    writeSnapshot(out);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                } finally {
                    // Nothing is written; the transaction only holds one committed state to read from.
                    status.setRollbackOnly();
                }
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    private void writeSnapshot(OutputStream out) throws IOException {
        FileTime now = FileTime.from(Instant.now(clock));
        ZipOutputStream zip = new ZipOutputStream(out);

        entry(zip, TRANSACTIONS_ENTRY, now);
        transactions.writeInSnapshot(TransactionFilter.none(), zip);
        zip.closeEntry();

        List<Account> every = new ArrayList<>(accounts.everyAccount());
        every.sort(Comparator.comparingLong(Account::id));
        Map<Long, String> accountNames = new HashMap<>();
        every.forEach(account -> accountNames.put(account.id(), account.name()));
        List<Category> allCategories = categories.categories();
        Map<Long, String> categoryNames = new HashMap<>();
        allCategories.forEach(category -> categoryNames.put(category.id(), category.name()));

        Map<Long, java.time.LocalDate> archivedOn = accounts.archiveDates();
        table(zip, ACCOUNTS_ENTRY, now, csv -> {
            for (Account a : every) {
                csv.row(List.of(Long.toString(a.id()), a.name(), a.scope().code(), a.kind().code(), a.source().code(), text(a.iban()), Regional.currency(),
                        yesNo(a.archived()), archivedOn.containsKey(a.id()) ? archivedOn.get(a.id()).toString() : ""));
            }
        });
        table(zip, BALANCES_ENTRY, now, csv -> {
            Long after = null;
            while (true) {
                List<StoredBalance> batch = accounts.balanceBatch(after, BATCH);
                for (StoredBalance b : batch) {
                    csv.row(List.of(Long.toString(b.id()), Long.toString(b.accountId()), name(accountNames, b.accountId()), b.date().toString(),
                            b.amount().plain(), Long.toString(b.amount().cents()), b.amount().currency(), b.enteredAt().toString(),
                            text(b.type()), b.asOf() == null ? "" : b.asOf().toString(), b.basis() == null ? "" : b.basis().code()));
                }
                csv.flush();
                if (batch.size() < BATCH) {
                    break;
                }
                after = batch.get(batch.size() - 1).id();
            }
        });
        table(zip, CATEGORIES_ENTRY, now, csv -> {
            for (Category c : allCategories.stream().sorted(Comparator.comparingLong(Category::id)).toList()) {
                csv.row(List.of(Long.toString(c.id()), c.name(), c.scope() == null ? "" : c.scope().code(), yesNo(c.archived())));
            }
        });
        table(zip, RULES_ENTRY, now, csv -> {
            for (CategoryRule r : categories.rules()) {
                csv.row(List.of(Long.toString(r.id()), Integer.toString(r.position()), Long.toString(r.categoryId()),
                        name(categoryNames, r.categoryId()), text(r.counterparty()), text(r.counterpartyIban()), text(r.descriptionWords()),
                        r.accountId() == null ? "" : r.accountId().toString(), r.accountId() == null ? "" : name(accountNames, r.accountId()),
                        r.scope() == null ? "" : r.scope().code(),
                        r.direction() == null ? "" : r.direction().name().toLowerCase(java.util.Locale.ROOT), text(r.categoryHint())));
            }
        });
        table(zip, RESERVATIONS_ENTRY, now, csv -> {
            for (Reservation r : reservations.all()) {
                csv.row(List.of(Long.toString(r.id()), r.name(), r.scope().code(), r.amount().plain(), Long.toString(r.amount().cents()),
                        r.amount().currency(), r.dueDate().toString(), yesNo(r.yearly()), r.isOpen() ? "open" : "closed",
                        moment(r.closedAt()), id(r.transactionId()), id(r.followsId()), moment(r.createdAt()), moment(r.changedAt()),
                        r.anchorDate().toString(), r.anchorAmount().plain(), Long.toString(r.anchorAmount().cents())));
            }
        });
        table(zip, FIXED_COSTS_ENTRY, now, csv -> {
            for (FixedCost f : fixedCosts.all()) {
                csv.row(List.of(Long.toString(f.id()), f.name(), f.scope().code(), f.amount().plain(), Long.toString(f.amount().cents()),
                        f.amount().currency(), f.rhythm().code(), f.firstDue().toString(), text(f.counterpartyName()),
                        text(f.counterpartyIban()), id(f.accountId()), f.accountId() == null ? "" : name(accountNames, f.accountId()),
                        moment(f.pausedAt()), date(f.endedOn()), moment(f.createdAt()), moment(f.changedAt()), id(f.categoryId()),
                        f.categoryId() == null ? "" : name(categoryNames, f.categoryId()), yesNo(f.transferByHand())));
            }
        });
        List<AfterTaxService.StoredValue> afterTaxValues = afterTax.everyValue().stream()
                .sorted(Comparator.comparingLong(entry -> entry.value().id())).toList();
        List<AfterTaxValue> values = afterTaxValues.stream().map(AfterTaxService.StoredValue::value).toList();
        table(zip, AFTER_TAX_VALUES_ENTRY, now, csv -> {
            for (AfterTaxService.StoredValue entry : afterTaxValues) {
                AfterTaxValue v = entry.value();
                csv.row(List.of(Long.toString(v.id()), v.receivedAt().toString(), v.asOf().toString(), v.available().plain(),
                        Long.toString(v.availableCents()), v.hasGross() ? v.gross().plain() : "",
                        v.hasGross() ? Long.toString(v.grossBalanceCents()) : "", Regional.currency(), yesNo(v.mismatch()), yesNo(entry.setApart())));
            }
        });
        table(zip, AFTER_TAX_RESERVED_ENTRY, now, csv -> {
            for (AfterTaxValue v : values) {
                int position = 0;
                for (AfterTaxValue.Reserved line : v.reserved()) {
                    csv.row(List.of(Long.toString(v.id()), Integer.toString(position++), line.label(), line.amount().plain(),
                            Long.toString(line.amountCents()), Regional.currency()));
                }
            }
        });
        Map<Long, String> fixedCostNames = new HashMap<>();
        fixedCosts.all().forEach(cost -> fixedCostNames.put(cost.id(), cost.name()));
        monthTable(zip, FIXED_COST_PAID_ENTRY, now, fixedCosts.ticks(), fixedCostNames);
        monthTable(zip, FIXED_COST_UNPAID_ENTRY, now, fixedCosts.unticks(), fixedCostNames);
        monthTable(zip, FIXED_COST_SKIPPED_ENTRY, now, fixedCosts.skips(), fixedCostNames);
        table(zip, FIXED_COST_MATCHES_ENTRY, now, csv -> {
            for (StoredFixedCostMatch m : fixedCosts.links()) {
                csv.row(List.of(Long.toString(m.fixedCostId()), name(fixedCostNames, m.fixedCostId()), m.month().toString(),
                        Long.toString(m.transactionId()), moment(m.matchedAt()), m.chosenByHand() ? "yes" : "no"));
            }
        });
        table(zip, FIXED_COST_PRICES_KEPT_ENTRY, now, csv -> {
            for (KeptPrice k : fixedCosts.keptPrices()) {
                csv.row(List.of(Long.toString(k.fixedCostId()), name(fixedCostNames, k.fixedCostId()), Long.toString(k.transactionId()),
                        k.amount() == null ? "" : k.amount().plain(), k.amount() == null ? "" : Long.toString(k.amount().cents()), Regional.currency(),
                        moment(k.keptAt())));
            }
        });
        table(zip, FIXED_COST_PROPOSALS_ENTRY, now, csv -> {
            for (StoredProposal p : proposals.storedProposals()) {
                csv.row(List.of(Long.toString(p.id()), p.name(), p.scope().code(), text(p.counterpartyName()), text(p.counterpartyIban()),
                        p.amount().plain(), Long.toString(p.amount().cents()), p.amount().currency(), p.rhythm().code(),
                        p.firstDue().toString(), p.latestBooked().toString(), moment(p.detectedAt())));
            }
        });
        table(zip, FIXED_COST_PROPOSAL_CHARGES_ENTRY, now, csv -> {
            for (StoredProposalCharge c : proposals.storedCharges()) {
                csv.row(List.of(Long.toString(c.proposalId()), Long.toString(c.transactionId())));
            }
        });
        table(zip, FIXED_COST_REJECTIONS_ENTRY, now, csv -> {
            for (FixedCostRejection r : proposals.rejections().stream().sorted(Comparator.comparingLong(FixedCostRejection::id)).toList()) {
                csv.row(List.of(Long.toString(r.id()), r.scope().code(), r.name(), text(r.counterpartyIban()), r.amount().plain(),
                        Long.toString(r.amount().cents()), r.amount().currency(), moment(r.rejectedAt())));
            }
        });

        List<IncomeSource> sources = income.sources().stream().sorted(Comparator.comparingLong(IncomeSource::id)).toList();
        Map<Long, String> sourceNames = new HashMap<>();
        sources.forEach(source -> sourceNames.put(source.id(), source.name()));
        table(zip, INCOME_SOURCES_ENTRY, now, csv -> {
            for (IncomeSource s : sources) {
                boolean amount = s.amount() != null;
                csv.row(List.of(Long.toString(s.id()), s.name(), s.kind().code(), amount ? s.amount().plain() : "",
                        amount ? Long.toString(s.amount().cents()) : "", Regional.currency(), s.rhythm() == null ? "" : s.rhythm().code(), date(s.firstDue()),
                        date(s.endedOn()), text(s.counterpartyName()), text(s.counterpartyIban()), moment(s.createdAt()), moment(s.changedAt()),
                        yesNo(s.builtIn())));
            }
        });
        table(zip, INCOME_EXPECTED_ENTRY, now, csv -> {
            for (StoredIncomeExpected e : income.storedExpected()) {
                csv.row(List.of(Long.toString(e.sourceId()), name(sourceNames, e.sourceId()), e.month().toString(), e.amount().plain(),
                        Long.toString(e.amount().cents()), e.amount().currency(), moment(e.setAt())));
            }
        });
        table(zip, INCOME_CHOICES_ENTRY, now, csv -> {
            for (StoredIncomeChoice c : income.storedChoices()) {
                csv.row(List.of(Long.toString(c.transactionId()), id(c.sourceId()), c.sourceId() == null ? "" : name(sourceNames, c.sourceId()),
                        c.month() == null ? "" : c.month().toString(), moment(c.chosenAt())));
            }
        });
        table(zip, BUDGETS_ENTRY, now, csv -> {
            for (StoredBudget b : budgets.storedBudgets()) {
                csv.row(List.of(Long.toString(b.categoryId()), name(categoryNames, b.categoryId()), b.fromMonth().toString(),
                        b.limit() == null ? "" : b.limit().plain(), b.limit() == null ? "" : Long.toString(b.limit().cents()), Regional.currency(),
                        moment(b.setAt())));
            }
        });
        table(zip, TRANSFER_CHOICES_ENTRY, now, csv -> {
            for (StoredTransferChoice c : transfers.storedChoices()) {
                csv.row(List.of(Long.toString(c.transactionId()), c.choice(), id(c.withTransactionId()), moment(c.setAt())));
            }
        });
        table(zip, TRANSFER_REJECTIONS_ENTRY, now, csv -> {
            for (StoredTransferRejection r : transfers.storedRejections()) {
                csv.row(List.of(Long.toString(r.outTransactionId()), Long.toString(r.inTransactionId()), moment(r.setAt())));
            }
        });
        table(zip, SPLITS_ENTRY, now, csv -> {
            for (StoredSplit s : categories.storedSplits()) {
                csv.row(List.of(Long.toString(s.transactionId()), s.amount().plain(), Long.toString(s.amount().cents()), s.amount().currency(),
                        moment(s.setAt())));
            }
        });
        table(zip, SPLIT_PARTS_ENTRY, now, csv -> {
            for (StoredSplitPart p : categories.storedSplitParts()) {
                csv.row(List.of(Long.toString(p.id()), Long.toString(p.transactionId()), Integer.toString(p.position()),
                        Long.toString(p.categoryId()), name(categoryNames, p.categoryId()), p.amount().plain(),
                        Long.toString(p.amount().cents()), p.amount().currency(), text(p.note())));
            }
        });
        table(zip, CATEGORY_CHOICES_ENTRY, now, csv -> {
            for (StoredCategoryChoice c : categories.storedChoices()) {
                csv.row(List.of(Long.toString(c.transactionId()), Long.toString(c.categoryId()), name(categoryNames, c.categoryId()),
                        moment(c.setAt())));
            }
        });
        table(zip, REVIEW_SKIPS_ENTRY, now, csv -> {
            for (StoredReviewSkip s : categories.storedSkips()) {
                csv.row(List.of(Long.toString(s.transactionId()), moment(s.setAt())));
            }
        });
        table(zip, INVESTMENT_FLOWS_ENTRY, now, csv -> {
            Long after = null;
            while (true) {
                List<InvestmentFlow> batch = investments.flowBatch(after, BATCH);
                for (InvestmentFlow f : batch) {
                    csv.row(List.of(Long.toString(f.id()), Long.toString(f.accountId()), name(accountNames, f.accountId()), f.date().toString(),
                            f.direction().code(), f.amount().plain(), Long.toString(f.amount().cents()), f.amount().currency(),
                            f.enteredAt().toString(), f.transactionId() == null ? "" : Long.toString(f.transactionId())));
                }
                csv.flush();
                if (batch.size() < BATCH) {
                    break;
                }
                after = batch.get(batch.size() - 1).id();
            }
        });

        table(zip, SAVINGS_GOALS_ENTRY, now, csv -> {
            Long after = null;
            while (true) {
                List<SavingsGoal> batch = savingsGoals.batch(after, BATCH);
                for (SavingsGoal g : batch) {
                    csv.row(List.of(Long.toString(g.id()), Long.toString(g.accountId()), name(accountNames, g.accountId()), g.name(),
                            g.target().plain(), Long.toString(g.target().cents()), g.target().currency(),
                            g.targetDate() == null ? "" : g.targetDate().toString(), g.share() == null ? "" : g.share().plain(),
                            g.share() == null ? "" : Long.toString(g.share().cents()), g.status().code(), g.createdAt().toString(),
                            g.changedAt() == null ? "" : g.changedAt().toString()));
                }
                csv.flush();
                if (batch.size() < BATCH) {
                    break;
                }
                after = batch.get(batch.size() - 1).id();
            }
        });

        table(zip, DEBTS_ENTRY, now, csv -> {
            for (StoredDebt d : debts.storedDebts()) {
                csv.row(List.of(Long.toString(d.accountId()), name(accountNames, d.accountId()), d.kind().code(), d.enteredAt().toString()));
            }
        });
        table(zip, DEBT_TERMS_ENTRY, now, csv -> {
            Long after = null;
            while (true) {
                List<DebtTerms> batch = debts.termsBatch(after, BATCH);
                for (DebtTerms t : batch) {
                    csv.row(List.of(Long.toString(t.id()), Long.toString(t.accountId()), name(accountNames, t.accountId()),
                            t.appliesFrom().toString(), t.rateText(), Long.toString(t.rateThousandths()), t.payment().plain(),
                            Long.toString(t.payment().cents()), t.payment().currency(), t.isPause() ? "yes" : "no", t.enteredAt().toString()));
                }
                csv.flush();
                if (batch.size() < BATCH) {
                    break;
                }
                after = batch.get(batch.size() - 1).id();
            }
        });

        table(zip, APPEARANCE_ENTRY, now, csv -> {
            ThemeService.Stored stored = themes.stored();
            csv.row(List.of(stored.theme().value(), moment(stored.changedAt()), pages.choice().value(), moment(setupList.hiddenAt().orElse(null)),
                    Regional.currency(), businessInNetWorth.choice().value(), Regional.language().code(), text(todayLayout.stored())));
        });

        table(zip, INBOX_START_ENTRY, now, csv -> {
            InboxStartService.Stored stored = inboxStart.stored();
            csv.row(List.of(stored.startDate().toString(), moment(stored.changedAt())));
        });

        table(zip, NOTIFICATION_SETTINGS_ENTRY, now, csv -> {
            NotificationService.StoredSettings stored = notifications.storedSettings();
            NotificationService.DigestSchedule digest = notifications.digestSchedule();
            csv.row(List.of(yesNo(stored.includeAmountsAndNames()), moment(stored.changedAt()), Long.toString(stored.freeToSpendBelowCents()),
                    Integer.toString(digest.day()), digest.time().toString(), Long.toString(notifications.businessAvailableBelow().cents()),
                    notifications.forecastWarnBelow().map(m -> Long.toString(m.cents())).orElse("")));
        });

        table(zip, NOTIFICATION_SWITCHES_ENTRY, now, csv -> {
            for (NotificationService.StoredSwitch s : notifications.storedSwitches()) {
                csv.row(List.of(s.kind(), yesNo(s.enabled()), moment(s.changedAt())));
            }
        });

        // Advances (issue #156): the person and the note are text, so the formula guard applies to them.
        table(zip, ADVANCES_ENTRY, now, csv -> {
            for (StoredAdvance a : categories.storedAdvances()) {
                csv.row(List.of(Long.toString(a.id()), Long.toString(a.transactionId()), Integer.toString(a.position()), a.person(), a.amount().plain(),
                        Long.toString(a.amount().cents()), a.amount().currency(), text(a.note()), moment(a.writtenOffAt()),
                        a.writtenOffCategoryId() == null ? "" : Long.toString(a.writtenOffCategoryId()), text(a.writtenOffCategory())));
            }
        });
        table(zip, ADVANCE_SETTLEMENTS_ENTRY, now, csv -> {
            for (StoredAdvanceSettlement s : categories.storedSettlements()) {
                csv.row(List.of(Long.toString(s.advanceId()), Long.toString(s.transactionId()), s.amount().plain(), Long.toString(s.amount().cents()),
                        s.amount().currency(), moment(s.setAt())));
            }
        });
        table(zip, FIXED_COST_PROPOSAL_EXCLUSIONS_ENTRY, now, csv -> {
            for (StoredExclusion e : proposals.storedExclusions()) {
                csv.row(List.of(Long.toString(e.transactionId()), moment(e.excludedAt())));
            }
        });

        table(zip, DEBT_LENDERS_ENTRY, now, csv -> {
            for (DebtLender l : debts.storedLenders()) {
                csv.row(List.of(Long.toString(l.accountId()), name(accountNames, l.accountId()), l.counterpartyName() == null ? "" : l.counterpartyName(),
                        l.counterpartyIban() == null ? "" : l.counterpartyIban(), moment(l.changedAt())));
            }
        });
        table(zip, DEBT_LINKS_ENTRY, now, csv -> {
            for (StoredDebtLink l : debts.storedLinks()) {
                csv.row(List.of(Long.toString(l.transactionId()), Long.toString(l.accountId()), name(accountNames, l.accountId()), moment(l.linkedAt())));
            }
        });
        table(zip, DEBT_LINK_REJECTIONS_ENTRY, now, csv -> {
            for (StoredDebtRejection r : debts.storedRejections()) {
                csv.row(List.of(Long.toString(r.accountId()), name(accountNames, r.accountId()), Long.toString(r.transactionId()), moment(r.rejectedAt())));
            }
        });
        // Parts of a split without a category (issue #258): the note is text, so the formula guard applies to it.
        table(zip, SPLIT_NO_CATEGORY_PARTS_ENTRY, now, csv -> {
            for (StoredNoCategoryPart n : categories.storedNoCategoryParts()) {
                csv.row(List.of(Long.toString(n.id()), Long.toString(n.transactionId()), Integer.toString(n.position()), n.amount().plain(),
                        Long.toString(n.amount().cents()), n.amount().currency(), text(n.note())));
            }
        });
        table(zip, DEBT_FIXED_COSTS_ENTRY, now, csv -> {
            for (StoredDebtFixedCost f : debts.storedFixedCostLinks()) {
                csv.row(List.of(Long.toString(f.accountId()), name(accountNames, f.accountId()), Long.toString(f.fixedCostId()),
                        name(fixedCostNames, f.fixedCostId()), moment(f.linkedAt())));
            }
        });
        // Own IBANs without an account (issue #234): the IBAN and the name are text, so the formula guard applies.
        table(zip, OWN_IBANS_ENTRY, now, csv -> {
            for (StoredOwnIban o : ownIbans.storedEntries()) {
                csv.row(List.of(Long.toString(o.id()), o.iban(), o.name(), o.scope().code(), moment(o.createdAt())));
            }
        });
        // "No category" marks (issue #256).
        table(zip, NO_CATEGORY_MARKS_ENTRY, now, csv -> {
            for (StoredNoCategoryMark m : categories.storedNoCategoryMarks()) {
                csv.row(List.of(Long.toString(m.transactionId()), moment(m.setAt())));
            }
        });

        // Pauses of a repeating income source (issue #168), by source then month, as IncomeService reads them.
        table(zip, INCOME_PAUSES_ENTRY, now, csv -> {
            for (IncomeService.Pause p : income.pauses()) {
                csv.row(List.of(Long.toString(p.id()), Long.toString(p.sourceId()), name(sourceNames, p.sourceId()), p.from().toString(),
                        p.until() == null ? "" : p.until().toString(), moment(p.createdAt())));
            }
        });

        // Income proposals and what the owner rejected (issue #528): the proposals are derived, the rejections are the owner's.
        table(zip, INCOME_PROPOSALS_ENTRY, now, csv -> {
            for (StoredIncomeProposal p : incomeProposals.storedProposals()) {
                csv.row(List.of(Long.toString(p.id()), p.name(), text(p.counterpartyName()), text(p.counterpartyIban()), p.amount().plain(),
                        Long.toString(p.amount().cents()), p.amount().currency(), p.rhythm().code(), p.firstDue().toString(),
                        p.latestBooked().toString(), moment(p.detectedAt())));
            }
        });
        table(zip, INCOME_PROPOSAL_CHARGES_ENTRY, now, csv -> {
            for (StoredProposalCharge c : incomeProposals.storedCharges()) {
                csv.row(List.of(Long.toString(c.proposalId()), Long.toString(c.transactionId())));
            }
        });
        table(zip, INCOME_REJECTIONS_ENTRY, now, csv -> {
            for (IncomeRejection r : incomeProposals.rejections().stream().sorted(Comparator.comparingLong(IncomeRejection::id)).toList()) {
                csv.row(List.of(Long.toString(r.id()), r.name(), text(r.counterpartyIban()), r.amount().plain(), Long.toString(r.amount().cents()),
                        r.amount().currency(), moment(r.rejectedAt())));
            }
        });

        // The business fixed costs the bookkeeping tool last told (issue #492): shown only, never part of a figure. Every row carries the
        // moment of the answer they come from (hard rule 9); nothing stored means no rows. The tool's own id is text, so it is guarded.
        table(zip, BUSINESS_FIXED_COSTS_ENTRY, now, csv -> {
            String asOf = businessFixedCosts.appliedAsOf().map(Instant::toString).orElse("");
            for (BusinessFixedCost c : businessFixedCosts.costs().stream().sorted(Comparator.comparing(BusinessFixedCost::id)).toList()) {
                csv.row(List.of(c.id(), c.name(), Money.ofCents(c.amountCents()).plain(), Long.toString(c.amountCents()), Regional.currency(), c.rhythm().code(),
                        c.nextDue().toString(), text(c.counterparty()), asOf));
            }
        });

        // The transfers the owner said are no deposit or withdrawal of an investment account (issue #279).
        table(zip, INVESTMENT_FLOW_REJECTIONS_ENTRY, now, csv -> {
            for (StoredFlowRejection r : investments.storedRejections()) {
                csv.row(List.of(Long.toString(r.transactionId()), moment(r.rejectedAt())));
            }
        });

        // What the owner chose about what happens by itself (docs/decisions/more-settings.md); empty for what follows the installation.
        table(zip, AUTOMATION_SETTINGS_ENTRY, now, csv -> {
            AutomationSettings.Stored stored = automation.stored();
            AutomationSettings.Ages ages = stored.ages();
            AutomationSettings.BackupPlan backup = automation.backup();
            csv.row(List.of(stored.syncTime() == null ? "" : stored.syncTime().toString(), number(ages.currentDays()), number(ages.savingsDays()),
                    number(ages.investmentDays()), number(ages.debtDays()), number(ages.bankSyncHours()), stored.spendingWarning().code(),
                    Integer.toString(stored.fileAfter()), moment(stored.changedAt()), backup.every().code(), Integer.toString(backup.keep()), text(backup.folder())));
        });

        zip.finish();
        zip.flush();
    }

    /** A file of the owner's answers about a month of a fixed cost: the fixed cost, its name, the month and when. */
    private void monthTable(ZipOutputStream zip, String entry, FileTime now, List<FixedCostTick> ticks, Map<Long, String> fixedCostNames)
            throws IOException {
        table(zip, entry, now, csv -> {
            for (FixedCostTick t : ticks) {
                csv.row(List.of(Long.toString(t.fixedCostId()), name(fixedCostNames, t.fixedCostId()), t.month().toString(), moment(t.at())));
            }
        });
    }

    // ----- one file

    private interface Rows {
        void write(Table csv) throws IOException;
    }

    private void table(ZipOutputStream zip, String name, FileTime now, Rows rows) throws IOException {
        entry(zip, name, now);
        Writer writer = new OutputStreamWriter(zip, StandardCharsets.UTF_8);
        CsvWriter csv = new CsvWriter(writer);
        csv.writeByteOrderMark();
        List<String> columns = COLUMNS.get(name);
        csv.record(columns);
        rows.write(new Table(csv, writer, numeric(columns)));
        writer.flush();
        zip.closeEntry();
    }

    private static void entry(ZipOutputStream zip, String name, FileTime now) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setLastModifiedTime(now);
        zip.putNextEntry(entry);
    }

    /** The writer of one file: the writer of the entry is flushed, never closed, because closing it would close the zip. */
    private record Table(CsvWriter csv, Writer writer, boolean[] numeric) {
        void row(List<String> fields) throws IOException {
            csv.record(fields, numeric);
        }

        void flush() throws IOException {
            writer.flush();
        }
    }

    /** Ids, dates, moments, amounts and cents are written as they are; everything else is text and guarded. */
    private static boolean[] numeric(List<String> columns) {
        boolean[] numeric = new boolean[columns.size()];
        for (int i = 0; i < numeric.length; i++) {
            String column = columns.get(i);
            numeric[i] = NUMERIC_NAMES.contains(column) || column.endsWith("_id");
        }
        return numeric;
    }

    // ----- field values

    private static String text(String value) {
        return value == null ? "" : value;
    }

    private static String yesNo(boolean value) {
        return value ? "yes" : "no";
    }

    private static String id(Long value) {
        return value == null ? "" : value.toString();
    }

    private static String number(Integer value) {
        return value == null ? "" : value.toString();
    }

    private static String moment(Instant value) {
        return value == null ? "" : value.toString();
    }

    private static String date(LocalDate value) {
        return value == null ? "" : value.toString();
    }

    private static String name(Map<Long, String> names, long id) {
        return text(names.get(id));
    }
}
