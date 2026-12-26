package finances.web;

import finances.money.Regional;
import finances.settings.RegionalService;
import java.text.Collator;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/** The currency of the installation in words (docs/decisions/main-currency.md), read in a template as {@code @regional}. The names are Java's own. */
@Component("regional")
public class RegionalText {

    private static final String EURO = "euro";
    private static final int LONG_FROM = 11;
    private static final int LONGEST_FROM = 14;

    private final RegionalService regional;

    RegionalText(RegionalService regional) {
        this.regional = regional;
    }

    /** One currency to choose: {@code Swedish Krona (SEK)}. */
    public record CurrencyChoice(String code, String name) {
    }

    /** What an amount field is asked in, between other words: {@code euro}, {@code USD}. */
    public String unit() {
        return Regional.DEFAULT_CURRENCY.equals(Regional.currency()) ? EURO : Regional.currency();
    }

    /** The currency in a sentence: {@code euro}, {@code Swedish Krona (SEK)}. */
    public String name() {
        return Regional.DEFAULT_CURRENCY.equals(Regional.currency()) ? EURO : nameOf(Regional.currency());
    }

    /**
     * The class that makes a big figure fit its card on a phone: none for a usual one ({@code €1,234.56}), and a smaller size for the long ones that a
     * currency written in letters and with small units has ({@code HUF 1,234,567.89}).
     */
    public String fit(String amount) {
        int length = amount == null ? 0 : amount.length();
        return length > LONGEST_FROM ? "longest" : length > LONG_FROM ? "long" : "";
    }

    /** Whether the owner can still choose another one. */
    public boolean canChange() {
        return regional.currencyCanChange();
    }

    /** Every currency an installation can have, by name, with the current one always among them. */
    List<CurrencyChoice> currencies() {
        return Stream.concat(Regional.supportedCurrencies().stream(), Stream.of(Regional.currency())).distinct().map(code -> new CurrencyChoice(code, nameOf(code)))
                .sorted(Comparator.comparing(CurrencyChoice::name, Collator.getInstance(Locale.ENGLISH))).toList();
    }

    private static String nameOf(String code) {
        return Regional.nameOf(code, Locale.ENGLISH) + " (" + code + ")";
    }
}
