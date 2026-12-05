package finances.accounts;

import java.text.Normalizer;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The folded text the transactions search compares (issue #135): lower case, accents and other marks removed, so "Café", "CAFE" and
 * "cafe" are the same word, and so are "Müller" and "muller". The database's own {@code LIKE} only folds the case of ASCII letters; this
 * folds the rest, in Java, and the result is stored in {@code transactions.search_text} (migration V44). The phrase that is searched is
 * folded the same way, so both sides of the comparison always agree.
 */
final class SearchText {

    private static final Pattern MARKS = Pattern.compile("\\p{M}+");

    private SearchText() {
    }

    /** The folded form of one text; null stays null. Letters that are not a base letter with a mark ({@code ß}, {@code ø}, {@code æ} …) are spelled out. */
    static String fold(String text) {
        if (text == null) {
            return null;
        }
        String folded = MARKS.matcher(Normalizer.normalize(text, Normalizer.Form.NFKD)).replaceAll("").toLowerCase(Locale.ROOT);
        StringBuilder out = null;
        for (int i = 0; i < folded.length(); i++) {
            String spelled = spell(folded.charAt(i));
            if (spelled != null && out == null) {
                out = new StringBuilder(folded.length() + 4).append(folded, 0, i);
            }
            if (out != null) {
                out.append(spelled != null ? spelled : String.valueOf(folded.charAt(i)));
            }
        }
        return (out == null ? folded : out.toString()).replace('\u03c2', '\u03c3'); // a final sigma is a sigma
    }

    private static String spell(char c) {
        return switch (c) {
            case 'ß' -> "ss"; // ß
            case 'æ' -> "ae"; // æ
            case 'œ' -> "oe"; // œ
            case 'ø' -> "o"; // ø
            case 'đ' -> "d"; // đ
            case 'ł' -> "l"; // ł
            case 'ı' -> "i"; // dotless ı
            case 'þ' -> "th"; // þ
            default -> null;
        };
    }

    /**
     * What is stored for a row: its four texts, each folded, one per line, in the order delivered name, delivered description, clean
     * counterparty, clean description; a text that is not there, or that is the same as one before it (the clean layer often repeats the
     * delivered text), is left out. Never null (an empty text is a derived text, not a missing one).
     */
    static String forRow(String counterpartyName, String description, String cleanCounterparty, String cleanDescription) {
        Set<String> texts = new LinkedHashSet<>();
        for (String text : new String[] {counterpartyName, description, cleanCounterparty, cleanDescription}) {
            String folded = fold(text);
            if (folded != null && !folded.isEmpty()) {
                texts.add(folded);
            }
        }
        return String.join("\n", texts);
    }

    /** The phrase as it is compared: folded, and a line break inside it (which a stored text has only between its parts) read as a space. */
    static String phrase(String text) {
        String folded = fold(text).replaceAll("\\R", " ");
        return folded.isEmpty() ? text : folded; // a phrase of marks only is searched as it is, not as "everything"
    }
}
