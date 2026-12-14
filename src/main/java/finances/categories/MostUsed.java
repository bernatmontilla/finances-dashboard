package finances.categories;

import finances.accounts.Scope;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The categories the review inbox's digit shortcuts stand for (issue #403, docs/decisions/403-inbox-shortcuts.md). Pure: no database. "Most used"
 * means: active categories that fit the scope, ranked by how many rows stand on them, then by name.
 */
public final class MostUsed {

    /** Digits 1 to 9. */
    public static final int LIMIT = 9;

    /** The category buttons of the one-at-a-time view (issue #725): six, and "All categories…" makes the seventh choice. */
    public static final int BUTTONS = 6;

    private MostUsed() {}

    /**
     * The first {@link #LIMIT} active categories of {@code all} that fit {@code scope}, the one with most rows first. A category that is not in
     * {@code rows} has none. Equal counts are ordered by name (case folded), then by id, so the digits do not move without a reason.
     */
    public static List<Category> top(List<Category> all, Map<Long, Long> rows, Scope scope) {
        return ranked(all, rows, scope).limit(LIMIT).toList();
    }

    /**
     * The buttons of the one-at-a-time view: the order of {@link #top} without the category that is already the suggestion ({@code excludedId},
     * null for none), at most {@link #BUTTONS}. Fewer when fewer fit, none when nothing fits.
     */
    public static List<Category> buttons(List<Category> all, Map<Long, Long> rows, Scope scope, Long excludedId) {
        return ranked(all, rows, scope).filter(c -> excludedId == null || c.id() != excludedId).limit(BUTTONS).toList();
    }

    private static java.util.stream.Stream<Category> ranked(List<Category> all, Map<Long, Long> rows, Scope scope) {
        return all.stream().filter(c -> !c.archived() && c.appliesTo(scope))
                .sorted(Comparator.<Category>comparingLong(c -> -rows.getOrDefault(c.id(), 0L))
                        .thenComparing(c -> c.name().toLowerCase(Locale.ROOT)).thenComparingLong(Category::id));
    }
}
