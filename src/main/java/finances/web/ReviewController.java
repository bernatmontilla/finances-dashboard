package finances.web;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.FixedCostProposalService;
import finances.accounts.FixedCostService;
import finances.accounts.IncomeProposalService;
import finances.accounts.Scope;
import finances.accounts.Transaction;
import finances.accounts.TransactionException;
import finances.accounts.TransactionPage;
import finances.accounts.TransactionService;
import finances.accounts.TransferService;
import finances.categories.Assignment;
import finances.categories.Category;
import finances.categories.CategoryException;
import finances.categories.CategoryService;
import finances.categories.InboxStartService;
import finances.categories.MostUsed;
import finances.categories.QueueGroup;
import finances.categories.RuleOffer;
import finances.categories.Suggestions;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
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
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

/**
 * The review inbox (issue #92), which is To do since issue #725: the booked transactions that have no category, a category for each from the list
 * itself or one at a time on a card, "leave uncategorised", and the rule offered after a correction. Its other tabs (transfers, fixed costs, income)
 * only count and lead to their own pages. Everything is written by {@link CategoryService}; a GET never writes, and counting what an offered
 * rule would catch (a GET with an offer, or {@code action=check}) writes nothing either. The view last used is a cookie that holds no data.
 */
@Controller
class ReviewController {

    private static final String PATH = "/review";
    /** The value of the select's "No category" option, the same word as on a transaction's page. */
    private static final String NO_CATEGORY = "none";
    /** The cookie that remembers which of the two views was used last (issue #725): "one" or "list". */
    private static final String VIEW_COOKIE = "review-view";
    private static final String ONE = "one";
    private static final String LIST = "list";
    /** How many rows "Up next" lists after the current one (issue #742). */
    private static final int UP_NEXT = 4;

    private final TransactionService transactions;
    private final CategoryService categories;
    private final AccountService accounts;
    private final InboxStartService inboxStart;
    private final TransferService transfers;
    private final FixedCostService fixedCosts;
    private final FixedCostProposalService fixedCostProposals;
    private final IncomeProposalService incomeProposals;
    private final FixedCostGroups fixedCostGroups;

    ReviewController(TransactionService transactions, CategoryService categories, AccountService accounts, InboxStartService inboxStart,
            TransferService transfers, FixedCostService fixedCosts, FixedCostProposalService fixedCostProposals, IncomeProposalService incomeProposals,
            FixedCostGroups fixedCostGroups) {
        this.fixedCostGroups = fixedCostGroups;
        this.transactions = transactions;
        this.categories = categories;
        this.accounts = accounts;
        this.inboxStart = inboxStart;
        this.transfers = transfers;
        this.fixedCosts = fixedCosts;
        this.fixedCostProposals = fixedCostProposals;
        this.incomeProposals = incomeProposals;
    }

    /**
     * To do, the Categorise tab. Which view: {@code view=one|list} wins and is remembered; else any parameter of the list's own links and redirects
     * (page, offer, caught, set, left) means the list, so every old address still works; else the remembered view; else one at a time.
     */
    @GetMapping(PATH)
    String inbox(@RequestParam(required = false) String page, @RequestParam(required = false) String offer,
            @RequestParam(required = false) String caught, @RequestParam(required = false) String set,
            @RequestParam(required = false) String left, @RequestParam(required = false) String view, @RequestParam(required = false) String at,
            @RequestParam(required = false) String done, @CookieValue(name = VIEW_COOKIE, required = false) String remembered,
            HttpServletResponse response, Model model) {
        String chosen = ONE.equals(view) || LIST.equals(view) ? view : null;
        if (chosen != null) {
            ResponseCookie cookie = ResponseCookie.from(VIEW_COOKIE, chosen).path(PATH).httpOnly(true).sameSite("Strict").maxAge(Duration.ofDays(365)).build();
            response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
        }
        boolean listParameters = page != null || offer != null || caught != null || set != null || left != null;
        boolean oneAtATime = chosen != null ? ONE.equals(chosen) : !listParameters && !LIST.equals(remembered);
        if (oneAtATime) {
            return showOne(model, TransactionViews.pageNumber(at == null ? "0" : at), null, done == null ? null : number(done));
        }
        int number = TransactionViews.pageNumber(page == null ? "0" : page);
        CategoryViews.OfferView offered = null;
        Long source = offer == null ? null : number(offer);
        if (source != null) {
            Optional<RuleOffer> found = categories.offer(source);
            if (found.isPresent()) {
                offered = CategoryViews.offer(categories, transaction(source), CategoryViews.offerForm(found.get()), number);
            }
        }
        Long caughtCount = caught == null ? null : number(caught);
        Long setCount = set == null ? null : number(set);
        Long leftCount = left == null ? null : number(left);
        return show(model, number, null, offered, caughtCount, setCount, leftCount);
    }

    /** To do, the Transfers tab (issue #743): each proposed pair as a card that answers it; the pairs are found as on the proposals page. */
    @GetMapping(PATH + "/transfers")
    String transfersTab(Model model) {
        model.addAttribute("transferCards", transfers.proposals().stream().map(TransfersController::view).toList());
        return tab(model, "transfers", "overview.transferProposals", "review.tab.empty.transfers");
    }

    /**
     * To do, the Fixed costs tab: the decision cards of the fixed costs list, answered with {@code from=todo} so every answer comes back here. The
     * proposals stay on their page; the tab says how many wait.
     */
    @GetMapping(PATH + "/fixed-costs")
    String fixedCostsTab(Model model) {
        model.addAttribute("decisions", FixedCostViews.decisions(fixedCostGroups.groups(FixedCostSort.NONE)));
        model.addAttribute("fromPage", "todo");
        // Issue #758: each open proposal is a card after the flags; the account and the charge list stay on the proposals page and the form.
        model.addAttribute("fixedCostProposalCards", fixedCostProposals.proposals().stream()
                .map(p -> FixedCostViews.proposalRow(p, List.of(), null)).toList());
        // The proposals page also holds the hidden ones and the exclusions, so the link is there for them too.
        model.addAttribute("fixedCostProposalsLink", !fixedCostProposals.proposals().isEmpty() || !fixedCostProposals.rejections().isEmpty()
                || !fixedCostProposals.exclusions().isEmpty());
        return tab(model, "fixedCosts", "overview.fixedCostsFlags", "review.tab.empty.fixedCosts");
    }

    /** To do, the Income tab: each possible income source as a card; adding one opens the pre-filled form, which comes back here. */
    @GetMapping(PATH + "/income")
    String incomeTab(Model model) {
        Map<Long, List<finances.accounts.IncomeProposalCharge>> charges = incomeProposals.charges();
        model.addAttribute("incomeCards", incomeProposals.proposals().stream()
                .map(p -> IncomeViews.proposalRow(p, charges.getOrDefault(p.id(), List.of()))).toList());
        // The page of the proposals also holds the hidden ones, so the link is there for them too (issue #748).
        model.addAttribute("incomeProposalsLink", !incomeProposals.proposals().isEmpty() || !incomeProposals.rejections().isEmpty());
        return tab(model, "income", "overview.incomeProposals", "review.tab.empty.income");
    }

    /** What every tab but Categorise shares: the tabs with their counts, the sentence that says how many wait and the sentence for none. */
    private String tab(Model model, String id, String sentenceKey, String emptyKey) {
        List<CategoryViews.TabView> tabs = tabs(transactions.reviewInboxCount());
        model.addAttribute("tabs", tabs);
        model.addAttribute("tabCurrent", id);
        model.addAttribute("tab", tabs.stream().filter(t -> t.id().equals(id)).findFirst().orElseThrow());
        model.addAttribute("tabSentence", sentenceKey);
        model.addAttribute("tabEmpty", emptyKey);
        return "review-tab";
    }

    /** The four tabs with what waits in each: the same counts as the overview's lines, read only on the To do pages. */
    private List<CategoryViews.TabView> tabs(long inbox) {
        return List.of(
                new CategoryViews.TabView("categorise", "review.tab.categorise", PATH, inbox),
                new CategoryViews.TabView("transfers", "review.tab.transfers", PATH + "/transfers", transfers.proposalCount()),
                new CategoryViews.TabView("fixedCosts", "review.tab.fixedCosts", PATH + "/fixed-costs",
                        fixedCosts.flags().size() + fixedCostProposals.proposals().size()),
                new CategoryViews.TabView("income", "review.tab.income", PATH + "/income", incomeProposals.proposals().size()));
    }

    /**
     * The card: the inbox row at position {@code at}, or the end state. A GET stores nothing; "Skip for now" is only the next position.
     * {@code doneId}: the row answered just before, for the status line.
     */
    private String showOne(Model model, int at, String error, Long doneId) {
        long total = transactions.reviewInboxCount();
        model.addAttribute("tabs", tabs(total));
        model.addAttribute("tabCurrent", "categorise");
        model.addAttribute("total", total);
        model.addAttribute("at", at);
        model.addAttribute("viewValue", ONE);
        model.addAttribute("noCategoryValue", NO_CATEGORY);
        addInboxFacts(model);
        model.addAttribute("doneLine", doneLine(doneId));
        LocalDate today = accounts.today();
        model.addAttribute("doneToday", transactions.reviewAnsweredOn(today));
        model.addAttribute("upNext", List.<CategoryViews.UpNextRow>of());
        if (error != null) {
            model.addAttribute("error", error);
        }
        Optional<Transaction> current = total == 0 ? Optional.empty() : transactions.reviewInboxAt(at);
        if (current.isEmpty()) {
            model.addAttribute("one", null);
            model.addAttribute("group", null);
            return "review-one";
        }
        Transaction t = current.get();
        Scope scope = accounts.everyAccount().stream().filter(a -> a.id() == t.accountId()).map(Account::scope).findFirst().orElse(Scope.PRIVATE);
        boolean transfer = !categories.transfersAmong(List.of(t.id())).isEmpty();
        Suggestions.Suggestion suggestion = transfer ? null : categories.suggestions(List.of(t.id())).get(t.id());
        List<Category> every = categories.categories();
        List<Category> buttons = transfer ? List.of()
                : MostUsed.buttons(every, categories.rowsPerCategory(), scope, suggestion == null ? null : suggestion.categoryId());
        model.addAttribute("one", CategoryViews.one(t, at, total, accounts.today(), every, scope, transfer, suggestion, buttons));
        model.addAttribute("group", group());
        List<Transaction> next = transactions.reviewInboxFrom(at + 1, UP_NEXT);
        List<CategoryViews.UpNextRow> upNext = new ArrayList<>();
        for (int i = 0; i < next.size(); i++) {
            upNext.add(CategoryViews.upNext(next.get(i), at + 1 + i, today));
        }
        model.addAttribute("upNext", upNext);
        return "review-one";
    }

    /** The one group offered above the card, from the newest page of the inbox; null when nothing looks like one thing. */
    private CategoryViews.QueueGroupView group() {
        List<Long> ids = transactions.reviewInbox(0).items().stream().map(Transaction::id).toList();
        Optional<QueueGroup> picked = QueueGroup.pick(ids, transfers.inProposals(ids), categories.inboxCountsOfCounterparty(ids));
        if (picked.isEmpty()) {
            return null;
        }
        QueueGroup group = picked.get();
        if (group.kind() == QueueGroup.Kind.TRANSFERS) {
            return new CategoryViews.QueueGroupView(true, group.count(), null, PATH + "/transfers");
        }
        String name = transaction(group.rowId()).shownCounterparty();
        return new CategoryViews.QueueGroupView(false, group.count(), name, PATH + "/counterparty/" + group.rowId());
    }

    /** What was done to the row answered just before, in the words of the card's status line; null when it is gone or nothing was stored for it. */
    private CategoryViews.DoneLine doneLine(Long id) {
        if (id == null) {
            return null;
        }
        try {
            Transaction t = transactions.get(id);
            Assignment assignment = categories.assignment(id);
            if (assignment.how() == Assignment.How.HAND && assignment.categoryName() != null) {
                return new CategoryViews.DoneLine(t.shownCounterparty(), assignment.categoryName(), false, categories.offer(id).isPresent(), id, false, false);
            }
            if (assignment.how() == Assignment.How.NONE_BY_HAND) {
                return new CategoryViews.DoneLine(t.shownCounterparty(), null, false, false, id, false, false);
            }
            if (categories.skipped(id)) {
                return new CategoryViews.DoneLine(t.shownCounterparty(), null, true, false, id, false, false);
            }
            // A split or a transfer mark was made on the transaction page, which the card sent the owner to (issue #744).
            if (assignment.how() == Assignment.How.SPLIT) {
                return new CategoryViews.DoneLine(t.shownCounterparty(), null, false, false, id, true, false);
            }
            if (!categories.transfersAmong(List.of(id)).isEmpty()) {
                return new CategoryViews.DoneLine(t.shownCounterparty(), null, false, false, id, false, true);
            }
        } catch (TransactionException | CategoryException e) {
            return null;
        }
        return null;
    }

    private static String again(int at, long id) {
        return "redirect:" + PATH + "?view=one&at=" + at + "&done=" + id;
    }

    /**
     * Set the category of a row from the inbox: the same hand choice as on the transaction's page. From the list the rule is offered next; from the
     * card ({@code view=one}) it goes back to the card at the same position, where the row's place is taken by the next one.
     */
    @PostMapping(PATH + "/{id}/category")
    String setCategory(@PathVariable long id, @RequestParam(defaultValue = "") String category, @RequestParam(defaultValue = "0") String page,
            @RequestParam(required = false) String view, @RequestParam(defaultValue = "0") String at, Model model) {
        int number = TransactionViews.pageNumber(page);
        int position = TransactionViews.pageNumber(at);
        boolean one = ONE.equals(view);
        try {
            if (NO_CATEGORY.equals(category.strip())) {
                // "No category" chosen by hand (issues #144, #255): the row leaves the inbox and there is no category to offer a rule for.
                categories.setNone(id);
                return one ? again(position, id) : "redirect:" + PATH + "?page=" + number;
            }
            categories.setHand(id, Long.parseLong(category.strip()));
        } catch (NumberFormatException e) {
            return one ? showOne(model, position, "error.rule.unknown_category", null) : show(model, number, "error.rule.unknown_category", null, null, null);
        } catch (CategoryException e) {
            if (e.reason() == CategoryException.Reason.NOT_FOUND) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            return one ? showOne(model, position, CategoryViews.errorKey(e), null) : show(model, number, CategoryViews.errorKey(e), null, null, null);
        }
        return one ? again(position, id) : "redirect:" + PATH + "?page=" + number + "&offer=" + id + "#offer";
    }

    @PostMapping(PATH + "/{id}/skip")
    String skip(@PathVariable long id, @RequestParam(defaultValue = "0") String page, @RequestParam(required = false) String view,
            @RequestParam(defaultValue = "0") String at) {
        try {
            categories.skip(id);
        } catch (CategoryException e) {
            throw new ResponseStatusException(e.reason() == CategoryException.Reason.NOT_FOUND ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST);
        }
        return ONE.equals(view) ? again(TransactionViews.pageNumber(at), id) : "redirect:" + PATH + "?page=" + TransactionViews.pageNumber(page);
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
        long total = transactions.reviewInboxCount();
        model.addAttribute("tabs", tabs(total));
        model.addAttribute("tabCurrent", "categorise");
        model.addAttribute("total", total);
        addInboxFacts(model);
        model.addAttribute("offer", offer);
        model.addAttribute("caught", caught);
        model.addAttribute("handSet", set);
        model.addAttribute("leftOut", left);
        if (error != null) {
            model.addAttribute("error", error);
        }
        return "review";
    }

    /** The day the inbox starts and how many older rows are not in it: shown under the card and under the list. */
    private void addInboxFacts(Model model) {
        LocalDate start = inboxStart.start();
        long older = transactions.olderUncategorisedCount();
        model.addAttribute("inboxStartDate", start.toString());
        model.addAttribute("olderCount", older);
        model.addAttribute("splitReviewCount", categories.splitReviewCount());
        if (older > 0) {
            model.addAttribute("olderHref", "/history-cleanup");
        }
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
