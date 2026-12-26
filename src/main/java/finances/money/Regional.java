package finances.money;

import java.util.Collections;
import java.util.Currency;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * What is the same for every amount and every page of one installation: its currency ({@code docs/decisions/main-currency.md}) and its language
 * ({@code docs/decisions/languages.md}). An installation has exactly one of each, so they are held here once instead of being handed to every calculation. The database is where it is kept; {@code finances.settings.RegionalService} is the
 * only one that writes it here (at start-up, on every page and when the owner changes it). Until then, and in tests of a calculation, it is the euro in English.
 */
public final class Regional {

    /** The currency of an installation whose owner chose nothing. */
    public static final String DEFAULT_CURRENCY = Money.EUR;

    /**
     * The currencies an installation can have: what a country uses today, with two decimals. An amount is whole hundredths everywhere ({@link Money}),
     * so a currency without decimals (the yen) or with three (the Kuwaiti dinar) would be shown wrong and is not offered.
     */
    private static final Set<String> SUPPORTED = supportedCodes();

    private static volatile String currency = DEFAULT_CURRENCY;
    private static volatile Language language = Language.ENGLISH;

    private Regional() {
    }

    /** The ISO 4217 code of the installation's currency. */
    public static String currency() {
        return currency;
    }

    /** Takes over what the installation's database says. */
    public static void useCurrency(String code) {
        if (!canBeShown(code)) {
            throw new UnsupportedCurrencyException();
        }
        currency = code;
    }

    /** The language every page, message and amount is written in. */
    public static Language language() {
        return language;
    }

    /** {@link #language()} for what Java names or writes itself: months, countries, currencies. */
    public static Locale locale() {
        return language.locale();
    }

    /** Takes over what the installation's database says. */
    public static void useLanguage(Language chosen) {
        language = chosen;
    }

    /**
     * Whether amounts in this currency can be shown: a real one with two decimals. Wider than {@link #supportedCurrencies()}, because a country can leave
     * its currency (and Java's list follows) while the amounts of an installation stay in it.
     */
    public static boolean canBeShown(String code) {
        try {
            return code != null && Currency.getInstance(code).getDefaultFractionDigits() == 2;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** The codes an owner can choose from, in alphabetical order. */
    public static Set<String> supportedCurrencies() {
        return SUPPORTED;
    }

    /** What Java calls the currency in this language: {@code Swedish Krona}. */
    public static String nameOf(String code, Locale language) {
        return Currency.getInstance(code).getDisplayName(language);
    }

    private static Set<String> supportedCodes() {
        Set<String> codes = new TreeSet<>();
        for (String country : Locale.getISOCountries()) {
            Currency used = Currency.getInstance(Locale.of("", country));
            if (used != null && used.getDefaultFractionDigits() == 2) {
                codes.add(used.getCurrencyCode());
            }
        }
        codes.add(DEFAULT_CURRENCY);
        return Collections.unmodifiableSet(codes);
    }
}
