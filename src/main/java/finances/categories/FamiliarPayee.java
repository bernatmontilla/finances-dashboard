package finances.categories;

import java.util.Optional;

/**
 * Whether a payee is familiar, so that a payment to it is filed without asking (docs/decisions/file-familiar-payments.md): the owner's newest
 * separate choices for it, as many as Settings asks for, are the same category. Pure: no database. The caller hands over the choices newest first; the
 * rows set in one action share their moment and are one choice, so setting a whole group at once is not enough on its own.
 */
final class FamiliarPayee {

    private final int needed;
    private int separate;
    private String last;
    private Long category;
    private boolean unclear;

    /** @param needed how many separate choices must agree, 1 or more */
    FamiliarPayee(int needed) {
        this.needed = needed;
    }

    /**
     * The next older choice.
     *
     * @param categoryId the category chosen, or null when the owner said "no category" or left the row uncategorised
     * @param setAt the stored moment of the choice
     */
    void older(Long categoryId, String setAt) {
        if (separate == 0) {
            category = categoryId;
        }
        if (!setAt.equals(last)) {
            separate++;
            last = setAt;
        }
        if (separate <= needed && (categoryId == null || !categoryId.equals(category))) {
            unclear = true;
        }
    }

    /** The category to file under; empty when the payee is not familiar. */
    Optional<Long> category() {
        return unclear || separate < needed ? Optional.empty() : Optional.ofNullable(category);
    }
}
