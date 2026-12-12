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
import finances.categories.BudgetService;
import finances.categories.CategoryService;
import finances.money.BalanceSeries;
import finances.money.Freshness;
import finances.sync.AfterTaxService;
import finances.sync.BankStatus;
import finances.sync.BusinessAvailableHistory;
import finances.sync.DailyHistory;
import finances.sync.PrivateFreeToSpendHistory;
import finances.sync.BusinessFixedCostsService;
import finances.sync.ForecastService;
import finances.sync.FreshnessService;
import finances.sync.HeadlineService;
import finances.sync.NetWorthService;
import finances.sync.NotificationService;
import finances.sync.PrivateExpensesService;
import finances.sync.RunwayService;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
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
    private final Clock clock;
    private final BusinessAvailableHistory availableHistory;
    private final PrivateFreeToSpendHistory privateHistory;

    OverviewController(AccountService accounts, BankStatus bank, FreshnessService freshness,
            HeadlineService headlines, ReservationService reservations, FixedCostService fixedCosts,
            FixedCostProposalService proposals, IncomeProposalService incomeProposals, TransactionService transactions, BudgetService budgets, ForecastService forecast,
            TransferService transfers, AfterTaxService afterTax, RunwayService runway, NetWorthService netWorth,
            NotificationService notifications, BusinessFixedCostsService businessFixedCosts, CategoryService categories, PrivateExpensesService privateExpenses,
            Clock clock, BusinessAvailableHistory availableHistory, PrivateFreeToSpendHistory privateHistory) {
        this.availableHistory = availableHistory;
        this.privateHistory = privateHistory;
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

    /** An account whose figure may be out of date, as the line at the top links to it. */
    record AttentionRow(long id, String name) {
    }

    /** A consent that has ended (issue #657), offered for renewal with the name of its bank only. */
    record ExpiredRow(long consentId, String bankName) {
    }

    /** A consent that ends soon, announced with its Renew action before it makes anything stale. */
    record ExpiringRow(long consentId, String bankName, String endsOn, long daysLeft) {
    }

    @GetMapping("/")
    String overview(@RequestParam(required = false) String sync, @RequestParam(defaultValue = "0") int ok,
            @RequestParam(defaultValue = "0") int failed, Model model) {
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
        model.addAttribute("headlines", HeadlineViews.headlines(both, accounts.today(), accounts.zone(), banks));
        model.addAttribute("yoursTotal", HeadlineViews.yoursInTotal(both, accounts.today(), accounts.zone(), banks));
        // The lowest expected balance of the forecast (issue #122), only when it is below zero or the threshold: an estimate with its age.
        ForecastService.Estimate estimate = forecast.estimate(both);
        model.addAttribute("forecastWarning", forecast.warns(estimate)
                ? ForecastViews.page(forecast, estimate, accounts.zone(), accounts.today(), banks, ForecastViews.basis(estimate, accounts, freshness))
                : null);
        // Runway of the private savings (issue #127): one line with its age, only when a private savings account is in use.
        RunwayService.Estimate runwayEstimate = runway.estimate(false);
        model.addAttribute("runway", RunwayViews.line(runwayEstimate, accounts, freshness));
        // Net worth today (issue #307): the light read, without the history of the wealth page; its age and stale mark come with it.
        model.addAttribute("wealth", WealthViews.glance(netWorth.today()));
        // The notification channel itself failing (issue #414): only when the newest attempt failed, as Settings says. It reads the stored attempts and
        // sends nothing; no address, token or message goes to the page.
        model.addAttribute("notificationFailure", NotificationViews.failure(notifications, accounts.zone()));
        model.addAttribute("reservationGroups", reservationGroups());
        // A fixed cost may rest on an account archived since: its figures keep the stale mark (hard rule 9), though the line at the top
        // below counts accounts in use only.
        model.addAttribute("fixedCostsComing", fixedCostsComing(FixedCostViews.staleOfAll(accounts, freshness)));
        // The business fixed costs the bookkeeping tool reports (issue #175): shown only, with their own age, never in a headline number.
        model.addAttribute("businessComing", BusinessFixedCostsViews.coming(businessFixedCosts, clock));
        // The line counts what needs a look: the flags and the open proposals (issue #71).
        model.addAttribute("fixedCostFlags", fixedCosts.flags().size() + proposals.proposals().size());
        // The open income proposals of the income page (issue #529): a count of rows, no figure from a source, so no age.
        model.addAttribute("incomeProposals", incomeProposals.proposals().size());
        // The transactions waiting in the review inbox (issue #92): a count of rows, no figure from a source, so no age.
        model.addAttribute("reviewInbox", transactions.reviewInboxCount());
        // The pairs of transactions that look like a transfer but have no IBAN to say so (issue #148): a count of rows, no age either.
        model.addAttribute("transferProposals", transfers.proposalCount());
        // A source that is stale is an item of its own in the Needs you card (issue #379), with the reason the headline's mark gives. Both read the stored
        // answer only and are null when nothing is stored, so an unconfigured source shows nothing.
        model.addAttribute("staleAfterTax", AccountViews.stale(afterTax.standing().orElse(null)));
        model.addAttribute("stalePrivateExpenses", PrivateExpensesViews.stale(privateExpenses));
        // Values of an earlier after-tax source that are set apart (issue #45): a count and dates, no figure, so no age; null when none.
        model.addAttribute("afterTaxSourceChanged", afterTax.sourceChange().isPresent());
        // The same for the business-fixed-costs list of an earlier source (issue #626): the Still to come list is empty until the new source answers.
        // The private-expenses source changed its address and fetching waits for the owner's answer (issue #681).
        model.addAttribute("privateExpensesSourceChanged", privateExpenses.sourceChange().isPresent());
        model.addAttribute("businessFixedCostsSourceChanged", businessFixedCosts.sourceChange().isPresent());
        // The splits whose transaction has another amount now than the one they were made for (issue #154): a count of rows, no age either.
        model.addAttribute("splitReview", categories.splitReviewCount());
        // The budgets of this month that are near or over their limit (issue #119), with the age of what they rest on (hard rule 9).
        var budgetMonth = budgets.month(budgets.thisMonth());
        var budgetAttention = BudgetViews.attention(budgetMonth);
        model.addAttribute("budgetAttention", budgetAttention);
        // The on-track sentence is a claim about the same spending, so it carries the age too; with no budget there is no claim and no basis.
        boolean hasBudgets = !budgetMonth.rows().isEmpty();
        model.addAttribute("hasBudgets", hasBudgets);
        model.addAttribute("budgetBasis", !hasBudgets ? null
                : IncomeViews.basis(budgetMonth.basis(), accounts.zone(), accounts.today(), BudgetViews.staleOf(accounts, freshness)));
        model.addAttribute("groups", AccountViews.groups(active, accounts.today(), Map.of(), accounts.zone(), banks, stale));
        model.addAttribute("attention", active.stream().filter(s -> stale.containsKey(s.account().id()))
                .map(s -> new AttentionRow(s.account().id(), s.account().name())).toList());
        model.addAttribute("expiring", freshness.expiringConsents().stream()
                .map(e -> new ExpiringRow(e.consent().id(), e.consent().bankName(), e.endsOn().toString(), e.daysLeft())).toList());
        // Issue #657: a consent that has ended is a Needs you item of its own, with Renew, not only a stale mark on its accounts.
        model.addAttribute("expired", freshness.expiredConsents().stream()
                .map(e -> new ExpiredRow(e.consent().id(), e.consent().bankName())).toList());
        return "overview";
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
        return new HistoryView(keyPrefix, false, usable.size() < 2, days.getFirst().day().toString(), chart);
    }
}
