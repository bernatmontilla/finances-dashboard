package finances.web;

import finances.accounts.Scope;
import finances.categories.Category;
import finances.categories.CategoryService;
import finances.categories.Suggestions;
import finances.money.Money;
import java.util.List;
import java.util.Map;

/** What the history clean-up page shows (issue #311): one line per group, texts are message keys in the template. Never decides a number. */
final class HistoryCleanupViews {

    private HistoryCleanupViews() {
    }

    /** One counterparty of old uncategorised rows: what to show, what to post back, and the categories of its scope. */
    record GroupView(String scopeCode, String key, String name, long count, String sum, boolean incoming, String first, String last,
            CategoryViews.SuggestionView suggestion, List<CategoryViews.Option> options, long newestId) {

        /** What the tick box of the card posts: the scope and the key, split at the first colon on the server (issue #418). */
        public String checkValue() {
            return scopeCode + ":" + key;
        }

        public boolean hasSuggestion() {
            return suggestion != null;
        }

        public boolean singleDay() {
            return first.equals(last);
        }
    }

    /** The progress line: the old rows, how many have a category and how many were left. */
    record ProgressView(long total, long categorised, long left) {

        public boolean hasLeft() {
            return left > 0;
        }
    }

    /** What the undo form of a notice posts back: its kind ({@code set} or {@code left}), the time of the write, its category (0 for leaving rows out) and how many rows it wrote. */
    record UndoView(String kind, String at, long categoryId, long count) {
    }

    static GroupView group(CategoryService.OlderGroup group, List<Category> categories, Suggestions.Suggestion suggestion) {
        Scope scope = group.scope();
        return new GroupView(scope.code(), group.key(), group.name(), group.count(), Money.ofCents(group.sumCents()).format(), group.sumCents() > 0,
                DateText.longDate(group.first()), DateText.longDate(group.last()), suggestion == null ? null : CategoryViews.suggestionView(suggestion),
                CategoryViews.optionsFor(categories, scope, null), group.newestId());
    }

    static List<GroupView> groups(CategoryService.OlderGroups found, List<Category> categories, Map<Long, Suggestions.Suggestion> suggestions) {
        return found.groups().stream().map(g -> group(g, categories, suggestions.get(g.newestId()))).toList();
    }
}
