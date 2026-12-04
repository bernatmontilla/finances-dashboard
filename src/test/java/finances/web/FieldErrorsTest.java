package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/** Which field a refusal belongs to (issue #316): pure, no web layer. */
class FieldErrorsTest {

    @Test
    void theFieldOfEachKeyIsTheOneItsFormUses() {
        Map<String, String> expected = Map.ofEntries(
                Map.entry("error.rule.text_too_long.counterparty", "counterparty"),
                Map.entry("error.rule.text_too_long.words", "words"),
                Map.entry("error.rule.iban_invalid", "iban"),
                Map.entry("error.rule.unknown_account", "account"),
                Map.entry("error.rule.unknown_category", "category"),
                Map.entry("error.rule.direction", "direction"),
                Map.entry("error.category.scope_conflict.scope", "scope"),
                Map.entry("error.category.scope_conflict.account", "account"),
                Map.entry("error.ownIban.invalid", "iban"),
                Map.entry("error.ownIban.taken", "iban"),
                Map.entry("error.ownIban.account", "iban"),
                Map.entry("error.ownIban.name", "name"),
                Map.entry("error.ownIban.nameLong", "name"),
                Map.entry("error.ownIban.scope", "scope"),
                Map.entry("backup.error.not_a_backup", "file"),
                Map.entry("backup.error.damaged", "file"));

        expected.forEach((key, field) -> assertThat(FieldErrors.field(key)).as(key).isEqualTo(field));
    }

    @Test
    void aRefusalOfTheWholeFormOrAnUnknownKeyHasNoField() {
        for (String key : new String[] {"error.rule.no_match_field", "error.rule.too_broad", "error.rule.not_matching_source", "error.category.in_use",
                "backup.error.busy", "backup.error.not_confirmed", "no.such.key", ""}) {
            assertThat(FieldErrors.field(key)).as(key).isNull();
        }
        assertThat(FieldErrors.field(null)).isNull();
    }

    @Test
    void everyKeyTheMapNamesExistsInTheMessages() throws IOException {
        Properties messages = new Properties();
        try (InputStream in = getClass().getResourceAsStream("/messages.properties")) {
            messages.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }

        assertThat(FieldErrors.keys()).isNotEmpty().allSatisfy(key -> assertThat(messages.getProperty(key)).as(key).isNotBlank());
    }
}
