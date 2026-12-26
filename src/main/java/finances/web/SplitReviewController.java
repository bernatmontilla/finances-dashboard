package finances.web;

import finances.accounts.AccountService;
import finances.accounts.AccountSummary;
import finances.accounts.TransactionService;
import finances.categories.CategoryService;
import finances.money.Money;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * The splits that need review (issue #154): every split whose transaction has another amount than the one it was made for. Read-only; the owner saves
 * the split again on the transaction's own page, which takes the amount of now and clears the mark. The figures come from {@link CategoryService};
 * this class only formats them, with the delivery age of the accounts they sit on (hard rule 9).
 */
@Controller
class SplitReviewController {

    private static final String PATH = "/splits/review";

    private final CategoryService categories;
    private final AccountService accounts;
    private final TransactionService transactions;

    SplitReviewController(CategoryService categories, AccountService accounts, TransactionService transactions) {
        this.categories = categories;
        this.accounts = accounts;
        this.transactions = transactions;
    }

    /** One row of the list: the amounts are formatted here, never added or compared in a template. */
    record Row(long id, String date, String counterparty, long accountId, String accountName, String madeFor, String now) {
        public boolean hasCounterparty() {
            return !counterparty.isEmpty();
        }
    }

    @GetMapping(PATH)
    String page(Model model) {
        List<CategoryService.SplitReviewRow> found = categories.splitsNeedingReview();
        model.addAttribute("rows", found.stream().map(r -> new Row(r.transactionId(), DateText.shortDate(r.bookingDate(), accounts.today()), r.counterparty(), r.accountId(),
                r.accountName(), Money.ofCents(r.madeForCents()).format(), Money.ofCents(r.currentCents()).format())).toList());
        Set<Long> shown = new HashSet<>();
        found.forEach(r -> shown.add(r.accountId()));
        model.addAttribute("shownAccounts", shown);
        // Archived accounts too: a flagged split on one still shows its amount, so it shows the age of that account's delivery (hard rule 9).
        List<AccountSummary> every = new ArrayList<>(accounts.list(false));
        every.addAll(accounts.list(true));
        model.addAttribute("groups", AccountViews.groups(every, accounts.today(), transactions.lastDelivered(), transactions.zone(),
                accounts.latestBankBalances()));
        return "split-review";
    }
}
