package finances.money;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.ResourceBundle;

/**
 * A language the dashboard can be shown in ({@code docs/decisions/languages.md}), with the way it writes an amount. The texts are in
 * {@code messages.properties} (English) and one {@code messages_<code>.properties} for each other language; {@code LanguageGuardTest} keeps them equal.
 */
public enum Language {

    /** {@code €1,234.56} */
    ENGLISH("en", '.', ',', false, false),
    /** {@code € 1.234,56} */
    DUTCH("nl", ',', '.', true, false),
    /** {@code 1.234,56 €} */
    SPANISH("es", ',', '.', true, true);

    private final String code;
    private final Locale locale;
    private final char decimal;
    private final char grouping;
    private final boolean spaced;
    private final boolean symbolLast;

    Language(String code, char decimal, char grouping, boolean spaced, boolean symbolLast) {
        this.code = code;
        this.locale = Locale.of(code);
        this.decimal = decimal;
        this.grouping = grouping;
        this.spaced = spaced;
        this.symbolLast = symbolLast;
    }

    /** What is stored and what the page says it is written in: {@code nl}. */
    public String code() {
        return code;
    }

    public Locale locale() {
        return locale;
    }

    /** Between the whole part and the decimals. */
    public char decimal() {
        return decimal;
    }

    /** Between the thousands. */
    public char grouping() {
        return grouping;
    }

    /** Whether a space stands between the digits and a sign such as {@code €}; beside letters there always is one. */
    public boolean spaced() {
        return spaced;
    }

    /** Whether the sign of the currency comes after the digits. */
    public boolean symbolLast() {
        return symbolLast;
    }

    /** A plain decimal ({@code -1234.56}, {@code 2.565}) as this language writes it, without grouping: for a field and a rate. */
    public String decimalText(String plain) {
        return plain.replace('.', decimal);
    }

    /**
     * The text of {@code key} in this language, for code that runs outside a page. English is the file without a language in its name: asked for as
     * "en" it would fall back to the language of the machine.
     */
    public String text(String key) {
        return ResourceBundle.getBundle("messages", this == ENGLISH ? Locale.ROOT : locale).getString(key);
    }

    /** The language with this code; empty for anything else. */
    public static Optional<Language> of(String code) {
        return Arrays.stream(values()).filter(language -> language.code.equals(code)).findFirst();
    }
}
