package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

/** What kind of shop a payment looks like. Fictional names only: a brand is taken from the public list itself, never written here. */
class ShopKindsTest {

    private static String kind(String code, String name, boolean toAccount, String description) {
        return ShopKinds.guess(code, name, toAccount, description).map(ShopKinds.Guess::kind).orElse(null);
    }

    private static String card(String name) {
        return kind(null, name, false, null);
    }

    private static List<String> file(String path) {
        try (InputStream in = ShopKindsTest.class.getResourceAsStream(path)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The first supermarket of the public list that fits. */
    private static String supermarket(Predicate<String> fits) {
        List<String> brands = file("/shops/brands.txt");
        int from = brands.indexOf("[supermarket]") + 1;
        return brands.subList(from, brands.size()).stream().takeWhile(line -> !line.startsWith("[")).filter(fits).findFirst().orElseThrow();
    }

    @Test
    void aKnownShopTypeOfTheBankDecidesAndAnUnknownOneIsNotUsed() {
        assertThat(ShopKinds.guess("5411", "Restaurant Example", false, null)).contains(new ShopKinds.Guess("supermarket", ShopKinds.Basis.BANK));
        assertThat(kind("3010", null, false, null)).as("an airline").isEqualTo("travel");
        assertThat(kind("3400", null, false, null)).as("a car rental").isEqualTo("car_rental");
        for (String none : new String[] {null, "", "0000", "9999", "541", "abcd"}) {
            assertThat(ShopKinds.guess(none, "Restaurant Example", false, null)).as("code " + none)
                    .contains(new ShopKinds.Guess("restaurant", ShopKinds.Basis.NAME));
        }
    }

    @Test
    void aWordInTheNameSaysTheKindInSeveralLanguagesWithOrWithoutAccents() {
        assertThat(card("Corner Grocery")).isEqualTo("supermarket");
        assertThat(card("Example Gym")).isEqualTo("sport");
        assertThat(card("Example Insurance")).isEqualTo("insurance");
        assertThat(card("RESTAURANTE EXAMPLE 12")).isEqualTo("restaurant");
        assertThat(card("Visrestaurant Example")).as("a compound word").isEqualTo("restaurant");
        assertThat(card("Café Example")).isEqualTo("restaurant");
        assertThat(card("Bäckerei Example")).isEqualTo("food_shop");
        assertThat(card("Farmacia Example")).isEqualTo("health");
        assertThat(card("Pharmacie Example")).isEqualTo("health");
        assertThat(card("Tankstation Example")).isEqualTo("fuel");
        assertThat(card("Parkeergarage Example")).isEqualTo("parking");
        assertThat(card("Belastingkantoor Example")).isEqualTo("taxes");
        assertThat(card("Example Energia S.p.A.")).as("a company form is no wellness resort").isEqualTo("energy");
    }

    @Test
    void aNameThatSaysNothingGivesNothing() {
        for (String name : List.of("Alex Sample", "Example Landlord", "Example Client BV", "Robin Example", "1234", "")) {
            assertThat(card(name)).as(name).isNull();
        }
        assertThat(card(null)).isNull();
    }

    @Test
    void aBrandCountsWithAShopNumberOrATownAfterItButToAnAccountOnlyAsTheWholeName() {
        String brand = supermarket(line -> !line.startsWith("=") && line.matches("[a-z]{6,}"));

        assertThat(card(brand)).isEqualTo("supermarket");
        assertThat(card(brand.toUpperCase(java.util.Locale.ROOT) + " 1234")).isEqualTo("supermarket");
        assertThat(card(brand + " Exampletown")).isEqualTo("supermarket");
        assertThat(kind(null, brand + " B.V.", true, null)).isEqualTo("supermarket");
        assertThat(kind(null, brand + " Example", true, null)).as("this may be a person").isNull();
        assertThat(card("Example " + brand)).as("not at the start").isNull();
    }

    @Test
    void aBrandThatIsAnEverydayWordCountsOnlyAsTheWholeName() {
        String brand = supermarket(line -> line.matches("=[a-z]{4,}")).substring(1);

        assertThat(card(brand + " 12")).isEqualTo("supermarket");
        assertThat(card(brand + " Example")).isNull();
    }

    @Test
    void theDescriptionIsReadOnlyWhenTheNameSaysNothingAndNotForShortOrGeneralWords() {
        assertThat(kind(null, "Alex Sample", true, "restaurant on Friday")).isEqualTo("restaurant");
        assertThat(kind(null, "Example Gym", false, "restaurant")).isEqualTo("sport");
        assertThat(kind(null, "Alex Sample", true, "bar shop store gas")).isNull();
    }

    @Test
    void theHabitOfTheOwnerDecidesFromTwoPaymentsElseTheNameOfTheCategory() {
        Category groceries = new Category(1, "Groceries", null, false);
        Category household = new Category(2, "Household things", null, false);
        List<Category> usable = List.of(groceries, household);
        Map<Long, Integer> habit = new LinkedHashMap<>();

        assertThat(ShopKinds.category("supermarket", habit, usable)).contains(groceries);
        habit.put(2L, 1);
        assertThat(ShopKinds.category("supermarket", habit, usable)).contains(groceries);
        assertThat(ShopKinds.category("supermarket", habit, List.of(household))).as("nothing is named like it").contains(household);
        habit.put(2L, 2);
        assertThat(ShopKinds.category("supermarket", habit, usable)).contains(household);
        assertThat(ShopKinds.category("supermarket", habit, List.of(groceries))).as("not usable").contains(groceries);
        assertThat(ShopKinds.category("supermarket", Map.of(), List.of(new Category(3, "Other", null, false)))).isEmpty();
        assertThat(ShopKinds.category("restaurant", Map.of(), List.of(new Category(4, "Food & drink", null, false)))).isPresent();
    }

    /** Every kind has its words for the owner, and the brand list uses no other kind and says where it came from. */
    @Test
    void theDataFilesFitTogether() throws IOException {
        Properties messages = new Properties();
        try (InputStream in = ShopKindsTest.class.getResourceAsStream("/messages.properties")) {
            messages.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        assertThat(ShopKinds.names()).doesNotHaveDuplicates().allSatisfy(kind -> assertThat(messages.getProperty("shop.kind." + kind)).as(kind).isNotBlank());
        assertThat(ShopKinds.names()).containsAll(ShopKinds.brandKinds());
        List<String> brands = file("/shops/brands.txt");
        assertThat(brands.getFirst()).contains("Generated by scripts/dev/brands.py from name-suggestion-index").contains("BSD-3-Clause");
        assertThat(String.join("\n", file("/shops/LICENSE-name-suggestion-index.txt"))).contains("Redistributions in binary form must reproduce");
        assertThat(brands.stream().filter(line -> !line.startsWith("#") && !line.startsWith("[")))
                .as("folded as a name is, so that it can be found").allSatisfy(line -> assertThat(ShopKinds.fold(line)).isEqualTo(line.replaceFirst("^=", "")));
    }
}
