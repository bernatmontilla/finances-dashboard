package finances.web;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.Scope;
import finances.accounts.Transaction;
import finances.accounts.TransactionException;
import finances.accounts.TransactionPage;
import finances.accounts.TransactionService;
import finances.categories.Category;
import finances.categories.CategoryException;
import finances.categories.CategoryService;
import finances.categories.InboxStartService;
import finances.categories.MostUsed;
import finances.categories.RuleOffer;
import finances.categories.Suggestions;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
    /** The value of the select's "No category" option, the same word as on a transaction's page. */
    private static final String NO_CATEGORY = "none";

    private final TransactionService transactions;
    private final CategoryService categories;
    private final AccountService accounts;
    private final InboxStartService inboxStart;

    ReviewController(TransactionService transactions, CategoryService categories, AccountService accounts, InboxStartService inboxStart) {
        this.transactions = transactions;
        this.categories = categories;
        this.accounts = accounts;
        this.inboxStart = inboxStart;
    }

    @GetMapping(PATH)
    String inbox(@RequestParam(defaultValue = "0") String page, @RequestParam(required = false) String offer,
            @RequestParam(required = false) String caught, @RequestParam(required = false) String set,
            @RequestParam(required = false) String left, Model model) {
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
        Long setCount = set == null ? null : number(set);
        Long leftCount = left == null ? null : number(left);
        return show(model, number, null, view, caughtCount, setCount, leftCount);
    }

    /** Set the category of a row from the inbox: the same hand choice as on the transaction's page, then the rule is offered. */
    @PostMapping(PATH + "/{id}/category")
    String setCategory(@PathVariable long id, @RequestParam(defaultValue = "") String category, @RequestParam(defaultValue = "0") String page,
            Model model) {
        int number = TransactionViews.pageNumber(page);
        try {
            if (NO_CATEGORY.equals(category.strip())) {
                // "No category" chosen by hand (issues #144, #255): the row leaves the inbox and there is no category to offer a rule for.
                categories.setNone(id);
                return "redirect:" + PATH + "?page=" + number;
            }
            categories.setHand(id, Long.parseLong(category.strip()));
        } catch (NumberFormatException e) {
            return show(model, number, "error.rule.unknown_category", null, null, null);
        } catch (CategoryException e) {
            if (e.reason() == CategoryException.Reason.NOT_FOUND) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            return show(model, number, CategoryViews.errorKey(e), null, null, null);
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
            @RequestParam(defaultValue = "") String hint,
            @RequestParam(defaultValue = "save") String action, @RequestParam(defaultValue = "0") String page, Model model) {
        int number = TransactionViews.pageNumber(page);
        Transaction from = transaction(source);
        CategoryViews.RuleForm form = new CategoryViews.RuleForm(counterparty, iban, "", "", "", direction, category, hint);
        if (action.equals("check")) {
            return show(model, number, null, CategoryViews.offer(categories, from, form, number), null, null);
        }
        CategoryViews.ParsedRule parsed = CategoryViews.parseRule(form);
        if (!parsed.valid()) {
            return show(model, number, null, CategoryViews.offerRefused(categories, from, form, number, parsed.error()), null, null);
        }
        long caught;
        try {
            caught = categories.rememberRule(parsed.input(), source);
        } catch (CategoryException e) {
            return show(model, number, null, CategoryViews.offerRefused(categories, from, form, number, CategoryViews.errorKey(e)), null, null);
        }
        return "redirect:" + PATH + "?page=" + number + "&caught=" + caught + "#caught";
    }

    /** The inbox rows of one counterparty on one page, all ticked: the owner unticks the exceptions and sets one category on the rest (issue #147). */
    @GetMapping(PATH + "/counterparty/{id}")
    String counterparty(@PathVariable long id, @RequestParam(defaultValue = "0") String page, Model model) {
        return showGroup(model, id, TransactionViews.pageNumber(page), null, null, null);
    }

    /** Set one category by hand on the ticked rows of a counterparty: no rule is made and none is offered. */
    @PostMapping(PATH + "/counterparty/{id}/category")
    String setCounterpartyCategory(@PathVariable long id, @RequestParam(name = "ids", required = false) List<String> ids,
            @RequestParam(defaultValue = "") String category, @RequestParam(defaultValue = "0") String page, Model model) {
        int number = TransactionViews.pageNumber(page);
        Set<Long> ticked = new LinkedHashSet<>();
        if (ids != null) {
            for (String text : ids) {
                Long value = number(text);
                if (value != null) {
                    ticked.add(value);
                }
            }
        }
        Long chosen = number(category);
        if (chosen == null) {
            return showGroup(model, id, number, "error.rule.unknown_category", ticked, null);
        }
        int set;
        try {
            set = categories.setHandForCounterparty(id, ticked, chosen);
        } catch (CategoryException e) {
            if (e.reason() == CategoryException.Reason.NOT_FOUND) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            return showGroup(model, id, number, CategoryViews.errorKey(e), ticked, chosen);
        }
        return "redirect:" + PATH + "?page=" + number + "&set=" + set + "#set";
    }

    /** The rows of one inbox page, none ticked: the owner ticks the ones that get one category, whatever their counterparty (issue #260). */
    @GetMapping(PATH + "/several")
    String several(@RequestParam(defaultValue = "0") String page, Model model) {
        int number = TransactionViews.pageNumber(page);
        String shown = showSeveral(model, number, null, null, null);
        return shown == null ? "redirect:" + PATH + "?page=" + number : shown;
    }

    /** Set one category by hand on the ticked rows: no rule is made and none is offered. */
    @PostMapping(PATH + "/several")
    String setSeveral(@RequestParam(name = "ids", required = false) List<String> ids, @RequestParam(defaultValue = "") String category,
            @RequestParam(defaultValue = "0") String page, Model model) {
        int number = TransactionViews.pageNumber(page);
        Set<Long> ticked = new LinkedHashSet<>();
        if (ids != null) {
            for (String text : ids) {
                Long value = number(text);
                if (value != null) {
                    ticked.add(value);
                }
            }
        }
        Long chosen = number(category);
        if (chosen == null) {
            return severalAgain(model, number, "error.rule.unknown_category", ticked, null);
        }
        int set;
        try {
            set = categories.setHandForRows(ticked, chosen);
        } catch (CategoryException e) {
            if (e.reason() == CategoryException.Reason.NOT_FOUND) {
                return severalAgain(model, number, "error.review.acceptAll.gone", ticked, chosen);
            }
            return severalAgain(model, number, CategoryViews.errorKey(e), ticked, chosen);
        }
        return "redirect:" + PATH + "?page=" + number + "&set=" + set + "#set";
    }

    private String severalAgain(Model model, int number, String error, Set<Long> ticked, Long selected) {
        String shown = showSeveral(model, number, error, ticked, selected);
        return shown == null ? "redirect:" + PATH + "?page=" + number : shown;
    }

    /** Fills the page from the inbox page now (transfers left out); null when no row on it can be ticked. */
    private String showSeveral(Model model, int number, String error, Set<Long> ticked, Long selected) {
        TransactionPage found = transactions.reviewInbox(number);
        Set<Long> transfers = categories.transfersAmong(found.items().stream().map(Transaction::id).toList());
        List<Transaction> rows = found.items().stream().filter(t -> !transfers.contains(t.id())).toList();
        if (rows.isEmpty()) {
            return null;
        }
        Map<Long, Scope> scopes = new HashMap<>();
        accounts.everyAccount().forEach(a -> scopes.put(a.id(), a.scope()));
        model.addAttribute("view", CategoryViews.several(rows, scopes, ticked, categories.categories(), selected, found.page()));
        model.addAttribute("backHref", PATH + "?page=" + found.page());
        if (error != null) {
            model.addAttribute("error", error);
        }
        return "review-several";
    }

    /** Leave the ticked rows of a counterparty uncategorised: skip marks, no category chosen or needed, no rule (issue #261). */
    @PostMapping(PATH + "/counterparty/{id}/skip")
    String skipCounterparty(@PathVariable long id, @RequestParam(name = "ids", required = false) List<String> ids,
            @RequestParam(defaultValue = "") String category, @RequestParam(defaultValue = "0") String page, Model model) {
        int number = TransactionViews.pageNumber(page);
        Set<Long> ticked = new LinkedHashSet<>();
        if (ids != null) {
            for (String text : ids) {
                Long value = number(text);
                if (value != null) {
                    ticked.add(value);
                }
            }
        }
        int left;
        try {
            left = categories.skipForCounterparty(id, ticked);
        } catch (CategoryException e) {
            if (e.reason() == CategoryException.Reason.NOT_FOUND) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            return showGroup(model, id, number, CategoryViews.errorKey(e), ticked, number(category));
        }
        return "redirect:" + PATH + "?page=" + number + "&left=" + left + "#left";
    }

    /**
     * The rows of one inbox page that have a suggestion, with what would be stored: the page the owner confirms before every suggestion on it is
     * accepted (issue #310). Writes nothing. A page without a suggestion goes back to the inbox.
     */
    @GetMapping(PATH + "/accept-all")
    String acceptAll(@RequestParam(defaultValue = "0") String page, Model model) {
        int number = TransactionViews.pageNumber(page);
        String shown = showAccept(model, number, null);
        return shown == null ? "redirect:" + PATH + "?page=" + number : shown;
    }

    /** Accept the suggestions as they were shown on the confirm page ({@code pick=<id>:<category>}): hand choices, no rule, none offered. */
    @PostMapping(PATH + "/accept-all")
    String acceptAllPost(@RequestParam(name = "pick", required = false) List<String> pick, @RequestParam(defaultValue = "0") String page, Model model) {
        int number = TransactionViews.pageNumber(page);
        Map<Long, Long> picks = new LinkedHashMap<>();
        if (pick != null) {
            for (String text : pick) {
                String[] parts = text.split(":", -1);
                Long row = parts.length == 2 ? number(parts[0]) : null;
                Long category = parts.length == 2 ? number(parts[1]) : null;
                if (row == null || category == null) {
                    return acceptAgain(model, number, "error.rule.unknown_category");
                }
                picks.put(row, category);
            }
        }
        int set;
        try {
            set = categories.acceptSuggestions(picks);
        } catch (CategoryException e) {
            if (e.reason() == CategoryException.Reason.NOT_FOUND) {
                return acceptAgain(model, number, "error.review.acceptAll.gone");
            }
            return acceptAgain(model, number, CategoryViews.errorKey(e));
        }
        return "redirect:" + PATH + "?page=" + number + "&set=" + set + "#set";
    }

    private String acceptAgain(Model model, int number, String error) {
        String shown = showAccept(model, number, error);
        return shown == null ? "redirect:" + PATH + "?page=" + number : shown;
    }

    /** Fills the confirm page from the suggestions now; null when no row on the page has one. */
    private String showAccept(Model model, int number, String error) {
        TransactionPage found = transactions.reviewInbox(number);
        Map<Long, Suggestions.Suggestion> suggested = categories.suggestions(found.items().stream().map(Transaction::id).toList());
        List<CategoryViews.AcceptRow> rows = found.items().stream().filter(t -> suggested.containsKey(t.id()))
                .map(t -> CategoryViews.acceptRow(t, suggested.get(t.id()))).toList();
        if (rows.isEmpty()) {
            return null;
        }
        model.addAttribute("view", new CategoryViews.AcceptView(number, rows));
        model.addAttribute("backHref", PATH + "?page=" + number);
        if (error != null) {
            model.addAttribute("error", error);
        }
        return "review-accept-all";
    }

    private String showGroup(Model model, long id, int number, String error, Set<Long> ticked, Long selected) {
        CategoryService.CounterpartyGroup group = categories.inboxOfCounterparty(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        List<Transaction> rows = group.ids().stream().map(this::transaction).toList();
        model.addAttribute("view", CategoryViews.group(group, id, rows, ticked, categories.categories(), selected, number));
        model.addAttribute("backHref", PATH + "?page=" + number);
        if (error != null) {
            model.addAttribute("error", error);
        }
        return "review-counterparty";
    }

    private String show(Model model, int number, String error, CategoryViews.OfferView offer, Long caught, Long set) {
        return show(model, number, error, offer, caught, set, null);
    }

    private String show(Model model, int number, String error, CategoryViews.OfferView offer, Long caught, Long set, Long left) {
        TransactionPage found = transactions.reviewInbox(number);
        List<Category> every = categories.categories();
        Map<Long, Scope> scopes = new HashMap<>();
        List<Account> all = accounts.everyAccount();
        all.forEach(a -> scopes.put(a.id(), a.scope()));
        Map<Long, Suggestions.Suggestion> suggested = categories.suggestions(found.items().stream().map(Transaction::id).toList());
        Map<Long, Long> groupCounts = categories.inboxCountsOfCounterparty(found.items().stream().map(Transaction::id).toList());
        Map<Long, Long> used = categories.rowsPerCategory();
        Map<Scope, List<Category>> digits = new EnumMap<>(Scope.class);
        for (Scope scope : Scope.values()) {
            digits.put(scope, MostUsed.top(every, used, scope));
        }
        model.addAttribute("rows", found.items().stream()
                .map(t -> CategoryViews.inboxRow(t, every, scopes.get(t.accountId()), suggested.get(t.id()), digits.get(scopes.get(t.accountId())), groupCounts.getOrDefault(t.id(), 0L))).toList());
        List<CategoryViews.ShortcutScope> shortcutScopes = new ArrayList<>();
        for (Scope scope : Scope.values()) {
            if (found.items().stream().anyMatch(t -> scopes.get(t.accountId()) == scope)) {
                shortcutScopes.add(new CategoryViews.ShortcutScope("scope." + scope.code(), CategoryViews.digitViews(digits.get(scope))));
            }
        }
        model.addAttribute("shortcutScopes", shortcutScopes);
        model.addAttribute("anySuggestion", !suggested.isEmpty());
        model.addAttribute("noCategoryValue", NO_CATEGORY);
        model.addAttribute("acceptAllHref", PATH + "/accept-all?page=" + found.page());
        model.addAttribute("severalHref", PATH + "/several?page=" + found.page());
        model.addAttribute("page", found.page());
        model.addAttribute("hasPrevious", found.hasPrevious());
        model.addAttribute("hasNext", found.hasNext());
        model.addAttribute("newerHref", PATH + "?page=" + (found.page() - 1));
        model.addAttribute("pageOlderHref", PATH + "?page=" + (found.page() + 1));
        LocalDate start = inboxStart.start();
        long older = transactions.olderUncategorisedCount();
        model.addAttribute("inboxStartDate", start.toString());
        model.addAttribute("olderCount", older);
        if (older > 0) {
            model.addAttribute("olderHref", "/history-cleanup");
        }
        model.addAttribute("offer", offer);
        model.addAttribute("caught", caught);
        model.addAttribute("handSet", set);
        model.addAttribute("leftOut", left);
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
