package finances.sync;

import finances.accounts.AccountService;
import finances.accounts.AccountSummary;
import finances.accounts.FixedCostProposalService;
import finances.accounts.FixedCostService;
import finances.accounts.OwnIban;
import finances.accounts.OwnIbanService;
import finances.accounts.Scope;
import finances.categories.CategoryService;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * What is left to do before the dashboard sees all spending, once (docs/decisions/first-setup-list.md): worked out from what is stored each time it
 * is read, so nothing has to be ticked. {@link #steps(Facts)} is the rule, without a database; nothing here asks a bank or a source for anything.
 */
@Service
public class FirstSetup {

    /** From how many handled old transactions in a hundred the categories count as checked: the last few are one-off payees. */
    static final int CHECKED_PERCENT = 80;

    /** The steps, in the order they are best done. */
    public enum Step {
        BANKS, BUSINESS_CARD, OWN_IBANS, CATEGORIES, FIXED_COSTS
    }

    /** {@code LATER}: there is nothing to do it with yet. {@code OPTIONAL}: only the owner knows whether it applies, so it never keeps the list open. */
    public enum State {
        OPEN, DONE, LATER, OPTIONAL
    }

    /**
     * One step.
     *
     * @param count what the step counts: accounts in use, old transactions still to handle, or fixed costs
     * @param waitingConsent the consent with accounts that were not added yet ({@code BANKS} only), else null; {@code count} is then how many wait
     */
    public record Item(Step step, State state, long count, Long waitingConsent) {
    }

    /**
     * The steps, and whether nothing is in the dashboard yet.
     *
     * @param noAccounts no account is in use, though a linked bank may have some that wait to be added
     */
    public record Steps(List<Item> items, boolean noAccounts) {

        /** Whether a step asks for something: only then is the list worth showing by itself. */
        public boolean unfinished() {
            return items.stream().anyMatch(item -> item.state() == State.OPEN);
        }
    }

    /**
     * What the steps are worked out from.
     *
     * @param business whether a business account or the bookkeeping tool's after-tax value is in use
     * @param privateExpensesRead whether the private-expenses source is configured and has answered
     * @param otherOwnIbans own IBANs on the list that are no account here
     * @param old the old transactions a category is asked for; {@code oldHandled} those that have one or that the owner left without
     */
    record Facts(long accounts, long waiting, Long waitingConsent, boolean business, boolean privateExpensesRead, long otherOwnIbans, long old,
            long oldHandled, long fixedCosts, long fixedCostProposals) {
    }

    private final AccountService accounts;
    private final BankStatus bank;
    private final AfterTaxService afterTax;
    private final PrivateExpensesService privateExpenses;
    private final OwnIbanService ownIbans;
    private final CategoryService categories;
    private final FixedCostService fixedCosts;
    private final FixedCostProposalService proposals;

    FirstSetup(AccountService accounts, BankStatus bank, AfterTaxService afterTax, PrivateExpensesService privateExpenses, OwnIbanService ownIbans,
            CategoryService categories, FixedCostService fixedCosts, FixedCostProposalService proposals) {
        this.accounts = accounts;
        this.bank = bank;
        this.afterTax = afterTax;
        this.privateExpenses = privateExpenses;
        this.ownIbans = ownIbans;
        this.categories = categories;
        this.fixedCosts = fixedCosts;
        this.proposals = proposals;
    }

    public Steps steps() {
        List<AccountSummary> active = accounts.list(false);
        long waiting = 0;
        Long waitingConsent = null;
        for (Consent consent : bank.consents()) {
            long here = consent.ended() ? 0 : bank.links(consent.id()).stream().filter(link -> !link.linked() && link.supported()).count();
            waiting += here;
            waitingConsent = waitingConsent == null && here > 0 ? Long.valueOf(consent.id()) : waitingConsent;
        }
        CategoryService.OlderProgress progress = categories.olderProgress();
        return steps(new Facts(active.size(), waiting, waitingConsent,
                afterTax.configured() || active.stream().anyMatch(s -> s.account().scope() == Scope.BUSINESS),
                privateExpenses.configured() && privateExpenses.appliedAsOf().isPresent(),
                ownIbans.list().stream().filter(entry -> !entry.isAccount()).map(OwnIban::id).count(),
                progress.total(), progress.categorised() + progress.left(), fixedCosts.all().size(), proposals.proposals().size()));
    }

    static Steps steps(Facts facts) {
        List<Item> steps = new ArrayList<>();
        boolean waiting = facts.waiting() > 0;
        steps.add(new Item(Step.BANKS, waiting || facts.accounts() == 0 ? State.OPEN : State.DONE, waiting ? facts.waiting() : facts.accounts(),
                facts.waitingConsent()));
        if (facts.business()) {
            steps.add(new Item(Step.BUSINESS_CARD, facts.privateExpensesRead() ? State.DONE : State.OPEN, 0, null));
        }
        steps.add(new Item(Step.OWN_IBANS, facts.otherOwnIbans() > 0 ? State.DONE : facts.accounts() == 0 ? State.LATER : State.OPTIONAL,
                facts.otherOwnIbans(), null));
        State categories = facts.old() == 0 ? State.LATER : facts.oldHandled() * 100 >= facts.old() * CHECKED_PERCENT ? State.DONE : State.OPEN;
        steps.add(new Item(Step.CATEGORIES, categories, facts.old() - facts.oldHandled(), null));
        // One confirmed fixed cost is enough: a later proposal is a card of Today, not a setup that starts again.
        State costs = facts.fixedCosts() > 0 ? State.DONE : facts.fixedCostProposals() > 0 ? State.OPEN : State.LATER;
        steps.add(new Item(Step.FIXED_COSTS, costs, facts.fixedCosts() > 0 ? facts.fixedCosts() : facts.fixedCostProposals(), null));
        return new Steps(List.copyOf(steps), facts.accounts() == 0);
    }
}
