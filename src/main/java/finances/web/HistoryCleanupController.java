package finances.web;

import finances.accounts.AccountException;
import finances.accounts.AccountService;
import finances.accounts.Scope;
import finances.accounts.Transaction;
import finances.accounts.TransactionException;
import finances.accounts.TransactionService;
import finances.categories.Category;
import finances.categories.CategoryException;
import finances.categories.CategoryService;
import finances.categories.InboxStartService;
import finances.categories.RuleOffer;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashSet;
import java.util.List;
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
 * The history clean-up (issue #311): the rows booked before the inbox start date that have no category, grouped by counterparty, biggest first.
 * One category for a whole group, or leave the group uncategorised. Everything is written by {@link CategoryService}; a GET never writes.
 */
@Controller
class HistoryCleanupController {

    private static final String PATH = "/history-cleanup";

    private final CategoryService categories;
    private final TransactionService transactions;
    private final InboxStartService inboxStart;
    private final AccountService accounts;

    HistoryCleanupController(CategoryService categories, TransactionService transactions, InboxStartService inboxStart, AccountService accounts) {
        this.categories = categories;
        this.transactions = transactions;
        this.inboxStart = inboxStart;
        this.accounts = accounts;
    }

    @GetMapping(PATH)
    String page(@RequestParam(defaultValue = "count") String sort, @RequestParam(defaultValue = "0") String page, @RequestParam(required = false) String offer,
            @RequestParam(required = false) String caught, @RequestParam(required = false) String set, @RequestParam(required = false) String left,
            @RequestParam(required = false) String at, @RequestParam(required = false) String cat, @RequestParam(required = false) String undone,
            @RequestParam(required = false) String of, Model model) {
        CategoryService.OlderSort order = CategoryService.OlderSort.parse(sort);
        int number = TransactionViews.pageNumber(page);
        CategoryViews.OfferView view = null;
        Long source = offer == null ? null : number(offer);
        if (source != null) {
            Optional<RuleOffer> offered = categories.offer(source);
            if (offered.isPresent()) {
                view = CategoryViews.offer(categories, transaction(source), CategoryViews.offerForm(offered.get()), number, accounts.today());
            }
        }
        model.addAttribute("undone", number(undone));
        model.addAttribute("undoneOf", number(of));
        Instant written = instant(at);
        Long setCount = number(set);
        Long leftCount = number(left);
        Long undoCategory = number(cat);
        if (written != null) {
            if (setCount != null && setCount > 0 && undoCategory != null) {
                model.addAttribute("undoSet", new HistoryCleanupViews.UndoView("set", written.toString(), undoCategory, setCount));
            } else if (leftCount != null && leftCount > 0 && cat == null) {
                model.addAttribute("undoLeft", new HistoryCleanupViews.UndoView("left", written.toString(), 0, leftCount));
            }
        }
        return show(model, order, number, null, view, number(caught), setCount, leftCount);
    }

    /**
     * Undoes the history clean-up write the notice is about, right after it (issue #419): {@code kind=set} removes the hand choices of that write,
     * {@code kind=left} its skip marks. The write is found by the time it stored on its rows, so a row changed since is left alone.
     */
    @PostMapping(PATH + "/undo")
    String undo(@RequestParam(defaultValue = "") String kind, @RequestParam(defaultValue = "") String at, @RequestParam(defaultValue = "") String category,
            @RequestParam(defaultValue = "0") String of, @RequestParam(defaultValue = "count") String sort, @RequestParam(defaultValue = "0") String page) {
        Instant written = instant(at);
        Long total = number(of);
        if (written == null || total == null || !(kind.equals("set") || kind.equals("left"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        int removed;
        if (kind.equals("set")) {
            Long chosen = number(category);
            if (chosen == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
            removed = categories.undoOlderSet(written, chosen);
        } else {
            removed = categories.undoOlderLeave(written);
        }
        return "redirect:" + href(CategoryService.OlderSort.parse(sort), TransactionViews.pageNumber(page)) + "&undone=" + removed + "&of=" + total + "#undone";
    }

    private static Instant instant(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(text.strip());
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** Give every old row of one group the chosen category by hand: no rule is made, the rule is offered after. */
    @PostMapping(PATH + "/category")
    String setCategory(@RequestParam(defaultValue = "") String scope, @RequestParam(defaultValue = "") String counterparty,
            @RequestParam(defaultValue = "") String category, @RequestParam(defaultValue = "count") String sort, @RequestParam(defaultValue = "0") String page,
            Model model) {
        CategoryService.OlderSort order = CategoryService.OlderSort.parse(sort);
        int number = TransactionViews.pageNumber(page);
        Scope parsed = scope(scope);
        Long chosen = number(category);
        if (chosen == null) {
            return show(model, order, number, "error.rule.unknown_category", null, null, null, null);
        }
        CategoryService.OlderSet done;
        Instant at = categories.writeTime();
        try {
            done = categories.setHandForOlderGroup(parsed, counterparty, chosen, at);
        } catch (CategoryException e) {
            if (e.reason() == CategoryException.Reason.NOT_FOUND) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            return show(model, order, number, CategoryViews.errorKey(e), null, null, null, null);
        }
        return "redirect:" + href(order, number) + "&set=" + done.count() + (done.count() > 0 ? "&offer=" + done.newestId() + undoParams(at, chosen) + "#offer" : "#set");
    }

    /**
     * Give every old row of several ticked groups one category by hand (issue #418): no rule is made and none is offered. A group is posted as
     * {@code group=<scope>:<key>}, split at the first colon; a value that cannot be read is a bad request.
     */
    @PostMapping(PATH + "/several")
    String setSeveral(@RequestParam(name = "group", required = false) List<String> groups, @RequestParam(defaultValue = "") String category,
            @RequestParam(defaultValue = "count") String sort, @RequestParam(defaultValue = "0") String page, Model model) {
        CategoryService.OlderSort order = CategoryService.OlderSort.parse(sort);
        int number = TransactionViews.pageNumber(page);
        List<CategoryService.OlderRef> refs = new java.util.ArrayList<>();
        Set<String> ticked = new LinkedHashSet<>();
        if (groups != null) {
            for (String value : groups) {
                int colon = value.indexOf(':');
                if (colon < 0) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
                }
                refs.add(new CategoryService.OlderRef(scope(value.substring(0, colon)), value.substring(colon + 1)));
                ticked.add(value);
            }
        }
        Long chosen = number(category);
        model.addAttribute("tickedGroups", ticked);
        if (chosen == null) {
            return show(model, order, number, "error.rule.unknown_category", null, null, null, null);
        }
        model.addAttribute("severalSelected", chosen);
        int set;
        Instant at = categories.writeTime();
        try {
            set = categories.setHandForOlderGroups(refs, chosen, at);
        } catch (CategoryException e) {
            if (e.reason() == CategoryException.Reason.NOT_FOUND) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            return show(model, order, number, CategoryViews.errorKey(e), null, null, null, null);
        }
        return "redirect:" + href(order, number) + "&set=" + set + (set > 0 ? undoParams(at, chosen) : "") + "#set";
    }

    /** The time of the write and its category, carried in the redirect so the notice can offer the undo (issue #419). */
    private static String undoParams(Instant at, long category) {
        return "&at=" + at + "&cat=" + category;
    }

    /** The old rows of one group, all ticked: the owner unticks the exceptions and sets one category on the rest (issue #418). */
    @GetMapping(PATH + "/group/{id}")
    String group(@PathVariable long id, @RequestParam(defaultValue = "count") String sort, @RequestParam(defaultValue = "0") String page, Model model) {
        return showGroup(model, id, CategoryService.OlderSort.parse(sort), TransactionViews.pageNumber(page), null, null, null);
    }

    @PostMapping(PATH + "/group/{id}/category")
    String setGroupRows(@PathVariable long id, @RequestParam(name = "ids", required = false) List<String> ids, @RequestParam(defaultValue = "") String category,
            @RequestParam(defaultValue = "count") String sort, @RequestParam(defaultValue = "0") String page, Model model) {
        CategoryService.OlderSort order = CategoryService.OlderSort.parse(sort);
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
            return showGroup(model, id, order, number, "error.rule.unknown_category", ticked, null);
        }
        int set;
        Instant at = categories.writeTime();
        try {
            set = categories.setHandForOlderRows(id, ticked, chosen, at);
        } catch (CategoryException e) {
            if (e.reason() == CategoryException.Reason.NOT_FOUND) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            return showGroup(model, id, order, number, CategoryViews.errorKey(e), ticked, chosen);
        }
        return "redirect:" + href(order, number) + "&set=" + set + (set > 0 ? undoParams(at, chosen) : "") + "#set";
    }

    private String showGroup(Model model, long id, CategoryService.OlderSort order, int number, String error, Set<Long> ticked, Long selected) {
        CategoryService.OlderRows group = categories.olderGroupRows(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        List<Transaction> rows = group.ids().stream().map(this::transaction).toList();
        model.addAttribute("view", CategoryViews.group(new CategoryService.CounterpartyGroup(group.scope(), group.name(), group.ids(), group.more()), id,
                rows, ticked, categories.categories(), selected, number, accounts.today()));
        model.addAttribute("sort", order.code());
        model.addAttribute("rowsAction", PATH + "/group/" + id + "/category");
        model.addAttribute("backHref", href(order, number));
        if (error != null) {
            model.addAttribute("error", error);
        }
        return "history-cleanup-group";
    }

    /** Leave every old row of one group out of the list. */
    @PostMapping(PATH + "/leave")
    String leave(@RequestParam(defaultValue = "") String scope, @RequestParam(defaultValue = "") String counterparty,
            @RequestParam(defaultValue = "count") String sort, @RequestParam(defaultValue = "0") String page) {
        Scope parsed = scope(scope);
        int left;
        Instant at = categories.writeTime();
        try {
            left = categories.leaveOlderGroup(parsed, counterparty, at);
        } catch (CategoryException e) {
            throw new ResponseStatusException(e.reason() == CategoryException.Reason.NOT_FOUND ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST);
        }
        return "redirect:" + href(CategoryService.OlderSort.parse(sort), TransactionViews.pageNumber(page)) + "&left=" + left + (left > 0 ? "&at=" + at : "") + "#left";
    }

    /** Save the offered rule, or count again with the edited values ({@code action=check}), which stores nothing. */
    @PostMapping(PATH + "/rule")
    String rule(@RequestParam long source, @RequestParam(defaultValue = "") String counterparty, @RequestParam(defaultValue = "") String iban,
            @RequestParam(defaultValue = "") String direction, @RequestParam(defaultValue = "") String category,
            @RequestParam(defaultValue = "") String hint,
            @RequestParam(defaultValue = "save") String action, @RequestParam(defaultValue = "count") String sort, @RequestParam(defaultValue = "0") String page,
            Model model) {
        CategoryService.OlderSort order = CategoryService.OlderSort.parse(sort);
        int number = TransactionViews.pageNumber(page);
        Transaction from = transaction(source);
        CategoryViews.RuleForm form = new CategoryViews.RuleForm(counterparty, iban, "", "", "", direction, category, hint);
        if (action.equals("check")) {
            return show(model, order, number, null, CategoryViews.offer(categories, from, form, number, accounts.today()), null, null, null);
        }
        CategoryViews.ParsedRule parsed = CategoryViews.parseRule(form);
        if (!parsed.valid()) {
            return show(model, order, number, null, CategoryViews.offerRefused(categories, from, form, number, parsed.error(), accounts.today()), null, null, null);
        }
        long caught;
        try {
            caught = categories.rememberRule(parsed.input(), source);
        } catch (CategoryException e) {
            return show(model, order, number, null, CategoryViews.offerRefused(categories, from, form, number, CategoryViews.errorKey(e), accounts.today()), null, null, null);
        }
        return "redirect:" + href(order, number) + "&caught=" + caught + "#caught";
    }

    private static String href(CategoryService.OlderSort sort, int page) {
        return PATH + "?sort=" + sort.code() + "&page=" + page;
    }

    private String show(Model model, CategoryService.OlderSort sort, int number, String error, CategoryViews.OfferView offer, Long caught, Long set, Long left) {
        CategoryService.OlderGroups found = categories.olderGroups(sort, number);
        List<Category> every = categories.categories();
        model.addAttribute("groups", HistoryCleanupViews.groups(found, every,
                categories.suggestions(found.groups().stream().map(CategoryService.OlderGroup::newestId).toList())));
        CategoryService.OlderProgress progress = categories.olderProgress();
        model.addAttribute("progress", new HistoryCleanupViews.ProgressView(progress.total(), progress.categorised(), progress.left()));
        LocalDate start = inboxStart.start();
        model.addAttribute("inboxStartDate", DateText.longDate(start));
        long without = categories.olderWithoutCounterparty();
        model.addAttribute("withoutCount", without);
        if (without > 0) {
            model.addAttribute("withoutHref", TransactionViews.href("/transactions",
                    new TransactionViews.FilterForm("", "", "", "", start.minusDays(1).toString(), "", "", "", "none"), 0));
        }
        model.addAttribute("sort", sort.code());
        model.addAttribute("sortCountHref", href(CategoryService.OlderSort.COUNT, 0));
        model.addAttribute("sortAmountHref", href(CategoryService.OlderSort.AMOUNT, 0));
        model.addAttribute("page", number);
        model.addAttribute("hasPrevious", number > 0);
        model.addAttribute("hasNext", found.more());
        model.addAttribute("newerHref", href(sort, number - 1));
        model.addAttribute("pageOlderHref", href(sort, number + 1));
        model.addAttribute("ruleAction", PATH + "/rule?sort=" + sort.code());
        model.addAttribute("severalAction", PATH + "/several");
        model.addAttribute("severalOptions", CategoryViews.ruleOptions(every, model.getAttribute("severalSelected") == null ? null : String.valueOf(model.getAttribute("severalSelected"))));
        if (!model.containsAttribute("tickedGroups")) {
            model.addAttribute("tickedGroups", Set.of());
        }
        model.addAttribute("offer", offer);
        model.addAttribute("caught", caught);
        model.addAttribute("handSet", set);
        model.addAttribute("leftCount", left);
        if (error != null) {
            model.addAttribute("error", error);
        }
        return "history-cleanup";
    }

    private Transaction transaction(long id) {
        try {
            return transactions.get(id);
        } catch (TransactionException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    private static Scope scope(String code) {
        try {
            return Scope.parse(code.strip());
        } catch (AccountException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
    }

    private static Long number(String text) {
        if (text == null) {
            return null;
        }
        try {
            long value = Long.parseLong(text.strip());
            return value < 0 ? null : value;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
