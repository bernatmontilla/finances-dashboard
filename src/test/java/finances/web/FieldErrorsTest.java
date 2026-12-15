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
    void theFieldOfAKeyIsAskedOfTheFormThatWasPosted() {
        assertThat(FieldErrors.field("reservation", "error.reservation.due_date_invalid")).isEqualTo("due");
        assertThat(FieldErrors.field("reservation-reserved", "error.reservation.reserved_out_of_range")).isEqualTo("setReserved");
        assertThat(FieldErrors.field("balance", "error.amount.ambiguous")).isEqualTo("amount");
        assertThat(FieldErrors.field("flow", "error.amount.ambiguous")).isEqualTo("flowAmount");
        assertThat(FieldErrors.field("flow-edit", "error.amount.ambiguous")).isEqualTo("amount");
        assertThat(FieldErrors.field("income", "error.account.iban_invalid")).isEqualTo("iban");
        assertThat(FieldErrors.field("offer", "error.rule.text_too_long.hint")).isEqualTo("offer-hint");
        assertThat(FieldErrors.field("import", "error.import.confirmation_required")).isEqualTo("confirmDuplicates");
    }

    @Test
    void theMergeAndWriteOffFormsNameTheirOneField() {
        assertThat(FieldErrors.field("merge", "error.category.same_category")).isEqualTo("target");
        assertThat(FieldErrors.field("merge", "error.category.archived")).isEqualTo("target");
        assertThat(FieldErrors.field("merge", "error.category.scope_conflict")).isEqualTo("target");
        assertThat(FieldErrors.field("merge", "error.rule.unknown_category")).isEqualTo("target");
        assertThat(FieldErrors.field("merge", "error.category.in_use")).isNull();
        assertThat(FieldErrors.field("write-off", "error.writeoff.category")).isEqualTo("writeoff-category");
        assertThat(FieldErrors.field("write-off", "error.writeoff.already")).isNull();
        assertThat(FieldErrors.field("account", "error.account.name_required")).isEqualTo("name");
        assertThat(FieldErrors.field("account", "error.account.not_bookkeeping")).isNull();
        assertThat(FieldErrors.field("income", "error.income.not_built_in")).isNull();
    }

    @Test
    void aRefusalOfTheWholeFormAnUnknownFormOrNoKeyHasNoField() {
        assertThat(FieldErrors.field("balance", "error.account.archived")).isNull();
        assertThat(FieldErrors.field("offer", "error.rule.too_broad")).isNull();
        assertThat(FieldErrors.field("import", "error.import.mapping_invalid")).isNull();
        assertThat(FieldErrors.field("no-such-form", "error.account.name_required")).isNull();
        assertThat(FieldErrors.field("account", null)).isNull();
    }

    @Test
    void everyStartTheFormsNameMatchesAMessage() throws IOException {
        Properties messages = new Properties();
        try (InputStream in = getClass().getResourceAsStream("/messages.properties")) {
            messages.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }

        FieldErrors.formStarts().forEach((form, starts) -> assertThat(starts).as(form).isNotEmpty().allSatisfy(start -> assertThat(messages.stringPropertyNames())
                .as(form + ": " + start).anyMatch(key -> key.startsWith(start))));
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
