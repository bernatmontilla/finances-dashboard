package finances.sync;

/**
 * One message to send: its kind, a short title, a short text, a priority from 1 to 5 and the page it leads to (a path starting with a slash,
 * visible ASCII only). Built by {@link NotificationMessages}, which cuts what is too long; a message that is still too long is refused here, so
 * no code path can hand the channel more than the limits.
 */
public record NotificationMessage(NotificationKind kind, String title, String text, int priority, String pagePath) {

    public static final int MAX_TITLE = 100;
    public static final int MAX_TEXT = 1000;

    public NotificationMessage {
        if (kind == null || title == null || title.isBlank() || text == null || pagePath == null) {
            throw new IllegalArgumentException("A notification needs a kind, a title, a text and a page.");
        }
        if (title.codePointCount(0, title.length()) > MAX_TITLE || text.codePointCount(0, text.length()) > MAX_TEXT) {
            throw new IllegalArgumentException("A notification title is at most " + MAX_TITLE + " characters and its text at most " + MAX_TEXT + ".");
        }
        if (priority < 1 || priority > 5) {
            throw new IllegalArgumentException("A notification priority is from 1 to 5.");
        }
        if (!pagePath.startsWith("/") || !pagePath.chars().allMatch(c -> c >= 0x21 && c <= 0x7E)) {
            throw new IllegalArgumentException("A notification page is a path that starts with a slash, in visible ASCII.");
        }
    }
}
