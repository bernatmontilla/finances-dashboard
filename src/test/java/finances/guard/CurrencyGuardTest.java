package finances.guard;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** The application never assumes the euro (docs/decisions/main-currency.md): the installation's currency is {@code Regional.currency()}. */
class CurrencyGuardTest {

    private static final Path MAIN = Path.of("src", "main", "java");
    /** Where the default is defined. */
    private static final Set<String> MAY_NAME_IT = Set.of("Money.java", "Regional.java");
    private static final Pattern EURO = Pattern.compile("Money\\.eur\\(|Money::eur\\b|Money\\.EUR\\b|[\"']EUR[\"']|€");
    private static final Pattern INSERT = Pattern.compile("insert (?:or \\w+ )?into (account|balance|transactions|reservation|fixed_cost|fixed_cost_proposal|income_source"
            + "|income_proposal|budget|investment_flow|savings_goal|debt_terms|business_fixed_cost)\\s*\\(([^)]*)\\)", Pattern.CASE_INSENSITIVE);

    static List<String> problems(String name, String code) {
        List<String> found = new ArrayList<>();
        // A comment may give an amount as an example.
        String withoutComments = code.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)//.*$", "");
        Matcher euro = EURO.matcher(withoutComments);
        while (!MAY_NAME_IT.contains(name) && euro.find()) {
            found.add(name + ": " + euro.group() + " assumes the euro; use Money.ofCents or Regional.currency()");
        }
        Matcher insert = INSERT.matcher(code);
        while (insert.find()) {
            if (!insert.group(2).contains("currency")) {
                found.add(name + ": an insert into " + insert.group(1) + " leaves out the currency, so it would store the column's default");
            }
        }
        return found;
    }

    @Test
    void theApplicationNamesNoCurrencyOfItsOwn() throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                found.addAll(problems(file.getFileName().toString(), Files.readString(file)));
            }
        }
        assertThat(found).isEmpty();
    }

    @Test
    void theGuardFindsWhatItIsMeantToFind() {
        assertThat(problems("A.java", "Money.eur(1); x = \"EUR\"; \"insert into balance (account_id, amount_cents) values (1, 2)\"")).hasSize(3);
        assertThat(problems("A.java", "/** {@code €1.00} */ Money.ofCents(1); // €\n\"insert into balance (account_id,\n currency) values\"")).isEmpty();
    }
}
