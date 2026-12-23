package finances.categories;

/**
 * The category a transaction has and how it got it (issue #88): the owner's choice always wins over a rule. A transaction with a split (issue
 * #99) has no single category: {@code how} is {@link How#SPLIT} and {@code categoryId} is null, so {@link #has()} is false.
 *
 * @param categoryId null when there is none
 * @param ruleId the rule that set it, when {@code how} is {@link How#RULE}
 * @param splitNeedsReview the transaction is split and its amount is not the one the split was made for
 */
public record Assignment(Long categoryId, String categoryName, boolean archived, How how, Long ruleId, boolean splitNeedsReview) {

    public enum How {
        HAND,
        RULE,
        /** Filed automatically because the payee is familiar (docs/decisions/file-familiar-payments.md): no rule, and no choice of the owner. */
        FILED,
        NONE,
        SPLIT,
        NONE_BY_HAND
    }

    public static final Assignment NONE = new Assignment(null, null, false, How.NONE, null);

    /** The owner chose "no category" (issue #144): no category, and no rule gives it one. */
    public static final Assignment NONE_BY_HAND = new Assignment(null, null, false, How.NONE_BY_HAND, null);

    public Assignment(Long categoryId, String categoryName, boolean archived, How how, Long ruleId) {
        this(categoryId, categoryName, archived, how, ruleId, false);
    }

    /** A split transaction: the parts are read with {@link CategoryService#split}. */
    public static Assignment split(boolean needsReview) {
        return new Assignment(null, null, false, How.SPLIT, null, needsReview);
    }

    /** One category stands for the transaction (a split has none). */
    public boolean has() {
        return categoryId != null;
    }

    public boolean isSplit() {
        return how == How.SPLIT;
    }
}
