package finances.categories;

/**
 * Which of the eight category colours (`--cat-1` … `--cat-8` in `app.css`) a category has (issue #302).
 *
 * <p>The rule is the category's id, so the colour never changes when a category is renamed, archived or when another one is added.
 * Categories 9 and up share the colours of 1 to 8. Every chart uses this one rule, so a category has the same colour everywhere.
 */
public final class CategoryColour {

    /** How many colours there are. */
    public static final int SLOTS = 8;

    private CategoryColour() {}

    /** The colour slot, from 1 to {@link #SLOTS}, of the category with this id. */
    public static int slot(long categoryId) {
        return (int) Math.floorMod(categoryId - 1, (long) SLOTS) + 1;
    }

    /** The CSS class (`cat-1` … `cat-8`) that sets `--cat` to the colour of the category with this id. */
    public static String cssClass(long categoryId) {
        return "cat-" + slot(categoryId);
    }
}
