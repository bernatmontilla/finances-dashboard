package finances.web;

import finances.accounts.Account;
import finances.accounts.AccountException;
import finances.accounts.AccountService;
import finances.accounts.AccountSummary;
import finances.accounts.DebtException;
import finances.accounts.DebtService;
import finances.accounts.FixedCost;
import finances.accounts.FixedCostException;
import finances.accounts.FixedCostProposal;
import finances.accounts.FixedCostProposalCharge;
import finances.accounts.FixedCostProposalService;
import finances.accounts.FixedCostService;
import finances.accounts.Scope;
import finances.categories.Category;
import finances.categories.CategoryService;
import finances.money.AmountFormatException;
import finances.money.Money;
import finances.money.Rhythm;
import finances.sync.BusinessFixedCostsService;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
 * The fixed costs pages (issue #21). Rules live in {@code FixedCostService} and {@code finances.money.ChargeSchedule}; this class
 * reads the forms, calls them and shows what they refuse as message keys. A refused form is shown again, filled in, with status 400.
 * Nothing here adds or compares amounts.
 */
@Controller
class FixedCostsController {

    private static final List<String> SCOPE_CODES = List.of("private", "business");

    private final FixedCostService fixedCosts;
    private final AccountService accounts;
    private final FixedCostProposalService proposals;
    private final CategoryService categories;
    private final BusinessFixedCostsService businessFixedCosts;
    private final Clock clock;
    private final DebtService debts;
    private final FixedCostGroups groupBuilder;
    private final ToDoTabs toDoTabs;

    FixedCostsController(FixedCostService fixedCosts, FixedCostProposalService proposals, AccountService accounts,
            CategoryService categories, BusinessFixedCostsService businessFixedCosts, Clock clock, DebtService debts,
            FixedCostGroups groupBuilder, ToDoTabs toDoTabs) {
        this.toDoTabs = toDoTabs;
        this.groupBuilder = groupBuilder;
        this.debts = debts;
        this.businessFixedCosts = businessFixedCosts;
        this.clock = clock;
        this.categories = categories;
        this.fixedCosts = fixedCosts;
        this.proposals = proposals;
        this.accounts = accounts;
    }

    // ----- the list

    @GetMapping("/fixed-costs")
    String list(@RequestParam(defaultValue = "") String sort, @RequestParam(defaultValue = "") String order,
            @RequestParam(required = false) Integer categorised, Model model) {
        model.addAttribute("categorised", categorised);
        return listPage(model, FixedCostSort.parse(sort, order));
    }

    private String listPage(Model model) {
        return listPage(model, FixedCostSort.NONE);
    }

    private String listPage(Model model, FixedCostSort sort) {
        model.addAttribute("fixedSort", FixedCostViews.sortView("/fixed-costs", sort));
        List<FixedCostViews.Group> groups = groupBuilder.groups(sort);
        // The costs the bookkeeping tool reports (issue #175) sit under the business group, even when the owner entered none of their own.
        BusinessFixedCostsViews.Block fromTool = BusinessFixedCostsViews.block(businessFixedCosts, clock);
        BusinessFixedCostsViews.SourceChange businessSourceChange = BusinessFixedCostsViews.sourceChange(businessFixedCosts, clock.getZone());
        // A set-apart list of an earlier source shows no costs, but its notice needs the business group to sit in (issue #626).
        if ((fromTool != null || businessSourceChange != null) && groups.stream().noneMatch(group -> group.slug().equals(Scope.BUSINESS.code()))) {
            groups.add(groupBuilder.emptyGroup(Scope.BUSINESS));
        }
        model.addAttribute("fromTool", fromTool);
        model.addAttribute("businessSourceChange", businessSourceChange);
        model.addAttribute("groups", groups);
        model.addAttribute("decisions", FixedCostViews.decisions(groups));
        model.addAttribute("monthName", DateText.monthName(YearMonth.from(accounts.today())));
        model.addAttribute("categoryProposalCount", fixedCosts.categoryProposals().size());
        model.addAttribute("proposalCount", proposals.proposals().size());
        model.addAttribute("hiddenProposals", !proposals.rejections().isEmpty() || !proposals.exclusions().isEmpty());
        return "fixed-costs";
    }

    // ----- one fixed cost's own page (issue #727)

    /** The facts of one fixed cost, this month, the past months and every action it has; an ended one has a page too, it is resumed there. */
    @GetMapping("/fixed-costs/{id}")
    String costPage(@PathVariable long id, Model model) {
        return costPageOf(found(id), model);
    }

    private String costPageOf(FixedCost cost, Model model) {
        FixedCostViews.Group group = groupBuilder.groupOf(cost.scope(), FixedCostSort.NONE);
        FixedCostViews.Row row = java.util.stream.Stream.of(group.running(), group.paused(), group.ended()).flatMap(List::stream)
                .filter(candidate -> candidate.id() == cost.id()).findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        model.addAttribute("row", row);
        // Last month's charge that can still arrive: it has its own buttons, because those of the page are about this month.
        model.addAttribute("lastMonth", group.carried().stream().filter(candidate -> candidate.id() == cost.id()).findFirst().orElse(null));
        model.addAttribute("fromPage", FROM_PAGE);
        model.addAttribute("scopeKey", group.labelKey());
        model.addAttribute("basis", group.basis());
        model.addAttribute("monthName", DateText.monthName(YearMonth.from(accounts.today())));
        return "fixed-cost";
    }

    // ----- the proposals page (issue #727; the rules are those of issue #71)

    @GetMapping("/fixed-costs/proposals")
    String proposalsPage(Model model) {
        return proposalsPageOf(model);
    }

    private String proposalsPageOf(Model model) {
        Map<Long, List<FixedCostProposalCharge>> charges = proposals.charges();
        Map<Long, Long> proposedAccounts = proposals.proposedAccounts();
        model.addAttribute("proposals", proposals.proposals().stream()
                .map(p -> FixedCostViews.proposalRow(p, charges.getOrDefault(p.id(), List.of()),
                        proposedAccounts.containsKey(p.id()) ? accountName(proposedAccounts.get(p.id())) : null, accounts.today())).toList());
        model.addAttribute("rejections", proposals.rejections().stream().map(FixedCostViews::rejectionRow).toList());
        model.addAttribute("exclusions", proposals.exclusions().stream().map(e -> FixedCostViews.excludedRow(e, accounts.today())).toList());
        return "fixed-cost-proposals";
    }

    // ----- one fixed cost: add, edit

    /**
     * The empty form, or with {@code proposal} the form filled in from an open proposal (issue #71), or with {@code debt} the form filled in with
     * the monthly payment of a debt (issue #288); posting it is the ordinary create.
     */
    @GetMapping("/fixed-costs/new")
    String newForm(@RequestParam(required = false) Long proposal, @RequestParam(required = false) Long debt,
            @RequestParam(defaultValue = "") String from, Model model, HttpServletResponse response) {
        if (debt != null) {
            try {
                DebtService.FixedCostOffer offer = debts.fixedCostOffer(debt);
                // The first charge is a guess the owner corrects: the first of next month. Nothing is stored before the form is posted.
                String view = form(model, null, offer.account().name(), offer.account().scope().code(), AccountsController.plainAmount(offer.payment()),
                        Rhythm.MONTHLY.code(), accounts.today().withDayOfMonth(1).plusMonths(1).toString(),
                        offer.counterpartyName() == null ? "" : offer.counterpartyName(), offer.counterpartyIban() == null ? "" : offer.counterpartyIban(), "",
                        "");
                model.addAttribute("debt", debt);
                return view;
            } catch (DebtException e) {
                return refused(response, model, e, form(model, null, "", "private", "", Rhythm.MONTHLY.code(), "", "", "", "", ""));
            }
        }
        if (proposal != null) {
            keepFromTodo(from, model);
            Optional<FixedCostProposal> open = proposals.open(proposal);
            if (open.isPresent()) {
                FixedCostProposal p = open.get();
                // Issue #194: the category of the proposal's newest charge is offered, never stored before the owner saves.
                Optional<Long> offered = proposals.charges().getOrDefault(p.id(), List.of()).stream().findFirst()
                        .flatMap(charge -> fixedCosts.offeredCategoryOf(charge.transactionId(), p.scope()));
                String view = form(model, null, p.name(), p.scope().code(), AccountsController.plainAmount(p.amount()), p.rhythm().code(),
                        p.firstDue().toString(), p.counterpartyName() == null ? "" : p.counterpartyName(),
                        p.counterpartyIban() == null ? "" : p.counterpartyIban(),
                        proposals.proposedAccount(proposal).map(Object::toString).orElse(""), offered.map(Object::toString).orElse(""));
                model.addAttribute("categoryOffered", offered.isPresent());
                return view;
            }
            return refused(response, model, new FixedCostException(FixedCostException.Reason.PROPOSAL_NOT_OPEN),
                    form(model, null, "", "private", "", Rhythm.MONTHLY.code(), "", "", "", "", ""));
        }
        return form(model, null, "", "private", "", Rhythm.MONTHLY.code(), "", "", "", "", "");
    }

    @PostMapping("/fixed-costs")
    String create(@RequestParam(defaultValue = "") String name, @RequestParam(defaultValue = "") String scope,
            @RequestParam(defaultValue = "") String amount, @RequestParam(defaultValue = "") String rhythm,
            @RequestParam(defaultValue = "") String firstDue, @RequestParam(defaultValue = "") String counterparty,
            @RequestParam(defaultValue = "") String iban, @RequestParam(defaultValue = "") String account,
            @RequestParam(defaultValue = "") String category, @RequestParam(defaultValue = "") String transfer,
            @RequestParam(defaultValue = "") String debt, @RequestParam(defaultValue = "") String from, Model model,
            HttpServletResponse response) {
        boolean byHand = TRANSFER_YES.equals(transfer);
        try {
            Long debtId = debt.isBlank() ? null : parseId(debt);
            if (debtId != null) {
                debts.fixedCostOffer(debtId); // the debt must still be one in use with a payment, before anything is stored (issue #288)
            }
            Scope parsedScope = Scope.parse(scope);
            Money parsedAmount = Money.parse(amount);
            Rhythm parsedRhythm = parseRhythm(rhythm);
            LocalDate parsedFirstDue = parseDate(firstDue);
            Long parsedAccount = parseAccount(account);
            Long parsedCategory = parseCategory(category);
            if (debtId == null) {
                fixedCosts.create(name, parsedScope, parsedAmount, parsedRhythm, parsedFirstDue, counterparty, iban, parsedAccount, parsedCategory,
                        byHand);
            } else {
                // One transaction in the service: a link that fails leaves no fixed cost without it (issue #597).
                debts.createFixedCostAndLink(debtId, () -> fixedCosts.create(name, parsedScope, parsedAmount, parsedRhythm, parsedFirstDue, counterparty,
                        iban, parsedAccount, parsedCategory, byHand));
            }
            return FROM_TODO.equals(from) && debtId == null ? "redirect:/review/fixed-costs" : "redirect:/fixed-costs";
        } catch (FixedCostException | AccountException | AmountFormatException | DebtException e) {
            if (debt.isBlank()) {
                keepFromTodo(from, model);
            }
            String view = form(model, null, name, scope, amount, rhythm, firstDue, counterparty, iban, account, category);
            model.addAttribute("transfer", byHand);
            model.addAttribute("debt", debt.isBlank() ? null : debt);
            return refused(response, model, e, view, "fixed-cost");
        }
    }

    @GetMapping("/fixed-costs/{id}/edit")
    String editForm(@PathVariable long id, Model model) {
        FixedCost cost = editable(id);
        // Issue #194: one that has no category is offered the category of its newest matched payment; the owner's own choice wins.
        Optional<Long> offered = cost.categoryId() == null ? fixedCosts.offeredCategory(id) : Optional.empty();
        Long selected = cost.categoryId() != null ? cost.categoryId() : offered.orElse(null);
        String view = form(model, cost, cost.name(), cost.scope().code(), AccountsController.plainAmount(cost.amount()), cost.rhythm().code(),
                cost.firstDue().toString(), cost.counterpartyName() == null ? "" : cost.counterpartyName(),
                cost.counterpartyIban() == null ? "" : cost.counterpartyIban(), cost.accountId() == null ? "" : cost.accountId().toString(),
                selected == null ? "" : selected.toString());
        model.addAttribute("categoryOffered", offered.isPresent());
        model.addAttribute("transfer", cost.transferByHand());
        return view;
    }

    @PostMapping("/fixed-costs/{id}")
    String update(@PathVariable long id, @RequestParam(defaultValue = "") String name, @RequestParam(defaultValue = "") String scope,
            @RequestParam(defaultValue = "") String amount, @RequestParam(defaultValue = "") String rhythm,
            @RequestParam(defaultValue = "") String firstDue, @RequestParam(defaultValue = "") String counterparty,
            @RequestParam(defaultValue = "") String iban, @RequestParam(defaultValue = "") String account,
            @RequestParam(defaultValue = "") String category, @RequestParam(defaultValue = "") String transfer, Model model,
            HttpServletResponse response) {
        FixedCost cost = editable(id);
        boolean byHand = TRANSFER_YES.equals(transfer);
        try {
            fixedCosts.update(id, name, Scope.parse(scope), Money.parse(amount), parseRhythm(rhythm), parseDate(firstDue), counterparty,
                    iban, parseAccount(account), parseCategory(category), byHand);
            return "redirect:/fixed-costs/" + id;
        } catch (FixedCostException | AccountException | AmountFormatException e) {
            String view = form(model, cost, name, scope, amount, rhythm, firstDue, counterparty, iban, account, category);
            model.addAttribute("transfer", byHand);
            return refused(response, model, e, view, "fixed-cost");
        }
    }

    // ----- pause, resume, end, remove, tick

    @PostMapping("/fixed-costs/{id}/pause")
    String pause(@PathVariable long id, @RequestParam(defaultValue = "") String from, Model model, HttpServletResponse response) {
        return act(id, from, model, response, () -> fixedCosts.pause(id));
    }

    @PostMapping("/fixed-costs/{id}/resume")
    String resume(@PathVariable long id, @RequestParam(defaultValue = "") String from, Model model, HttpServletResponse response) {
        return act(id, from, model, response, () -> fixedCosts.resume(id));
    }

    /** Ends a fixed cost on the date given, or today when it is blank. */
    @PostMapping("/fixed-costs/{id}/end")
    String end(@PathVariable long id, @RequestParam(defaultValue = "") String endedOn, @RequestParam(defaultValue = "") String from, Model model,
            HttpServletResponse response) {
        return act(id, from, model, response, () -> fixedCosts.end(id, parseEndDate(endedOn)));
    }

    @PostMapping("/fixed-costs/{id}/remove")
    String remove(@PathVariable long id, @RequestParam(defaultValue = "") String from, Model model, HttpServletResponse response) {
        return act(id, from, model, response, () -> fixedCosts.remove(id));
    }

    @PostMapping("/fixed-costs/{id}/tick")
    String tick(@PathVariable long id, @RequestParam(defaultValue = "") String from, Model model, HttpServletResponse response) {
        return act(id, from, model, response, () -> fixedCosts.tick(id));
    }

    @PostMapping("/fixed-costs/{id}/untick")
    String untick(@PathVariable long id, @RequestParam(defaultValue = "") String from, Model model, HttpServletResponse response) {
        return act(id, from, model, response, () -> fixedCosts.untick(id));
    }

    /** Next month's charge was paid already (issue #67). */
    @PostMapping("/fixed-costs/{id}/tick-next")
    String tickNext(@PathVariable long id, @RequestParam(defaultValue = "") String from, Model model, HttpServletResponse response) {
        return act(id, from, model, response, () -> fixedCosts.tickNext(id));
    }

    @PostMapping("/fixed-costs/{id}/untick-next")
    String untickNext(@PathVariable long id, @RequestParam(defaultValue = "") String from, Model model, HttpServletResponse response) {
        return act(id, from, model, response, () -> fixedCosts.untickNext(id));
    }

    // ----- a category for every uncategorised fixed cost in bulk (issue #387)

    /** The categories proposed for the fixed costs that have none; the owner confirms them on this page, and only then are they stored. */
    @GetMapping("/fixed-costs/categories")
    String categoriesPage(Model model) {
        List<FixedCostViews.CategoryProposalRow> rows = categoryProposalRows();
        if (rows.isEmpty()) {
            return "redirect:/fixed-costs";
        }
        model.addAttribute("rows", rows);
        return "fixed-cost-categories";
    }

    /** Stores what was shown ({@code pick=<fixedCost>:<category>}); refused as a whole when a proposal changed since. */
    @PostMapping("/fixed-costs/categories")
    String acceptCategories(@RequestParam(name = "pick", required = false) List<String> pick, Model model, HttpServletResponse response) {
        java.util.Map<Long, Long> picks = new java.util.LinkedHashMap<>();
        try {
            if (pick != null) {
                for (String text : pick) {
                    String[] parts = text.split(":", -1);
                    try {
                        picks.put(Long.parseLong(parts[0].strip()), Long.parseLong(parts[1].strip()));
                    } catch (NumberFormatException | ArrayIndexOutOfBoundsException e) {
                        throw new FixedCostException(FixedCostException.Reason.CATEGORY_NOT_OFFERED);
                    }
                }
            }
            int stored = fixedCosts.acceptCategoryProposals(picks);
            return "redirect:/fixed-costs?categorised=" + stored + "#categorised";
        } catch (FixedCostException e) {
            List<FixedCostViews.CategoryProposalRow> rows = categoryProposalRows();
            if (rows.isEmpty()) {
                return refused(response, model, e, listPage(model));
            }
            model.addAttribute("rows", rows);
            return refused(response, model, e, "fixed-cost-categories");
        }
    }

    private List<FixedCostViews.CategoryProposalRow> categoryProposalRows() {
        return fixedCosts.categoryProposals().stream()
                .map(proposal -> FixedCostViews.categoryProposalRow(proposal, categoryName(proposal.categoryId()))).toList();
    }

    // ----- choosing the payment by hand (issue #68)

    @GetMapping("/fixed-costs/{id}/match")
    String paymentPage(@PathVariable long id, Model model, HttpServletResponse response) {
        FixedCost cost = found(id);
        try {
            return paymentForm(model, cost);
        } catch (FixedCostException e) {
            return refused(response, model, e, costPageOf(cost, model));
        }
    }

    @PostMapping("/fixed-costs/{id}/match")
    String choosePayment(@PathVariable long id, @RequestParam(defaultValue = "") String transaction, Model model,
            HttpServletResponse response) {
        FixedCost cost = found(id);
        try {
            fixedCosts.choosePayment(id, parseTransaction(transaction));
            return "redirect:/fixed-costs/" + id;
        } catch (FixedCostException e) {
            try {
                return refused(response, model, e, paymentForm(model, cost));
            } catch (FixedCostException unavailable) {
                return refused(response, model, e, costPageOf(cost, model));
            }
        }
    }

    private String paymentForm(Model model, FixedCost cost) {
        var choices = fixedCosts.paymentChoices(cost.id());
        model.addAttribute("cost", cost.name());
        model.addAttribute("amount", cost.amount().format());
        model.addAttribute("expected", cost.schedule().chargeIn(YearMonth.from(accounts.today())).map(DateText::longDate).orElse(""));
        model.addAttribute("id", cost.id());
        model.addAttribute("choices", ChoiceFold.split(choices.stream().map(c -> FixedCostViews.paymentRow(c, accounts.today())).toList(),
                c -> c.likely() || c.current()));
        return "fixed-cost-match";
    }

    // ----- the flags and the owner's answers (issue #22)

    /** The owner says the charge of a month flagged as missing was paid. */
    @PostMapping("/fixed-costs/{id}/mark-paid")
    String markPaid(@PathVariable long id, @RequestParam(defaultValue = "") String month, @RequestParam(defaultValue = "") String from,
            Model model, HttpServletResponse response) {
        return act(id, from, model, response, () -> fixedCosts.markPaid(id, parseMonth(month)));
    }

    @PostMapping("/fixed-costs/{id}/skip")
    String skip(@PathVariable long id, @RequestParam(defaultValue = "") String month, @RequestParam(defaultValue = "") String from,
            Model model, HttpServletResponse response) {
        return act(id, from, model, response, () -> fixedCosts.skip(id, parseMonth(month)));
    }

    @PostMapping("/fixed-costs/{id}/unskip")
    String unskip(@PathVariable long id, @RequestParam(defaultValue = "") String month, @RequestParam(defaultValue = "") String from,
            Model model, HttpServletResponse response) {
        return act(id, from, model, response, () -> fixedCosts.unskip(id, parseMonth(month)));
    }

    @PostMapping("/fixed-costs/{id}/take-over-amount")
    String takeOverAmount(@PathVariable long id, @RequestParam(defaultValue = "") String transaction, @RequestParam(defaultValue = "") String from,
            Model model, HttpServletResponse response) {
        return act(id, from, model, response, () -> fixedCosts.takeOverAmount(id, parseTransaction(transaction)));
    }

    @PostMapping("/fixed-costs/{id}/keep-amount")
    String keepAmount(@PathVariable long id, @RequestParam(defaultValue = "") String transaction, @RequestParam(defaultValue = "") String from,
            Model model, HttpServletResponse response) {
        return act(id, from, model, response, () -> fixedCosts.keepAmount(id, parseTransaction(transaction)));
    }

    // ----- proposals (issue #71)

    /** "Not a fixed cost": the proposal is hidden until the owner undoes it, or its amount changes beyond the matching tolerance. */
    @PostMapping("/fixed-costs/proposals/{id}/reject")
    String rejectProposal(@PathVariable long id, @RequestParam(defaultValue = "") String from, Model model, HttpServletResponse response) {
        try {
            proposals.reject(id);
            return FROM_TODO.equals(from) ? "redirect:/review/fixed-costs" : "redirect:/fixed-costs/proposals";
        } catch (FixedCostException e) {
            if (FROM_TODO.equals(from)) {
                return refusedOnTab(response, model, e);
            }
            return refused(response, model, e, proposalsPageOf(model));
        }
    }

    /** "This charge is not part of it": the charge is left out of every proposal and the proposals are worked out again (issue #133). */
    @PostMapping("/fixed-costs/proposals/{id}/charges/{transaction}/exclude")
    String excludeCharge(@PathVariable long id, @PathVariable long transaction, Model model, HttpServletResponse response) {
        try {
            proposals.exclude(id, transaction);
            return "redirect:/fixed-costs/proposals";
        } catch (FixedCostException e) {
            return refused(response, model, e, proposalsPageOf(model));
        }
    }

    @PostMapping("/fixed-costs/exclusions/{transaction}/undo")
    String includeCharge(@PathVariable long transaction, Model model, HttpServletResponse response) {
        try {
            proposals.includeAgain(transaction);
            return "redirect:/fixed-costs/proposals";
        } catch (FixedCostException e) {
            return refused(response, model, e, proposalsPageOf(model));
        }
    }

    @PostMapping("/fixed-costs/rejections/{id}/undo")
    String undoRejection(@PathVariable long id, Model model, HttpServletResponse response) {
        try {
            proposals.undoRejection(id);
            return "redirect:/fixed-costs/proposals";
        } catch (FixedCostException e) {
            return refused(response, model, e, proposalsPageOf(model));
        }
    }

    // ----- pages and helpers

    /**
     * Runs one answer about a fixed cost. A form on the cost's own page posts {@code from=page} (issue #727): then the answer comes back to that
     * page, and a refusal is shown on it. A card of the To do tab posts {@code from=todo} (issue #743): the answer comes back to the tab, and so does a
     * refusal (issue #760); every other form behaves as before.
     */
    private String act(long id, String from, Model model, HttpServletResponse response, Runnable change) {
        FixedCost cost = found(id);
        boolean onPage = FROM_PAGE.equals(from);
        try {
            change.run();
            if (FROM_TODO.equals(from)) {
                return "redirect:/review/fixed-costs";
            }
            return onPage ? "redirect:/fixed-costs/" + id : "redirect:/fixed-costs";
        } catch (FixedCostException e) {
            if (FROM_TODO.equals(from)) {
                return refusedOnTab(response, model, e);
            }
            return refused(response, model, e, onPage ? costPageOf(cost, model) : listPage(model));
        }
    }

    /** The value of the hidden field that says a form is on the page of one fixed cost. */
    private static final String FROM_PAGE = "page";

    /** The value of the hidden field that says a form is a card of the To do tab (issue #743): the answer comes back to that tab; a refusal is shown here. */
    private static final String FROM_TODO = "todo";

    /** The add form keeps {@code from=todo} (issue #758) through a refusal, so its Cancel and its next try still lead back to the tab. A debt form never has it. */
    private static void keepFromTodo(String from, Model model) {
        if (FROM_TODO.equals(from)) {
            model.addAttribute("from", FROM_TODO);
        }
    }

    /** The value of the box "this is a transfer to one of my own accounts" (issue #482). */
    private static final String TRANSFER_YES = "yes";

    private String form(Model model, FixedCost cost, String name, String scope, String amount, String rhythm, String firstDue,
            String counterparty, String iban, String account, String category) {
        model.addAttribute("cost", cost);
        model.addAttribute("name", name);
        model.addAttribute("scope", scope);
        model.addAttribute("amount", amount);
        model.addAttribute("rhythm", rhythm);
        model.addAttribute("firstDue", firstDue);
        model.addAttribute("counterparty", counterparty);
        model.addAttribute("iban", iban);
        model.addAttribute("account", account);
        model.addAttribute("scopes", SCOPE_CODES);
        model.addAttribute("rhythms", java.util.Arrays.stream(Rhythm.values()).map(Rhythm::code).toList());
        model.addAttribute("accountOptions", accountOptions(account));
        model.addAttribute("category", category);
        model.addAttribute("categoryOptions", categoryOptions(category));
        model.addAttribute("categoryOffered", false);
        model.addAttribute("transfer", false);
        model.addAttribute("yesValue", TRANSFER_YES);
        // Issue #482: the form says so when the IBAN alone already makes this cost a transfer, whatever the box shows.
        model.addAttribute("transferByIban", cost != null && fixedCosts.transferCostsByIban().contains(cost.id()));
        return "fixed-cost-form";
    }

    /**
     * The categories a fixed cost can get (issue #194): the active ones, with their scope so that the owner sees which one fits. An archived
     * category that is the one selected (still set, or posted back) is listed too, marked archived, so saving the form keeps it.
     */
    private List<AccountOption> categoryOptions(String selected) {
        List<AccountOption> options = new ArrayList<>();
        for (Category category : categories.active()) {
            options.add(new AccountOption(Long.toString(category.id()), category.name(), CategoryViews.scopeKey(category.scope()), false));
        }
        Long selectedId = selectedId(selected);
        if (selectedId != null && options.stream().noneMatch(option -> option.value().equals(selectedId.toString()))) {
            try {
                Category category = categories.category(selectedId);
                options.add(new AccountOption(Long.toString(category.id()), category.name(), CategoryViews.scopeKey(category.scope()), true));
            } catch (finances.categories.CategoryException e) {
                // A category that does not exist is not listed; the service refuses it when the form is saved.
            }
        }
        return options;
    }

    /**
     * The accounts in use that a fixed cost can leave from, with their scope so that the owner sees which one fits. An archived
     * account that is the one selected (still linked, or posted back) is listed too, marked archived, so saving the form keeps the link.
     */
    private List<AccountOption> accountOptions(String selected) {
        List<AccountOption> options = new ArrayList<>();
        for (AccountSummary summary : accounts.list(false)) {
            Account account = summary.account();
            options.add(new AccountOption(Long.toString(account.id()), account.name(), AccountViews.scopeKey(account.scope()), false));
        }
        Long selectedId = selectedId(selected);
        if (selectedId != null && options.stream().noneMatch(option -> option.value().equals(selectedId.toString()))) {
            accounts.find(selectedId).filter(Account::archived).ifPresent(account -> options
                    .add(new AccountOption(Long.toString(account.id()), account.name(), AccountViews.scopeKey(account.scope()), true)));
        }
        return options;
    }

    private static Long selectedId(String selected) {
        try {
            return selected == null || selected.isBlank() ? null : Long.valueOf(selected.strip());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    record AccountOption(String value, String name, String scopeKey, boolean archived) {
    }

    private String categoryName(long id) {
        try {
            return categories.category(id).name();
        } catch (finances.categories.CategoryException e) {
            return null;
        }
    }

    private String accountName(long id) {
        return accounts.find(id).map(Account::name).orElse(null);
    }

    /** The same, and the field of {@code form} the reason belongs to (issue #651), so the page marks it and the box on top links to it. */
    private String refused(jakarta.servlet.http.HttpServletResponse response, Model model, RuntimeException e, String view, String form) {
        model.addAttribute("errorField", FieldErrors.field(form, errorKey(e)));
        return refused(response, model, e, view);
    }

    /** Issue #760: a refused answer of a To do card is shown on the Fixed costs tab, drawn from what is open now, with status 400. */
    private String refusedOnTab(jakarta.servlet.http.HttpServletResponse response, Model model, FixedCostException e) {
        response.setStatus(HttpStatus.BAD_REQUEST.value());
        return toDoTabs.fixedCosts(model, errorKey(e));
    }

    private String refused(jakarta.servlet.http.HttpServletResponse response, Model model, RuntimeException e, String view) {
        model.addAttribute("error", errorKey(e));
        response.setStatus(HttpStatus.BAD_REQUEST.value());
        return view;
    }

    static String errorKey(RuntimeException e) {
        if (e instanceof FixedCostException fixedCost) {
            return "error.fixedcost." + fixedCost.reason().name().toLowerCase(Locale.ROOT);
        }
        return AccountsController.errorKey(e);
    }

    /** The id of the debt a form was opened from (issue #288); anything else is refused as no such debt. */
    private static long parseId(String typed) {
        try {
            return Long.parseLong(typed.strip());
        } catch (NumberFormatException e) {
            throw new DebtException(DebtException.Reason.NOT_FOUND);
        }
    }

    private FixedCost found(long id) {
        return fixedCosts.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    /** An ended fixed cost is not edited: it is resumed first. */
    private FixedCost editable(long id) {
        FixedCost cost = found(id);
        if (cost.isEnded(accounts.today())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return cost;
    }

    private static Rhythm parseRhythm(String rhythm) {
        try {
            return Rhythm.parse(rhythm);
        } catch (IllegalArgumentException e) {
            throw new FixedCostException(FixedCostException.Reason.INVALID_RHYTHM);
        }
    }

    private static Long parseAccount(String account) {
        if (account.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(account.strip());
        } catch (NumberFormatException e) {
            throw new FixedCostException(FixedCostException.Reason.ACCOUNT_NOT_FOUND);
        }
    }

    private static Long parseCategory(String category) {
        if (category.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(category.strip());
        } catch (NumberFormatException e) {
            throw new FixedCostException(FixedCostException.Reason.CATEGORY_NOT_FOUND);
        }
    }

    private static LocalDate parseDate(String date) {
        if (date.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(date.strip());
        } catch (DateTimeParseException e) {
            throw new FixedCostException(FixedCostException.Reason.FIRST_DUE_INVALID);
        }
    }

    /** A month or a transaction that cannot be read is no flag: refused as such, never guessed. */
    private static YearMonth parseMonth(String month) {
        try {
            return YearMonth.parse(month.strip());
        } catch (DateTimeParseException e) {
            throw new FixedCostException(FixedCostException.Reason.NOT_FLAGGED);
        }
    }

    private static long parseTransaction(String transaction) {
        try {
            return Long.parseLong(transaction.strip());
        } catch (NumberFormatException e) {
            throw new FixedCostException(FixedCostException.Reason.NOT_FLAGGED);
        }
    }

    private static LocalDate parseEndDate(String date) {
        if (date.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(date.strip());
        } catch (DateTimeParseException e) {
            throw new FixedCostException(FixedCostException.Reason.END_DATE_INVALID);
        }
    }
}
