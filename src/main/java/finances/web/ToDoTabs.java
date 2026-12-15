package finances.web;

import finances.accounts.AccountService;
import finances.accounts.FixedCostProposalService;
import finances.accounts.FixedCostService;
import finances.accounts.IncomeProposalCharge;
import finances.accounts.IncomeProposalService;
import finances.accounts.TransactionService;
import finances.accounts.TransferService;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.ui.Model;

/**
 * The model of the To do tabs Transfers, Fixed costs and Income, in one place: the tab's own GET ({@link ReviewController}) and a refused answer
 * from one of its cards (issue #760: the transfers, fixed-cost and income controllers) render the same page from it. A GET stores nothing.
 */
@Component
class ToDoTabs {

    private static final String PATH = ReviewController.PATH;

    private final TransactionService transactions;
    private final TransferService transfers;
    private final FixedCostService fixedCosts;
    private final FixedCostProposalService fixedCostProposals;
    private final IncomeProposalService incomeProposals;
    private final FixedCostGroups fixedCostGroups;
    private final AccountService accounts;

    ToDoTabs(TransactionService transactions, TransferService transfers, FixedCostService fixedCosts, FixedCostProposalService fixedCostProposals,
            IncomeProposalService incomeProposals, FixedCostGroups fixedCostGroups, AccountService accounts) {
        this.transactions = transactions;
        this.transfers = transfers;
        this.fixedCosts = fixedCosts;
        this.fixedCostProposals = fixedCostProposals;
        this.incomeProposals = incomeProposals;
        this.fixedCostGroups = fixedCostGroups;
        this.accounts = accounts;
    }

    /** The Transfers tab; {@code error} is the message key of a refused answer, or null. */
    String transfers(Model model, String error) {
        model.addAttribute("transferCards", transfers.proposals().stream().map(TransfersController::view).toList());
        return tab(model, error, "transfers", "overview.transferProposals", "review.tab.empty.transfers");
    }

    /** The Fixed costs tab: the decision cards of the list, then a card for each open proposal (issue #758). */
    String fixedCosts(Model model, String error) {
        model.addAttribute("decisions", FixedCostViews.decisions(fixedCostGroups.groups(FixedCostSort.NONE)));
        model.addAttribute("fromPage", "todo");
        // Issue #758: each open proposal is a card after the flags; the account and the charge list stay on the proposals page and the form.
        var open = fixedCostProposals.proposals();
        model.addAttribute("fixedCostProposalCards", open.stream().map(p -> FixedCostViews.proposalRow(p, List.of(), null, accounts.today())).toList());
        // The proposals page also holds the hidden ones and the exclusions, so the link is there for them too.
        model.addAttribute("fixedCostProposalsLink", !open.isEmpty() || !fixedCostProposals.rejections().isEmpty()
                || !fixedCostProposals.exclusions().isEmpty());
        return tab(model, error, "fixedCosts", "overview.fixedCostsFlags", "review.tab.empty.fixedCosts");
    }

    /** The Income tab: each possible income source as a card; adding one opens the pre-filled form, which comes back here. */
    String income(Model model, String error) {
        Map<Long, List<IncomeProposalCharge>> charges = incomeProposals.charges();
        model.addAttribute("incomeCards", incomeProposals.proposals().stream()
                .map(p -> IncomeViews.proposalRow(p, charges.getOrDefault(p.id(), List.of()), accounts.today())).toList());
        // The page of the proposals also holds the hidden ones, so the link is there for them too (issue #748).
        model.addAttribute("incomeProposalsLink", !incomeProposals.proposals().isEmpty() || !incomeProposals.rejections().isEmpty());
        return tab(model, error, "income", "overview.incomeProposals", "review.tab.empty.income");
    }

    /** What every tab but Categorise shares: the tabs with their counts, the sentence that says how many wait and the sentence for none. */
    private String tab(Model model, String error, String id, String sentenceKey, String emptyKey) {
        List<CategoryViews.TabView> tabs = tabs(transactions.reviewInboxCount());
        model.addAttribute("tabs", tabs);
        model.addAttribute("tabCurrent", id);
        model.addAttribute("tab", tabs.stream().filter(t -> t.id().equals(id)).findFirst().orElseThrow());
        model.addAttribute("tabSentence", sentenceKey);
        model.addAttribute("tabEmpty", emptyKey);
        if (error != null) {
            model.addAttribute("error", error);
        }
        return "review-tab";
    }

    /** The four tabs with what waits in each: the same counts as the overview's lines, read only on the To do pages. */
    List<CategoryViews.TabView> tabs(long inbox) {
        return List.of(
                new CategoryViews.TabView("categorise", "review.tab.categorise", PATH, inbox),
                new CategoryViews.TabView("transfers", "review.tab.transfers", PATH + "/transfers", transfers.proposalCount()),
                new CategoryViews.TabView("fixedCosts", "review.tab.fixedCosts", PATH + "/fixed-costs",
                        fixedCosts.flags().size() + fixedCostProposals.proposals().size()),
                new CategoryViews.TabView("income", "review.tab.income", PATH + "/income", incomeProposals.proposals().size()));
    }
}
