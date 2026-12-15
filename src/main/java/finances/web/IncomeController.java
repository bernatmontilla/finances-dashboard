package finances.web;

import finances.accounts.AccountException;
import finances.accounts.AccountService;
import finances.accounts.IncomeException;
import finances.accounts.IncomeException.Reason;
import finances.accounts.IncomeKind;
import finances.accounts.IncomeMonth;
import finances.accounts.IncomeProposal;
import finances.accounts.IncomeProposalService;
import finances.accounts.IncomeService;
import finances.accounts.IncomeSource;
import finances.money.AmountFormatException;
import finances.money.Freshness;
import finances.money.Money;
import finances.money.Rhythm;
import finances.sync.FreshnessService;
import jakarta.servlet.http.HttpServletResponse;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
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
 * The income page (issue #118). Rules live in {@code IncomeService} and {@code IncomeAttribution}; this class reads the forms, calls them
 * and shows what they refuse as message keys. A refused form is shown again, filled in, with status 400. An unreadable month shows its
 * error and no table, never another month. Nothing here adds or compares amounts.
 */
@Controller
class IncomeController {

    private static final List<String> KIND_CODES = Arrays.stream(IncomeKind.values()).map(IncomeKind::code).toList();

    private final IncomeService income;
    private final IncomeProposalService proposals;
    private final AccountService accounts;
    private final FreshnessService freshness;
    private final ToDoTabs toDoTabs;

    IncomeController(IncomeService income, IncomeProposalService proposals, AccountService accounts, FreshnessService freshness,
            ToDoTabs toDoTabs) {
        this.toDoTabs = toDoTabs;
        this.income = income;
        this.proposals = proposals;
        this.accounts = accounts;
        this.freshness = freshness;
    }

    // ----- the month

    @GetMapping("/income")
    String month(@RequestParam(required = false) String month, Model model, HttpServletResponse response) {
        return monthPage(month, model, response, null);
    }

    /** The page of one month; with {@code error} (a refused action) it also carries the reason and status 400. */
    private String monthPage(String monthText, Model model, HttpServletResponse response, RuntimeException error) {
        YearMonth month;
        try {
            month = monthText == null || monthText.isBlank() ? income.thisMonth() : readMonth(monthText);
        } catch (DateTimeException e) {
            model.addAttribute("invalidMonth", true);
            return refused(response, model, new IncomeException(Reason.MONTH_INVALID), "income");
        }
        // The private-expenses source's own standing is in it (the built-in source "Paid by the business" rests on it, issue #296).
        Map<Long, Freshness.Stale> stale = BudgetViews.staleOf(accounts, freshness);
        IncomeMonth result = income.month(month);
        model.addAttribute("view", IncomeViews.month(result, income.thisMonth(), accounts.zone(), accounts.today(), stale,
                income.pauses().stream().filter(pause -> pause.until() == null).map(finances.accounts.IncomeService.Pause::sourceId)
                        .collect(java.util.stream.Collectors.toSet())));
        // Proposals count in no figure above: they are what the owner may still confirm (issue #167). Only a line with their count is here (issue #748).
        model.addAttribute("proposalCount", proposals.proposals().size());
        model.addAttribute("hiddenProposals", !proposals.rejections().isEmpty());
        if (error != null) {
            return refused(response, model, error, "income");
        }
        return "income";
    }

    // ----- one source: add, edit, remove

    /** The empty form, or with {@code proposal} the form filled in from an open proposal (issue #167); posting it is the ordinary create. */
    @GetMapping("/income/new")
    String newForm(@RequestParam(required = false) Long proposal, @RequestParam(defaultValue = "") String from, Model model,
            HttpServletResponse response) {
        keepFrom(from, model);
        if (proposal != null) {
            Optional<IncomeProposal> open = proposals.open(proposal);
            if (open.isPresent()) {
                IncomeProposal p = open.get();
                if (p.kind() == IncomeKind.IRREGULAR) {
                    // An irregular source has no amount, rhythm or date: the typical month becomes this month's expected amount (issue #530).
                    return form(model, null, p.name(), IncomeKind.IRREGULAR.code(), "", "", "", "",
                            p.counterpartyName() == null ? "" : p.counterpartyName(), p.counterpartyIban() == null ? "" : p.counterpartyIban(),
                            AccountsController.plainAmount(p.amount()), income.thisMonth().toString());
                }
                return form(model, null, p.name(), IncomeKind.REPEATING.code(), AccountsController.plainAmount(p.amount()), p.rhythm().code(),
                        p.firstDue().toString(), "", p.counterpartyName() == null ? "" : p.counterpartyName(),
                        p.counterpartyIban() == null ? "" : p.counterpartyIban());
            }
            return refused(response, model, new IncomeException(Reason.PROPOSAL_NOT_OPEN),
                    form(model, null, "", IncomeKind.REPEATING.code(), "", Rhythm.MONTHLY.code(), "", "", "", ""));
        }
        return form(model, null, "", IncomeKind.REPEATING.code(), "", Rhythm.MONTHLY.code(), "", "", "", "");
    }

    @PostMapping("/income")
    String create(@RequestParam(defaultValue = "") String name, @RequestParam(defaultValue = "") String kind,
            @RequestParam(defaultValue = "") String amount, @RequestParam(defaultValue = "") String rhythm,
            @RequestParam(defaultValue = "") String firstDue, @RequestParam(defaultValue = "") String endedOn,
            @RequestParam(defaultValue = "") String payer, @RequestParam(defaultValue = "") String iban,
            @RequestParam(defaultValue = "") String expected, @RequestParam(defaultValue = "") String expectedMonth,
            @RequestParam(defaultValue = "") String from, Model model, HttpServletResponse response) {
        keepFrom(from, model);
        try {
            Money expectedAmount = parseAmount(expected);
            income.create(name, parseKind(kind), parseAmount(amount), parseRhythm(rhythm), parseDate(firstDue, Reason.FIRST_DUE_INVALID),
                    parseDate(endedOn, Reason.END_DATE_INVALID), payer, iban, expectedAmount == null ? null : parseMonth(expectedMonth),
                    expectedAmount);
            return FROM_TODO.equals(from) ? "redirect:/review/income" : FROM_PROPOSALS.equals(from) ? "redirect:/income/proposals" : "redirect:/income";
        } catch (IncomeException | AccountException | AmountFormatException e) {
            String view = refused(response, model, e,
                    form(model, null, name, kind, amount, rhythm, firstDue, endedOn, payer, iban, expected, expectedMonth), "income");
            if (e instanceof AmountFormatException) {
                model.addAttribute("errorField",
                        FieldErrors.firstBadAmount(new FieldErrors.Amount("amount", amount, true), new FieldErrors.Amount("expected", expected, true)));
            }
            return view;
        }
    }

    @GetMapping("/income/{id}/edit")
    String editForm(@PathVariable long id, Model model) {
        IncomeSource source = found(id);
        if (source.builtIn()) {
            return "redirect:/income"; // kept by the dashboard: nothing to edit, and no remove button
        }
        return form(model, source, source.name(), source.kind().code(), source.amount() == null ? "" : AccountsController.plainAmount(source.amount()),
                source.rhythm() == null ? "" : source.rhythm().code(), source.firstDue() == null ? "" : source.firstDue().toString(),
                source.endedOn() == null ? "" : source.endedOn().toString(), source.counterpartyName() == null ? "" : source.counterpartyName(),
                source.counterpartyIban() == null ? "" : source.counterpartyIban());
    }

    /** The one thing that can be changed of the built-in source is its name (issue #300). */
    @GetMapping("/income/{id}/rename")
    String renameForm(@PathVariable long id, Model model) {
        IncomeSource source = found(id);
        if (!source.builtIn()) {
            return "redirect:/income/" + id + "/edit";
        }
        return renamePage(model, source, source.name());
    }

    @PostMapping("/income/{id}/rename")
    String rename(@PathVariable long id, @RequestParam(defaultValue = "") String name, Model model, HttpServletResponse response) {
        IncomeSource source = found(id);
        if (!source.builtIn()) {
            return "redirect:/income/" + id + "/edit";
        }
        try {
            income.renameBuiltIn(id, name);
            return "redirect:/income";
        } catch (IncomeException e) {
            return refused(response, model, e, renamePage(model, source, name), "income");
        }
    }

    private static String renamePage(Model model, IncomeSource source, String name) {
        model.addAttribute("source", source);
        model.addAttribute("name", name);
        return "income-rename";
    }

    @PostMapping("/income/{id}")
    String update(@PathVariable long id, @RequestParam(defaultValue = "") String name, @RequestParam(defaultValue = "") String kind,
            @RequestParam(defaultValue = "") String amount, @RequestParam(defaultValue = "") String rhythm,
            @RequestParam(defaultValue = "") String firstDue, @RequestParam(defaultValue = "") String endedOn,
            @RequestParam(defaultValue = "") String payer, @RequestParam(defaultValue = "") String iban, Model model,
            HttpServletResponse response) {
        IncomeSource source = found(id);
        try {
            income.update(id, name, parseKind(kind), parseAmount(amount), parseRhythm(rhythm), parseDate(firstDue, Reason.FIRST_DUE_INVALID),
                    parseDate(endedOn, Reason.END_DATE_INVALID), payer, iban);
            return "redirect:/income";
        } catch (IncomeException | AccountException | AmountFormatException e) {
            String view = refused(response, model, e, form(model, source, name, kind, amount, rhythm, firstDue, endedOn, payer, iban), "income");
            if (e instanceof AmountFormatException) {
                model.addAttribute("errorField", FieldErrors.firstBadAmount(new FieldErrors.Amount("amount", amount, true)));
            }
            return view;
        }
    }

    @PostMapping("/income/{id}/remove")
    String remove(@PathVariable long id, Model model, HttpServletResponse response) {
        found(id);
        try {
            income.remove(id);
        } catch (IncomeException e) {
            return monthPage(null, model, response, e); // the built-in source while expenses are stored (issue #296)
        }
        return "redirect:/income";
    }

    /** Pauses a repeating source from this month on (issue #168); the page of this month shows it. */
    @PostMapping("/income/{id}/pause")
    String pause(@PathVariable long id, @RequestParam(defaultValue = "") String view, Model model, HttpServletResponse response) {
        found(id);
        return act(view, model, response, () -> income.pause(id));
    }

    /** Resumes a paused source: it expects again from this month on (issue #168). */
    @PostMapping("/income/{id}/resume")
    String resume(@PathVariable long id, @RequestParam(defaultValue = "") String view, Model model, HttpServletResponse response) {
        found(id);
        return act(view, model, response, () -> income.resume(id));
    }

    // ----- expected amounts and the owner's choices (they come back to the month page that posted them)

    /** The expected amount of an irregular source for one month; blank removes it. */
    @PostMapping("/income/{id}/expected")
    String expected(@PathVariable long id, @RequestParam(defaultValue = "") String month, @RequestParam(defaultValue = "") String amount,
            Model model, HttpServletResponse response) {
        found(id);
        return act(month, model, response, () -> income.setExpected(id, parseMonth(month), amount.isBlank() ? null : Money.parse(amount)));
    }

    @PostMapping("/income/transactions/{transaction}/link")
    String link(@PathVariable long transaction, @RequestParam(defaultValue = "") String view, @RequestParam(defaultValue = "") String source,
            @RequestParam(defaultValue = "") String month, Model model, HttpServletResponse response) {
        return act(view, model, response, () -> income.link(transaction, parseId(source), parseMonth(month)));
    }

    @PostMapping("/income/transactions/{transaction}/unlink")
    String unlink(@PathVariable long transaction, @RequestParam(defaultValue = "") String view, Model model, HttpServletResponse response) {
        return act(view, model, response, () -> income.unlink(transaction));
    }

    @PostMapping("/income/transactions/{transaction}/decide")
    String decide(@PathVariable long transaction, @RequestParam(defaultValue = "") String view, Model model, HttpServletResponse response) {
        return act(view, model, response, () -> income.decide(transaction));
    }

    // ----- proposals (issue #167)

    /** The proposals and the hidden ones on a page of their own (issue #748); the month page holds only a line with their count. */
    @GetMapping("/income/proposals")
    String proposalsPage(Model model) {
        return proposalsPageOf(model);
    }

    private String proposalsPageOf(Model model) {
        Map<Long, List<finances.accounts.IncomeProposalCharge>> charges = proposals.charges();
        model.addAttribute("proposals", proposals.proposals().stream()
                .map(p -> IncomeViews.proposalRow(p, charges.getOrDefault(p.id(), List.of()), accounts.today())).toList());
        model.addAttribute("rejections", proposals.rejections().stream().map(IncomeViews::rejectionRow).toList());
        return "income-proposals";
    }

    /** "Not an income source": the proposal is hidden until the owner undoes it, or its amount changes beyond the matching tolerance. */
    @PostMapping("/income/proposals/{id}/reject")
    String rejectProposal(@PathVariable long id, @RequestParam(defaultValue = "") String from, Model model, HttpServletResponse response) {
        try {
            proposals.reject(id);
            return FROM_TODO.equals(from) ? "redirect:/review/income" : "redirect:/income/proposals";
        } catch (IncomeException e) {
            if (FROM_TODO.equals(from)) {
                // Issue #760: a refused card of the To do tab is shown on the Income tab, drawn from what is open now.
                response.setStatus(HttpStatus.BAD_REQUEST.value());
                return toDoTabs.income(model, errorKey(e));
            }
            return refused(response, model, e, proposalsPageOf(model));
        }
    }

    @PostMapping("/income/rejections/{id}/undo")
    String undoRejection(@PathVariable long id, Model model, HttpServletResponse response) {
        try {
            proposals.undoRejection(id);
            return "redirect:/income/proposals";
        } catch (IncomeException e) {
            return refused(response, model, e, proposalsPageOf(model));
        }
    }

    // ----- helpers

    /** The value of the hidden field that says a form was opened from a card of the To do tab (issue #743): saving or answering comes back to that tab. */
    private static final String FROM_TODO = "todo";

    /** The value that says the add form was opened from a proposal on the proposals page (issue #762): saving and Cancel come back to that page. */
    private static final String FROM_PROPOSALS = "proposals";

    /**
     * The add form keeps {@code from=todo} or {@code from=proposals} through a refusal, so its Cancel and its next try still lead back to where
     * it was opened. Any other value is ignored, so a redirect is always one of three fixed paths.
     */
    private static void keepFrom(String from, Model model) {
        if (FROM_TODO.equals(from) || FROM_PROPOSALS.equals(from)) {
            model.addAttribute("from", from);
        }
    }

    private String act(String viewMonth, Model model, HttpServletResponse response, Runnable change) {
        YearMonth month;
        try {
            month = viewMonth.isBlank() ? income.thisMonth() : readMonth(viewMonth);
        } catch (DateTimeException e) {
            model.addAttribute("invalidMonth", true);
            return refused(response, model, new IncomeException(Reason.MONTH_INVALID), "income");
        }
        try {
            change.run();
            return "redirect:/income?month=" + month;
        } catch (IncomeException | AmountFormatException e) {
            return monthPage(month.toString(), model, response, e);
        }
    }

    private String form(Model model, IncomeSource source, String name, String kind, String amount, String rhythm, String firstDue,
            String endedOn, String payer, String iban) {
        return form(model, source, name, kind, amount, rhythm, firstDue, endedOn, payer, iban, "", income.thisMonth().toString());
    }

    /** {@code expected} is the amount of {@code expectedMonth} that adding an irregular source also stores (issue #530); only the add form has it. */
    private String form(Model model, IncomeSource source, String name, String kind, String amount, String rhythm, String firstDue,
            String endedOn, String payer, String iban, String expected, String expectedMonth) {
        model.addAttribute("expected", expected);
        model.addAttribute("expectedMonth", expectedMonth.isBlank() ? income.thisMonth().toString() : expectedMonth);
        model.addAttribute("expectedMonthText", monthText(expectedMonth.isBlank() ? income.thisMonth().toString() : expectedMonth));
        model.addAttribute("source", source);
        model.addAttribute("name", name);
        model.addAttribute("kind", kind);
        model.addAttribute("amount", amount);
        model.addAttribute("rhythm", rhythm);
        model.addAttribute("firstDue", firstDue);
        model.addAttribute("endedOn", endedOn);
        model.addAttribute("payer", payer);
        model.addAttribute("iban", iban);
        model.addAttribute("kinds", KIND_CODES);
        model.addAttribute("rhythms", Arrays.stream(Rhythm.values()).map(Rhythm::code).toList());
        return "income-source-form";
    }

    /** The same, and the field of {@code form} the reason belongs to (issue #651), so the page marks it and the box on top links to it. */
    private String refused(HttpServletResponse response, Model model, RuntimeException e, String view, String form) {
        model.addAttribute("errorField", FieldErrors.field(form, errorKey(e)));
        return refused(response, model, e, view);
    }

    private String refused(HttpServletResponse response, Model model, RuntimeException e, String view) {
        model.addAttribute("error", errorKey(e));
        response.setStatus(HttpStatus.BAD_REQUEST.value());
        return view;
    }

    static String errorKey(RuntimeException e) {
        if (e instanceof IncomeException incomeException) {
            return "error.income." + incomeException.reason().name().toLowerCase(Locale.ROOT);
        }
        return AccountsController.errorKey(e);
    }

    private IncomeSource found(long id) {
        return income.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private static IncomeKind parseKind(String kind) {
        try {
            return IncomeKind.parse(kind);
        } catch (IllegalArgumentException e) {
            throw new IncomeException(Reason.INVALID_KIND);
        }
    }

    /** A blank amount is none: the service says whether one was needed. */
    private static Money parseAmount(String amount) {
        return amount.isBlank() ? null : Money.parse(amount);
    }

    /** A blank rhythm is none ("does not repeat"). */
    private static Rhythm parseRhythm(String rhythm) {
        if (rhythm.isBlank()) {
            return null;
        }
        try {
            return Rhythm.parse(rhythm);
        } catch (IllegalArgumentException e) {
            throw new IncomeException(Reason.INVALID_RHYTHM);
        }
    }

    private static LocalDate parseDate(String date, Reason unreadable) {
        if (date.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(date.strip());
        } catch (DateTimeParseException e) {
            throw new IncomeException(unreadable);
        }
    }

    /** A posted month as the page reads it back (issue #826): in words when it is a month, as typed when it is not. */
    private static String monthText(String month) {
        try {
            return DateText.monthAndYear(YearMonth.parse(month.strip()));
        } catch (java.time.format.DateTimeParseException e) {
            return month;
        }
    }

    private static YearMonth parseMonth(String month) {
        try {
            return readMonth(month);
        } catch (DateTimeException e) {
            throw new IncomeException(Reason.MONTH_INVALID);
        }
    }

    /** A month as {@code 2026-06}; a year outside 0001 to 9999 is not read (the neighbouring months and the stored form need four digits). */
    private static YearMonth readMonth(String text) {
        YearMonth month = YearMonth.parse(text.strip());
        if (month.getYear() < 1 || month.getYear() > 9998) {
            throw new DateTimeException("month out of range");
        }
        return month;
    }

    private static long parseId(String id) {
        try {
            return Long.parseLong(id.strip());
        } catch (NumberFormatException e) {
            throw new IncomeException(Reason.NOT_FOUND);
        }
    }
}
