package finances.testing;

/** The sign of a figure that is out of date as a page holds it (issue #846): the sign for the eye and the words for a screen reader. */
public final class StaleSign {

    /** The sign with its words. A page may name the figure after the words, so the end of the text is left open: this also finds a named one. */
    public static final String SIGN = "<span aria-hidden=\"true\">\u26A0</span><span class=\"visually-hidden\">out of date";

    private StaleSign() {
    }
}
