package finances.accounts;

import java.util.BitSet;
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
        return text != null && !found(text).isEmpty();
    }

    /** The text with every account number replaced by {@link #MASK}; null stays null. */
    public static String mask(String text) {
        BitSet found = text == null ? new BitSet() : found(text);
        if (found.isEmpty()) {
            return text;
        }
        StringBuilder masked = new StringBuilder();
        int from = 0;
        for (int start = found.nextSetBit(0); start >= 0; start = found.nextSetBit(from)) {
            masked.append(text, from, start).append(MASK);
            from = found.nextClearBit(start);
        }
        return masked.append(text, from, text.length()).toString();
    }

    /**
     * Every character that is part of something shaped like an IBAN. It looks from every place, also inside one that was found: ordinary text before a number
     * can look like the start of another one, and must not hide the rest of the real one.
     */
    private static BitSet found(String original) {
        String text = spaced(original);
        BitSet found = new BitSet();
        Matcher usual = SHAPE.matcher(text);
        Matcher start = START.matcher(text);
        for (int at = 0; at < text.length(); at++) {
            if (usual.region(at, text.length()).lookingAt() && usual.group().substring(4).chars().filter(IbanText::digit).count() >= MIN_DIGITS) {
                found.set(at, usual.end());
            }
            // Letters in the middle of one that was found are no new start: they would take the words behind it along.
            boolean within = at > 0 && found.get(at - 1) && letterOrDigit(text.charAt(at - 1));
            if (!within && start.region(at, text.length()).lookingAt()) {
                int end = gapped(text, at, start.end());
                if (end > 0) {
                    found.set(at, end);
                }
            }
        }
        return found;
    }

    /** The same text, same length, with every line break, tab and other white space as a plain space, so a number split over lines is found at the same places. */
    private static String spaced(String text) {
        StringBuilder spaced = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            spaced.append(c != ' ' && c != '\u00a0' && c != '\u202f' && Character.isWhitespace(c) ? ' ' : c);
        }
        return spaced.toString();
    }

    /**
     * Where one ends that has spaces, dots or dashes anywhere ({@code NL51 XMPL 0000000001}), or -1. The gaps make many ordinary texts look alike, so this one
     * must be exactly as long as an IBAN of its country is, and end there.
     */
    private static int gapped(String text, int country, int afterCheckDigits) {
        int left = IbanLengths.of(text.substring(country, country + 2)) - 4;
        return left > 0 ? end(text, afterCheckDigits, left) : -1;
    }

    /** Where the {@code left} letters and digits after the check digits end; -1 when they are not there, hold too few digits or go on with a digit (letters glued behind it are text, as for the compact form). */
    private static int end(String text, int from, int left) {
        int at = from;
        int digits = 0;
        for (int i = 0; i < left; i++) {
            int gap = 0;
            while (at < text.length() && gap < WIDEST_GAP && GAPS.indexOf(text.charAt(at)) >= 0) {
                boolean blank = text.charAt(at) == ' ';
                at++;
                while (blank && at < text.length() && text.charAt(at) == ' ') {
                    at++; // a run of blanks, such as the indent of the next line, is one gap
                }
                gap++;
            }
            if (at >= text.length() || !letterOrDigit(text.charAt(at))) {
                return -1;
            }
            digits += digit(text.charAt(at)) ? 1 : 0;
            at++;
        }
        return digits < MIN_DIGITS || at < text.length() && digit(text.charAt(at)) ? -1 : at;
    }

    private static boolean digit(int c) {
        return c >= '0' && c <= '9';
    }

    private static boolean letterOrDigit(char c) {
        return digit(c) || c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z';
    }
}
