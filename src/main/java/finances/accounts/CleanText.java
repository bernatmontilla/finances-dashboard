package finances.accounts;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Works out a clean counterparty, counterparty IBAN and description from what a source delivered, with local,
 * ordered patterns for the common Dutch and SEPA formats (docs/decisions/81-clean-counterparty.md) and, in
 * {@link SpanishText}, the Spanish ones. Pure code: no database, no lookup, no logging. The first pattern whose
 * anchor matches wins. When a pattern cannot read a piece, that field keeps the delivered value; a wrong clean name is worse than the delivered one.
 * {@link #VERSION} goes up whenever the patterns change, which makes {@link CleaningService} derive every row again.
 */
final class CleanText {

    static final int VERSION = 2;

    private static final int MIN_NAME = 2;

    /** {@code BEA}/{@code GEA}, the merchant, then the reference marker {@code NR:}. */
    private static final Pattern TERMINAL = Pattern.compile("^(BEA|GEA)[, ](.*?)\\bNR:");
    private static final Pattern LABEL = Pattern.compile("(?<![^\\s])(IBAN|BIC|Naam|Omschrijving|Kenmerk|Machtiging|Incassant):");
    private static final Pattern SLASH_KEY = Pattern.compile("/(TRTP|IBAN|BIC|NAME|REMI|EREF|CSID|MARF)/");
    private static final Pattern VIA = Pattern.compile("^(.+?)\\s+via\\s+\\S.*$");

    private CleanText() {
    }

    static Cleaned derive(String counterpartyName, String counterpartyIban, String description) {
        String name = blankToNull(collapse(counterpartyName));
        String iban = counterpartyIban == null || counterpartyIban.isBlank() ? null
                : counterpartyIban.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        String text = collapse(description);

        Cleaned read = terminal(text, name, iban);
        if (read == null) {
            read = labelled(text, name, iban);
        }
        if (read == null) {
            read = slash(text, name, iban);
        }
        if (read == null) {
            read = SpanishText.read(text, name, iban);
        }
        if (read == null) {
            read = new Cleaned(name, iban, text, "none");
        }
        return new Cleaned(withoutProcessor(read.counterparty()), read.counterpartyIban(), read.description(), read.pattern());
    }

    /** A card payment or a cash withdrawal at a terminal. The town, time, reference and card number are dropped. */
    private static Cleaned terminal(String text, String name, String iban) {
        Matcher m = TERMINAL.matcher(text);
        if (!m.find()) {
            return null;
        }
        String merchant = m.group(2).replaceAll("^[,\\s]+|[,\\s]+$", "");
        int star = merchant.indexOf('*');
        if (star >= 0) {
            merchant = merchant.substring(star + 1).strip();
        }
        if (merchant.length() < MIN_NAME) {
            return null;
        }
        return new Cleaned(name != null ? name : merchant, iban, "", "BEA".equals(m.group(1)) ? "card" : "cash");
    }

    /** {@code SEPA Overboeking}, {@code SEPA iDEAL}, {@code SEPA Incasso} and similar: labelled fields in the text. */
    private static Cleaned labelled(String text, String name, String iban) {
        if (!text.startsWith("SEPA ")) {
            return null;
        }
        Map<String, String> fields = new HashMap<>();
        Matcher m = LABEL.matcher(text);
        String label = null;
        int valueFrom = 0;
        while (m.find()) {
            if (label != null) {
                fields.putIfAbsent(label, text.substring(valueFrom, m.start()).strip());
            }
            label = m.group(1);
            valueFrom = m.end();
        }
        if (label != null) {
            fields.putIfAbsent(label, text.substring(valueFrom).strip());
        }
        if (!fields.containsKey("Naam") && !fields.containsKey("Omschrijving")) {
            return null;
        }
        return build(fields.get("Naam"), fields.get("IBAN"), fields.get("Omschrijving"), name, iban, "sepa-labelled");
    }

    /** {@code /TRTP/SEPA OVERBOEKING/IBAN/…/NAME/…/REMI/…}: the slash-separated form of the same fields. */
    private static Cleaned slash(String text, String name, String iban) {
        if (!text.startsWith("/TRTP/")) {
            return null;
        }
        Map<String, String> fields = new HashMap<>();
        Matcher m = SLASH_KEY.matcher(text);
        String key = null;
        int valueFrom = 0;
        while (m.find()) {
            if (key != null) {
                fields.putIfAbsent(key, text.substring(valueFrom, m.start()).strip());
            }
            key = m.group(1);
            valueFrom = m.end();
        }
        if (key != null) {
            fields.putIfAbsent(key, text.substring(valueFrom).strip());
        }
        return build(fields.get("NAME"), fields.get("IBAN"), fields.get("REMI"), name, iban, "sepa-slash");
    }

    private static Cleaned build(String foundName, String foundIban, String foundDescription, String name, String iban, String pattern) {
        String counterparty = name != null ? name : blankToNull(foundName);
        String cleanIban = iban;
        if (cleanIban == null && foundIban != null) {
            String compact = foundIban.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
            cleanIban = AccountService.isValidIban(compact) ? compact : null;
        }
        return new Cleaned(counterparty, cleanIban, foundDescription == null ? "" : foundDescription, pattern);
    }

    /** "Example Gym via Example Pay" is Example Gym, as long as something readable is left. */
    private static String withoutProcessor(String counterparty) {
        if (counterparty == null) {
            return null;
        }
        Matcher m = VIA.matcher(counterparty);
        if (m.matches() && m.group(1).length() >= MIN_NAME) {
            return m.group(1);
        }
        return counterparty;
    }

    private static String collapse(String text) {
        return text == null ? "" : text.strip().replaceAll("\\s+", " ");
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text;
    }
}
