package finances.accounts;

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
    /** The start of one that is written with other gaps: the country and the check digits, perhaps with something between them. */
    private static final Pattern START = Pattern.compile("[A-Z]{2}[ \\u00a0\\u202f.\\-]{0,2}[0-9]{2}", Pattern.CASE_INSENSITIVE);
    private static final String GAPS = " \u00a0\u202f.-";
    private static final int WIDEST_GAP = 2;
    /** The part after the check digits holds at least this many digits, so words like {@code AB12 OVER THEN THAT} pass. */
    private static final int MIN_DIGITS = 7;

    private IbanText() {
    }

    public static boolean isIn(String text) {
        return text != null && next(text, 0) != null;
    }

    /** The text with every account number replaced by {@link #MASK}; null stays null. */
    public static String mask(String text) {
        if (text == null) {
            return null;
        }
        StringBuilder masked = new StringBuilder();
        int from = 0;
        for (Found found = next(text, 0); found != null; found = next(text, from)) {
            masked.append(text, from, found.start()).append(MASK);
            from = found.end();
        }
        return from == 0 ? text : masked.append(text, from, text.length()).toString();
    }

    private record Found(int start, int end) {
    }

    /** The first one from here on, in either way of writing. */
    private static Found next(String text, int from) {
        Found usual = usual(text, from);
        Found gapped = gapped(text, from);
        return usual == null || gapped != null && gapped.start() <= usual.start() ? gapped : usual;
    }

    private static Found usual(String text, int from) {
        Matcher matcher = SHAPE.matcher(text);
        int at = from;
        while (matcher.find(at)) {
            if (matcher.group().substring(4).chars().filter(IbanText::digit).count() >= MIN_DIGITS) {
                return new Found(matcher.start(), matcher.end());
            }
            at = matcher.start() + 1;
        }
        return null;
    }

    /**
     * With spaces, dots or dashes anywhere ({@code NL51 XMPL 0000000001}). The gaps make many ordinary texts look alike, so this one must be exactly as long as
     * an IBAN of its country is, and end there.
     */
    private static Found gapped(String text, int from) {
        Matcher matcher = START.matcher(text);
        int at = from;
        while (matcher.find(at)) {
            int left = IbanLengths.of(text.substring(matcher.start(), matcher.start() + 2)) - 4;
            int end = left > 0 ? end(text, matcher.end(), left) : -1;
            if (end > 0) {
                return new Found(matcher.start(), end);
            }
            at = matcher.start() + 1;
        }
        return null;
    }

    /** Where the {@code left} letters and digits after the check digits end; -1 when they are not there, hold too few digits or go on. */
    private static int end(String text, int from, int left) {
        int at = from;
        int digits = 0;
        for (int i = 0; i < left; i++) {
            int gap = 0;
            while (at < text.length() && gap < WIDEST_GAP && GAPS.indexOf(text.charAt(at)) >= 0) {
                at++;
                gap++;
            }
            if (at >= text.length() || !letterOrDigit(text.charAt(at))) {
                return -1;
            }
            digits += digit(text.charAt(at)) ? 1 : 0;
            at++;
        }
        return digits < MIN_DIGITS || at < text.length() && letterOrDigit(text.charAt(at)) ? -1 : at;
    }

    private static boolean digit(int c) {
        return c >= '0' && c <= '9';
    }

    private static boolean letterOrDigit(char c) {
        return digit(c) || c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z';
    }
}
