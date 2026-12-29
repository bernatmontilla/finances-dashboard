package finances.accounts;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds what is shaped like an IBAN inside a text (docs/decisions/406-notification-iban-guard.md): shape only, no checksum, because a mistyped IBAN is still
 * an IBAN and the fictional ones fail the checksum. Used where a text leaves the machine: a notification is refused, an answer to an assistant has it masked.
 */
public final class IbanText {

    /** What stands in the place of an account number in a masked text. */
    public static final String MASK = "[account number]";

    /**
     * Two letters, two check digits, then 11 to 30 letters or digits, compact or in groups of four (the last group 1 to 4) with single spaces, in any
     * case and without word boundaries: an IBAN glued to other text is still found.
     */
    private static final Pattern SHAPE = Pattern.compile("[A-Z]{2}[0-9]{2}([A-Z0-9]{11,30}|(?: [A-Z0-9]{4}){2,7}(?: [A-Z0-9]{1,4})?)", Pattern.CASE_INSENSITIVE);
    /** The part after the check digits holds at least this many digits, so words like {@code AB12 OVER THEN THAT} pass. */
    private static final int MIN_DIGITS = 7;

    private IbanText() {
    }

    public static boolean isIn(String text) {
        if (text == null) {
            return false;
        }
        Matcher matcher = SHAPE.matcher(text.toUpperCase(Locale.ROOT));
        return next(matcher, 0);
    }

    /** The text with every account number replaced by {@link #MASK}; null stays null. */
    public static String mask(String text) {
        if (text == null) {
            return null;
        }
        Matcher matcher = SHAPE.matcher(text);
        StringBuilder masked = new StringBuilder();
        int from = 0;
        while (next(matcher, from)) {
            masked.append(text, from, matcher.start()).append(MASK);
            from = matcher.end();
        }
        return from == 0 ? text : masked.append(text, from, text.length()).toString();
    }

    private static boolean next(Matcher matcher, int from) {
        int at = from;
        while (matcher.find(at)) {
            if (matcher.group().substring(4).chars().filter(c -> c >= '0' && c <= '9').count() >= MIN_DIGITS) {
                return true;
            }
            at = matcher.start() + 1;
        }
        return false;
    }
}
