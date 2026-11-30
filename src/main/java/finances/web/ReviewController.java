package finances.web;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.AccountSummary;
import finances.accounts.Scope;
import finances.accounts.Transaction;
import finances.accounts.TransactionException;
import finances.accounts.TransactionPage;
import finances.accounts.TransactionService;
import finances.categories.Category;
import finances.categories.CategoryException;
import finances.categories.CategoryService;
import finances.categories.RuleOffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

/**
 * The review inbox (issue #92): the booked transactions that have no category, a category for each from the list itself, "leave uncategorised",
 * and the rule offered after a correction. Everything is written by {@link CategoryService}; a GET never writes, and counting what an offered
 * rule would catch (a GET with an offer, or {@code action=check}) writes nothing either.
 */
@Controller
class ReviewController {

    private static final String PATH = "/review";

    private final TransactionService transactions;
    private final CategoryService categories;
    private final AccountService accounts;

    ReviewController(TransactionService transactions, CategoryService categories, AccountService accounts) {
        this.transactions = transactions;
        this.categories = categories;
        this.accounts = accounts;
    }

    @GetMapping(PATH)
    String inbox(@RequestParam(defaultValue = "0") String page, @RequestParam(required = false) String offer,
            @RequestParam(required = false) String caught, Model model) {
        int number = TransactionViews.pageNumber(page);
        CategoryViews.OfferView view = null;
        Long source = offer == null ? null : number(offer);
        if (source != null) {
            Optional<RuleOffer> offered = categories.offer(source);
            if (offered.isPresent()) {
                view = CategoryViews.offer(categories, transaction(source), CategoryViews.offerForm(offered.get()), number);
            }
        }
        Long caughtCount = caught == null ? null : number(caught);
        return show(model, number, null, view, caughtCount);
    }

    /** Set the category of a row from the inbox: the same hand choice as on the transaction's page, then the rule is offered. */
    @PostMapping(PATH + "/{id}/category")
    String setCategory(@PathVariable long id, @RequestParam(defaultValue = "") String category, @RequestParam(defaultValue = "0") String page,
            Model model) {
        int number = TransactionViews.pageNumber(page);
        try {
            categories.setHand(id, Long.parseLong(category.strip()));
        } catch (NumberFormatException e) {
            return show(model, number, "error.rule.unknown_category", null, null);
        } catch (CategoryException e) {
            if (e.reason() == CategoryException.Reason.NOT_FOUND) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            return show(model, number, CategoryViews.errorKey(e), null, null);
        }
        return "redirect:" + PATH + "?page=" + number + "&offer=" + id + "#offer";
    }

    @PostMapping(PATH + "/{id}/skip")
    String skip(@PathVariable long id, @RequestParam(defaultValue = "0") String page) {
        try {
            categories.skip(id);
        } catch (CategoryException e) {
            throw new ResponseStatusException(e.reason() == CategoryException.Reason.NOT_FOUND ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST);
        }
        return "redirect:" + PATH + "?page=" + TransactionViews.pageNumber(page);
    }

    /** Save the offered rule, or count again with the edited values ({@code action=check}), which stores nothing. */
    @PostMapping(PATH + "/rule")
    String rule(@RequestParam long source, @RequestParam(defaultValue = "") String counterparty, @RequestParam(defaultValue = "") String iban,
            @RequestParam(defaultValue = "") String direction, @RequestParam(defaultValue = "") String category,
            @RequestParam(defaultValue = "save") String action, @RequestParam(defaultValue = "0") String page, Model model) {
        int number = TransactionViews.pageNumber(page);
        Transaction from = transaction(source);
        CategoryViews.RuleForm form = new CategoryViews.RuleForm(counterparty, iban, "", "", "", direction, category);
        if (action.equals("check")) {
            return show(model, number, null, CategoryViews.offer(categories, from, form, number), null);
        }
        CategoryViews.ParsedRule parsed = CategoryViews.parseRule(form);
        if (!parsed.valid()) {
            return show(model, number, null, CategoryViews.offerRefused(categories, from, form, number, parsed.error()), null);
        }
        long caught;
        try {
            caught = categories.rememberRule(parsed.input(), source);
        } catch (CategoryException e) {
            return show(model, number, null, CategoryViews.offerRefused(categories, from, form, number, CategoryViews.errorKey(e)), null);
        }
        return "redirect:" + PATH + "?page=" + number + "&caught=" + caught + "#caught";
    }

    private String show(Model model, int number, String error, CategoryViews.OfferView offer, Long caught) {
        TransactionPage found = transactions.reviewInbox(number);
        List<Category> every = categories.categories();
        Map<Long, Scope> scopes = new HashMap<>();
        List<Account> all = new ArrayList<>(accounts.list(false).stream().map(AccountSummary::account).toList());
        all.addAll(accounts.list(true).stream().map(AccountSummary::account).toList());
        all.forEach(a -> scopes.put(a.id(), a.scope()));
        model.addAttribute("rows", found.items().stream().map(t -> CategoryViews.inboxRow(t, every, scopes.get(t.accountId()))).toList());
        model.addAttribute("page", found.page());
        model.addAttribute("hasPrevious", found.hasPrevious());
        model.addAttribute("hasNext", found.hasNext());
        model.addAttribute("newerHref", PATH + "?page=" + (found.page() - 1));
        model.addAttribute("olderHref", PATH + "?page=" + (found.page() + 1));
        model.addAttribute("offer", offer);
        model.addAttribute("caught", caught);
        if (error != null) {
            model.addAttribute("error", error);
        }
        return "review";
    }

    private Transaction transaction(long id) {
        try {
            return transactions.get(id);
        } catch (TransactionException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    private static Long number(String text) {
        try {
            long value = Long.parseLong(text.strip());
            return value < 0 ? null : value;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
