package finances.web;

import finances.accounts.AccountService;
import finances.categories.BudgetException;
import finances.categories.BudgetService;
import finances.money.AmountFormatException;
import finances.money.Money;
import finances.money.Regional;
import finances.sync.FreshnessService;
import jakarta.servlet.http.HttpServletResponse;
import java.time.DateTimeException;
import java.time.YearMonth;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * The budgets page (issue #119). The rules live in {@code BudgetService}, {@code BudgetProgress} and {@code BudgetHistory}; this class
 * reads the forms, calls them and shows what they refuse as message keys. A refused form is shown again with status 400. An unreadable
 * month shows its error and no table, never another month. Nothing here adds or compares amounts.
 */
@Controller
class BudgetsController {

    private final BudgetService budgets;
    private final AccountService accounts;
    private final FreshnessService freshness;

    BudgetsController(BudgetService budgets, AccountService accounts, FreshnessService freshness) {
        this.budgets = budgets;
        this.accounts = accounts;
        this.freshness = freshness;
    }

    @GetMapping("/budgets")
    String month(@RequestParam(required = false) String month, Model model, HttpServletResponse response) {
        YearMonth wanted;
        try {
            wanted = month == null || month.isBlank() ? budgets.thisMonth() : readMonth(month);
        } catch (DateTimeException e) {
            return refused(response, model, "error.budget.month_invalid");
        }
        return page(wanted, model, null, "", "");
    }

    /** The add form on a page of its own (issue #751, the Plan-page pattern). With no category left to give a budget it says so and shows no form. {@code category} is chosen already. */
    @GetMapping("/budgets/new")
    String newForm(@RequestParam(defaultValue = "") String category, Model model) {
        return form(model, category, "", "");
    }

    /** Sets or changes a limit from this month on, or from the later month the form names (issue #199): the form of the category list and the form below it both come here. */
    @PostMapping("/budgets")
    String add(@RequestParam(defaultValue = "") String category, @RequestParam(defaultValue = "") String amount,
            @RequestParam(defaultValue = "") String from, Model model, HttpServletResponse response) {
        return save(category, amount, from, model, response, null);
    }

    /** Changes a limit from the month the form names (issue #199): empty or this month is the ordinary change, a later month is planned. */
    @PostMapping("/budgets/{category}/limit")
    String change(@PathVariable long category, @RequestParam(defaultValue = "") String amount, @RequestParam(defaultValue = "") String from,
            Model model, HttpServletResponse response) {
        return save(String.valueOf(category), amount, from, model, response, category);
    }

    /** Takes back a limit planned for a month that has not begun (issue #199). */
    @PostMapping("/budgets/{category}/planned/remove")
    String cancelPlanned(@PathVariable long category, @RequestParam(defaultValue = "") String from, Model model, HttpServletResponse response) {
        try {
            budgets.cancelPlanned(category, readMonth(from));
            return "redirect:/budgets#planned";
        } catch (DateTimeException e) {
            return refusedPage(response, model, "error.budget.month_invalid", "", "");
        } catch (BudgetException e) {
            return refusedPage(response, model, errorKey(e), "", "");
        }
    }

    @PostMapping("/budgets/{category}/remove")
    String remove(@PathVariable long category, Model model, HttpServletResponse response) {
        try {
            budgets.remove(category);
            return "redirect:/budgets";
        } catch (BudgetException e) {
            return refusedPage(response, model, errorKey(e), "", "");
        }
    }

    /** {@code rowId} is the category of the row form that was posted, or null for the add form: the field ids differ (issue #651). */
    private String save(String category, String amount, String from, Model model, HttpServletResponse response, Long rowId) {
        try {
            long id = parseId(category);
            long cents = Money.parse(amount).cents();
            if (from.isBlank()) {
                budgets.set(id, cents, Regional.currency());
                return "redirect:/budgets";
            }
            budgets.set(id, cents, Regional.currency(), readMonth(from));
            return "redirect:/budgets#planned";
        } catch (DateTimeException e) {
            model.addAttribute("errorField", fieldOf("error.budget.month_invalid", rowId));
            return rowId == null ? refusedForm(response, model, "error.budget.month_invalid", category, amount, from)
                    : refusedPage(response, model, "error.budget.month_invalid", "", amount);
        } catch (BudgetException | AmountFormatException e) {
            model.addAttribute("errorField", fieldOf(errorKey(e), rowId));
            return rowId == null ? refusedForm(response, model, errorKey(e), category, amount, from)
                    : refusedPage(response, model, errorKey(e), "", amount);
        }
    }

    /** The field of the budget form that was posted: the add form's ids, or those of the row (`limit-N`, `from-N`); the category select exists only on the add form. */
    private static String fieldOf(String errorKey, Long rowId) {
        String field = FieldErrors.field("budget", errorKey);
        if (rowId == null || field == null) {
            return field;
        }
        return switch (field) {
            case "budget-amount" -> "limit-" + rowId;
            case "budget-from" -> "from-" + rowId;
            default -> null;
        };
    }

    private String page(YearMonth month, Model model, String error, String typedCategory, String typedAmount) {
        model.addAttribute("view", BudgetViews.month(budgets.month(month), accounts.zone(), accounts.today(),
                BudgetViews.staleOf(accounts, freshness), budgets.planned()));
        model.addAttribute("typedCategory", typedCategory);
        model.addAttribute("typedAmount", typedAmount);
        if (error != null) {
            model.addAttribute("error", error);
        }
        return "budgets";
    }

    /** The add form with what was typed, from the current month's view: it offers the categories and the months to plan from. */
    private String form(Model model, String typedCategory, String typedAmount, String typedFrom) {
        model.addAttribute("view", BudgetViews.month(budgets.month(budgets.thisMonth()), accounts.zone(), accounts.today(),
                BudgetViews.staleOf(accounts, freshness), budgets.planned()));
        model.addAttribute("typedCategory", typedCategory);
        model.addAttribute("typedAmount", typedAmount);
        model.addAttribute("typedFrom", typedFrom);
        return "budget-form";
    }

    private String refusedForm(HttpServletResponse response, Model model, String error, String typedCategory, String typedAmount, String typedFrom) {
        response.setStatus(HttpStatus.BAD_REQUEST.value());
        model.addAttribute("error", error);
        return form(model, typedCategory, typedAmount, typedFrom);
    }

    private String refusedPage(HttpServletResponse response, Model model, String error, String typedCategory, String typedAmount) {
        response.setStatus(HttpStatus.BAD_REQUEST.value());
        return page(budgets.thisMonth(), model, error, typedCategory, typedAmount);
    }

    private static String refused(HttpServletResponse response, Model model, String error) {
        model.addAttribute("error", error);
        response.setStatus(HttpStatus.BAD_REQUEST.value());
        return "budgets";
    }

    static String errorKey(RuntimeException e) {
        if (e instanceof BudgetException budget) {
            return "error.budget." + budget.reason().name().toLowerCase(Locale.ROOT);
        }
        return AccountsController.errorKey(e);
    }

    private static long parseId(String id) {
        try {
            return Long.parseLong(id.strip());
        } catch (NumberFormatException e) {
            throw new BudgetException(BudgetException.Reason.NOT_FOUND);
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
}
