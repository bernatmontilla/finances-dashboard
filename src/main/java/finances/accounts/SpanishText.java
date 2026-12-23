package finances.accounts;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Who was paid, from the texts Spanish banks put in the description of a card purchase, a transfer, a Bizum and a direct debit
 * (docs/decisions/spanish-bank-texts.md). Part of {@link CleanText}, under the same rules: pure code, the first pattern that
 * matches wins, and a text that names nobody for sure is left as delivered. Only the counterparty is read: the description stays
 * whole, because a rule on its words may be what gives such a row its category.
 */
final class SpanishText {

    private static final int MIN_NAME = 2;
    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    private static final String BOUGHT_IN = "^(?:COMPRA(?: INTERNET)?|PAGO M[OÓ]VIL|PAGO CON TARJETA|TRANSACCI[OÓ]N CONTACTLESS) EN ";
    private static final String RECEIPT_NUMBER = ",? (?:N(?:[º°]|\\.|[UÚ]M\\.?) ?RECIBO|REF)\\b.*";

    /** {@code COMPRA EN <shop>, <town>, TARJ. :*1234 …}: the town is the last part before the card. */
    private static final Pattern CARD_IN_TOWN = Pattern.compile(BOUGHT_IN + "(.+?)(?:,[^,]*)?,\\s*(?:CON LA )?TARJ(?:ETA|\\.).*$", FLAGS);
    private static final Pattern CARD_IN = Pattern.compile(BOUGHT_IN + "(.+)$", FLAGS);
    /** {@code COMPRA TARJ. 1234XXXXXXXX5678 12.09 <shop>-<town>}: a town only follows the long card number. */
    private static final Pattern CARD_NUMBER_FIRST = Pattern.compile(
            "^COMPRA TARJ(?:ETA|\\.) [\\dX*]{4}(?: ?[\\dX*]{4}){2,3}(?: \\d{2}[./]\\d{2})?(?: (.+?)(?:-[^-]*)?)?$", FLAGS);
    private static final Pattern CARD_FIRST = Pattern.compile("^COMPRA TARJ(?:ETA|\\.)(?: \\*?\\d{4})?(?: (.+))?$", FLAGS);

    /** Words that are always followed by a person or a company. */
    private static final Pattern TO_SOMEONE = Pattern.compile(
            "^(?:TRANSFERENCIA(?: INMEDIATA)? A FAVOR DE|BIZUM (?:A FAVOR DE|ENVIADO A|RECIBIDO DE|DE|A)) (.+?)(?:,? (?:CONCEPTO|REF)\\b.*)?$", FLAGS);
    /** {@code TRANSFERENCIA DE} may also be followed by a kind of transfer, so it counts only with the rest of the bank's own form behind it. */
    private static final Pattern TRANSFER_FROM = Pattern.compile("^TRANSFERENCIA(?: INMEDIATA)? (?:DE|A) (.+?)(?:, \\.|,? CONCEPTO\\b.*)$", FLAGS);

    private static final Pattern DEBIT = Pattern.compile("^ADEUDO RECIBO (?:DE )?(.+?)(?:" + RECEIPT_NUMBER + ")?$", FLAGS);
    private static final Pattern DEBIT_NUMBERED = Pattern.compile("^RECIBO (?:DE )?(.+?)" + RECEIPT_NUMBER + "$", FLAGS);

    /** What a name never holds: the card, a masked number, a date, a fee. Then the text is a form not known here, and its rest is no name. */
    private static final Pattern NOT_A_NAME = Pattern.compile("\\bTARJ|\\bCOMISI[OÓ]N\\b|[X*]{3}|\\*\\d{3}|\\b\\d{1,2}[/.-]\\d{1,2}\\b", FLAGS);
    /** Words that stand where a name would, for the owner's own money or for nobody. */
    private static final Pattern NOBODY = Pattern.compile("^(?:SU FAVOR|(?:SU |MI |LA |OTRA )?(?:CUENTAS?|AHORROS?)|N[OÓ]MINA|EFECTIVO|PR[EÉ]STAMO|FONDOS?)\\b.*$", FLAGS);

    private SpanishText() {
    }

    /** The text with who was paid, or null when it is none of these forms or names nobody for sure. */
    static Cleaned read(String text, String name, String iban) {
        Cleaned read = named(text, name, iban, "es-card", CARD_IN_TOWN, CARD_IN, CARD_NUMBER_FIRST, CARD_FIRST);
        if (read == null) {
            read = named(text, name, iban, "es-transfer", TO_SOMEONE, TRANSFER_FROM);
        }
        return read != null ? read : named(text, name, iban, "es-debit", DEBIT, DEBIT_NUMBERED);
    }

    /** What the first of the patterns that matches gives; a later one is not tried, because it would read less of the same text. */
    private static Cleaned named(String text, String name, String iban, String code, Pattern... patterns) {
        for (Pattern pattern : patterns) {
            Matcher m = pattern.matcher(text);
            if (m.matches()) {
                String found = m.group(1) == null ? "" : m.group(1).strip();
                boolean someone = found.length() >= MIN_NAME && !NOT_A_NAME.matcher(found).find() && !NOBODY.matcher(found).matches();
                return someone ? new Cleaned(name != null ? name : found, iban, text, code) : null;
            }
        }
        return null;
    }
}
