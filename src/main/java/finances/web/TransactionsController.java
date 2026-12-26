package finances.web;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.AccountSummary;
import finances.accounts.DebtService;
import finances.accounts.FixedCostService;
import finances.accounts.IncomeService;
import finances.accounts.IncomeSource;
import finances.accounts.TransactionFilter;
import finances.accounts.ReservationService;
import finances.accounts.Transaction;
import finances.accounts.TransactionException;
import finances.accounts.TransactionService;
import finances.accounts.TransactionSort;
import finances.accounts.Transfer;
import finances.accounts.TransferException;
import finances.accounts.TransferService;
import finances.backup.TransactionExport;
import finances.categories.AdvanceException;
import finances.categories.AdvanceService;
import finances.categories.Assignment;
import finances.categories.Category;
import finances.categories.CategoryException;
import finances.categories.CategoryService;
import finances.categories.MostUsed;
import finances.money.Money;
import finances.sync.FreshnessService;
import finances.sync.PrivateExpensesService;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * The page of all transactions across accounts, newest first, paged, with search and filters in the address (issue #84), and the page of
 * one transaction with its note. Everything is read in the database; the only things written are the owner's note, category and split.
 */
@Controller
class TransactionsController {

    private static final String PATH = "/transactions";
    /** The value of the category select that means "no category" chosen by hand (issue #144). */
    private static final String NO_CATEGORY = "none";

    private final AccountService accounts;
    private final TransactionService transactions;
    private final ReservationService reservations;
    private final FixedCostService fixedCosts;
    private final CategoryService categories;
    private final AdvanceService advances;
    private final TransferService transfers;
    private final TransactionExport export;
    private final PrivateExpensesService privateExpenses;
    private final IncomeService income;
    private final DebtService debts;
    private final FreshnessService freshness;
    private final Clock clock;

    TransactionsController(AccountService accounts, TransactionService transactions, ReservationService reservations,
            FixedCostService fixedCosts, CategoryService categories, AdvanceService advances, TransferService transfers,
            TransactionExport export, PrivateExpensesService privateExpenses, IncomeService income, DebtService debts, FreshnessService freshness, Clock clock) {
        this.income = income;
        this.debts = debts;
        this.freshness = freshness;
        this.advances = advances;
        this.export = export;
        this.privateExpenses = privateExpenses;
        this.clock = clock;
        this.categories = categories;
        this.transfers = transfers;
        this.accounts = accounts;
        this.transactions = transactions;
        this.reservations = reservations;
        this.fixedCosts = fixedCosts;
    }

    @GetMapping(PATH)
    String list(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String account,
            @RequestParam(defaultValue = "") String scope, @RequestParam(defaultValue = "") String from,
            @RequestParam(defaultValue = "") String to, @RequestParam(defaultValue = "") String direction,
            @RequestParam(defaultValue = "") String min, @RequestParam(defaultValue = "") String max,
            @RequestParam(defaultValue = "") String category, @RequestParam(defaultValue = "") String income,
            @RequestParam(defaultValue = "") String hint,
            @RequestParam(defaultValue = "") String sort, @RequestParam(defaultValue = "") String order,
            @RequestParam(defaultValue = "0") String page, @RequestParam(defaultValue = "") String select,
            @RequestParam(defaultValue = "") String all, @RequestParam(defaultValue = "") String set,
            @RequestParam(defaultValue = "") String month, Model model) {
        LocalDate today = accounts.today();
        TransactionViews.FilterForm form = new TransactionViews.FilterForm(q, account, scope, from, to, direction, min, max, category, income, hint);
        // The month select of the filter card (issue #726) is a way to fill in from and to: a GET that stores nothing and goes back to the same list
        // with the two dates, so the address, the back link and the export keep the filters they always had. Empty leaves the dates as they are.
        boolean monthError = false;
        String chosen = month.strip();
        if (!chosen.isEmpty()) {
            TransactionSort keep = TransactionSort.parse(sort, order);
            if (TransactionViews.ANY_MONTH.equals(chosen)) {
                return "redirect:" + TransactionViews.href(PATH, new TransactionViews.FilterForm(q, account, scope, "", "", direction, min, max, category, income, hint),
                        keep, 0, "1".equals(select));
            }
            LocalDate[] range = TransactionViews.monthRange(chosen);
            if (range != null) {
                return "redirect:" + TransactionViews.href(PATH, form.between(range[0], range[1]), keep, 0, "1".equals(select));
            }
            monthError = true;
        }
        TransactionViews.Parsed read = withIncomeRows(TransactionViews.parse(form));
        TransactionViews.Parsed parsed = monthError ? new TransactionViews.Parsed(read.filter(), List.of("transactions.filter.error.month")) : read;
        List<IncomeSource> incomeSources = this.income.sources();
        TransactionSort sorted = TransactionSort.parse(sort, order);
        List<Account> everyAccount = accounts.everyAccount();
        model.addAttribute("form", form);
        model.addAttribute("errors", parsed.errors());
        model.addAttribute("accountOptions", TransactionViews.accountOptions(everyAccount, form.account()));
        // Choosing several rows (issue #262): a mode of the page, not a filter. The links that stay on the list keep it (issue #577); the ticks are per page.
        boolean selecting = "1".equals(select);
        model.addAttribute("quick", TransactionViews.quickChoices(form, sorted, today, selecting));
        List<Category> everyCategory = categories.categories();
        model.addAttribute("categoryOptions", CategoryViews.filterOptions(everyCategory, form.category()));
        model.addAttribute("incomeOptions", TransactionViews.incomeOptions(incomeSources, form.income()));
        model.addAttribute("otherIncomeValue", TransactionViews.OTHER_INCOME);
        model.addAttribute("otherIncomeSelected", TransactionViews.OTHER_INCOME.equals(form.income()));
        model.addAttribute("clearPath", selecting ? PATH + "?select=1" : PATH);
        model.addAttribute("card", TransactionViews.card(form, today));
        model.addAttribute("sortInForm", !sorted.isDefault());
        model.addAttribute("sortCode", sorted.code());
        model.addAttribute("orderCode", sorted.orderCode());
        model.addAttribute("selecting", selecting);
        model.addAttribute("pageNumber", TransactionViews.pageNumber(page));
        String listHref = TransactionViews.href(PATH, form, sorted, TransactionViews.pageNumber(page), false);
        String choosingHref = TransactionViews.href(PATH, form, sorted, TransactionViews.pageNumber(page), true);
        model.addAttribute("selectHref", selecting ? listHref : choosingHref);
        // Without the script, ticking every row of the page is a link of its own (issue #577): the same page with every box ticked.
        boolean allTicked = selecting && "1".equals(all) && !model.containsAttribute("tickedIds");
        model.addAttribute("allHref", choosingHref + "&all=1");
        model.addAttribute("untickHref", choosingHref);
        model.addAttribute("allTicked", allTicked);
        if (set.matches("[0-9]{1,4}") && Integer.parseInt(set) > 0) {
            model.addAttribute("setCount", Integer.parseInt(set));
        }
        changed(form, sorted, TransactionViews.pageNumber(page)).ifPresent(view -> model.addAttribute("changed", view));
        Map<Long, Instant> delivered = transactions.lastDelivered();
        List<AccountSummary> activeAccounts = accounts.list(false);
        if (parsed.valid()) {
            String accountName = TransactionViews.accountNames(parsed.filter(), everyAccount);
            String categoryName = everyCategory.stream().filter(c -> parsed.filter().categoryId() != null && c.id() == parsed.filter().categoryId())
                    .map(Category::name).findFirst().orElse(null);
            var found = transactions.search(parsed.filter(), sorted, TransactionViews.pageNumber(page));
            Map<Long, Assignment> assignments = categories.assignments(found.items().stream().map(Transaction::id).toList());
            List<Long> shownIds = found.items().stream().map(Transaction::id).toList();
            Map<Long, Transfer> transferViews = transfers.transfers(shownIds);
            model.addAttribute("transactions", TransactionViews.page(found, PATH, form, sorted, assignments, transferViews, transfers.inProposals(shownIds), selecting, today));
            rowId("changed").filter(id -> !shownIds.contains(id)).ifPresent(id -> rowId("near").filter(shownIds::contains).ifPresent(near -> {
                model.addAttribute("changedId", id);
                model.addAttribute("goneRow", near);
            }));
            if (allTicked) {
                // Every box that is not disabled: a transfer between own accounts cannot be given a category.
                model.addAttribute("tickedIds", ((TransactionViews.PageView) model.getAttribute("transactions")).rows().stream()
                        .filter(row -> !(row.hasTransfer() && !row.transfer().notTransfer())).map(TransactionViews.Row::id).toList());
            }
            if (!selecting) {
                // One dialog for the whole list, not a form per row: the script opens it on the row whose category was tapped.
                model.addAttribute("pick", CategoryViews.pick(everyCategory, NO_CATEGORY, TransactionViews.backQuery(form, sorted, TransactionViews.pageNumber(page))));
                model.addAttribute("accountScopes", everyAccount.stream().collect(java.util.stream.Collectors.toMap(Account::id, one -> one.scope().code())));
            }
            if (selecting) {
                // The categories a row can be given by hand: active ones (a row of another scope is refused with its reason).
                model.addAttribute("pickOptions", CategoryViews.ruleOptions(everyCategory, ""));
            }
            model.addAttribute("totals", TransactionViews.totals(transactions.totals(parsed.filter())));
            // How old the list is (hard rule 9, issue #726): the oldest delivery of the accounts it covers.
            model.addAttribute("listAge", TransactionViews.oldestDelivery(parsed.filter(), activeAccounts.stream().map(AccountSummary::account).toList(), everyAccount, delivered)
                    .map(at -> AccountViews.delivery(at, transactions.zone(), today)).orElse(null));
            // ... and whether it is out of date, with the accounts list's rule (issue #768).
            model.addAttribute("listStale", AccountViews.stale(TransactionViews.listStale(parsed.filter(),
                    activeAccounts.stream().map(AccountSummary::account).toList(), freshness.stale(activeAccounts))));
            model.addAttribute("applied", TransactionViews.applied(TransactionViews.summary(parsed.filter(), accountName, categoryName,
                    incomeSources.stream().filter(source -> parsed.filter().incomeRows() != null && source.id() == parsed.filter().incomeRows().sourceId())
                            .map(IncomeSource::name).findFirst().orElse(null)), form, sorted, selecting));
        }
        model.addAttribute("privateExpenses", PrivateExpensesViews.line(privateExpenses, clock));
        model.addAttribute("groups", AccountViews.groups(activeAccounts, today, delivered, transactions.zone(), accounts.latestBankBalances()));
        return "transactions";
    }

    /**
     * Sets one category by hand on the ticked rows of the page (issue #262), then goes back to the same list. A refusal stores nothing and
     * shows the list again, still choosing, with the ticked rows still ticked.
     */
    @PostMapping(PATH + "/categorise")
    String categorise(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String account,
            @RequestParam(defaultValue = "") String scope, @RequestParam(defaultValue = "") String from,
            @RequestParam(defaultValue = "") String to, @RequestParam(defaultValue = "") String direction,
            @RequestParam(defaultValue = "") String min, @RequestParam(defaultValue = "") String max,
            @RequestParam(defaultValue = "") String category, @RequestParam(defaultValue = "") String income,
            @RequestParam(defaultValue = "") String hint,
            @RequestParam(defaultValue = "") String sort, @RequestParam(defaultValue = "") String order,
            @RequestParam(defaultValue = "0") String page, @RequestParam(name = "ids", required = false) List<String> ids,
            @RequestParam(name = "pick", defaultValue = "") String pick, Model model) {
        TransactionViews.FilterForm form = new TransactionViews.FilterForm(q, account, scope, from, to, direction, min, max, category, income, hint);
        int number = TransactionViews.pageNumber(page);
        List<Long> ticked = new ArrayList<>();
        if (ids != null) {
            for (String text : ids) {
                try {
                    ticked.add(Long.parseLong(text.strip()));
                } catch (NumberFormatException e) {
                    // Not an id: it is simply not a row.
                }
            }
        }
        String error = null;
        int set = 0;
        try {
            set = categories.setHandForTransactions(ticked, Long.parseLong(pick.strip()));
        } catch (NumberFormatException e) {
            error = "error.rule.unknown_category";
        } catch (CategoryException e) {
            error = CategoryViews.errorKey(e);
        }
        if (error == null) {
            String back = TransactionViews.href(PATH, form, TransactionSort.parse(sort, order), number);
            return "redirect:" + back + (back.contains("?") ? "&" : "?") + "set=" + set + "#set";
        }
        model.addAttribute("selectError", error);
        model.addAttribute("tickedIds", ticked);
        return list(q, account, scope, from, to, direction, min, max, category, income, hint, sort, order, page, "1", "", "", "", model);
    }

    /**
     * The transactions the page lists for a filter, as a CSV download (issue #103). A POST like the backup download, so a page of another site
     * cannot start it. A filter that cannot be read writes no file: the page shows what is wrong (never "no filter" instead).
     */
    @PostMapping(PATH + "/export")
    void export(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String account,
            @RequestParam(defaultValue = "") String scope, @RequestParam(defaultValue = "") String from,
            @RequestParam(defaultValue = "") String to, @RequestParam(defaultValue = "") String direction,
            @RequestParam(defaultValue = "") String min, @RequestParam(defaultValue = "") String max,
            @RequestParam(defaultValue = "") String category, @RequestParam(defaultValue = "") String income,
            @RequestParam(defaultValue = "") String hint,
            HttpServletResponse response) throws IOException {
        TransactionViews.FilterForm form = new TransactionViews.FilterForm(q, account, scope, from, to, direction, min, max, category, income, hint);
        TransactionViews.Parsed parsed = withIncomeRows(TransactionViews.parse(form));
        if (!parsed.valid()) {
            response.sendRedirect(TransactionViews.href(PATH, form, 0));
            return;
        }
        response.setContentType("text/csv; charset=UTF-8");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"transactions-" + accounts.today() + ".csv\"");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        export.write(parsed.filter(), response.getOutputStream());
        response.flushBuffer();
    }

    /**
     * Adds the rows of the income source of the filter (issue #248), or of other income (issue #671): they come from the income attribution, so
     * the page, its totals and the export all list what the income page counts. A source that does not exist is an error, never "no filter".
     */
    private TransactionViews.Parsed withIncomeRows(TransactionViews.Parsed parsed) {
        if (!parsed.valid() || parsed.incomeSourceId() == null) {
            return parsed;
        }
        TransactionFilter filter = parsed.filter();
        if (parsed.incomeSourceId() == TransactionFilter.IncomeRows.OTHER) {
            // Other income (issue #671): the rows the income page lists as other income, from the same code, never a rule of its own here.
            List<Long> rows = List.copyOf(income.otherIncomeRows(filter.from(), filter.to()));
            return new TransactionViews.Parsed(filter.withIncomeRows(TransactionFilter.IncomeRows.other(rows)), List.of(), parsed.incomeSourceId());
        }
        if (income.find(parsed.incomeSourceId()).filter(source -> !source.builtIn()).isEmpty()) {
            return new TransactionViews.Parsed(filter, List.of("transactions.filter.error.income"), null);
        }
        List<Long> rows = income.rowsOfSource(parsed.incomeSourceId(), filter.from(), filter.to());
        return new TransactionViews.Parsed(filter.withIncomeRows(new TransactionFilter.IncomeRows(parsed.incomeSourceId(), rows)), List.of(),
                parsed.incomeSourceId());
    }

    @GetMapping(PATH + "/{id}")
    String one(@PathVariable long id, @RequestParam(required = false) String offer, Model model) {
        showOne(id, model, null, null);
        if (offer != null) {
            // After a hand choice: the rule to remember for this counterparty, counted but not saved (issue #92).
            categories.offer(id).ifPresent(offered -> model.addAttribute("offer",
                    CategoryViews.offer(categories, transactions.get(id), CategoryViews.offerForm(offered), 0, accounts.today())));
        }
        return "transaction";
    }

    @PostMapping(PATH + "/{id}/note")
    String saveNote(@PathVariable long id, @RequestParam(defaultValue = "") String note, Model model) {
        try {
            transactions.setNote(id, note);
        } catch (TransactionException e) {
            if (e.reason() == TransactionException.Reason.NOTE_TOO_LONG) {
                showOne(id, model, "error.transaction.note_too_long", note);
                return "transaction";
            }
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return redirectOne(id, "", "");
    }

    @PostMapping(PATH + "/{id}/category")
    String setCategory(@PathVariable long id, @RequestParam(defaultValue = "") String category, Model model) {
        try {
            if (NO_CATEGORY.equals(category.strip())) {
                // "No category" chosen by hand (issue #144): there is no category to offer a rule for.
                categories.setNone(id);
                return fromList() ? backToList(id) : redirectOne(id, "", "#category");
            }
            categories.setHand(id, Long.parseLong(category.strip()));
        } catch (NumberFormatException e) {
            showOne(id, model, null, null, "error.rule.unknown_category");
            return "transaction";
        } catch (CategoryException e) {
            if (e.reason() == CategoryException.Reason.NOT_FOUND) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            showOne(id, model, null, null, CategoryViews.errorKey(e));
            return "transaction";
        }
        return fromList() ? backToList(id) : redirectOne(id, "offer=1", "#category");
    }

    @PostMapping(PATH + "/{id}/category/remove")
    String removeCategory(@PathVariable long id) {
        categories.removeHand(id);
        return redirectOne(id, "", "");
    }

    @PostMapping(PATH + "/{id}/transfer")
    String markTransfer(@PathVariable long id, Model model) {
        return transferAction(id, model, transfers::markTransfer, "", true);
    }

    @PostMapping(PATH + "/{id}/transfer/not")
    String markNotTransfer(@PathVariable long id, Model model) {
        return transferAction(id, model, transfers::markNotTransfer);
    }

    @PostMapping(PATH + "/{id}/transfer/undo")
    String undoTransfer(@PathVariable long id, Model model) {
        return transferAction(id, model, transfers::undoChoice);
    }

    /** Pairs this transaction by hand with the one the owner picked from the candidates (issue #148). */
    @PostMapping(PATH + "/{id}/transfer/pair")
    String pairTransfer(@PathVariable long id, @RequestParam long with, Model model) {
        return transferAction(id, model, mine -> transfers.pairByHand(mine, with), "#transfer", true);
    }

    /** A transaction that blocks freeing a transfer row: what the refusal lists, with the link to its page (issue #503). */
    record BlockingRow(long id, String date, String counterparty) {

        public boolean hasCounterparty() {
            return !counterparty.isEmpty();
        }
    }

    private String transferAction(long id, Model model, java.util.function.LongConsumer action) {
        return transferAction(id, model, action, "", false);
    }

    /** {@code marks}: the action makes the row a transfer, so a request that came from To do goes on to the next card (issue #744). */
    private String transferAction(long id, Model model, java.util.function.LongConsumer action, String anchor, boolean marks) {
        try {
            action.accept(id);
        } catch (TransferException e) {
            if (e.reason() == TransferException.Reason.NOT_FOUND) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            showOne(id, model, null, null, null);
            // The rows that block freeing the row are listed with a link each (issue #503); newest first is not needed, there are few.
            model.addAttribute("transferBlocking", e.blocking().stream().distinct().limit(20).map(rowId -> {
                try {
                    Transaction t = transactions.get(rowId);
                    return new BlockingRow(rowId, DateText.shortDate(t.bookingDate(), accounts.today()), t.shownCounterparty() == null ? "" : t.shownCounterparty().strip());
                } catch (TransactionException ignored) {
                    return null;
                }
            }).filter(java.util.Objects::nonNull).toList());
            model.addAttribute("transferError", switch (e.reason()) {
                case NOT_BOOKED -> "error.transfer.not_booked";
                case BOOKKEEPING -> "error.transfer.bookkeeping";
                case SAME_ACCOUNT -> "error.transfer.same_account";
                case NOT_A_CANDIDATE -> "error.transfer.not_a_candidate";
                case IN_PAIR -> "error.transfer.in_pair";
                case SCOPE_CHOICE -> "error.transfer.scope_choice";
                default -> "error.transfer.already";
            });
            return "transaction";
        }
        // A transfer row stays in the inbox, so the card moves on to the next row instead of showing the same one again (issue #744).
        return marks && fromToDo() ? backToToDo(id, 1) : redirectOne(id, "", anchor);
    }

    /** Puts a transaction the owner left out of the review inbox back in it (issue #92). */
    @PostMapping(PATH + "/{id}/skip/remove")
    String putBack(@PathVariable long id) {
        try {
            categories.unskip(id);
        } catch (CategoryException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return redirectOne(id, "", "#category");
    }

    // ----- a split over several categories (issue #99)

    /** The split form: what was typed when there is any (the "More parts" button sends it back as it is), else the parts of the split, else empty rows. */
    @GetMapping(PATH + "/{id}/split")
    String splitForm(@PathVariable long id, @RequestParam(defaultValue = "0") String rows, @RequestParam(required = false) List<String> category,
            @RequestParam(required = false) List<String> person, @RequestParam(required = false) List<String> amount,
            @RequestParam(required = false) List<String> note, Model model) {
        showSplitForm(id, model, new CategoryViews.Typed(category, person, amount, note), TransactionViews.pageNumber(rows), null, "", null);
        return "transaction-split";
    }

    @PostMapping(PATH + "/{id}/split")
    String saveSplit(@PathVariable long id, @RequestParam(required = false) List<String> category, @RequestParam(required = false) List<String> person,
            @RequestParam(required = false) List<String> amount, @RequestParam(required = false) List<String> note, Model model) {
        CategoryViews.Typed typed = new CategoryViews.Typed(category, person, amount, note);
        try {
            categories.setSplit(id, typed.rows());
        } catch (CategoryException e) {
            if (e.reason() == CategoryException.Reason.NOT_FOUND && "transaction".equals(e.field())) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            boolean hasDifference = e.reason() == CategoryException.Reason.SPLIT_SUM_SHORT || e.reason() == CategoryException.Reason.SPLIT_SUM_OVER;
            showSplitForm(id, model, typed, 0, CategoryViews.errorKey(e), hasDifference ? Money.ofCents(e.count()).format() : "",
                    CategoryViews.splitErrorField(e));
            return "transaction-split";
        }
        // A split takes the row out of the inbox, so the next row now stands at the same position (issue #744).
        return fromToDo() ? backToToDo(id, 0) : "redirect:" + PATH + "/" + id + "#split";
    }

    @PostMapping(PATH + "/{id}/split/remove")
    String removeSplit(@PathVariable long id, Model model) {
        try {
            categories.removeSplit(id);
        } catch (CategoryException e) {
            if (e.reason() == CategoryException.Reason.NOT_FOUND) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            // Money paid back is linked to an advance of this split (issue #156): the page says to unlink it first.
            showOne(id, model, null, null);
            model.addAttribute("splitError", CategoryViews.errorKey(e));
            return "transaction";
        }
        return redirectOne(id, "", "#category");
    }

    // ----- money paid back for an advance (issue #156)

    /** The form that links this incoming transaction to the open advances it pays back; the amounts already linked are filled in. */
    @GetMapping(PATH + "/{id}/payback")
    String paybackForm(@PathVariable long id, @RequestParam(required = false) Long advance, Model model) {
        showPayback(id, model, null, null, "", advance, null);
        return "transaction-payback";
    }

    @PostMapping(PATH + "/{id}/payback")
    String savePayback(@PathVariable long id, @RequestParam(required = false) List<String> advance, @RequestParam(required = false) List<String> amount,
            Model model) {
        List<AdvanceService.Entry> entries = new ArrayList<>();
        List<String> typedAdvances = advance == null ? List.of() : advance;
        List<String> typedAmounts = amount == null ? List.of() : amount;
        for (int i = 0; i < typedAdvances.size(); i++) {
            entries.add(new AdvanceService.Entry(typedAdvances.get(i), i < typedAmounts.size() ? typedAmounts.get(i) : ""));
        }
        try {
            advances.link(id, entries);
        } catch (AdvanceException e) {
            if (e.reason() == AdvanceException.Reason.NOT_FOUND) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            boolean hasDifference = e.reason() == AdvanceException.Reason.SUM_OVER;
            showPayback(id, model, entries, AdvanceViews.errorKey(e.reason()), hasDifference ? Money.ofCents(e.count()).format() : "", null,
                    e.advanceId());
            return "transaction-payback";
        }
        return "redirect:" + PATH + "/" + id + "#payback";
    }

    @PostMapping(PATH + "/{id}/payback/remove")
    String removePayback(@PathVariable long id) {
        try {
            transactions.get(id);
        } catch (TransactionException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        advances.unlink(id);
        return "redirect:" + PATH + "/" + id + "#payback";
    }

    private void showPayback(long id, Model model, List<AdvanceService.Entry> typed, String error, String errorValue, Long preferred,
            Long errorAdvance) {
        Transaction transaction;
        try {
            transaction = transactions.get(id);
        } catch (TransactionException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        var refusal = advances.refusal(id);
        // A refused row shows why and no rows to fill in; a refused save shows the form again with what was typed.
        // Opening the page saves nothing, so a refused row is a plain notice there; a refused save keeps its error ("Nothing was saved").
        String refused = error == null ? refusal.map(AdvanceViews::refusedKey).orElse(null) : null;
        String shownError = error != null ? error : refusal.filter(r -> refused == null).map(AdvanceViews::errorKey).orElse(null);
        model.addAttribute("form", AdvanceViews.payback(transaction, refusal.isEmpty() ? advances.openFor(id) : List.of(), advances.linksOf(id), typed,
                shownError, errorValue, preferred, errorAdvance, refused));
    }

    private void showSplitForm(long id, Model model, CategoryViews.Typed typed, int wanted, String error, String errorValue,
            String errorField) {
        addToDo(model);
        Transaction transaction;
        try {
            transaction = transactions.get(id);
        } catch (TransactionException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        model.addAttribute("form", CategoryViews.splitForm(transaction, accounts.get(transaction.accountId()).scope(), categories.categories(),
                categories.split(id).orElse(null), typed, wanted, error, errorValue, errorField, accounts.today()));
    }

    private void showOne(long id, Model model, String error, String typedNote) {
        showOne(id, model, error, typedNote, null);
    }

    /**
     * Goes back to the page of the transaction after something was saved on it, keeping the list it was opened from (issue #137): the forms of
     * that page post {@code back} along, and it is put in the address again.
     */
    private static String redirectOne(long id, String query, String anchor) {
        String back = currentBack();
        String joined = query.isEmpty() ? "" : query;
        if (fromToDo()) {
            joined = (joined.isEmpty() ? "" : joined + "&") + "from=todo&at=" + toDoPosition();
        }
        if (back != null) {
            joined = (joined.isEmpty() ? "" : joined + "&") + UriComponentsBuilder.newInstance().queryParam("back", back).build().encode().getQuery();
        }
        return "redirect:" + PATH + "/" + id + (joined.isEmpty() ? "" : "?" + joined) + anchor;
    }

    /** A parameter of the current request, or null outside a request. */
    private static String requestParameter(String name) {
        if (!(org.springframework.web.context.request.RequestContextHolder.getRequestAttributes()
                instanceof org.springframework.web.context.request.ServletRequestAttributes attributes)) {
            return null;
        }
        return attributes.getRequest().getParameter(name);
    }

    /** Whether the category was changed from the list itself: then the answer is that list again, at the row, and not the page of the transaction. */
    private static boolean fromList() {
        return "list".equals(requestParameter("return"));
    }

    /** The list the row stands in, at that row; the address is rebuilt from the known filters, so nothing else a request carried survives. */
    private static String backToList(long id) {
        String href = TransactionViews.listContext(currentBack()).href(PATH);
        // The row beside it: a row that leaves the list with its new category (the list of rows without one) still brings the page back to its place.
        String near = rowId("near").map(row -> "&near=" + row).orElse("");
        return "redirect:" + href + (href.contains("?") ? "&" : "?") + "changed=" + id + near + "#row-" + id;
    }

    /** The id of a row in a parameter of the current request; empty for anything that is not a number. */
    private static java.util.Optional<Long> rowId(String name) {
        String text = requestParameter(name);
        return text == null || !text.matches("[0-9]{1,18}") ? java.util.Optional.empty() : java.util.Optional.of(Long.parseLong(text));
    }

    /** What was just changed from the list ({@code changed} in the address), read again from the stored row; empty for anything that is not such a row. */
    private java.util.Optional<CategoryViews.ChangedView> changed(TransactionViews.FilterForm form, TransactionSort sort, int page) {
        Long id = rowId("changed").orElse(null);
        if (id == null) {
            return java.util.Optional.empty();
        }
        try {
            Transaction one = transactions.get(id);
            CategoryViews.Label label = CategoryViews.label(categories.assignment(one.id()));
            String back = TransactionViews.backQuery(form, sort, page);
            UriComponentsBuilder rule = UriComponentsBuilder.fromPath(PATH + "/" + one.id()).queryParam("offer", "1");
            if (back != null) {
                rule.queryParam("back", back);
            }
            return java.util.Optional.of(new CategoryViews.ChangedView(one.shownCounterparty(), label.hasCategory() ? label.name() : null,
                    !label.hasCategory() || categories.offer(id).isEmpty() ? null : rule.build().encode().toUriString() + "#category"));
        } catch (TransactionException e) {
            return java.util.Optional.empty();
        }
    }

    /** Whether the current request came from the To do card ({@code from=todo}, issue #744); any other value is no marker. */
    private static boolean fromToDo() {
        return "todo".equals(requestParameter("from"));
    }

    /** The position on the To do card the request came from; anything that is not a number is the first. */
    private static int toDoPosition() {
        String at = requestParameter("at");
        return TransactionViews.pageNumber(at == null ? "0" : at);
    }

    /** Back to the To do card at the position the request came from (plus {@code step}), saying which row was answered; the address is built from a number only. */
    private static String backToToDo(long id, int step) {
        return "redirect:/review?view=one&at=" + ((long) toDoPosition() + step) + "&done=" + id;
    }

    /** What the pages need to keep the To do marker in their forms and links (issue #744). */
    private static void addToDo(Model model) {
        boolean from = fromToDo();
        model.addAttribute("fromToDo", from);
        model.addAttribute("toDoAt", from ? toDoPosition() : 0);
    }

    /** The list the current request says it came from, as the normal query of that list; null when it has none or it is the plain list. */
    private static String currentBack() {
        if (!(org.springframework.web.context.request.RequestContextHolder.getRequestAttributes()
                instanceof org.springframework.web.context.request.ServletRequestAttributes attributes)) {
            return null;
        }
        String raw = attributes.getRequest().getParameter("back");
        if (raw == null || raw.isBlank()) {
            return null;
        }
        TransactionViews.ListContext context = TransactionViews.listContext(raw);
        return TransactionViews.backQuery(context.form(), context.sort(), context.page());
    }

    private void showOne(long id, Model model, String error, String typedNote, String categoryError) {
        String back = currentBack();
        TransactionViews.ListContext listContext = TransactionViews.listContext(back);
        model.addAttribute("back", back);
        model.addAttribute("backHref", listContext.href(PATH));
        addToDo(model);
        Transaction transaction;
        String raw;
        try {
            transaction = transactions.get(id);
            raw = transactions.raw(id);
        } catch (TransactionException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        model.addAttribute("transaction", TransactionViews.detail(transaction, raw, reservations.closedAgainst(id),
                fixedCosts.matchOf(id).orElse(null), transactions.zone(), transfers.transfer(id)));
        model.addAttribute("categoryHint", transactions.categoryHint(id).orElse(null));
        model.addAttribute("debtLink", debts.debtsOf(List.of(id)).get(id));
        Assignment assignment = categories.assignment(id);
        CategoryViews.Label label = CategoryViews.label(assignment);
        model.addAttribute("pairDays", TransferService.PAIR_DAYS);
        model.addAttribute("transferCandidates", TransactionViews.candidates(transfers.candidates(id), accounts.today()));
        model.addAttribute("category", label);
        model.addAttribute("noCategoryValue", NO_CATEGORY);
        model.addAttribute("noCategoryChosen", assignment.how() == Assignment.How.NONE_BY_HAND);
        model.addAttribute("ruleParts", label.hasRule() ? ruleParts(assignment.ruleId()) : List.of());
        model.addAttribute("categoryOptions", CategoryViews.optionsFor(categories.categories(), accounts.get(transaction.accountId()).scope(),
                assignment.how() == Assignment.How.HAND ? assignment.categoryId() : null));
        // The most used other categories as buttons: one tap changes it. A split has its own categories, a transfer none.
        model.addAttribute("categoryPills", categories.split(id).isPresent() ? List.of() : CategoryViews.pills(MostUsed.buttons(categories.categories(),
                categories.rowsPerCategory(), accounts.get(transaction.accountId()).scope(), assignment.categoryId())));
        model.addAttribute("categoryError", categoryError);
        model.addAttribute("skipped", categories.skipped(id));
        // A transfer row shows no category, so a hand choice of another scope than its account's would sit hidden under it and block freeing it or
        // changing a scope. Only then is it shown, with a way to remove it (issue #503); a hidden split already shows in its own section.
        boolean hidden = assignment.how() == Assignment.How.HAND && label.hasCategory() && !transfers.withChoiceOfAnotherScope(List.of(id)).isEmpty()
                && categories.split(id).isEmpty();
        model.addAttribute("hiddenChoice", hidden ? label.name() : null);
        model.addAttribute("split", categories.split(id).map(split -> CategoryViews.splitView(split, advances.ofTransaction(id))).orElse(null));
        // What this row pays back (issue #156): a row that cannot be split because it is linked to advances, and the link form when it could be.
        List<AdvanceService.Link> links = advances.linksOf(id);
        model.addAttribute("canSplit", !transaction.amount().isZero() && links.isEmpty());
        model.addAttribute("payback", AdvanceViews.paybackSection(links, advances.refusal(id).isEmpty() && !advances.openFor(id).isEmpty(), advances.restOf(id)));
        model.addAttribute("noteText", typedNote != null ? typedNote : transaction.note() == null ? "" : transaction.note());
        if (error != null) {
            model.addAttribute("error", error);
        }
    }

    /** The words of the rule that set a transaction's category; empty if the rule is gone. */
    private List<CategoryViews.Part> ruleParts(long ruleId) {
        try {
            return CategoryViews.parts(categories.rule(ruleId), CategoryViews.accountNames(accounts.everyAccount()));
        } catch (CategoryException e) {
            return List.of();
        }
    }
}
