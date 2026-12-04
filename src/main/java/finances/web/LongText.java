package finances.web;

/**
 * When a text is too long for a list row (issue #109). Decided here, never in a template: a long text is cut off by the page
 * and opens to the whole text; a short one is shown as it is. Display only, the stored text is never changed.
 */
final class LongText {

    /** A transaction description: about two lines of a row at 360 px. */
    static final int DESCRIPTION = 70;

    /** A note the owner wrote on a transaction (issue #221): it may be up to a thousand characters, in a list it is cut like a description. */
    static final int NOTE = 70;

    /** A cell or header of the import preview: about what fits in 14rem. */
    static final int CELL = 24;

    private LongText() {
    }

    /** More than {@code limit} code points once runs of spaces are collapsed and the ends stripped, as the browser shows it. */
    static boolean isLong(String text, int limit) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        String shown = text.strip().replaceAll("\\s+", " ");
        return shown.codePointCount(0, shown.length()) > limit;
    }
}
