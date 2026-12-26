package finances.web;

import finances.accounts.AccountService;
import finances.categories.BudgetException;
import finances.categories.BudgetService;
import finances.money.AmountFormatException;
import finances.money.Money;
import finances.money.SuggestedLimits;
import finances.sync.FreshnessService;
import finances.sync.MonthlyReviewService;
import jakarta.servlet.http.HttpServletResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Budgets started from what is usually spent, in one go (docs/decisions/goals-and-budgets-little-upkeep.md): the page proposes a limit per category and
 * saves the ticked ones. The rules live in {@link SuggestedLimits} and {@link BudgetService#start}; nothing here adds or compares amounts. A GET writes
 * nothing.
 */
@Controller
class SuggestedBudgetsController {

    private final MonthlyReviewService reviews;
    private final BudgetService budgets;
    private final AccountService accounts;
    private final FreshnessService freshness;

    SuggestedBudgetsController(MonthlyReviewService reviews, BudgetService budgets, AccountService accounts, FreshnessService freshness) {
        this.reviews = reviews;
        this.budgets = budgets;
        this.accounts = accounts;
        this.freshness = freshness;
    }

    /** One suggested limit: {@code limit} is the text of its field and {@code bills} is null when the category has none. */
    record Row(long id, String name, String usual, String bills, boolean regular, boolean ticked, String limit) {

        public boolean hasBills() {
            return bills != null;
        }

        public String fieldId() {
            return "limit-" + id;
        }
    }

    /** An aim the page offers: how much less than usual, in percent. */
    record Aim(int less, boolean chosen) {
    }

    record Page(int months, List<Aim> aims, int less, List<Row> regular, List<Row> others, String mostlyBills, IncomeViews.Basis basis,
            List<MonthlyReviewViews.GapView> gaps) {

        public boolean empty() {
            return regular.isEmpty() && others.isEmpty();
        }

        public boolean hasMostlyBills() {
            return mostlyBills != null;
        }
    }

    @GetMapping("/budgets/suggested")
    String suggested(@RequestParam(defaultValue = "") String less, Model model) {
        return page(model, aim(less), null, Map.of());
    }

    /** Saves the ticked limits, all or none. A category that got a budget since the page was opened keeps it. */
    @PostMapping("/budgets/suggested")
    String save(@RequestParam MultiValueMap<String, String> form, Model model, HttpServletResponse response) {
        int less = aim(form.getFirst("less"));
        Set<Long> ticked = new TreeSet<>();
        Map<Long, String> typed = new LinkedHashMap<>();
        form.forEach((name, values) -> {
            if (name.startsWith("limit-")) {
                id(name.substring("limit-".length())).ifPresent(id -> typed.put(id, values.getFirst()));
            }
        });
        form.getOrDefault("pick", List.of()).forEach(value -> id(value).ifPresent(ticked::add));
        if (ticked.isEmpty()) {
            return refused(model, response, less, ticked, typed, "error.budget.none_picked", null);
        }
        Map<Long, Long> limits = new LinkedHashMap<>();
        for (long id : ticked) {
            try {
                limits.put(id, Money.parse(typed.getOrDefault(id, "")).cents());
            } catch (AmountFormatException e) {
                return refused(model, response, less, ticked, typed, BudgetsController.errorKey(e), "limit-" + id);
            }
        }
        try {
            budgets.start(limits);
            return "redirect:/budgets";
        } catch (BudgetService.StartRefused e) {
            return refused(model, response, less, ticked, typed, BudgetsController.errorKey((BudgetException) e.getCause()), "limit-" + e.categoryId());
        }
    }

    private String refused(Model model, HttpServletResponse response, int less, Set<Long> ticked, Map<Long, String> typed, String error, String field) {
        response.setStatus(HttpStatus.BAD_REQUEST.value());
        model.addAttribute("error", error);
        String page = page(model, less, ticked, typed);
        // A field that is not on the page any more has nothing to link to.
        Page view = (Page) model.getAttribute("view");
        boolean shown = java.util.stream.Stream.concat(view.regular().stream(), view.others().stream()).anyMatch(row -> row.fieldId().equals(field));
        model.addAttribute("errorField", shown ? field : null);
        return page;
    }

    /** {@code ticked} is null for a page that was not posted: then the regular ones are. */
    private String page(Model model, int less, Set<Long> ticked, Map<Long, String> typed) {
        SuggestedLimits.Result result = reviews.suggestedLimits();
        List<Row> rows = result.suggestions().stream().map(each -> new Row(each.categoryId(), each.name(), Money.ofCents(each.usualCents()).format(),
                each.billsCents() == 0 ? null : Money.ofCents(each.billsCents()).format(), each.regular(),
                ticked == null ? each.regular() : ticked.contains(each.categoryId()),
                typed.getOrDefault(each.categoryId(), AccountsController.plainAmount(Money.ofCents(each.limitCents(less)))))).toList();
        model.addAttribute("view", new Page(result.months(), SuggestedLimits.AIMS.stream().map(aim -> new Aim(aim, aim == less)).toList(), less,
                rows.stream().filter(Row::regular).toList(), rows.stream().filter(row -> !row.regular()).toList(),
                result.mostlyBills().isEmpty() ? null : String.join(", ", result.mostlyBills()),
                IncomeViews.basis(budgets.basis(), accounts.zone(), accounts.today(), BudgetViews.staleOf(accounts, freshness)),
                reviews.suggestedLimitsGaps(result.months()).stream().map(gap -> RunwayViews.gap(gap, accounts.zone())).toList()));
        return "budgets-suggested";
    }

    /** One of the aims the page offers; anything else is as usual. */
    private static int aim(String text) {
        return id(text == null ? "" : text).filter(less -> SuggestedLimits.AIMS.contains(less.intValue())).map(Long::intValue).orElse(0);
    }

    private static java.util.Optional<Long> id(String text) {
        try {
            return java.util.Optional.of(Long.parseLong(text.strip()));
        } catch (NumberFormatException e) {
            return java.util.Optional.empty();
        }
    }
}
