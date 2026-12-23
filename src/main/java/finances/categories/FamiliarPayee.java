package finances.categories;

import java.util.Optional;

/**
 * Whether a payee is familiar, so that a payment to it is filed without asking (docs/decisions/file-familiar-payments.md): the owner's two newest
 * separate choices for it are the same category. Pure: no database. The caller hands over the choices newest first; the rows set in one action share
 * their moment and are one choice, so setting a whole group at once is not enough on its own.
 */
final class FamiliarPayee {

    private String newest;
    private String second;
    private Long category;
    private boolean unclear;

    /**
     * The next older choice.
     *
     * @param categoryId the category chosen, or null when the owner said "no category" or left the row uncategorised
     * @param setAt the stored moment of the choice
     */
    void older(Long categoryId, String setAt) {
        if (newest == null) {
            newest = setAt;
            category = categoryId;
        } else if (second == null && !setAt.equals(newest)) {
            second = setAt;
        }
        boolean counts = setAt.equals(newest) || setAt.equals(second);
        if (counts && (categoryId == null || !categoryId.equals(category))) {
            unclear = true;
        }
    }

    /** The category to file under; empty when the payee is not familiar. */
    Optional<Long> category() {
        return unclear || second == null ? Optional.empty() : Optional.ofNullable(category);
    }
}
