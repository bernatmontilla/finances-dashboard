package finances.categories;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What kind of shop a payment went to, for a payee the owner has not categorised yet (docs/decisions/suggest-new-shops.md): from the shop type the
 * bank sent, else from the brand, else from a word in the name or the description. Pure: no database, nothing looked up elsewhere. The kinds, their
 * codes, words and category names are data in {@code shops/kinds.properties}; the brands are the public list {@code shops/brands.txt}.
 */
public final class ShopKinds {

    private ShopKinds() {
    }

    /** Where a kind was read: the shop type of the bank, or the name and the text of the payment. */
    public enum Basis {
        BANK, NAME
    }

    /** @param kind a kind of {@code kinds.properties}; its words for the owner are the message {@code shop.kind.<kind>} */
    public record Guess(String kind, Basis basis) {
    }

    private record Kind(String name, List<int[]> codes, List<String> words, List<String> longWords, List<String> categories) {
    }

    private record Brand(String kind, boolean wholeOnly) {
    }

    /** A word in the free text of a bank says less than one in a name: short ones and the general words for a shop do not count there. */
    private static final int LONG_WORD = 5;
    private static final String ANY_SHOP = "shop";

    private static final int LONGEST_BRAND = 6;
    private static final Pattern ACCENT = Pattern.compile("\\p{M}+");
    private static final Pattern IN_WORD = Pattern.compile("['’`.]");
    private static final Pattern NOT_A_WORD = Pattern.compile("[^a-z0-9]+");
    private static final Pattern WEB_ADDRESS = Pattern.compile("(?i)\\bwww\\.|\\.(com|[a-z]{2})\\b(?!\\.)");
    private static final Pattern NUMBER = Pattern.compile("[0-9]+");
    /** What follows a name in the books of a company and is no part of it. */
    private static final Set<String> COMPANY_FORMS = Set.of("bv", "nv", "sa", "sl", "slu", "sau", "sarl", "sas", "srl", "spa", "gmbh", "ag", "kg", "ltd",
            "limited", "inc", "lda", "oy", "online");

    private static final List<Kind> KINDS = kinds();
    private static final Map<String, Brand> BRANDS = brands();

    /**
     * The kind of shop, or empty when nothing says so.
     *
     * @param code the merchant category code of the bank, or null
     * @param name the counterparty as shown, or null
     * @param toAccount whether the payment went to an account number. It may then be a person, so only the whole name counts as a brand
     * @param description the description as shown, or null; read only when the name says nothing
     */
    public static Optional<Guess> guess(String code, String name, boolean toAccount, String description) {
        Optional<String> fromBank = ofCode(code);
        if (fromBank.isPresent()) {
            return Optional.of(new Guess(fromBank.get(), Basis.BANK));
        }
        String payee = fold(name == null ? "" : WEB_ADDRESS.matcher(name).replaceAll(" "));
        Brand whole = BRANDS.get(withoutExtras(payee));
        if (whole != null) {
            return named(whole.kind());
        }
        Optional<String> leading = toAccount ? Optional.empty() : leadingBrand(payee, 2);
        if (leading.isEmpty()) {
            leading = ofWords(withoutExtras(payee), false);
        }
        if (leading.isEmpty() && !toAccount) {
            leading = leadingBrand(payee, 1);
        }
        if (leading.isEmpty()) {
            leading = ofWords(fold(description), true);
        }
        return leading.flatMap(ShopKinds::named);
    }

    /**
     * The category to suggest for a kind: the owner's own habit when it is one (at least two payments), else the category whose name fits the kind
     * best, else what the owner chose once.
     *
     * @param habit how many payments of this kind have each category, most recent payment first
     * @param usable the categories that may be suggested: not archived and of the right scope
     */
    static Optional<Category> category(String kind, Map<Long, Integer> habit, Collection<Category> usable) {
        Category most = null;
        int count = 0;
        for (Map.Entry<Long, Integer> entry : habit.entrySet()) {
            Optional<Category> category = usable.stream().filter(c -> c.id() == entry.getKey()).findFirst();
            if (category.isPresent() && entry.getValue() > count) {
                most = category.get();
                count = entry.getValue();
            }
        }
        if (count >= 2) {
            return Optional.of(most);
        }
        for (String name : KINDS.stream().filter(k -> k.name().equals(kind)).findFirst().map(Kind::categories).orElse(List.of())) {
            for (Category category : usable) {
                if (fold(category.name()).equals(name)) {
                    return Optional.of(category);
                }
            }
        }
        return Optional.ofNullable(most);
    }

    /** Every kind, in the order they are tried. */
    static List<String> names() {
        return KINDS.stream().map(Kind::name).toList();
    }

    /** The kinds the brand list uses. */
    static Set<String> brandKinds() {
        return BRANDS.values().stream().map(Brand::kind).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private static Optional<Guess> named(String kind) {
        return Optional.of(new Guess(kind, Basis.NAME));
    }

    private static Optional<String> ofCode(String code) {
        if (code == null || !code.strip().matches("[0-9]{4}")) {
            return Optional.empty();
        }
        int number = Integer.parseInt(code.strip());
        return KINDS.stream().filter(k -> k.codes().stream().anyMatch(range -> range[0] <= number && number <= range[1])).map(Kind::name).findFirst();
    }

    /** The kind of the longest brand of at least this many words that the name starts with. */
    private static Optional<String> leadingBrand(String payee, int atLeast) {
        String[] words = payee.split(" ");
        for (int length = Math.min(words.length, LONGEST_BRAND); length >= atLeast; length--) {
            Brand brand = BRANDS.get(String.join(" ", Arrays.copyOf(words, length)));
            if (brand != null && !brand.wholeOnly()) {
                return Optional.of(brand.kind());
            }
        }
        return Optional.empty();
    }

    private static Optional<String> ofWords(String text, boolean freeText) {
        if (text.isEmpty()) {
            return Optional.empty();
        }
        String spaced = " " + text + " ";
        return KINDS.stream().filter(k -> !(freeText && k.name().equals(ANY_SHOP)))
                .filter(k -> (freeText ? k.longWords() : k.words()).stream().anyMatch(spaced::contains)).map(Kind::name).findFirst();
    }

    /** The name without shop numbers and company forms at its end. */
    private static String withoutExtras(String payee) {
        List<String> words = new ArrayList<>(List.of(payee.split(" ")));
        while (words.size() > 1 && (NUMBER.matcher(words.getLast()).matches() || COMPANY_FORMS.contains(words.getLast()))) {
            words.removeLast();
        }
        return String.join(" ", words);
    }

    /** Lower case, no accents, only letters and digits with one space between the words. {@code scripts/dev/brands.py} writes the brands the same way. */
    static String fold(String text) {
        if (text == null) {
            return "";
        }
        String plain = text.toLowerCase(Locale.ROOT).replace("ß", "ss").replace("ø", "o").replace("æ", "ae").replace("œ", "oe").replace("ł", "l");
        plain = ACCENT.matcher(Normalizer.normalize(plain, Normalizer.Form.NFD)).replaceAll("");
        return NOT_A_WORD.matcher(IN_WORD.matcher(plain).replaceAll("")).replaceAll(" ").strip();
    }

    // ----- the data files

    private static List<Kind> kinds() {
        Properties file = new Properties();
        try (InputStream in = resource("/shops/kinds.properties")) {
            file.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("shops/kinds.properties cannot be read", e);
        }
        return Arrays.stream(file.getProperty("kinds").split("\\s+")).map(name -> {
            List<int[]> codes = Arrays.stream(file.getProperty(name + ".codes").split("\\s+")).map(ShopKinds::range).toList();
            List<String> words = List.of(file.getProperty(name + ".words").split("\\s+"));
            return new Kind(name, codes, words.stream().map(ShopKinds::word).toList(),
                    words.stream().filter(w -> w.replace("*", "").length() >= LONG_WORD).map(ShopKinds::word).toList(),
                    Arrays.stream(file.getProperty(name + ".categories").split("\\s+")).map(c -> fold(c.replace('_', ' '))).toList());
        }).toList();
    }

    private static int[] range(String text) {
        String[] ends = text.split("-");
        return new int[] {Integer.parseInt(ends[0]), Integer.parseInt(ends[ends.length - 1])};
    }

    /** The text to look for in a name with a space around it: a side without {@code *} has to be the end of a word. */
    private static String word(String text) {
        String word = text.replace("*", "").replace('_', ' ');
        return (text.startsWith("*") ? "" : " ") + word + (text.endsWith("*") ? "" : " ");
    }

    private static Map<String, Brand> brands() {
        try (InputStream in = resource("/shops/brands.txt")) {
            Map<String, Brand> brands = new HashMap<>();
            String kind = null;
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList()) {
                if (line.startsWith("[")) {
                    kind = line.substring(1, line.length() - 1);
                } else if (!line.startsWith("#")) {
                    boolean wholeOnly = line.startsWith("=");
                    brands.put(wholeOnly ? line.substring(1) : line, new Brand(kind, wholeOnly));
                }
            }
            return Map.copyOf(brands);
        } catch (IOException e) {
            throw new IllegalStateException("shops/brands.txt cannot be read", e);
        }
    }

    private static InputStream resource(String path) {
        InputStream in = ShopKinds.class.getResourceAsStream(path);
        if (in == null) {
            throw new IllegalStateException(path + " is missing");
        }
        return in;
    }
}
