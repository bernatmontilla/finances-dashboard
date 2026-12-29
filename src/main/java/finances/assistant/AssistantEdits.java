package finances.assistant;

import finances.accounts.IbanText;
import finances.accounts.Scope;
import finances.accounts.Transaction;
import finances.accounts.TransactionService;
import finances.categories.Assignment;
import finances.categories.BudgetService;
import finances.categories.Category;
import finances.categories.CategoryException;
import finances.categories.CategoryRule;
import finances.categories.CategoryService;
import finances.categories.RuleOffer;
import finances.money.Money;
import finances.money.Regional;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * What the assistant can change (docs/decisions/ai-assistant.md): the same writes as the pages do, through the same services with the same checks. Every
 * change is noted with what was there before, and {@link #undo} puts it back where the owner has not changed it since (hard rule 10). Nothing here logs.
 */
@Component
public class AssistantEdits {

    private static final String AUTOMATIC = "automatic";
    private static final String NONE = "none";
    /** Before: left without a category in the inbox by the owner. */
    private static final String SKIPPED = "skipped";

    private final TransactionService transactions;
    private final CategoryService categories;
    private final BudgetService budgets;
    private final AssistantChanges changes;

    AssistantEdits(TransactionService transactions, CategoryService categories, BudgetService budgets, AssistantChanges changes) {
        this.transactions = transactions;
        this.categories = categories;
        this.budgets = budgets;
        this.changes = changes;
    }

    synchronized Map<String, Object> setCategory(Arguments given) {
        List<Long> ids = given.numbers("transaction_ids");
        if (ids.isEmpty() || ids.size() > TransactionService.PAGE_SIZE) {
            throw new ToolRefused("Give 1 to " + TransactionService.PAGE_SIZE + " transaction_ids.");
        }
        String word = given.has("category") && given.given().get("category").isString() ? given.word("category", NONE, AUTOMATIC) : null;
        Long category = word == null ? Long.valueOf(given.requiredNumber("category")) : null;
        Map<Long, Assignment> now = categories.assignments(ids);
        if (now.size() < ids.size()) {
            throw new ToolRefused("There is no transaction with one of these ids. Nothing was changed.");
        }
        if (now.values().stream().anyMatch(Assignment::isSplit)) {
            throw new ToolRefused("One of these is split over several categories: the owner changes that in the app. Nothing was changed.");
        }
        if (!categories.transfersAmong(ids).isEmpty()) {
            throw new ToolRefused("One of these is a transfer between own accounts, which has no category. Nothing was changed.");
        }
        List<Map<String, Object>> before = ids.stream().map(id -> Answer.of("id", id, "was", was(id, now.get(id)))).toList();
        long filed = filed(() -> {
            if (category != null) {
                categories.setHandForTransactions(ids, category);
            } else {
                ids.forEach(word.equals(NONE) ? categories::setNone : categories::removeHand);
            }
            return ids.size();
        });
        return noted("set_category", Answer.of("set", category == null ? word : category, "name", category == null ? null : categories.category(category).name(),
                "count", ids.size(), "also_filed", filed == 0 ? null : filed, "before", before));
    }

    /** What the owner had chosen: a category by its id, or a word when there was no such choice. */
    private Object was(long id, Assignment now) {
        return switch (now.how()) {
            case HAND -> now.categoryId();
            case NONE_BY_HAND -> NONE;
            default -> categories.skipped(id) ? SKIPPED : AUTOMATIC;
        };
    }

    /** Runs a write and says how many payments the app filed by itself because of it. */
    private long filed(LongSupplier write) {
        long before = transactions.filedCount();
        write.getAsLong();
        return Math.max(0, transactions.filedCount() - before);
    }

    synchronized Map<String, Object> categoriseOlderPayee(Arguments given) {
        long example = given.requiredNumber("transaction_id");
        long category = given.requiredNumber("category_id");
        CategoryService.OlderRows group = categories.olderGroupRows(example).orElseThrow(() -> new ToolRefused("That transaction is in no group of older ones without a category."));
        Instant at = categories.writeTime();
        int[] count = new int[1];
        long filed = filed(() -> count[0] = categories.setHandForOlderGroup(group.scope(), group.key(), category, at).count());
        if (count[0] == 0) {
            throw new ToolRefused("This payee has no older transactions without a category any more. Nothing was changed.");
        }
        return noted("categorise_older_payee", Answer.of("set", category, "name", categories.category(category).name(), "payee", group.name(), "count", count[0],
                "also_filed", filed == 0 ? null : filed, "set_at", at.toString()));
    }

    synchronized Map<String, Object> addRule(Arguments given) {
        Transaction example = transactions.get(given.requiredNumber("transaction_id"));
        long category = given.requiredNumber("category_id");
        String contains = given.text("payee_contains");
        String iban = example.cleanCounterpartyIban() == null ? example.counterpartyIban() : example.cleanCounterpartyIban();
        RuleOffer offer = RuleOffer.of(contains == null ? example.shownCounterparty() : contains, contains == null ? iban : null, example.amount().cents(), category)
                .orElseThrow(() -> new ToolRefused("This transaction names no payee, so no rule can be made from it."));
        Set<Long> had = categories.rules().stream().map(CategoryRule::id).collect(Collectors.toSet());
        long caught = categories.rememberRule(offer.toInput(), example.id());
        long rule = categories.rules().stream().map(CategoryRule::id).filter(id -> !had.contains(id)).findFirst().orElseThrow();
        return noted("add_rule", Answer.of("rule_id", rule, "category_id", category, "name", categories.category(category).name(), "payee_contains", offer.counterparty(),
                "by_account_number", offer.iban() == null ? null : true, "count", caught));
    }

    synchronized Map<String, Object> addCategory(Arguments given) {
        String scope = given.word("scope", "private", "business", "both");
        Category added = categories.add(given.requiredText("name"), "both".equals(scope) ? null : scope == null ? Scope.PRIVATE : Scope.parse(scope));
        return noted("add_category", Answer.of("category_id", added.id(), "name", added.name()));
    }

    synchronized Map<String, Object> renameCategory(Arguments given) {
        long id = given.requiredNumber("category_id");
        String before = categories.category(id).name();
        Category renamed = categories.rename(id, given.requiredText("name"));
        return noted("rename_category", Answer.of("category_id", id, "name", renamed.name(), "before", before));
    }

    synchronized Map<String, Object> setNote(Arguments given) {
        long id = given.requiredNumber("transaction_id");
        String note = given.requiredText("note");
        String before = transactions.get(id).note();
        if (IbanText.isIn(before)) {
            // The assistant sees the number masked, so whatever it writes would lose it.
            throw new ToolRefused("This note holds an account number, which you cannot see: the owner changes it in the app.");
        }
        transactions.setNote(id, note);
        return noted("set_note", Answer.of("transaction_id", id, "note", transactions.get(id).note(), "before", before));
    }

    synchronized Map<String, Object> setBudget(Arguments given) {
        long id = given.requiredNumber("category_id");
        if (!given.given().has("monthly_limit")) {
            throw new ToolRefused("monthly_limit is missing. Give null to remove the budget.");
        }
        Long limit = given.cents("monthly_limit");
        OptionalLong before = budgets.limitIn(id, budgets.thisMonth());
        if (limit == null) {
            budgets.remove(id);
        } else {
            budgets.set(id, limit, Regional.currency());
        }
        return noted("set_budget", Answer.of("category_id", id, "name", categories.category(id).name(), "monthly_limit", limit == null ? null : Answer.amount(limit),
                "before", Answer.amount(before)));
    }

    synchronized Map<String, Object> undo(Arguments given) {
        long id = given.requiredNumber("change_id");
        Undone undone = undo(id);
        if (undone.back() == 0) {
            throw new ToolRefused("Nothing was put back: there is no such change, it was put back already, or everything of it was changed again since.");
        }
        return Answer.of("done", true, "change_id", id, "put_back", undone.back(), "kept_because_changed_since", undone.kept() == 0 ? null : undone.kept());
    }

    private Map<String, Object> noted(String tool, Map<String, Object> detail) {
        Map<String, Object> answer = Answer.of("done", true, "change_id", changes.note(tool, detail));
        answer.putAll(detail);
        return answer;
    }

    // ----- putting a change back

    /** How much of a change was put back, and how much was left because it was changed again since. */
    public record Undone(int back, int kept) {

        /** Nothing was put back. */
        public static final Undone CHANGED_SINCE = new Undone(0, 1);
    }

    /**
     * Puts one change back and notes that it was. What the owner changed since stays. Nothing happens when there is no such change, when it was put back
     * already and when nothing of it can be put back any more.
     */
    public synchronized Undone undo(long id) {
        AssistantChanges.Change change = changes.find(id).orElse(null);
        if (change == null || change.undone()) {
            return Undone.CHANGED_SINCE;
        }
        JsonNode detail = change.detail();
        Undone undone = switch (change.tool()) {
            case "set_category" -> undoCategories(detail);
            case "categorise_older_payee" -> {
                int back = categories.undoOlderSet(Instant.parse(detail.get("set_at").stringValue()), detail.get("set").longValue());
                yield new Undone(back, detail.get("count").intValue() - back);
            }
            default -> undoOne(change.tool(), detail) ? new Undone(1, 0) : Undone.CHANGED_SINCE;
        };
        if (undone.back() > 0) {
            changes.undone(id);
        }
        return undone;
    }

    private boolean undoOne(String tool, JsonNode detail) {
        switch (tool) {
            case "add_rule" -> {
                if (categories.rules().stream().noneMatch(rule -> rule.id() == detail.get("rule_id").longValue())) {
                    return false;
                }
                categories.deleteRule(detail.get("rule_id").longValue());
            }
            case "add_category" -> categories.delete(detail.get("category_id").longValue()); // refused while something has it
            case "rename_category" -> {
                long id = detail.get("category_id").longValue();
                if (!categories.category(id).name().equals(text(detail, "name"))) {
                    return false;
                }
                categories.rename(id, text(detail, "before"));
            }
            case "set_note" -> {
                long id = detail.get("transaction_id").longValue();
                if (!Objects.equals(transactions.get(id).note(), text(detail, "note"))) {
                    return false;
                }
                transactions.setNote(id, text(detail, "before"));
            }
            case "set_budget" -> {
                long id = detail.get("category_id").longValue();
                if (!budgets.limitIn(id, budgets.thisMonth()).equals(cents(detail, "monthly_limit"))) {
                    return false;
                }
                OptionalLong before = cents(detail, "before");
                if (before.isPresent()) {
                    budgets.set(id, before.getAsLong(), Regional.currency());
                } else {
                    budgets.remove(id);
                }
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    /** Only the rows that still have what the assistant set. */
    private Undone undoCategories(JsonNode detail) {
        List<JsonNode> rows = new ArrayList<>();
        detail.get("before").forEach(rows::add);
        JsonNode set = detail.get("set");
        Map<Long, Assignment> now = categories.assignments(rows.stream().map(row -> row.get("id").longValue()).toList());
        int back = 0;
        for (JsonNode row : rows) {
            long id = row.get("id").longValue();
            if (now.containsKey(id) && stillSet(now.get(id), set) && putBack(id, row.get("was"))) {
                back++;
            }
        }
        return new Undone(back, rows.size() - back);
    }

    private static boolean stillSet(Assignment now, JsonNode set) {
        return switch (now.how()) {
            case HAND -> set.isNumber() && now.categoryId() == set.longValue();
            case NONE_BY_HAND -> set.isString() && set.stringValue().equals(NONE);
            case SPLIT -> false;
            default -> set.isString() && set.stringValue().equals(AUTOMATIC);
        };
    }

    /** False when it is refused by now, for example because the category of before is archived. */
    private boolean putBack(long id, JsonNode was) {
        try {
            if (was.isNumber()) {
                categories.setHand(id, was.longValue());
            } else if (was.stringValue().equals(NONE)) {
                categories.setNone(id);
            } else {
                categories.removeHand(id);
                if (was.stringValue().equals(SKIPPED) && !categories.assignment(id).has()) {
                    categories.skip(id);
                }
            }
            return true;
        } catch (CategoryException e) {
            return false;
        }
    }

    private static String text(JsonNode detail, String name) {
        return detail.hasNonNull(name) ? detail.get(name).stringValue() : null;
    }

    private static OptionalLong cents(JsonNode detail, String name) {
        return detail.hasNonNull(name) ? OptionalLong.of(Money.parse(detail.get(name).stringValue()).cents()) : OptionalLong.empty();
    }
}
