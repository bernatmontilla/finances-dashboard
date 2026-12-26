package finances.web;

import finances.money.Regional;
import java.text.Collator;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/** The currency of the installation in words (docs/decisions/main-currency.md), read in a template as {@code @regional}. The names are Java's own. */
@Component("regional")
public class RegionalText {

    private static final String EURO = "euro";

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

    /** Every currency an installation can have, by name. */
    List<CurrencyChoice> currencies() {
        return Regional.supportedCurrencies().stream().map(code -> new CurrencyChoice(code, nameOf(code)))
                .sorted(Comparator.comparing(CurrencyChoice::name, Collator.getInstance(Locale.ENGLISH))).toList();
    }

    private static String nameOf(String code) {
        return Regional.nameOf(code, Locale.ENGLISH) + " (" + code + ")";
    }
}
