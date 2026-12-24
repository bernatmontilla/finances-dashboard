package finances.categories;

import java.util.List;
import java.util.Optional;

/**
 * Picks the category to suggest for a review-inbox row (issue #310, docs/decisions/310-inbox-suggestions.md). Pure: no database. The caller hands over
 * the categories of the rows that have the same counterparty and scope as the inbox row, newest first (by booking date, then id), and this
 * picks the first one that can still be used.
 */
public final class Suggestions {

    private Suggestions() {}

    /** The category one earlier row of the counterparty has: a split row gives the category of its largest part. */
    public record Candidate(long categoryId, String name, boolean archived) {
    }

    /**
     * The suggestion, and the category the next usable row had when that differs from it (shown as "also: X", never as a button).
     *
     * @param alsoId null when there is no next usable row or it has the same category
     * @param alsoName null exactly when {@code alsoId} is
     * @param guess what the shop looks like, when the category comes from that and not from an earlier payment to the same counterparty; else null
     */
    public record Suggestion(long categoryId, String name, Long alsoId, String alsoName, ShopKinds.Guess guess) {

        /** A suggestion from the counterparty's own earlier payments. */
        public Suggestion(long categoryId, String name, Long alsoId, String alsoName) {
            this(categoryId, name, alsoId, alsoName, null);
        }

        public boolean hasAlso() {
            return alsoId != null;
        }
    }

    /**
     * The first candidate whose category is not archived; the next one after it that is not archived either is the "also" when its category
     * differs. An archived category is passed over and the search goes further back. Empty when there is no usable candidate.
     */
    public static Optional<Suggestion> pick(List<Candidate> newestFirst) {
        Candidate first = null;
        for (Candidate candidate : newestFirst) {
            if (candidate.archived()) {
                continue;
            }
            if (first == null) {
                first = candidate;
                continue;
            }
            boolean differs = candidate.categoryId() != first.categoryId();
            return Optional.of(new Suggestion(first.categoryId(), first.name(), differs ? candidate.categoryId() : null,
                    differs ? candidate.name() : null));
        }
        return first == null ? Optional.empty() : Optional.of(new Suggestion(first.categoryId(), first.name(), null, null));
    }
}
