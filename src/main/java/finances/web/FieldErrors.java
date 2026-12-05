package finances.web;

import java.util.Map;

/**
 * Which field of a form a refusal belongs to (issue #316): the page marks that field (an error beside it, {@code aria-invalid}) and links to it from the
 * box on top. A refusal about the form as a whole belongs to no field.
 *
 * <p>The controller asks only for the form that was posted: a key that two forms can raise (a name already taken, when adding and when renaming) names a
 * field of the add form, and the controllers of the other forms leave the field out.
 */
final class FieldErrors {

    private static final Map<String, String> FIELDS = Map.ofEntries(
            Map.entry("error.rule.text_too_long.counterparty", "counterparty"),
            Map.entry("error.rule.text_too_long.words", "words"),
            Map.entry("error.rule.text_too_long.hint", "hint"),
            Map.entry("error.rule.iban_invalid", "iban"),
            Map.entry("error.rule.unknown_account", "account"),
            Map.entry("error.rule.unknown_category", "category"),
            Map.entry("error.rule.direction", "direction"),
            Map.entry("error.category.scope_conflict.scope", "scope"),
            Map.entry("error.category.scope_conflict.account", "account"),
            Map.entry("error.category.name_required", "name"),
            Map.entry("error.category.name_too_long", "name"),
            Map.entry("error.category.name_taken", "name"),
            Map.entry("error.ownIban.invalid", "iban"),
            Map.entry("error.ownIban.taken", "iban"),
            Map.entry("error.ownIban.account", "iban"),
            Map.entry("error.ownIban.name", "name"),
            Map.entry("error.ownIban.nameLong", "name"),
            Map.entry("error.ownIban.scope", "scope"),
            Map.entry("backup.error.not_a_backup", "file"),
            Map.entry("backup.error.damaged", "file"),
            Map.entry("backup.error.newer_format", "file"),
            Map.entry("backup.error.newer_schema", "file"),
            Map.entry("backup.error.unknown_upload", "file"));

    private FieldErrors() {
    }

    /** The id of the field the refusal belongs to, or null when it belongs to the form as a whole (or is not known). */
    static String field(String errorKey) {
        return errorKey == null ? null : FIELDS.get(errorKey);
    }

    /** Every key that names a field, for the test that each exists in the messages. */
    static java.util.Set<String> keys() {
        return FIELDS.keySet();
    }
}
