package finances.assistant;

import finances.accounts.IbanText;
import finances.accounts.Scope;
import finances.accounts.Transaction;
import finances.accounts.TransactionService;
import finances.categories.Assignment;
import finances.categories.BudgetService;
import finances.categories.Category;
import finances.categories.CategoryRule;
import finances.categories.CategoryService;
import finances.categories.CategoryService.ChoiceChange;
import finances.categories.CategoryService.StoredChoice;
import finances.categories.RuleOffer;
import finances.money.Money;
import finances.money.Regional;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * What the assistant can change (docs/decisions/ai-assistant.md): the same writes as the pages do, through the same services with the same checks. Every
 * change is noted with what was there before, and {@link #undo} puts it back where the owner has not changed it since (hard rule 10). Nothing here logs.
 */
@Component
public class AssistantEdits {

    private static final String AUTOMATIC = "automatic";
    private static final String NONE = "none";
    /** Kept to put a change back, and in no answer: each transaction with its choice before and after, the ones the app filed, and a rule as it was made. */
    static final String ROWS = "rows";
    static final String FILED = "filed";
    static final String RULE = "rule";

    private final TransactionService transactions;
    private final CategoryService categories;
    private final BudgetService budgets;
    private final AssistantChanges changes;
    private final TransactionTemplate transaction;

    AssistantEdits(TransactionService transactions, CategoryService categories, BudgetService budgets, AssistantChanges changes,
            PlatformTransactionManager manager) {
        this.transactions = transactions;
        this.categories = categories;
        this.budgets = budgets;
        this.changes = changes;
        this.transaction = new TransactionTemplate(manager);
    }

    /**
     * A change and the note of it are stored together or not at all, so there is no change that cannot be put back. The category service is locked first: it
     * locks itself for every write, and a page that waits for the database inside that lock would otherwise wait for this step while this step waits for it.
     * It is the only lock here: with a second one, an edit and an undo at the same moment could each hold the one the other needs.
     */
    <T> T together(Supplier<T> step) {
        synchronized (categories) {
            return transaction.execute(status -> step.get());
        }
    }

    Map<String, Object> setCategory(Arguments given) {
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
        Map<Long, StoredChoice> before = categories.storedChoices(ids);
        Map<Long, Long> filed = transactions.filed();
        if (category != null) {
            categories.setHandForTransactions(ids, category);
        } else {
            ids.forEach(word.equals(NONE) ? categories::setNone : categories::removeHand);
        }
        Map<String, Object> detail = Answer.of("set", category == null ? word : category, "name", category == null ? null : categories.category(category).name(),
                "count", ids.size());
        if (ids.size() == 1) {
            detail.putAll(which(ids.getFirst()));
        }
        return noted("set_category", withRows(detail, before, filed));
    }

    /** Which transaction a change is about, in words the owner knows. */
    private Map<String, Object> which(long id) {
        Transaction row = transactions.get(id);
        return Answer.of("payee", row.shownCounterparty(), "date", row.bookingDate().toString());
    }

    /** Adds what putting it back needs, and how many other payments the app filed by itself because of it. */
    private Map<String, Object> withRows(Map<String, Object> detail, Map<Long, StoredChoice> before, Map<Long, Long> filedBefore) {
        Map<Long, StoredChoice> after = categories.storedChoices(before.keySet());
        List<Map<String, Object>> filed = transactions.filed().entrySet().stream().filter(one -> !filedBefore.containsKey(one.getKey()) && !before.containsKey(one.getKey()))
                .map(one -> Answer.of("id", one.getKey(), "category", one.getValue())).toList();
        if (!filed.isEmpty()) {
            detail.put("also_filed", filed.size());
            detail.put(FILED, filed);
        }
        detail.put(ROWS, before.entrySet().stream().map(row -> Answer.of("id", row.getKey(), "before", stored(row.getValue()), "after", stored(after.get(row.getKey())))).toList());
        return detail;
    }

    private static Map<String, Object> stored(StoredChoice choice) {
        return Answer.of("kind", choice.kind().name(), "category", choice.categoryId(), "at", choice.at());
    }

    private static StoredChoice stored(JsonNode choice) {
        return new StoredChoice(CategoryService.ChoiceKind.valueOf(choice.get("kind").stringValue()), choice.hasNonNull("category") ? (Long) choice.get("category").longValue() : null,
                text(choice, "at"));
    }

    Map<String, Object> categoriseOlderPayee(Arguments given) {
        long example = given.requiredNumber("transaction_id");
        long category = given.requiredNumber("category_id");
        CategoryService.OlderRows group = categories.olderGroupRows(example).orElseThrow(() -> new ToolRefused("That transaction is in no group of older ones without a category."));
        Map<Long, Long> filed = transactions.filed();
        Instant at = categories.writeTime();
        int count = categories.setHandForOlderGroup(group.scope(), group.key(), category, at).count();
        if (count == 0) {
            throw new ToolRefused("This payee has no older transactions without a category any more. Nothing was changed.");
        }
        Map<Long, StoredChoice> before = new LinkedHashMap<>(); // the group holds only transactions without any choice
        categories.chosenAt(at, category).forEach(id -> before.put(id, new StoredChoice(CategoryService.ChoiceKind.NONE, null, null)));
        return noted("categorise_older_payee", withRows(Answer.of("set", category, "name", categories.category(category).name(), "payee", group.name(), "count", count), before, filed));
    }

    Map<String, Object> addRule(Arguments given) {
        Transaction example = transactions.get(given.requiredNumber("transaction_id"));
        long category = given.requiredNumber("category_id");
        String contains = given.text("payee_contains");
        String iban = example.cleanCounterpartyIban() == null ? example.counterpartyIban() : example.cleanCounterpartyIban();
        RuleOffer offer = RuleOffer.of(contains == null ? example.shownCounterparty() : contains, contains == null ? iban : null, example.amount().cents(), category)
                .orElseThrow(() -> new ToolRefused("This transaction names no payee, so no rule can be made from it."));
        Set<Long> had = categories.rules().stream().map(CategoryRule::id).collect(Collectors.toSet());
        long caught = categories.rememberRule(offer.toInput(), example.id());
        CategoryRule rule = categories.rules().stream().filter(one -> !had.contains(one.id())).findFirst().orElseThrow();
        return noted("add_rule", Answer.of("rule_id", rule.id(), "category_id", category, "name", categories.category(category).name(), "payee_contains", offer.counterparty(),
                "by_account_number", offer.iban() == null ? null : true, "count", caught, RULE, asMade(rule)));
    }

    /** Everything of a rule but its place in the order, to see whether the owner changed it since. */
    private static String asMade(CategoryRule rule) {
        return new CategoryRule(rule.id(), 0, rule.counterparty(), rule.counterpartyIban(), rule.descriptionWords(), rule.accountId(), rule.scope(), rule.direction(),
                rule.categoryId(), null, rule.categoryHint()).toString();
    }

    Map<String, Object> addCategory(Arguments given) {
        String scope = given.word("scope", "private", "business", "both");
        Category added = categories.add(given.requiredText("name"), "both".equals(scope) ? null : scope == null ? Scope.PRIVATE : Scope.parse(scope));
        return noted("add_category", Answer.of("category_id", added.id(), "name", added.name()));
    }

    Map<String, Object> renameCategory(Arguments given) {
        long id = given.requiredNumber("category_id");
        String before = categories.category(id).name();
        Category renamed = categories.rename(id, given.requiredText("name"));
        return noted("rename_category", Answer.of("category_id", id, "name", renamed.name(), "before", before));
    }

    Map<String, Object> setNote(Arguments given) {
        long id = given.requiredNumber("transaction_id");
        String note = given.requiredText("note");
        String before = transactions.get(id).note();
        if (IbanText.isIn(before)) {
            // The assistant sees the number masked, so whatever it writes would lose it.
            throw new ToolRefused("This note holds an account number, which you cannot see: the owner changes it in the app.");
        }
        transactions.setNote(id, note);
        return noted("set_note", Answer.of("transaction_id", id, "note", transactions.get(id).note(), "before", before, "payee", which(id).get("payee"), "date", which(id).get("date")));
    }

    Map<String, Object> setBudget(Arguments given) {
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

    Map<String, Object> undo(Arguments given) {
        long id = given.requiredNumber("change_id");
        Undone undone = undo(id);
        if (undone.back() == 0) {
            throw new ToolRefused("Nothing was put back: there is no such change, it was put back already, or everything of it was changed again since.");
        }
        return Answer.of("done", true, "change_id", id, "put_back", undone.back(), "kept_because_changed_since", undone.kept() == 0 ? null : undone.kept());
    }

    private Map<String, Object> noted(String tool, Map<String, Object> detail) {
        Map<String, Object> answer = Answer.of("done", true, "change_id", changes.note(tool, detail));
        answer.putAll(shown(detail));
        return answer;
    }

    /** A detail as an answer gives it: without what is kept only to put it back, but with the ids of the transactions. */
    static Map<String, Object> shown(Map<String, Object> detail) {
        Map<String, Object> shown = new LinkedHashMap<>(detail);
        shown.keySet().removeAll(Set.of(ROWS, FILED, RULE));
        if (detail.get(ROWS) instanceof List<?> rows) {
            shown.put(rows.size() > TransactionService.PAGE_SIZE ? "first_transaction_ids" : "transaction_ids", rows.stream().limit(TransactionService.PAGE_SIZE).map(row -> ((Map<?, ?>) row).get("id")).toList());
        }
        return shown;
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
    public Undone undo(long id) {
        Undone undone = together(() -> {
            AssistantChanges.Change change = changes.find(id).orElse(null);
            if (change == null || change.undone()) {
                return Undone.CHANGED_SINCE;
            }
            JsonNode detail = change.detail();
            Undone done = detail.has(ROWS) ? undoCategories(detail) : undoOne(change.tool(), detail) ? new Undone(1, 0) : Undone.CHANGED_SINCE;
            if (done.back() > 0) {
                changes.undone(id);
            }
            return done;
        });
        if (undone.back() > 0) {
            categories.fileWaiting(); // on its own, now that only the owner's choices are left to learn from
        }
        return undone;
    }

    private boolean undoOne(String tool, JsonNode detail) {
        switch (tool) {
            case "add_rule" -> {
                if (categories.rules().stream().noneMatch(rule -> asMade(rule).equals(text(detail, RULE)))) {
                    return false;
                }
                categories.deleteRule(detail.get("rule_id").longValue());
            }
            case "add_category" -> {
                Category now = categories.category(detail.get("category_id").longValue());
                if (now.archived() || !now.name().equals(text(detail, "name"))) {
                    return false;
                }
                categories.delete(now.id()); // refused while something has it, or a budget was ever set on it
            }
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

    private Undone undoCategories(JsonNode detail) {
        List<ChoiceChange> rows = new ArrayList<>();
        detail.get(ROWS).forEach(row -> rows.add(new ChoiceChange(row.get("id").longValue(), stored(row.get("before")), stored(row.get("after")))));
        Map<Long, Long> filed = new LinkedHashMap<>();
        detail.path(FILED).forEach(one -> filed.put(one.get("id").longValue(), one.get("category").longValue()));
        int back = categories.putBack(rows, filed);
        return new Undone(back, rows.size() - back);
    }

    private static String text(JsonNode detail, String name) {
        return detail.hasNonNull(name) ? detail.get(name).stringValue() : null;
    }

    private static OptionalLong cents(JsonNode detail, String name) {
        return detail.hasNonNull(name) ? OptionalLong.of(Money.parse(detail.get(name).stringValue()).cents()) : OptionalLong.empty();
    }
}
