package finances.categories;

/**
 * The category a transaction has and how it got it (issue #88): the owner's choice always wins over a rule.
 *
 * @param categoryId null when there is none
 * @param ruleId the rule that set it, when {@code how} is {@link How#RULE}
 */
public record Assignment(Long categoryId, String categoryName, boolean archived, How how, Long ruleId) {

    public enum How {
        HAND,
        RULE,
        NONE
    }

    public static final Assignment NONE = new Assignment(null, null, false, How.NONE, null);

    public boolean has() {
        return categoryId != null;
    }
}
