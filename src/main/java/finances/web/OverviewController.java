package finances.web;

import finances.accounts.AccountService;
import finances.accounts.AccountSummary;
import finances.accounts.BankBalanceInfo;
import finances.accounts.FixedCostProposalService;
import finances.accounts.FixedCostService;
import finances.accounts.IncomeProposalService;
import finances.accounts.ReservationService;
import finances.accounts.Scope;
import finances.accounts.TransactionService;
import finances.accounts.TransferService;
import finances.backup.AutomaticBackup;
import finances.categories.BudgetService;
import finances.categories.CategoryService;
import finances.money.BalanceSeries;
import finances.money.Freshness;
import finances.sync.AfterTaxService;
import finances.sync.BankAccountLink;
import finances.sync.BankStatus;
import finances.sync.BusinessAvailableHistory;
import finances.sync.DailyHistory;
import finances.sync.PrivateFreeToSpendHistory;
import finances.sync.BusinessFixedCostsService;
import finances.settings.OptionalPages;
import finances.settings.SetupListService;
import finances.settings.TodayLayout;
import finances.sync.FirstSetup;
import finances.sync.ForecastService;
import finances.sync.FreshnessService;
import finances.sync.HeadlineService;
import finances.sync.MonthlyReviewService;
import finances.sync.NetWorthService;
import finances.sync.Needs;
import finances.sync.NotificationService;
import finances.sync.PrivateExpensesService;
import finances.sync.RunwayService;
import java.time.Clock;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

/**
 * The overview and the build-up pages of its two headline numbers (issue #19). Only reads: no GET here asks the bank or the
 * after-tax source for anything. The numbers are {@code finances.money.BuildUp}, fed by {@link HeadlineService}.
 */
@Controller
class OverviewController {

    /** How many of the next reservations that come due the overview lists per scope. */
    private static final int NEXT_DUE = 3;

    private final AccountService accounts;
    private final BankStatus bank;
    private final FreshnessService freshness;
    private final HeadlineService headlines;
    private final ReservationService reservations;
    private final FixedCostService fixedCosts;
    private final FixedCostProposalService proposals;
    private final IncomeProposalService incomeProposals;
    private final TransactionService transactions;
    private final BudgetService budgets;
    private final ForecastService forecast;
    private final TransferService transfers;
    private final AfterTaxService afterTax;
    private final RunwayService runway;
    private final NetWorthService netWorth;
    private final NotificationService notifications;
    private final BusinessFixedCostsService businessFixedCosts;
    private final CategoryService categories;
    private final PrivateExpensesService privateExpenses;
    private final MonthlyReviewService reviews;
    private final Clock clock;
    private final BusinessAvailableHistory availableHistory;
    private final PrivateFreeToSpendHistory privateHistory;
    private final FirstSetup setup;
    private final SetupListService setupList;
    private final TodayLayout layout;
    private final OptionalPages pages;
    private final AutomaticBackup automaticBackup;
    private final GoalBlocks goalBlocks;

    OverviewController(AccountService accounts, BankStatus bank, FreshnessService freshness,
            HeadlineService headlines, ReservationService reservations, FixedCostService fixedCosts,
            FixedCostProposalService proposals, IncomeProposalService incomeProposals, TransactionService transactions, BudgetService budgets, ForecastService forecast,
            TransferService transfers, AfterTaxService afterTax, RunwayService runway, NetWorthService netWorth,
            NotificationService notifications, BusinessFixedCostsService businessFixedCosts, CategoryService categories, PrivateExpensesService privateExpenses,
            MonthlyReviewService reviews, Clock clock, BusinessAvailableHistory availableHistory, PrivateFreeToSpendHistory privateHistory,
            FirstSetup setup, SetupListService setupList, TodayLayout layout, OptionalPages pages, GoalBlocks goalBlocks, AutomaticBackup automaticBackup) {
        this.automaticBackup = automaticBackup;
        this.layout = layout;
        this.pages = pages;
        this.goalBlocks = goalBlocks;
        this.setup = setup;
        this.setupList = setupList;
        this.availableHistory = availableHistory;
        this.privateHistory = privateHistory;
        this.reviews = reviews;
        this.categories = categories;
        this.privateExpenses = privateExpenses;
        this.businessFixedCosts = businessFixedCosts;
        this.clock = clock;
        this.accounts = accounts;
        this.bank = bank;
        this.freshness = freshness;
        this.headlines = headlines;
        this.reservations = reservations;
        this.fixedCosts = fixedCosts;
        this.proposals = proposals;
        this.incomeProposals = incomeProposals;
        this.transactions = transactions;
        this.budgets = budgets;
        this.forecast = forecast;
        this.transfers = transfers;
        this.afterTax = afterTax;
        this.runway = runway;
        this.netWorth = netWorth;
        this.notifications = notifications;
    }

    @GetMapping("/")
    String overview(@RequestParam(required = false) String sync, @RequestParam(defaultValue = "0") int ok,
            @RequestParam(defaultValue = "0") int failed, @RequestParam(required = false) String scope,
            @RequestParam(required = false) String setupList, Model model) {
        // "Sync now" is offered when a bank is linked and the application is set up.
        model.addAttribute("canSync", bank.applicationConfigured() && !bank.consents().isEmpty());
        String key = sync == null ? null : switch (sync) {
            case "done" -> "bank.sync.done";
            case "failed" -> "bank.sync.failed";
            case "busy" -> "bank.sync.busy";
            case "notConfigured" -> "bank.sync.notConfigured";
            default -> null;
        };
        model.addAttribute("syncKey", key);
        model.addAttribute("syncOk", Math.max(0, ok));
        model.addAttribute("syncFailed", Math.max(0, failed));
        // Only accounts in use count: an archived one is not listed here and is not synced.
        List<AccountSummary> active = accounts.list(false);
        Map<Long, Freshness.Stale> stale = freshness.stale(active);
        Map<Long, BankBalanceInfo> banks = accounts.latestBankBalances();
        HeadlineService.Headlines both = headlines.headlines(active, stale);
        List<TodayLayout.Item> blocks = layout.items();
        Predicate<TodayLayout.Block> shows = one -> blocks.stream().anyMatch(item -> item.block() == one && item.shown()); // what is hidden is not worked out
        if (shows.test(TodayLayout.Block.NUMBER)) {
            // Runway of the private savings (issue #127): one line with its age, only when a private savings account is in use.
            RunwayService.Estimate runwayEstimate = runway.estimate(false);
            // The headline block of the selected scope (issue #724): Private unless the address says another one. Net worth (issue #307) is the light
            // read, without the history of the wealth page; its age and stale mark come with it.
            model.addAttribute("block", HeadlineViews.block(HeadlineViews.scopeOf(scope), both, accounts.today(), accounts.zone(), banks,
                    WealthViews.glance(netWorth.today()), RunwayViews.line(runwayEstimate, accounts, freshness)));
        }
        Map<Long, Freshness.Stale> staleOfSpending = BudgetViews.staleOf(accounts, freshness);
        SpendingViews.Card spent = null;
        if (shows.test(TodayLayout.Block.SPENT)) {
            // Where the money goes, first on the page: what was spent so far this month per category, against the same part of the months before.
            spent = SpendingViews.card(reviews.soFar(staleOfSpending), accounts.zone(), accounts.today(), staleOfSpending);
            model.addAttribute("spent", spent);
        }
        model.addAttribute("today", needs(active, stale, both, banks));
        // The first setup list: the steps that are left, until all are done or the owner hides it. A hidden list is not worked out.
        boolean setupHidden = this.setupList.hiddenAt().isPresent();
        model.addAttribute("setupHiddenNow", setupHidden && "hidden".equals(setupList));
        model.addAttribute("setup", setupHidden ? null : SetupViews.today(setup.steps(), false, SetupController.bankReady(bank)));
        if (shows.test(TodayLayout.Block.COMING)) {
            // A fixed cost may rest on an account archived since: its figures keep the stale mark (hard rule 9), though the stale accounts
            // count accounts in use only.
            model.addAttribute("fixedCostsComing", fixedCostsComing(FixedCostViews.staleOfAll(accounts, freshness)));
            // The business fixed costs the bookkeeping tool reports (issue #175): shown only, with their own age, never in a headline number.
            model.addAttribute("businessComing", BusinessFixedCostsViews.coming(businessFixedCosts, clock));
        }
        var reserved = shows.test(TodayLayout.Block.RESERVED) ? reservationGroups() : List.of();
        model.addAttribute("reservationGroups", reserved);
        // The open savings goals, with the age of the balance they are read from (docs/decisions/goals-and-budgets-little-upkeep.md).
        var goals = shows.test(TodayLayout.Block.GOALS) ? goalBlocks.forWealth() : List.of();
        model.addAttribute("goalBlocks", goals);
        boolean budgetPages = pages.shown().budgets();
        if (budgetPages && shows.test(TodayLayout.Block.BUDGETS)) {
            // The budgets of this month (issue #119): at most three, over and near first, with the age of what they rest on (hard rule 9).
            var budgetMonth = budgets.month(budgets.thisMonth());
            model.addAttribute("budgetAttention", BudgetViews.attention(budgetMonth));
            model.addAttribute("budgetsToday", BudgetViews.today(budgetMonth));
            // The on-track sentence is a claim about the same spending, so it carries the age too; with no budget there is no claim and no basis.
            boolean hasBudgets = !budgetMonth.rows().isEmpty();
            model.addAttribute("hasBudgets", hasBudgets);
            model.addAttribute("budgetBasis", !hasBudgets ? null
                    : IncomeViews.basis(budgetMonth.basis(), accounts.zone(), accounts.today(), staleOfSpending));
        }
        Set<TodayLayout.Block> empty = EnumSet.noneOf(TodayLayout.Block.class);
        if (spent == null) {
            empty.add(TodayLayout.Block.SPENT);
        }
        if (!budgetPages) {
            empty.add(TodayLayout.Block.BUDGETS);
        }
        if (reserved.isEmpty()) {
            empty.add(TodayLayout.Block.RESERVED);
        }
        if (goals.isEmpty()) {
            empty.add(TodayLayout.Block.GOALS);
        }
        // Without an account its card is where the first one is added, so it is there whatever the owner hid.
        model.addAttribute("parts", TodayLayout.parts(blocks, active.isEmpty() ? Set.of(TodayLayout.Block.ACCOUNTS) : Set.of(), empty));
        model.addAttribute("groups", AccountViews.groups(active, accounts.today(), Map.of(), accounts.zone(), banks, stale));
        model.addAttribute("accountCount", active.size());
        return "overview";
    }

    /**
     * Everything the old <i>Needs you</i> card could list, as needs (issue #724): {@link TodayViews} orders them by the rule of
     * {@link finances.sync.Needs} and splits them into cards and links. Every read is of what is stored: no GET asks the bank or a source.
     */
    private TodayViews.Today needs(List<AccountSummary> active, Map<Long, Freshness.Stale> stale, HeadlineService.Headlines both,
            Map<Long, BankBalanceInfo> banks) {
        List<TodayViews.Entry> entries = new java.util.ArrayList<>();
        // One cause, said once (issue #846): an account that is out of date because its consent ended is listed under that consent only.
        Set<Long> explained = new HashSet<>();
        for (FreshnessService.ExpiredConsent expired : freshness.expiredConsents()) {
            Set<Long> linked = bank.links(expired.consent().id()).stream().filter(BankAccountLink::linked).map(BankAccountLink::accountId)
                    .collect(Collectors.toSet());
            List<TodayViews.AccountLink> affected = active.stream().filter(s -> linked.contains(s.account().id()))
                    .filter(s -> endedConsent(stale.get(s.account().id()))).map(s -> new TodayViews.AccountLink(s.account().id(), s.account().name(), null)).toList();
            affected.forEach(account -> explained.add(account.id()));
            entries.add(TodayViews.consentExpired(expired.consent().id(), expired.consent().bankName(), affected));
        }
        freshness.expiringConsents().forEach(e -> entries.add(TodayViews.consentEnds(e.consent().id(), e.consent().bankName(), DateText.longDate(e.endsOn()),
                e.daysLeft())));
        // A source that changed its address and set older values apart (issues #45, #626 and #681).
        if (afterTax.sourceChange().isPresent()) {
            entries.add(TodayViews.sourceChanged(Needs.AFTER_TAX));
        }
        if (privateExpenses.sourceChange().isPresent()) {
            entries.add(TodayViews.sourceChanged(Needs.PRIVATE_EXPENSES));
        }
        if (businessFixedCosts.sourceChange().isPresent()) {
            entries.add(TodayViews.sourceChanged(Needs.BUSINESS_FIXED_COSTS));
        }
        List<TodayViews.AccountLink> staleAccounts = active.stream().filter(s -> stale.containsKey(s.account().id()))
                .filter(s -> !explained.contains(s.account().id()))
                .map(s -> new TodayViews.AccountLink(s.account().id(), s.account().name(), AccountViews.stale(stale.get(s.account().id())))).toList();
        if (!staleAccounts.isEmpty()) {
            entries.add(TodayViews.accountsStale(staleAccounts));
        }
        // A source that is stale is a need of its own (issue #379), with the reason the headline's mark gives. Both read the stored answer only and are
        // null when nothing is stored, so an unconfigured source shows nothing.
        AccountViews.StaleView staleAfterTax = AccountViews.stale(afterTax.standing().orElse(null));
        if (staleAfterTax != null) {
            entries.add(TodayViews.afterTaxStale(staleAfterTax));
        }
        AccountViews.StaleView stalePrivateExpenses = PrivateExpensesViews.stale(privateExpenses);
        if (stalePrivateExpenses != null) {
            entries.add(TodayViews.privateExpensesStale(stalePrivateExpenses));
        }
        AccountViews.StaleView staleBusinessFixedCosts = BusinessFixedCostsViews.stale(businessFixedCosts);
        if (staleBusinessFixedCosts != null) {
            entries.add(TodayViews.businessFixedCostsStale(staleBusinessFixedCosts));
        }
        // The lowest expected balance of the forecast (issue #122), only when it is below zero or the threshold: an estimate with its age.
        ForecastService.Estimate estimate = forecast.estimate(both);
        if (forecast.warns(estimate)) {
            entries.add(TodayViews.forecast(ForecastViews.page(forecast, estimate, accounts.zone(), accounts.today(), banks,
                    ForecastViews.basis(estimate, accounts, freshness))));
        }
        // The notification channel itself failing (issue #414): only when the newest attempt failed, as Settings says. It reads the stored attempts
        // and sends nothing; no address, token or message goes to the page.
        NotificationViews.FailureView notificationFailure = NotificationViews.failure(notifications, accounts.zone());
        if (notificationFailure != null) {
            entries.add(TodayViews.notificationFailed(notificationFailure));
        }
        if (automaticBackup.needsAttention()) {
            entries.add(TodayViews.backupFailed(automaticBackup.state().failing(), automaticBackup.lastGood().map(moment -> DateText.moment(moment, accounts.zone())).orElse(null)));
        }
        // The rest are counts of rows, no figure from a source, so no age: the review inbox (issue #92), the flags and the open proposals of the fixed
        // costs (issue #71), the pairs that look like a transfer but have no IBAN to say so (issue #148), the open income proposals (issue #529) and
        // the splits whose transaction has another amount now than the one they were made for (issue #154).
        entries.add(TodayViews.toCategorise(transactions.reviewInboxCount()));
        entries.add(TodayViews.fixedCosts(fixedCosts.flags().size() + proposals.proposals().size()));
        entries.add(TodayViews.transfers(transfers.proposalCount()));
        entries.add(TodayViews.income(incomeProposals.proposals().size()));
        entries.add(TodayViews.splits(categories.splitReviewCount()));
        return TodayViews.of(entries);
    }

    private static boolean endedConsent(Freshness.Stale stale) {
        return stale != null && stale.reason() == Freshness.Reason.CONSENT_EXPIRED;
    }

    /** Per scope with an open reservation: the total reserved and the next ones that come due (issue #20). */
    private List<ReservationViews.Group> reservationGroups() {
        boolean source = headlines.businessSourceConfigured();
        List<ReservationViews.Group> groups = new java.util.ArrayList<>();
        for (Scope scope : Scope.values()) {
            var summary = reservations.summary(scope, NEXT_DUE);
            if (summary.hasOpen()) {
                groups.add(ReservationViews.overview(scope, summary, source));
            }
        }
        return groups;
    }

    /**
     * Per scope with a fixed cost still to come this month: the total and each one with its expected date (issue #21), and how old the
     * transactions are that it rests on (issue #63).
     */
    private List<FixedCostViews.Coming> fixedCostsComing(Map<Long, Freshness.Stale> stale) {
        List<FixedCostViews.Coming> groups = new java.util.ArrayList<>();
        for (Scope scope : Scope.values()) {
            var summary = fixedCosts.summary(scope);
            FixedCostViews.Coming coming = FixedCostViews.coming(scope, summary, id -> null,
                    FixedCostViews.basis(summary, accounts.zone(), accounts.today(), stale));
            if (coming != null) {
                groups.add(coming);
            }
        }
        return groups;
    }

    /** The build-up of one number: every line that goes into it, with its own amount and age. */
    @GetMapping("/build-up/{number}")
    String buildUp(@PathVariable String number, Model model) {
        HeadlineViews.Page page = HeadlineViews.page(number, headlines.headlines(), accounts.today(), accounts.zone(),
                accounts.latestBankBalances());
        if (page == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        model.addAttribute("page", page);
        if ("business".equals(page.headline().slug())) {
            // Outside the branch below: after a change of source there is no current value, so that branch is not taken (issue #45).
            model.addAttribute("afterTaxSourceChange", AfterTaxViews.sourceChange(afterTax, accounts.zone()));
        }
        if ("business".equals(page.headline().slug()) && page.hasAfterTax()) {
            // Only what is stored is read: no GET asks the source (issue #42). A stretch longer than the freshness limit is a break.
            var days = afterTax.dailyHistory(accounts.zone());
            model.addAttribute("afterTaxChartNotEnough", days.size() < 2);
            // A value the headline marks as stale (too old, or the newest fetch failed) is not carried on to today: the line ends on its own day.
            var end = days.isEmpty() || afterTax.standing().isEmpty() ? accounts.today() : days.getLast().day();
            model.addAttribute("afterTaxChart", days.size() < 2 ? null
                    : LineChart.of(BalanceSeries.of(days, end, afterTax.limitDays()), false).orElse(null));
            // The gross balance and what was held back (issue #277), from the same stored values and with the same ends and breaks. Shown only
            // when some value had a gross balance; the reserved line only where the source sent reserved lines.
            var gross = afterTax.dailyGross(accounts.zone());
            var reserved = afterTax.dailyReserved(accounts.zone());
            model.addAttribute("hasGross", !gross.isEmpty());
            model.addAttribute("grossChartNotEnough", gross.size() == 1);
            if (gross.size() >= 2) {
                // Cut at the days that have a stored value without the figure: such a day is a break, not the day before carried over it (issue #597).
                var held = reserved.isEmpty() ? List.<BalanceSeries.Segment>of()
                        : afterTax.reservedSeries(accounts.zone(), afterTax.standing().isEmpty() ? accounts.today() : reserved.getLast().day());
                model.addAttribute("grossChart", LineChart.ofGrossAndReserved(
                        afterTax.grossSeries(accounts.zone(), afterTax.standing().isEmpty() ? accounts.today() : gross.getLast().day()), held)
                        .orElse(null));
            }
            model.addAttribute("figureHistory", history(availableHistory, "buildup.availableHistory", LineChart::ofAvailableAndReserved));
        }
        if ("private".equals(page.headline().slug()) && page.headline().shown()) {
            model.addAttribute("figureHistory", history(privateHistory, "buildup.privateHistory", LineChart::ofPrivateFreeAndReserved));
        }
        return "build-up";
    }

    /** The history section of a build-up page: its words (the keys under {@code keyPrefix}), where recording started, and the chart if there is one. */
    record HistoryView(String keyPrefix, boolean none, boolean notEnough, String start, LineChart chart) {
    }

    /**
     * A headline number over time (issues #276, #601, #598, #666): only what is stored, a GET records nothing. A stale day is left out of the line, so it is a break,
     * and the line ends on the newest day that was not stale; a day without a record is a break too (limit of one day). The caption names the day
     * the recording started.
     */
    private static HistoryView history(DailyHistory recorded, String keyPrefix,
            BiFunction<List<BalanceSeries.Segment>, List<BalanceSeries.Segment>, Optional<LineChart>> chartOf) {
        var days = recorded.days();
        if (days.isEmpty()) {
            return new HistoryView(keyPrefix, true, false, null, null);
        }
        var usable = DailyHistory.series(days);
        LineChart chart = null;
        if (usable.size() >= 2) {
            var end = usable.getLast().day();
            // The reserved amount of the same days as a second, dashed line (issues #598 and #666), in the words of the number; the same ends and breaks.
            chart = chartOf.apply(BalanceSeries.of(usable, end, 1), BalanceSeries.of(DailyHistory.reservedSeries(days), end, 1)).orElse(null);
        }
        return new HistoryView(keyPrefix, false, usable.size() < 2, DateText.longDate(days.getFirst().day()), chart);
    }
}
