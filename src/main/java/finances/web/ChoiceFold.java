package finances.web;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Splits a long list of equal choices into the ones that stay in view and the ones folded behind a closed fold (issue #850,
 * "Easy to read" rule 4: at most seven choices of equal weight in view). The preferred rows (the one linked now, the likely ones) stay
 * in view, at most {@value #MAX_IN_VIEW}; with none preferred the first {@value #MAX_IN_VIEW} rows do. The order of the rows is kept, and a list of
 * {@value #MAX_IN_VIEW} rows or fewer is never folded. Nothing is removed: every row is in exactly one of the two lists.
 */
public record ChoiceFold<T>(List<T> inView, List<T> folded) {

    static final int MAX_IN_VIEW = 7;

    static <T> ChoiceFold<T> split(List<T> rows, Predicate<T> preferred) {
        if (rows.size() <= MAX_IN_VIEW) {
            return new ChoiceFold<>(List.copyOf(rows), List.of());
        }
        List<T> inView = new ArrayList<>();
        List<T> folded = new ArrayList<>();
        for (T row : rows) {
            if (preferred.test(row) && inView.size() < MAX_IN_VIEW) {
                inView.add(row);
            } else {
                folded.add(row);
            }
        }
        if (inView.isEmpty()) {
            inView.addAll(folded.subList(0, MAX_IN_VIEW));
            folded = new ArrayList<>(folded.subList(MAX_IN_VIEW, folded.size()));
        }
        return new ChoiceFold<>(List.copyOf(inView), List.copyOf(folded));
    }

    /** A list shown whole, as the results of a search are. */
    static <T> ChoiceFold<T> whole(List<T> rows) {
        return new ChoiceFold<>(List.copyOf(rows), List.of());
    }

    public boolean isEmpty() {
        return inView.isEmpty();
    }

    public boolean hasFold() {
        return !folded.isEmpty();
    }
}
