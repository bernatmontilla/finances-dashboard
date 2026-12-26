package finances.web;

import finances.accounts.Account;
import finances.accounts.AccountException;
import finances.accounts.AccountService;
import finances.accounts.BalanceEntry;
import finances.accounts.DebtException;
import finances.accounts.DebtKind;
import finances.accounts.DebtService;
import finances.accounts.DebtTerms;
import finances.accounts.InvestmentException;
import finances.accounts.InvestmentFlow;
import finances.accounts.InvestmentFlowProposals;
import finances.accounts.InvestmentService;
import finances.accounts.Kind;
import finances.accounts.SavingsGoalService;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.Transaction;
import finances.accounts.TransactionPage;
import finances.accounts.TransactionSort;
import finances.accounts.TransactionService;
import finances.accounts.TransferService;
import finances.categories.CategoryService;
import finances.money.AmountFormatException;
import finances.money.BalanceSeries;
import finances.money.InvestmentResult;
import finances.money.PutInSeries;
import finances.sync.BankStatus;
import finances.sync.FreshnessService;
import finances.money.Money;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

/**
 * The accounts pages. Rules live in {@code finances.accounts} and {@code finances.money}; this
 * class reads the forms, calls them and shows what they refuse as message keys. A refused form is
 * shown again, filled in, with status 400. Nothing here deletes an account.
 */
@Controller
class AccountsController {

    private static final List<String> SCOPE_CODES = List.of("private", "business");
    private static final List<String> SOURCE_CODES = List.of("manual", "csv");
    private static final List<String> DIRECTION_CODES = List.of("deposit", "withdrawal");
    private static final List<String> DEBT_KIND_CODES = List.of("general", "student");
    private static final List<String> KIND_CODES = List.of("current", "savings", "investment", "debt");

    private final AccountService accounts;
    private final TransactionService transactions;
    private final BankStatus bank;
    private final FreshnessService freshness;
    private final CategoryService categories;
    private final TransferService transfers;
    private final InvestmentService investments;
    private final InvestmentFlowProposals flowProposals;
    private final SavingsGoalService savingsGoals;
    private final DebtService debts;

    AccountsController(AccountService accounts, InvestmentService investments, InvestmentFlowProposals flowProposals, SavingsGoalService savingsGoals, DebtService debts, TransactionService transactions, BankStatus bank, FreshnessService freshness,
            CategoryService categories, TransferService transfers) {
        this.investments = investments;
        this.flowProposals = flowProposals;
        this.savingsGoals = savingsGoals;
        this.debts = debts;
        this.categories = categories;
        this.transfers = transfers;
        this.accounts = accounts;
        this.transactions = transactions;
        this.bank = bank;
        this.freshness = freshness;
    }

    // ----- the list

    @GetMapping("/accounts")
    String list(Model model) {
        LocalDate today = accounts.today();
        Map<Long, Instant> delivered = transactions.lastDelivered();
        var banks = accounts.latestBankBalances();
        var active = accounts.list(false);
        model.addAttribute("scopes", AccountViews.kindGroups(active, today, delivered, transactions.zone(), banks, freshness.stale(active)));
        var archivedGroups = AccountViews.groups(accounts.list(true), today, delivered, transactions.zone(), banks);
        model.addAttribute("archivedGroups", archivedGroups);
        model.addAttribute("archivedCount", archivedGroups.stream().mapToInt(group -> group.rows().size()).sum());
        return "accounts";
    }

    // ----- one account: add, edit, archive

    @GetMapping("/accounts/new")
    String newForm(Model model) {
        return accountForm(model, null, "", "private", "current", "", "manual");
    }

    @PostMapping("/accounts")
    String create(@RequestParam(defaultValue = "") String name, @RequestParam(defaultValue = "") String scope,
            @RequestParam(defaultValue = "") String kind, @RequestParam(defaultValue = "") String iban,
            @RequestParam(defaultValue = "manual") String source, Model model, HttpServletResponse response) {
        try {
            Account account = accounts.add(name, Scope.parse(scope), Kind.parse(kind), iban, Source.choose(source));
            transfers.recogniseAfterChange();
            return "redirect:/accounts/" + account.id();
        } catch (AccountException e) {
            return refused(response, model, e, accountForm(model, null, name, scope, kind, iban, source), "account");
        }
    }

    @GetMapping("/accounts/{id}/edit")
    String editForm(@PathVariable long id, @RequestParam(required = false) String scope, @RequestParam(required = false) String cleared,
            @RequestParam(required = false) String kept, Model model) {
        Account account = found(id);
        if (account.source() == Source.BOOKKEEPING) {
            return "redirect:/accounts/" + id; // the account of the private-expenses source is read-only (issue #117)
        }
        // After the choices were cleared (issue #503) the form comes back with the scope the owner wanted, ready to save.
        String shownScope = scope != null && validScope(scope) ? scope.strip() : account.scope().code();
        Long clearedCount = count(cleared);
        if (clearedCount != null) {
            model.addAttribute("scopeCleared", clearedCount);
            model.addAttribute("scopeKept", count(kept) == null ? 0 : count(kept));
        }
        return accountForm(model, account, account.name(), shownScope, account.kind().code(),
                account.iban() == null ? "" : account.iban(), account.source().code());
    }

    /** The one thing that can be changed of the account of the private-expenses source is its name (issue #174). */
    @GetMapping("/accounts/{id}/rename")
    String renameForm(@PathVariable long id, Model model) {
        Account account = found(id);
        if (account.source() != Source.BOOKKEEPING) {
            return "redirect:/accounts/" + id + "/edit";
        }
        return renamePage(model, account, account.name());
    }

    @PostMapping("/accounts/{id}/rename")
    String rename(@PathVariable long id, @RequestParam(defaultValue = "") String name, Model model, HttpServletResponse response) {
        Account account = found(id);
        if (account.source() != Source.BOOKKEEPING) {
            return "redirect:/accounts/" + id + "/edit";
        }
        try {
            accounts.renameBookkeeping(id, name);
            return "redirect:/accounts/" + id;
        } catch (AccountException e) {
            return refused(response, model, e, renamePage(model, account, name), "account");
        }
    }

    private static String renamePage(Model model, Account account, String name) {
        model.addAttribute("account", account);
        model.addAttribute("name", name);
        return "account-rename";
    }

    private static Long count(String text) {
        try {
            long value = text == null ? -1 : Long.parseLong(text.strip());
            return value < 0 ? null : value;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * The way out of a refused scope change (issue #503), step one: says what clearing the choices that block it would remove, and asks. Nothing is
     * written by a GET.
     */
    @GetMapping("/accounts/{id}/clear-choices")
    String clearChoicesForm(@PathVariable long id, @RequestParam(defaultValue = "") String scope, Model model) {
        Account account = found(id);
        Scope newScope = scopeOrBadRequest(scope);
        CategoryService.ScopeChangeBlock block = categories.scopeChangeBlock(id, newScope, SCOPE_BLOCK_ROWS);
        if (block.plan().isEmpty() && block.plan().kept() == 0) {
            return "redirect:/accounts/" + id + "/edit?scope=" + newScope.code();
        }
        model.addAttribute("account", account);
        model.addAttribute("scope", newScope.code());
        model.addAttribute("plan", block.plan());
        model.addAttribute("scopeBlock", block.choices());
        model.addAttribute("scopeBlockRows", CategoryViews.outOfScope(block.choices().rows(), accounts.today()));
        model.addAttribute("scopeBlockMore", Math.max(0, block.choices().total() - block.choices().rows().size()));
        return "account-clear-choices";
    }

    /** Step two: removes exactly those choices, nothing else, and goes back to the form with the scope the owner wanted. */
    @PostMapping("/accounts/{id}/clear-choices")
    String clearChoices(@PathVariable long id, @RequestParam(defaultValue = "") String scope, @RequestParam(defaultValue = "") String choices,
            @RequestParam(defaultValue = "") String splits) {
        found(id);
        Scope newScope = scopeOrBadRequest(scope);
        Long confirmedChoices = count(choices);
        Long confirmedSplits = count(splits);
        if (confirmedChoices == null || confirmedSplits == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        // Only what the owner saw is cleared: when the numbers changed since the confirmation page was built, it is shown again with the new ones.
        java.util.Optional<CategoryService.ClearPlan> cleared = categories.clearScopeBlockers(id, newScope, confirmedChoices, confirmedSplits);
        if (cleared.isEmpty()) {
            return "redirect:/accounts/" + id + "/clear-choices?scope=" + newScope.code();
        }
        CategoryService.ClearPlan done = cleared.get();
        return "redirect:/accounts/" + id + "/edit?scope=" + scope.strip() + "&cleared=" + (done.choices() + done.splits()) + "&kept=" + done.kept() + "#cleared";
    }

    private static boolean validScope(String code) {
        try {
            Scope.parse(code.strip());
            return true;
        } catch (AccountException e) {
            return false;
        }
    }

    private static Scope scopeOrBadRequest(String code) {
        try {
            return Scope.parse(code.strip());
        } catch (AccountException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
    }

    @PostMapping("/accounts/{id}")
    String update(@PathVariable long id, @RequestParam(defaultValue = "") String name,
            @RequestParam(defaultValue = "") String scope, @RequestParam(defaultValue = "") String kind,
            @RequestParam(defaultValue = "") String iban, @RequestParam(required = false) String confirmScope, Model model,
            HttpServletResponse response) {
        Account account = found(id);
        try {
            Scope newScope = Scope.parse(scope);
            if (newScope != account.scope() && !newScope.code().equals(confirmScope)) {
                // Rules that could never match the account once it has the new scope are a warning, not a refusal: the owner confirms (issue #359).
                // Rows with a choice of the old scope refuse first, so the owner does not confirm a change that is then refused (issue #531).
                List<CategoryService.OutOfScopeRule> rules = categories.outOfScopeRules(id, newScope);
                if (!rules.isEmpty()) {
                    // The same dry run as the save (rolled back), so a transfer row the new scope un-flags is seen too: nobody confirms a rules
                    // warning and is then refused for it (issue #503).
                    CategoryService.OutOfScopeChoices blocking = categories.scopeChangeBlock(id, newScope, SCOPE_BLOCK_ROWS).choices();
                    if (blocking.total() > 0) {
                        return scopeRefused(model, response, blocking, account, name, scope, kind, iban);
                    }
                    model.addAttribute("scopeWarningRules", rules);
                    model.addAttribute("confirmScope", newScope.code());
                    return accountForm(model, account, name, scope, kind, iban, account.source().code());
                }
            }
            // A scope change that leaves a hand choice or split part of the old scope is refused, whatever the request says (issue #531):
            // the check and the save are one transaction. There is no way to save anyway.
            categories.saveUnlessScopeBlocked(id, newScope, SCOPE_BLOCK_ROWS, () -> accounts.update(id, name, newScope, Kind.parse(kind), iban));
            transfers.recogniseAfterChange();
            categories.categoriseAfterChange();
            return "redirect:/accounts/" + id;
        } catch (CategoryService.ScopeChangeRefused e) {
            return scopeRefused(model, response, e.choices(), account, name, scope, kind, iban);
        } catch (AccountException e) {
            return refused(response, model, e, accountForm(model, account, name, scope, kind, iban, account.source().code()), "account");
        }
    }

    private String scopeRefused(Model model, HttpServletResponse response, CategoryService.OutOfScopeChoices choices, Account account, String name,
            String scope, String kind, String iban) {
        model.addAttribute("scopeBlock", choices);
        model.addAttribute("scopeBlockRows", CategoryViews.outOfScope(choices.rows(), accounts.today()));
        model.addAttribute("scopeBlockMore", Math.max(0, choices.total() - choices.rows().size()));
        // The way out: a confirmation page that clears exactly these choices (issue #503). Only for an account that exists; the typed scope goes along.
        if (account != null && validScope(scope)) {
            model.addAttribute("scopeBlockClearHref", "/accounts/" + account.id() + "/clear-choices?scope=" + scope.strip());
        }
        response.setStatus(HttpStatus.BAD_REQUEST.value());
        return accountForm(model, account, name, scope, kind, iban, account.source().code());
    }

    @PostMapping("/accounts/{id}/archive")
    String archive(@PathVariable long id, Model model, HttpServletResponse response) {
        Account account = found(id);
        try {
            accounts.archive(id);
        } catch (AccountException e) {
            return refused(response, model, e, setupPage(model, account));
        }
        return "redirect:/accounts";
    }

    @PostMapping("/accounts/{id}/restore")
    String restore(@PathVariable long id, Model model, HttpServletResponse response) {
        Account account = found(id);
        try {
            accounts.unarchive(id);
        } catch (AccountException e) {
            return refused(response, model, e, setupPage(model, account));
        }
        return "redirect:/accounts/" + id;
    }

    // ----- the page of one account, with its balance history

    /**
     * The overview of an account (issue #755): its balance, its newest transactions and the cards of its kind. An old address with a page or an order
     * (issue #488) leads to the Transactions tab, which keeps them.
     */
    @GetMapping("/accounts/{id}")
    String detail(@PathVariable long id, @RequestParam(defaultValue = "") String page, @RequestParam(defaultValue = "") String sort,
            @RequestParam(defaultValue = "") String order, Model model) {
        Account account = found(id);
        if (!page.isEmpty() || !sort.isEmpty() || !order.isEmpty()) {
            return "redirect:" + transactionsAddress(id, page, sort, order);
        }
        return overviewPage(model, account);
    }

    /** {@code /accounts/{id}/transactions} with the parameters that were given, in the order page, sort, order. */
    private static String transactionsAddress(long id, String page, String sort, String order) {
        var query = org.springframework.web.util.UriComponentsBuilder.fromPath("/accounts/" + id + "/transactions");
        if (!page.isEmpty()) {
            query.queryParam("page", "{page}");
        }
        if (!sort.isEmpty()) {
            query.queryParam("sort", "{sort}");
        }
        if (!order.isEmpty()) {
            query.queryParam("order", "{order}");
        }
        return query.encode().buildAndExpand(Map.of("page", page, "sort", sort, "order", order)).toUriString();
    }

    /** The full table of an account's transactions, with paging and sorting (issues #488, #755). */
    @GetMapping("/accounts/{id}/transactions")
    String transactionsTab(@PathVariable long id, @RequestParam(defaultValue = "0") String page, @RequestParam(defaultValue = "") String sort,
            @RequestParam(defaultValue = "") String order, Model model) {
        Account account = found(id);
        header(model, account);
        LocalDate today = accounts.today();
        TransactionSort chosen = TransactionSort.parse(sort, order);
        TransactionPage found = transactions.forAccount(id, chosen, TransactionViews.pageNumber(page));
        model.addAttribute("transactions", TransactionViews.accountPage(found, "/accounts/" + id + "/transactions", chosen,
                categories.assignments(found.items().stream().map(Transaction::id).toList()),
                transfers.transfers(found.items().stream().map(Transaction::id).toList()), today));
        delivery(model, account, today);
        return "account-transactions";
    }

    /** The balances of an account over time: the form to add one, the chart, the history and an investment's flows (issue #755). */
    @GetMapping("/accounts/{id}/balances")
    String balancesTab(@PathVariable long id, Model model) {
        Account account = found(id);
        if (account.source() == Source.BOOKKEEPING) {
            return "redirect:/accounts/" + id; // a bookkeeping account has no balance (issue #117)
        }
        return balancesPage(model, account, "", "");
    }

    /** Edit, archive and restore, and a debt's lender, terms and kind (issue #755); the one thing of a bookkeeping account is its name. */
    @GetMapping("/accounts/{id}/setup")
    String setupTab(@PathVariable long id, Model model) {
        return setupPage(model, found(id));
    }

    @PostMapping("/accounts/{id}/balances")
    String addBalance(@PathVariable long id, @RequestParam(defaultValue = "") String amount,
            @RequestParam(defaultValue = "") String date, Model model, HttpServletResponse response) {
        Account account = found(id);
        try {
            accounts.addBalance(id, Money.parse(amount), parseDate(date));
            return "redirect:/accounts/" + id;
        } catch (AccountException | AmountFormatException e) {
            return refused(response, model, e, balancesPage(model, account, amount, date), "balance");
        }
    }

    @GetMapping("/accounts/{id}/balances/{entryId}/edit")
    String editBalanceForm(@PathVariable long id, @PathVariable long entryId, Model model) {
        BalanceEntry entry = entry(id, entryId);
        return balanceForm(model, found(id), entry, plainAmount(entry.amount()), entry.date().toString());
    }

    @PostMapping("/accounts/{id}/balances/{entryId}")
    String correctBalance(@PathVariable long id, @PathVariable long entryId,
            @RequestParam(defaultValue = "") String amount, @RequestParam(defaultValue = "") String date, Model model, HttpServletResponse response) {
        Account account = found(id);
        BalanceEntry entry = entry(id, entryId);
        try {
            accounts.correctBalance(id, entryId, Money.parse(amount), parseDate(date));
            return "redirect:/accounts/" + id + "/balances#balance-history";
        } catch (AccountException | AmountFormatException e) {
            return refused(response, model, e, balanceForm(model, account, entry, amount, date), "balance");
        }
    }

    @PostMapping("/accounts/{id}/balances/{entryId}/remove")
    String removeBalance(@PathVariable long id, @PathVariable long entryId, Model model, HttpServletResponse response) {
        Account account = found(id);
        BalanceEntry entry = entry(id, entryId);
        try {
            accounts.removeBalance(id, entryId);
            return "redirect:/accounts/" + id + "/balances#balance-history";
        } catch (AccountException e) {
            return refused(response, model, e, balanceForm(model, account, entry, plainAmount(entry.amount()), entry.date().toString()));
        }
    }

    // ----- deposits and withdrawals of an investment account (issue #124)

    @PostMapping("/accounts/{id}/flows")
    String addFlow(@PathVariable long id, @RequestParam(defaultValue = "") String amount,
            @RequestParam(defaultValue = "deposit") String direction, @RequestParam(defaultValue = "") String date, Model model,
            HttpServletResponse response) {
        Account account = found(id);
        try {
            investments.addFlow(id, InvestmentFlow.Direction.parse(direction), InvestmentService.parseTyped(amount),
                    InvestmentService.parseDate(date));
            return "redirect:/accounts/" + id + "/balances#account-flows";
        } catch (InvestmentException | AmountFormatException e) {
            String view = balancesPage(model, account, "", "");
            model.addAttribute("flowAmount", amount);
            model.addAttribute("flowDirection", direction);
            model.addAttribute("flowDate", date.isEmpty() ? accounts.today().toString() : date);
            // The reason is shown by the deposit form it belongs to, not above the balance form further up the page.
            model.addAttribute("flowError", errorKey(e));
            model.addAttribute("flowErrorField", FieldErrors.field("flow", errorKey(e)));
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return view;
        }
    }

    // ----- deposits and withdrawals taken from transfers (issue #279)

    @PostMapping("/accounts/{id}/flow-proposals/{transactionId}/confirm")
    String confirmFlow(@PathVariable long id, @PathVariable long transactionId, @RequestParam(defaultValue = "") String separate, Model model,
            HttpServletResponse response) {
        return answer(id, model, response, () -> flowProposals.confirm(id, transactionId, !separate.isEmpty()));
    }

    @PostMapping("/accounts/{id}/flow-proposals/{transactionId}/link")
    String linkFlow(@PathVariable long id, @PathVariable long transactionId, @RequestParam long flow, Model model, HttpServletResponse response) {
        return answer(id, model, response, () -> flowProposals.link(id, transactionId, flow));
    }

    @PostMapping("/accounts/{id}/flow-proposals/{transactionId}/reject")
    String rejectFlow(@PathVariable long id, @PathVariable long transactionId, Model model, HttpServletResponse response) {
        return answer(id, model, response, () -> flowProposals.reject(id, transactionId));
    }

    @PostMapping("/accounts/{id}/flow-proposals/{transactionId}/undo")
    String undoFlowRejection(@PathVariable long id, @PathVariable long transactionId, Model model, HttpServletResponse response) {
        return answer(id, model, response, () -> flowProposals.undoRejection(id, transactionId));
    }

    private String answer(long id, Model model, HttpServletResponse response, Runnable action) {
        Account account = found(id);
        try {
            action.run();
            return "redirect:/accounts/" + id + "#account-investment";
        } catch (InvestmentException e) {
            String view = overviewPage(model, account);
            model.addAttribute("flowError", errorKey(e));
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return view;
        }
    }

    @GetMapping("/accounts/{id}/flows/{flowId}/edit")
    String editFlowForm(@PathVariable long id, @PathVariable long flowId, Model model) {
        InvestmentFlow flow = flow(id, flowId);
        return flowForm(model, found(id), flow, plainAmount(Money.ofCents(Math.abs(flow.amount().cents()))), flow.direction().code(),
                flow.date().toString());
    }

    @PostMapping("/accounts/{id}/flows/{flowId}")
    String correctFlow(@PathVariable long id, @PathVariable long flowId, @RequestParam(defaultValue = "") String amount,
            @RequestParam(defaultValue = "deposit") String direction, @RequestParam(defaultValue = "") String date, Model model,
            HttpServletResponse response) {
        Account account = found(id);
        InvestmentFlow flow = flow(id, flowId);
        try {
            investments.correctFlow(id, flowId, InvestmentFlow.Direction.parse(direction), InvestmentService.parseTyped(amount),
                    InvestmentService.parseDate(date));
            return "redirect:/accounts/" + id + "/balances#account-flows";
        } catch (InvestmentException | AmountFormatException e) {
            return refused(response, model, e, flowForm(model, account, flow, amount, direction, date), "flow-edit");
        }
    }

    @PostMapping("/accounts/{id}/flows/{flowId}/remove")
    String removeFlow(@PathVariable long id, @PathVariable long flowId, Model model, HttpServletResponse response) {
        Account account = found(id);
        InvestmentFlow flow = flow(id, flowId);
        try {
            investments.removeFlow(id, flowId);
            return "redirect:/accounts/" + id + "/balances#account-flows";
        } catch (InvestmentException e) {
            return refused(response, model, e, flowForm(model, account, flow, plainAmount(Money.ofCents(Math.abs(flow.amount().cents()))),
                    flow.direction().code(), flow.date().toString()));
        }
    }

    // ----- the terms of a debt account (issue #125)

    @PostMapping("/accounts/{id}/terms")
    String addTerms(@PathVariable long id, @RequestParam(defaultValue = "") String kind, @RequestParam(defaultValue = "") String from,
            @RequestParam(defaultValue = "") String rate, @RequestParam(defaultValue = "") String payment, Model model,
            HttpServletResponse response) {
        Account account = found(id);
        try {
            debts.addTerms(id, kind.isBlank() ? null : DebtKind.parse(kind), DebtService.parseDate(from), DebtService.parseRate(rate),
                    Money.parse(payment));
            return "redirect:/accounts/" + id + "/setup#terms";
        } catch (DebtException | AmountFormatException e) {
            String view = setupPage(model, account);
            model.addAttribute("termsKind", kind.isEmpty() ? "general" : kind);
            model.addAttribute("termsFrom", from.isEmpty() ? accounts.today().toString() : from);
            model.addAttribute("termsRate", rate);
            model.addAttribute("termsMonthly", payment);
            // The reason is shown by the terms form it belongs to, not above the balance form further up the page.
            model.addAttribute("termsError", errorKey(e));
            model.addAttribute("termsErrorField", FieldErrors.field("terms", errorKey(e)));
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return view;
        }
    }

    @PostMapping("/accounts/{id}/debt-kind")
    String setDebtKind(@PathVariable long id, @RequestParam(defaultValue = "") String kind, Model model, HttpServletResponse response) {
        Account account = found(id);
        try {
            debts.setKind(id, DebtKind.parse(kind));
            return "redirect:/accounts/" + id + "/setup#terms";
        } catch (DebtException e) {
            String view = setupPage(model, account);
            model.addAttribute("termsError", errorKey(e));
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return view;
        }
    }

    @GetMapping("/accounts/{id}/terms/{termsId}/edit")
    String editTermsForm(@PathVariable long id, @PathVariable long termsId, Model model) {
        DebtTerms terms = terms(id, termsId);
        return termsForm(model, found(id), terms, terms.appliesFrom().toString(), terms.rateText(), plainAmount(terms.payment()));
    }

    @PostMapping("/accounts/{id}/terms/{termsId}")
    String correctTerms(@PathVariable long id, @PathVariable long termsId, @RequestParam(defaultValue = "") String from,
            @RequestParam(defaultValue = "") String rate, @RequestParam(defaultValue = "") String payment, Model model,
            HttpServletResponse response) {
        Account account = found(id);
        DebtTerms terms = terms(id, termsId);
        try {
            debts.correctTerms(id, termsId, DebtService.parseDate(from), DebtService.parseRate(rate), Money.parse(payment));
            return "redirect:/accounts/" + id + "/setup#terms";
        } catch (DebtException | AmountFormatException e) {
            return refused(response, model, e, termsForm(model, account, terms, from, rate, payment), "terms-edit");
        }
    }

    @PostMapping("/accounts/{id}/terms/{termsId}/remove")
    String removeTerms(@PathVariable long id, @PathVariable long termsId, Model model, HttpServletResponse response) {
        Account account = found(id);
        DebtTerms terms = terms(id, termsId);
        try {
            debts.removeTerms(id, termsId);
            return "redirect:/accounts/" + id + "/setup#terms";
        } catch (DebtException e) {
            return refused(response, model, e, termsForm(model, account, terms, terms.appliesFrom().toString(), terms.rateText(),
                    plainAmount(terms.payment())));
        }
    }

    // ----- the lender and the payments linked to transactions (issue #287)

    @PostMapping("/accounts/{id}/lender")
    String setLender(@PathVariable long id, @RequestParam(defaultValue = "") String name, @RequestParam(defaultValue = "") String iban, Model model,
            HttpServletResponse response) {
        Account account = found(id);
        try {
            debts.setLender(id, name, iban);
            return "redirect:/accounts/" + id + "/setup#lender";
        } catch (DebtException e) {
            String view = setupPage(model, account);
            model.addAttribute("lenderName", name);
            model.addAttribute("lenderIban", iban);
            model.addAttribute("lenderError", errorKey(e));
            model.addAttribute("lenderErrorField", FieldErrors.field("lender", errorKey(e)));
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return view;
        }
    }

    @PostMapping("/accounts/{id}/debt-links")
    String linkPayment(@PathVariable long id, @RequestParam(name = "transaction", defaultValue = "0") long transaction, Model model, HttpServletResponse response) {
        return linkAction(id, model, response, () -> debts.link(id, transaction));
    }

    @PostMapping("/accounts/{id}/debt-links/{transactionId}/reject")
    String rejectPayment(@PathVariable long id, @PathVariable long transactionId, Model model, HttpServletResponse response) {
        return linkAction(id, model, response, () -> debts.reject(id, transactionId));
    }

    @PostMapping("/accounts/{id}/debt-links/{transactionId}/ask-again")
    String askAgain(@PathVariable long id, @PathVariable long transactionId, Model model, HttpServletResponse response) {
        return linkAction(id, model, response, () -> debts.askAgain(id, transactionId));
    }

    @PostMapping("/accounts/{id}/debt-links/{transactionId}/remove")
    String removePayment(@PathVariable long id, @PathVariable long transactionId, Model model, HttpServletResponse response) {
        return linkAction(id, model, response, () -> debts.unlink(id, transactionId));
    }

    /** One write on the links: done, then back to the debt; a row that does not exist is a 404, any other refusal a 400 next to the suggestions. */
    private String linkAction(long id, Model model, HttpServletResponse response, Runnable action) {
        Account account = found(id);
        try {
            action.run();
            return "redirect:/accounts/" + id + "#account-debt";
        } catch (DebtException e) {
            if (e.reason() == DebtException.Reason.NOT_FOUND) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            String view = overviewPage(model, account);
            model.addAttribute("linkError", errorKey(e));
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return view;
        }
    }

    // ----- pages

    /** The rows the refusal of a scope change lists; the rest is a count. */
    private static final int SCOPE_BLOCK_ROWS = 20;

    private String accountForm(Model model, Account account, String name, String scope, String kind, String iban, String source) {
        model.addAttribute("account", account);
        model.addAttribute("name", name);
        model.addAttribute("scope", scope);
        model.addAttribute("kind", kind);
        model.addAttribute("iban", iban);
        model.addAttribute("source", source);
        model.addAttribute("sources", SOURCE_CODES);
        model.addAttribute("scopes", SCOPE_CODES);
        model.addAttribute("kinds", KIND_CODES);
        return "account-form";
    }

    // ----- the four pages of one account (issue #755): overview, Transactions, Balances over time, Settings of this account

    /** What every page of an account needs: the account, what it is called and which kind of balance it takes. */
    private void header(Model model, Account account) {
        model.addAttribute("account", account);
        model.addAttribute("scopeKey", AccountViews.scopeKey(account.scope()));
        model.addAttribute("kindKey", AccountViews.kindKey(account.kind()));
        model.addAttribute("sourceKey", "source." + account.source().code());
        model.addAttribute("debt", account.kind() == Kind.DEBT);
        // Balances are typed in for an account that no bank feeds: a manual one or a CSV one.
        model.addAttribute("manual", account.source() != Source.BANK && account.source() != Source.BOOKKEEPING);
        model.addAttribute("bookkeeping", account.source() == Source.BOOKKEEPING);
        model.addAttribute("csv", account.source() == Source.CSV);
        model.addAttribute("today", accounts.today().toString());
    }

    private void delivery(Model model, Account account, LocalDate today) {
        model.addAttribute("delivery", transactions.lastDelivered(account.id())
                .map(at -> AccountViews.delivery(at, transactions.zone(), today))
                .orElse(null));
    }

    /** The balance with its age: the newest balance is the current figure; the older ones are history and are never marked. */
    private void balanceFigure(Model model, Account account, List<BalanceEntry> entries, LocalDate today) {
        // The key figure: the newest balance, by the same rule as the row of the list (the bank's own type and age included).
        model.addAttribute("latest", entries.isEmpty() ? null
                : AccountViews.balance(entries.getFirst(), today, accounts.latestBankBalance(account.id()).orElse(null), transactions.zone()));
        model.addAttribute("stale", staleView(account, entries));
    }

    private AccountViews.StaleView staleView(Account account, List<BalanceEntry> entries) {
        return account.archived() ? null
                : AccountViews.stale(freshness.standing(account, entries.isEmpty() ? null : entries.getFirst()).orElse(null));
    }

    /** The first page: the balance and its age, the newest transactions and the cards of the account's kind. */
    private String overviewPage(Model model, Account account) {
        LocalDate today = accounts.today();
        header(model, account);
        var entries = accounts.history(account.id());
        balanceFigure(model, account, entries, today);
        TransactionPage found = transactions.forAccount(account.id(), TransactionSort.DEFAULT, 0);
        List<Long> newestIds = found.items().stream().limit(TransactionViews.NEWEST_ROWS).map(Transaction::id).toList();
        var newest = TransactionViews.accountNewest(found, categories.assignments(newestIds), transfers.transfers(newestIds), today);
        model.addAttribute("transactions", newest.view());
        model.addAttribute("allTransactions", newest.hasMore());
        delivery(model, account, today);
        if (account.kind() == Kind.INVESTMENT && account.source() != Source.BOOKKEEPING) {
            model.addAttribute("investment", InvestmentViews.of(investments.flows(account.id()), entries.isEmpty() ? null : entries.getFirst()));
            model.addAttribute("flowAllowed", !account.archived());
            model.addAttribute("flowProposals", InvestmentViews.proposals(flowProposals.proposals(account.id())));
        }
        if (account.kind() == Kind.DEBT && account.source() != Source.BOOKKEEPING) {
            debtFigures(model, account, today);
        }
        // The goals of a savings or investment account (issue #126): their progress is this balance, so it carries the same age and stale mark.
        if ((account.kind() == Kind.SAVINGS || account.kind() == Kind.INVESTMENT) && account.source() != Source.BOOKKEEPING) {
            model.addAttribute("goals", GoalViews.block(savingsGoals.ofAccount(account), staleView(account, entries), accounts.zone()));
        }
        model.addAttribute("bank", account.source() != Source.BANK ? null : bank.consentOfAccount(account.id())
                .map(consent -> BankViews.account(consent, accounts.latestBankBalance(account.id()).orElse(null),
                        bank.lastRun(account.id()).orElse(null), transactions.zone(), accounts.today()))
                .orElse(null));
        return "account";
    }

    /** What the debt card shows and what the lender and terms forms need: the same figures on the overview and on the settings page. */
    private void debtFigures(Model model, Account account, LocalDate today) {
        var days = accounts.dailyHistory(account.id());
        model.addAttribute("debtTerms", DebtViews.of(debts.kind(account.id()).orElse(null), debts.terms(account.id()), days, today,
                debts.lender(account.id()).orElse(null), debts.proposals(account.id()), debts.links(account.id()), debts.dismissed(account.id())));
        // The monthly payment as a fixed cost (issue #288): the link when there is one, else an offer when the terms have a payment in force.
        var fixedCost = debts.fixedCost(account.id());
        var inForce = debts.paymentInForce(account.id());
        model.addAttribute("debtFixedCost", fixedCost.map(f -> new DebtViews.FixedCostLink(f.fixedCostId(), f.name(), f.amount().format(),
                inForce.isPresent() && !inForce.get().equals(f.amount()) ? inForce.get().format() : null)).orElse(null));
        model.addAttribute("debtFixedCostOffer", fixedCost.isEmpty() && inForce.isPresent() && !account.archived() && debts.kind(account.id()).isPresent());
        model.addAttribute("termsAllowed", !account.archived());
        model.addAttribute("hasDebtKind", debts.kind(account.id()).isPresent());
    }

    /** The balances over time: add one, the chart, the history, and the deposits and withdrawals of an investment account. */
    private String balancesPage(Model model, Account account, String amount, String date) {
        LocalDate today = accounts.today();
        header(model, account);
        var entries = accounts.history(account.id());
        var historyRows = entries.stream()
                .map(e -> new AccountViews.EntryRow(e.id(), AccountViews.balance(e, today)))
                .toList();
        // A linked bank account keeps a balance per day for good: the newest ones are listed, the rest sit in a fold (issue #267).
        model.addAttribute("history", AccountViews.recentBalances(historyRows));
        model.addAttribute("olderHistory", AccountViews.olderBalances(historyRows));
        var days = accounts.dailyHistory(account.id()).stream()
                .map(e -> new BalanceSeries.DayValue(e.date(), e.amount().cents()))
                .toList();
        model.addAttribute("chartNotEnough", days.size() < 2);
        var putIn = account.kind() == Kind.INVESTMENT
                ? PutInSeries.of(investments.flows(account.id()).stream()
                        .map(f -> new InvestmentResult.Flow(f.date(), f.amount().cents())).toList(), today).stream().toList()
                : List.<BalanceSeries.Segment>of();
        model.addAttribute("chart", days.size() < 2 ? null
                : LineChart.of(BalanceSeries.of(days, today, freshness.limitDays(account)), putIn, account.kind() == Kind.DEBT).orElse(null));
        if (account.kind() == Kind.INVESTMENT) {
            model.addAttribute("investment", InvestmentViews.of(investments.flows(account.id()), entries.isEmpty() ? null : entries.getFirst()));
            model.addAttribute("flowAllowed", !account.archived());
            model.addAttribute("flowRejections", InvestmentViews.rejected(flowProposals.rejections(account.id())));
        }
        model.addAttribute("amount", amount);
        model.addAttribute("date", date.isEmpty() ? today.toString() : date);
        model.addAttribute("directions", DIRECTION_CODES);
        model.addAttribute("flowAmount", "");
        model.addAttribute("flowDirection", "deposit");
        model.addAttribute("flowDate", today.toString());
        return "account-balances";
    }

    /** Settings of this account: edit, archive and restore (rename for a bookkeeping account), and a debt's lender, terms and kind. */
    private String setupPage(Model model, Account account) {
        LocalDate today = accounts.today();
        header(model, account);
        if (account.kind() == Kind.DEBT && account.source() != Source.BOOKKEEPING) {
            debtFigures(model, account, today);
        }
        model.addAttribute("debtKinds", DEBT_KIND_CODES);
        model.addAttribute("termsKind", "general");
        model.addAttribute("termsFrom", today.toString());
        model.addAttribute("termsRate", "");
        model.addAttribute("termsMonthly", "");
        return "account-setup";
    }

    private String balanceForm(Model model, Account account, BalanceEntry entry, String amount, String date) {
        model.addAttribute("account", account);
        model.addAttribute("entry", entry);
        model.addAttribute("amount", amount);
        model.addAttribute("date", date);
        model.addAttribute("today", accounts.today().toString());
        model.addAttribute("debt", account.kind() == Kind.DEBT);
        return "balance-form";
    }

    private String flowForm(Model model, Account account, InvestmentFlow flow, String amount, String direction, String date) {
        model.addAttribute("account", account);
        model.addAttribute("flow", flow);
        model.addAttribute("directions", DIRECTION_CODES);
        model.addAttribute("amount", amount);
        model.addAttribute("direction", direction);
        model.addAttribute("date", date);
        model.addAttribute("today", accounts.today().toString());
        return "investment-flow-form";
    }

    private String termsForm(Model model, Account account, DebtTerms terms, String from, String rate, String payment) {
        model.addAttribute("account", account);
        model.addAttribute("terms", terms);
        model.addAttribute("from", from);
        model.addAttribute("rate", rate);
        model.addAttribute("monthly", payment);
        return "debt-terms-form";
    }

    // ----- helpers

    /** Marks the response as refused (400) and names the reason as a message key; returns the view given. */
    private String refused(HttpServletResponse response, Model model, RuntimeException e, String view) {
        model.addAttribute("error", errorKey(e));
        response.setStatus(HttpStatus.BAD_REQUEST.value());
        return view;
    }

    /** The same, and the field of {@code form} the reason belongs to (issue #651), so the page marks it and the box on top links to it. */
    private String refused(HttpServletResponse response, Model model, RuntimeException e, String view, String form) {
        model.addAttribute("errorField", FieldErrors.field(form, errorKey(e)));
        return refused(response, model, e, view);
    }

    static String errorKey(RuntimeException e) {
        if (e instanceof AccountException account) {
            return "error.account." + account.reason().name().toLowerCase(Locale.ROOT);
        }
        if (e instanceof AmountFormatException amount) {
            return "error.amount." + amount.reason().name().toLowerCase(Locale.ROOT);
        }
        if (e instanceof InvestmentException investment) {
            return "error.investment." + investment.reason().name().toLowerCase(Locale.ROOT);
        }
        if (e instanceof DebtException debt) {
            return "error.debt." + debt.reason().name().toLowerCase(Locale.ROOT);
        }
        throw e;
    }

    private DebtTerms terms(long id, long termsId) {
        try {
            return debts.getTerms(id, termsId);
        } catch (DebtException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    private InvestmentFlow flow(long id, long flowId) {
        try {
            return investments.getFlow(id, flowId);
        } catch (InvestmentException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    private Account found(long id) {
        return accounts.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private BalanceEntry entry(long id, long entryId) {
        try {
            return accounts.getEntry(id, entryId);
        } catch (AccountException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    private static LocalDate parseDate(String date) {
        if (date.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(date.strip());
        } catch (DateTimeParseException e) {
            throw new AccountException(AccountException.Reason.DATE_INVALID);
        }
    }

    /** The amount as the owner can type it back: {@code 1234.56}, no grouping, no sign confusion. */
    static String plainAmount(Money money) {
        long absolute = Math.abs(money.cents());
        return (money.isNegative() ? "-" : "") + absolute / 100 + "." + (absolute % 100 < 10 ? "0" : "") + absolute % 100;
    }
}
