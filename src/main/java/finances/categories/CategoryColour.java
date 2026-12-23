package finances.categories;

/**
 * Which of the eight category colours (`--cat-1` … `--cat-8` in `app.css`) a category has (issue #302).
 *
 * <p>The rule is the category's id, so the colour never changes when a category is renamed, archived or when another one is added.
 * Categories 9 and up share the colours of 1 to 8 and get the class {@link #SHARED} too, which draws another shape (a ring for a dot, an outlined
 * light bar for a bar), so two categories that share a colour still differ. Every chart uses this one rule, so a category looks the same everywhere.
 */
public final class CategoryColour {

    /** How many colours there are. */
    public static final int SLOTS = 8;

    /** The CSS class of a category whose colour also belongs to one of the first {@link #SLOTS}. */
    public static final String SHARED = "cat-alt";

    private CategoryColour() {}

    /** The colour slot, from 1 to {@link #SLOTS}, of the category with this id. */
    public static int slot(long categoryId) {
        return (int) Math.floorMod(categoryId - 1, (long) SLOTS) + 1;
    }

    /** The CSS classes of the category with this id: `cat-1` … `cat-8` sets `--cat` to its colour, and {@link #SHARED} follows from category 9 on. */
    public static String cssClass(long categoryId) {
        return "cat-" + slot(categoryId) + (categoryId > SLOTS ? " " + SHARED : "");
    }
}
