package finances.money;

import java.util.Collection;
import java.util.Currency;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * An amount: whole cents as a {@code long} plus a currency. Only the installation's own currency exists ({@link Regional}, AGENTS.md,
 * hard rule 8); no {@code double}, {@code float} or decimal arithmetic anywhere in here.
 */
public record Money(long cents, String currency) {

    public static final String EUR = "EUR";

    private static final char NO_BREAK_SPACE = '\u00A0';

    public Money {
        if (!Regional.currency().equals(currency)) {
            throw new UnsupportedCurrencyException();
        }
        if (cents == Long.MIN_VALUE) {
            // Math.abs has no answer for it, so formatting could not be right.
            throw new AmountFormatException(AmountFormatException.Reason.TOO_LARGE);
        }
    }

    /** An amount in the installation's currency. */
    public static Money ofCents(long cents) {
        return new Money(cents, Regional.currency());
    }

    /** An amount in euro, whatever the installation's currency is: for tests. The application uses {@link #ofCents} ({@code CurrencyGuardTest}). */
    public static Money eur(long cents) {
        return new Money(cents, EUR);
    }

    public static Money of(long cents, String currency) {
        return new Money(cents, currency);
    }

    public static Money zero() {
        return ofCents(0);
    }

    public static Money sum(Collection<Money> amounts) {
        long total = 0;
        for (Money amount : amounts) {
            total = Math.addExact(total, amount.cents);
        }
        return ofCents(total);
    }

    public Money plus(Money other) {
        return ofCents(Math.addExact(cents, other.cents));
    }

    public Money minus(Money other) {
        return ofCents(Math.subtractExact(cents, other.cents));
    }

    public Money negate() {
        return ofCents(-cents);
    }

    public boolean isNegative() {
        return cents < 0;
    }

    public boolean isZero() {
        return cents == 0;
    }

    /**
     * The amount as the installation's language writes it: {@code €1,234.56}, {@code € 1.234,56}, {@code 1.234,56 €}. A minus always comes first
     * ({@code -€12.34}), and a currency without a sign of its own keeps a space: {@code SEK 1,234.56}.
     */
    public String format() {
        Language language = Regional.language();
        long absolute = Math.abs(cents);
        String units = Long.toString(absolute / 100);
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < units.length(); i++) {
            if (i > 0 && (units.length() - i) % 3 == 0) {
                digits.append(language.grouping());
            }
            digits.append(units.charAt(i));
        }
        long fraction = absolute % 100;
        digits.append(language.decimal()).append(fraction < 10 ? "0" : "").append(fraction);
        // English, so one currency has one sign in every language; an installation has only one currency, so "$" needs no country before it.
        String symbol = Currency.getInstance(currency).getSymbol(Locale.ENGLISH);
        // The space is one that does not break, so an amount stays on one line.
        String space = language.spaced() || Character.isLetter(symbol.charAt(symbol.length() - 1)) ? String.valueOf(NO_BREAK_SPACE) : "";
        return (cents < 0 ? "-" : "") + (language.symbolLast() ? digits + space + symbol : symbol + space + digits);
    }

    /** The amount as it stands in a field to change: {@link #plain()} with the decimal separator of the language ({@code 1234,56}). */
    public String typed() {
        return Regional.language().decimalText(plain());
    }

    /**
     * {@link #format()} for a sentence on a page: a word joiner (U+2060, not visible) keeps the minus sign on the line of its amount. A browser may break a
     * line after a minus, and the amount on the next line then reads as a positive one (issue #871).
     */
    public String inText() {
        return inText(format());
    }

    /** {@link #inText()} for an amount that is already written out. */
    public static String inText(String formatted) {
        return formatted.startsWith("-") ? "-\u2060" + formatted.substring(1) : formatted;
    }

    /** The amount for a file another tool reads: a plain decimal with a point, two decimals, no grouping and no symbol ({@code -1234.56}). */
    public String plain() {
        long absolute = Math.abs(cents);
        long fraction = absolute % 100;
        return (cents < 0 ? "-" : "") + absolute / 100 + "." + (fraction < 10 ? "0" : "") + fraction;
    }

    /**
     * Reads a typed amount: {@code 1234,56}, {@code 1.234,56}, {@code 1234.56}, {@code 1,234.56}.
     * An optional sign in front. When both separators appear, the last one is the decimal
     * separator. One separator followed by three digits ({@code 1,234}) could be thousands or
     * decimals and is refused, never guessed (after a leading zero it cannot be thousands, so it
     * is simply too many decimals).
     */
    public static Money parse(String input) {
        if (input == null || input.isBlank()) {
            throw new AmountFormatException(AmountFormatException.Reason.EMPTY);
        }
        String text = input.strip();
        boolean negative = false;
        if (text.charAt(0) == '-' || text.charAt(0) == '+') {
            negative = text.charAt(0) == '-';
            text = text.substring(1);
        }
        if (text.isEmpty() || !isDigit(text.charAt(0)) || !isDigit(text.charAt(text.length() - 1))) {
            throw notANumber();
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!isDigit(c) && c != ',' && c != '.') {
                throw notANumber();
            }
        }

        int last = Math.max(text.lastIndexOf(','), text.lastIndexOf('.'));
        String whole = text;
        String fraction = "";
        if (last >= 0) {
            char separator = text.charAt(last);
            char other = separator == ',' ? '.' : ',';
            boolean repeated = text.indexOf(separator) != last;
            boolean otherPresent = text.indexOf(other) >= 0;
            String before = text.substring(0, last);
            String after = text.substring(last + 1);
            if (otherPresent) {
                // "1.234,56" / "1,234.56": the last separator is the decimal one.
                if (repeated || !validGrouping(before, other)) {
                    throw notANumber();
                }
                whole = before.replace(String.valueOf(other), "");
                fraction = after;
            } else if (repeated) {
                // "1.234.567": the same separator twice can only be grouping.
                if (!validGrouping(text, separator)) {
                    throw notANumber();
                }
                whole = text.replace(String.valueOf(separator), "");
            } else if (after.length() == 3 && before.length() <= 3 && !before.startsWith("0")) {
                throw new AmountFormatException(AmountFormatException.Reason.AMBIGUOUS);
            } else {
                whole = before;
                fraction = after;
            }
        }
        if (fraction.length() > 2) {
            throw new AmountFormatException(AmountFormatException.Reason.TOO_MANY_DECIMALS);
        }
        try {
            long units = 0;
            for (int i = 0; i < whole.length(); i++) {
                units = Math.addExact(Math.multiplyExact(units, 10L), whole.charAt(i) - '0');
            }
            long hundredths = fraction.isEmpty() ? 0 : (fraction.charAt(0) - '0') * 10L;
            if (fraction.length() == 2) {
                hundredths += fraction.charAt(1) - '0';
            }
            long cents = Math.addExact(Math.multiplyExact(units, 100L), hundredths);
            return ofCents(negative ? -cents : cents);
        } catch (ArithmeticException e) {
            throw new AmountFormatException(AmountFormatException.Reason.TOO_LARGE);
        }
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static AmountFormatException notANumber() {
        return new AmountFormatException(AmountFormatException.Reason.NOT_A_NUMBER);
    }

    /** One to three digits, then groups of exactly three, split by {@code separator}. */
    private static boolean validGrouping(String text, char separator) {
        String[] groups = text.split(Pattern.quote(String.valueOf(separator)), -1);
        for (int i = 0; i < groups.length; i++) {
            String group = groups[i];
            boolean sizeOk = i == 0 ? group.length() >= 1 && group.length() <= 3 : group.length() == 3;
            if (!sizeOk) {
                return false;
            }
            for (int j = 0; j < group.length(); j++) {
                if (!isDigit(group.charAt(j))) {
                    return false;
                }
            }
        }
        return true;
    }
}
