package finances.web;

import finances.accounts.Account;
import finances.accounts.AccountException;
import finances.accounts.AccountService;
import finances.accounts.FixedCost;
import finances.accounts.FixedCostService;
import finances.accounts.Scope;
import finances.categories.ApplyPreview;
import finances.categories.Category;
import finances.categories.CategoryException;
import finances.categories.CategoryRule;
import finances.categories.CategoryService;
import finances.categories.InboxStartService;
import finances.money.Money;
import finances.money.SpendingSignals;
import finances.settings.AutomationSettings;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

/**
 * The categories and the rules that set them (issue #88). Every change goes through {@link CategoryService}; a GET never writes. A rule that
 * is saved, moved or deleted changes no existing transaction: only applying the rules does, after a preview.
 */
@Controller
class CategoriesController {

    private final CategoryService categories;
    private final AccountService accounts;
    private final InboxStartService inboxStart;
    private final Clock clock;
    private final FixedCostService fixedCosts;
    private final AutomationSettings automation;

    /** What the owner can answer: after one, two or three equal choices, or never (0). */
    private static final List<String> FILE_AFTER = List.of("1", "2", "3", "0");

    CategoriesController(CategoryService categories, AccountService accounts, InboxStartService inboxStart, Clock clock,
            FixedCostService fixedCosts, AutomationSettings automation) {
        this.automation = automation;
        this.fixedCosts = fixedCosts;
        this.categories = categories;
        this.accounts = accounts;
        this.inboxStart = inboxStart;
        this.clock = clock;
    }

    // ----- categories

    @GetMapping("/categories")
    String list(@RequestParam(name = "inboxStart", required = false) String saved, Model model) {
        model.addAttribute("inboxStartSaved", "saved".equals(saved));
        return categoriesPage(model, null, "", "");
    }

    /** Saves the inbox start date (issue #309). A missing, unreadable or future date is refused with a 400 and stores nothing. */
    @PostMapping("/categories/inbox-start")
    String setInboxStart(@RequestParam(defaultValue = "") String date, Model model, HttpServletResponse response) {
        LocalDate parsed;
        try {
            parsed = LocalDate.parse(date.strip());
        } catch (DateTimeParseException e) {
            return inboxStartRefused(model, response, "error.inbox_start.invalid", date);
        }
        if (parsed.isAfter(LocalDate.now(clock.withZone(accounts.zone())))) {
            return inboxStartRefused(model, response, "error.inbox_start.future", date);
        }
        inboxStart.set(parsed);
        return "redirect:/categories?inboxStart=saved#inbox-start";
    }

    private String inboxStartRefused(Model model, HttpServletResponse response, String errorKey, String typed) {
        response.setStatus(HttpStatus.BAD_REQUEST.value());
        model.addAttribute("typedInboxStart", typed);
        model.addAttribute("inboxStartError", errorKey);
        return categoriesPage(model, null, "", "");
    }

    /** After how many equal choices a payment is filed without asking, or never (docs/decisions/more-settings.md). Payments filed before stay as they are. */
    @PostMapping("/categories/automatic-filing")
    String setAutomaticFiling(@RequestParam(defaultValue = "") String fileAfter, Model model, HttpServletResponse response) {
        if (!FILE_AFTER.contains(fileAfter)) {
            return choiceRefused(model, response, "error.automatic_filing.invalid", "fileAfter");
        }
        automation.setFileAfter(Integer.parseInt(fileAfter));
        categories.fileWaiting();
        return "redirect:/categories?automaticFiling=saved#automatic-filing";
    }

    /** When a category counts as well above its usual. */
    @PostMapping("/categories/spending-warning")
    String setSpendingWarning(@RequestParam(defaultValue = "") String spendingWarning, Model model, HttpServletResponse response) {
        Optional<SpendingSignals.Sensitivity> chosen = SpendingSignals.Sensitivity.of(spendingWarning);
        if (chosen.isEmpty()) {
            return choiceRefused(model, response, "error.spending_warning.invalid", "spendingWarning");
        }
        automation.setSpendingWarning(chosen.get());
        return "redirect:/categories?spendingWarning=saved#spending-warning";
    }

    private String choiceRefused(Model model, HttpServletResponse response, String error, String field) {
        response.setStatus(HttpStatus.BAD_REQUEST.value());
        model.addAttribute("errorField", field);
        return categoriesPage(model, error, "", "");
    }

    @PostMapping("/categories")
    String add(@RequestParam(defaultValue = "") String name, @RequestParam(defaultValue = "") String scope, Model model) {
        try {
            categories.add(name, scopeOf(scope));
        } catch (CategoryException | AccountException e) {
            String error = errorKey(e);
            model.addAttribute("errorField", FieldErrors.field(error));
            return categoriesPage(model, error, name, scope);
        }
        return "redirect:/categories";
    }

    @PostMapping("/categories/{id}/rename")
    String rename(@PathVariable long id, @RequestParam(defaultValue = "") String name, Model model) {
        try {
            categories.rename(id, name);
        } catch (CategoryException e) {
            return categoriesPage(model, errorKey(e), "", "");
        }
        return "redirect:/categories#category-" + id;
    }

    @PostMapping("/categories/{id}/archive")
    String archive(@PathVariable long id, Model model) {
        try {
            categories.archive(id);
        } catch (CategoryException e) {
            return categoriesPage(model, errorKey(e), "", "");
        }
        return "redirect:/categories#category-" + id;
    }

    @PostMapping("/categories/{id}/unarchive")
    String unarchive(@PathVariable long id, Model model) {
        try {
            categories.unarchive(id);
        } catch (CategoryException e) {
            return categoriesPage(model, errorKey(e), "", "");
        }
        return "redirect:/categories#category-" + id;
    }

    @PostMapping("/categories/{id}/delete")
    String delete(@PathVariable long id, Model model) {
        try {
            categories.delete(id);
        } catch (CategoryException e) {
            return categoriesPage(model, errorKey(e), "", "");
        }
        return "redirect:/categories";
    }

    @GetMapping("/categories/{id}/merge")
    String mergeForm(@PathVariable long id, Model model) {
        return mergePage(model, id, null);
    }

    @PostMapping("/categories/{id}/merge")
    String merge(@PathVariable long id, @RequestParam(defaultValue = "") String target, Model model) {
        try {
            categories.merge(id, Long.parseLong(target.strip()));
        } catch (NumberFormatException e) {
            return mergePage(model, id, "error.rule.unknown_category");
        } catch (CategoryException e) {
            return mergePage(model, id, errorKey(e));
        }
        return "redirect:/categories";
    }

    private String categoriesPage(Model model, String error, String typedName, String typedScope) {
        model.addAttribute("categories", CategoryViews.categoryRows(categories.categories(), categories));
        model.addAttribute("ruleCount", categories.rules().size());
        model.addAttribute("name", typedName);
        model.addAttribute("scope", typedScope);
        model.addAttribute("scopes", List.of("private", "business"));
        model.addAttribute("inboxStartDate", inboxStart.start().toString());
        model.addAttribute("today", LocalDate.now(clock.withZone(accounts.zone())).toString());
        model.addAttribute("fileAfterCodes", FILE_AFTER);
        model.addAttribute("fileAfterChoice", Integer.toString(automation.fileAfter()));
        model.addAttribute("warningCodes", Arrays.stream(SpendingSignals.Sensitivity.values()).map(SpendingSignals.Sensitivity::code).toList());
        model.addAttribute("warningAmounts", Arrays.stream(SpendingSignals.Sensitivity.values())
                .collect(Collectors.toMap(SpendingSignals.Sensitivity::code, one -> Money.ofCents(one.fromCents()).format())));
        model.addAttribute("warningChoice", automation.spendingWarning().code());
        model.addAttribute("error", error);
        return "categories";
    }

    private String mergePage(Model model, long id, String error) {
        Category category = find(id);
        CategoryService.Usage usage = categories.usage(id);
        List<CategoryViews.Option> targets = categories.active().stream()
                .filter(c -> c.id() != id && (c.forBoth() || c.scope() == category.scope()))
                .map(c -> new CategoryViews.Option(c.id(), c.name(), false, false))
                .toList();
        model.addAttribute("category", category);
        model.addAttribute("scopeKey", CategoryViews.scopeKey(category.scope()));
        model.addAttribute("usage", usage);
        model.addAttribute("budgetRows", categories.budgetRows(id));
        model.addAttribute("targets", targets);
        model.addAttribute("error", error);
        // With no target the form is not on the page, so a link to it would lead nowhere.
        model.addAttribute("errorField", targets.isEmpty() ? null : FieldErrors.field("merge", error));
        return "category-merge";
    }

    // ----- rules

    @GetMapping("/rules")
    String rules(@RequestParam(required = false) Integer cleared, Model model) {
        List<CategoryRule> rules = categories.rules();
        List<Account> accounts = everyAccount();
        List<CategoryViews.RuleRow> rows = CategoryViews.ruleRows(rules, CategoryViews.categoryNames(categories.categories()),
                CategoryViews.accountNames(accounts), CategoryViews.accountScopes(accounts));
        model.addAttribute("rules", rows);
        model.addAttribute("contradicting", rows.stream().filter(CategoryViews.RuleRow::contradicts).count());
        model.addAttribute("cleared", cleared == null || cleared < 1 ? null : cleared);
        return "rules";
    }

    /** What removing the account limit of every rule that never matches would do (issue #537): the rules listed, nothing written. */
    @GetMapping("/rules/clear-limits")
    String clearLimitsForm(Model model) {
        return clearLimitsPage(model, null);
    }

    /** Removes the account limit of exactly the rules the page listed; when they are not the flagged ones any more, nothing is changed and the page shows the new list. */
    @PostMapping("/rules/clear-limits")
    String clearLimits(@RequestParam(name = "ids", required = false) List<String> ids, Model model) {
        Set<Long> shown = new LinkedHashSet<>();
        if (ids != null) {
            for (String text : ids) {
                try {
                    shown.add(Long.parseLong(text.strip()));
                } catch (NumberFormatException e) {
                    return clearLimitsPage(model, "rules.clearLimits.stale");
                }
            }
        }
        CategoryService.LimitsCleared result = categories.clearAccountLimits(shown);
        if (!result.cleared()) {
            return clearLimitsPage(model, "rules.clearLimits.stale");
        }
        return "redirect:/rules?cleared=" + result.count();
    }

    private String clearLimitsPage(Model model, String error) {
        List<CategoryRule> flagged = categories.clearableRules();
        Map<Long, String> names = CategoryViews.categoryNames(categories.categories());
        Function<Long, String> accountName = CategoryViews.accountNames(everyAccount());
        List<CategoryViews.ClearLimitRow> rows = new ArrayList<>();
        for (CategoryRule rule : flagged) {
            rows.add(new CategoryViews.ClearLimitRow(rule.id(), CategoryViews.parts(rule, accountName), names.getOrDefault(rule.categoryId(), "")));
        }
        model.addAttribute("flagged", rows);
        model.addAttribute("error", error);
        return "rules-clear-limits";
    }

    /**
     * The empty rule form, or with {@code fixedCost} one filled in from that fixed cost (issue #389): its counterparty, IBAN, scope and
     * category, for spending. Nothing is stored until the owner saves; an unknown fixed cost gives the empty form.
     */
    @GetMapping("/rules/new")
    String newRule(@RequestParam(required = false) Long fixedCost, Model model) {
        CategoryViews.RuleForm form = fixedCost == null ? CategoryViews.RuleForm.EMPTY
                : fixedCosts.find(fixedCost).map(CategoriesController::formFrom).orElse(CategoryViews.RuleForm.EMPTY);
        return ruleForm(model, null, form, null);
    }

    private static CategoryViews.RuleForm formFrom(FixedCost cost) {
        return new CategoryViews.RuleForm(cost.counterpartyName(), cost.counterpartyIban(), "", "", cost.scope().code(), "out",
                cost.categoryId() == null ? "" : String.valueOf(cost.categoryId()));
    }

    @PostMapping("/rules")
    String addRule(RuleParams params, Model model) {
        CategoryViews.RuleForm form = params.form();
        CategoryViews.ParsedRule parsed = CategoryViews.parseRule(form);
        if (!parsed.valid()) {
            return ruleForm(model, null, form, parsed.error());
        }
        try {
            CategoryRule rule = categories.addRule(parsed.input());
            return "redirect:/rules#rule-" + rule.id();
        } catch (CategoryException e) {
            return ruleForm(model, null, form, errorKey(e));
        }
    }

    @GetMapping("/rules/{id}/edit")
    String editRule(@PathVariable long id, Model model) {
        CategoryRule rule = findRule(id);
        return ruleForm(model, rule, CategoryViews.RuleForm.of(rule), null);
    }

    @PostMapping("/rules/{id}")
    String saveRule(@PathVariable long id, RuleParams params, Model model) {
        CategoryRule rule = findRule(id);
        CategoryViews.RuleForm form = params.form();
        CategoryViews.ParsedRule parsed = CategoryViews.parseRule(form);
        if (!parsed.valid()) {
            return ruleForm(model, rule, form, parsed.error());
        }
        try {
            categories.updateRule(id, parsed.input());
        } catch (CategoryException e) {
            return ruleForm(model, rule, form, errorKey(e));
        }
        return "redirect:/rules#rule-" + id;
    }

    @PostMapping("/rules/{id}/up")
    String up(@PathVariable long id) {
        move(id, true);
        return "redirect:/rules#rule-" + id;
    }

    @PostMapping("/rules/{id}/down")
    String down(@PathVariable long id) {
        move(id, false);
        return "redirect:/rules#rule-" + id;
    }

    private void move(long id, boolean up) {
        try {
            categories.move(id, up);
        } catch (CategoryException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    @GetMapping("/rules/{id}/delete")
    String deleteForm(@PathVariable long id, Model model) {
        CategoryRule rule = findRule(id);
        model.addAttribute("ruleId", id);
        model.addAttribute("parts", CategoryViews.parts(rule, CategoryViews.accountNames(everyAccount())));
        model.addAttribute("setCount", categories.setBy(id));
        return "rule-delete";
    }

    @PostMapping("/rules/{id}/delete")
    String delete(@PathVariable long id) {
        findRule(id);
        categories.deleteRule(id);
        return "redirect:/rules";
    }

    private String ruleForm(Model model, CategoryRule rule, CategoryViews.RuleForm form, String error) {
        List<Category> all = categories.categories();
        model.addAttribute("errorField", FieldErrors.field(error));
        model.addAttribute("rule", rule);
        model.addAttribute("form", form);
        model.addAttribute("error", error);
        model.addAttribute("categoryOptions", CategoryViews.ruleOptions(all, form.category()));
        model.addAttribute("accountOptions", TransactionViews.accountOptions(everyAccount(), form.account()));
        model.addAttribute("scopes", List.of("private", "business"));
        return "rule-form";
    }

    // ----- applying the rules

    @GetMapping("/rules/apply")
    String preview(Model model) {
        return previewPage(model, null);
    }

    @PostMapping("/rules/apply")
    String apply(@RequestParam(defaultValue = "") String fingerprint, Model model) {
        CategoryService.ApplyResult result = categories.apply(fingerprint);
        if (!result.applied()) {
            return previewPage(model, "rules.apply.stale");
        }
        model.addAttribute("changed", result.changed());
        // Nothing is left to change; no second pass over every transaction, only what is already known.
        model.addAttribute("preview", CategoryViews.preview(new ApplyPreview(0, 0, 0, 0, categories.keptByHand(), "")));
        model.addAttribute("error", null);
        model.addAttribute("done", true);
        return "rules-apply";
    }

    private String previewPage(Model model, String error) {
        model.addAttribute("preview", CategoryViews.preview(categories.preview()));
        model.addAttribute("error", error);
        model.addAttribute("done", false);
        model.addAttribute("changed", 0L);
        return "rules-apply";
    }

    // ----- helpers

    /** What the rule form posts: one field for each part of a rule. */
    record RuleParams(String counterparty, String iban, String words, String account, String scope, String direction, String category,
            String hint) {

        CategoryViews.RuleForm form() {
            return new CategoryViews.RuleForm(counterparty, iban, words, account, scope, direction, category, hint);
        }
    }

    private List<Account> everyAccount() {
        return accounts.everyAccount();
    }

    private Category find(long id) {
        try {
            return categories.category(id);
        } catch (CategoryException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    private CategoryRule findRule(long id) {
        try {
            return categories.rule(id);
        } catch (CategoryException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    private static Scope scopeOf(String code) {
        return code == null || code.isBlank() ? null : Scope.parse(code.strip());
    }

    private static String errorKey(RuntimeException e) {
        return e instanceof CategoryException category ? CategoryViews.errorKey(category) : "error.category.scope_conflict";
    }
}
