package finances.sync;

import java.util.Locale;
import java.util.ResourceBundle;

/**
 * Builds the message of each kind of notification, from the facts of the event and the owner's switch <em>include amounts and names</em>
 * (docs/decisions/arch-notifications-ntfy.md). By default a message names the kind of event and the owner's own labels for a category, budget or
 * savings goal, never an amount, counterparty, fixed-cost or account name, person or IBAN; with the switch on it may add amounts and fixed-cost,
 * account and counterparty names; a person's name and an IBAN are never in a message. {@code NotificationPrivacyTest} builds every kind with the
 * switch off and on and fails for a kind it has no fixture for. The texts are in {@code messages.properties}, like every text a person reads.
 */
public final class NotificationMessages {

    private static final String ELLIPSIS = "…";

    private NotificationMessages() {
    }

    /** The message of {@link NotificationKind#TEST}: no facts, so nothing to leave out. */
    public static NotificationMessage test() {
        return message(NotificationKind.TEST, text("notification.test.title"), text("notification.test.text"), 3, "/settings#notifications");
    }

    /** Every builder ends here: the title and the text are cut to their limits, never refused. */
    static NotificationMessage message(NotificationKind kind, String title, String text, int priority, String pagePath) {
        return new NotificationMessage(kind, cut(title, NotificationMessage.MAX_TITLE), cut(text, NotificationMessage.MAX_TEXT), priority, pagePath);
    }

    /** At most {@code max} characters (code points): a longer text is cut and ends with an ellipsis. */
    static String cut(String value, int max) {
        if (value.codePointCount(0, value.length()) <= max) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, max - 1)) + ELLIPSIS;
    }

    private static String text(String key) {
        return ResourceBundle.getBundle("messages", Locale.ROOT).getString(key);
    }
}
