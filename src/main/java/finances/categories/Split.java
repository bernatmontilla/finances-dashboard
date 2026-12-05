package finances.categories;

import java.util.List;

/**
 * A transaction divided over several categories (issue #99). The parts are what the owner entered; they always add up to
 * {@code madeForCents}, the transaction's amount when the split was saved. When the bank later changes the amount, the split is left as it
 * is and {@link #needsReview()} says so: it is worked out when read, so nothing writes it and nothing is adjusted silently.
 *
 * @param madeForCents the amount of the transaction when the split was saved
 * @param currentCents the amount of the transaction now
 * @param parts the parts that have a category
 * @param advances the parts that are advanced for a person (issue #156): they are in no category and count in no spending
 * @param noCategory the parts the owner chose "no category" for (issue #258): they count in the spending of "no category"
 */
public record Split(long transactionId, long madeForCents, long currentCents, List<Part> parts, List<AdvancePart> advances, List<NoCategoryPart> noCategory) {

    /**
     * One part: its amount has the sign of the transaction and is never 0.
     *
     * @param note null when there is none
     * @param archived the category is archived: the part keeps showing it
     */
    public record Part(long id, int position, long amountCents, long categoryId, String categoryName, boolean archived, String note) {

        public boolean hasNote() {
            return note != null;
        }
    }

    /**
     * One part advanced for a person (issue #156): its amount has the sign of the transaction and is never 0; its position is its own, from 1.
     *
     * @param note null when there is none
     */
    public record AdvancePart(long id, int position, long amountCents, String person, String note) {

        public boolean hasNote() {
            return note != null;
        }
    }

    /**
     * One part without a category (issue #258): its amount has the sign of the transaction and is never 0; its position is its own, from 1.
     *
     * @param note null when there is none
     */
    public record NoCategoryPart(long id, int position, long amountCents, String note) {

        public boolean hasNote() {
            return note != null;
        }
    }

    public Split {
        parts = List.copyOf(parts);
        advances = List.copyOf(advances);
        noCategory = List.copyOf(noCategory);
    }

    /** The transaction's amount is no longer the one the split was made for. */
    public boolean needsReview() {
        return madeForCents != currentCents;
    }
}
