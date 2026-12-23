package finances.web;

import java.util.List;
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

    /** A message key, or the start of one, and the field it belongs to. */
    private record Prefix(String start, String field) {
    }

    private static Prefix p(String start, String field) {
        return new Prefix(start, field);
    }

    /**
     * The other forms (issue #651): per form, the first entry whose start the key begins with names the field. A key that is not listed (a refusal of the
     * form as a whole, such as a missing account) belongs to no field. Ids are the ids of the inputs on the page.
     */
    private static final Map<String, List<Prefix>> FORMS = Map.ofEntries(
            Map.entry("account", List.of(p("error.account.name_", "name"), p("error.account.invalid_scope", "scope"), p("error.account.invalid_kind", "kind"),
                    p("error.account.kind_change_", "kind"), p("error.account.invalid_source", "source"), p("error.account.iban_", "iban"))),
            Map.entry("balance", List.of(p("error.account.date_", "date"), p("error.account.debt_negative", "amount"), p("error.amount.", "amount"))),
            Map.entry("flow", List.of(p("error.investment.invalid_direction", "flowDirection"), p("error.investment.amount_", "flowAmount"),
                    p("error.investment.total_too_large", "flowAmount"), p("error.investment.date_", "flowDate"), p("error.amount.", "flowAmount"))),
            Map.entry("flow-edit", List.of(p("error.investment.invalid_direction", "direction"), p("error.investment.amount_", "amount"),
                    p("error.investment.total_too_large", "amount"), p("error.investment.date_", "date"), p("error.amount.", "amount"))),
            Map.entry("terms", List.of(p("error.debt.kind_", "termsKind"), p("error.debt.invalid_kind", "termsKind"), p("error.debt.date_", "termsFrom"),
                    p("error.debt.rate_", "termsRate"), p("error.debt.paym", "termsMonthly"), p("error.debt.pause_not_general", "termsMonthly"),
                    p("error.amount.", "termsMonthly"))),
            Map.entry("terms-edit", List.of(p("error.debt.date_", "from"), p("error.debt.rate_", "rate"), p("error.debt.paym", "monthly"),
                    p("error.debt.pause_not_general", "monthly"), p("error.amount.", "monthly"))),
            Map.entry("lender", List.of(p("error.debt.lender_iban_invalid", "lenderIban"), p("error.debt.lender_too_long", "lenderName"))),
            Map.entry("reservation", List.of(p("error.reservation.name_", "name"), p("error.reservation.invalid_scope", "scope"),
                    p("error.reservation.amount_", "amount"), p("error.reservation.due_date_", "due"), p("error.reservation.reserved_out_of_range", "reserved"))),
            Map.entry("reservation-reserved", List.of(p("error.reservation.reserved_out_of_range", "setReserved"), p("error.reservation.due_not_settable", "setReserved"),
                    p("error.amount.", "setReserved"))),
            Map.entry("fixed-cost", List.of(p("error.fixedcost.name_", "name"), p("error.fixedcost.invalid_scope", "scope"), p("error.fixedcost.invalid_rhythm", "rhythm"),
                    p("error.fixedcost.amount_", "amount"), p("error.fixedcost.first_due_", "firstDue"), p("error.fixedcost.counterparty_", "counterparty"),
                    p("error.fixedcost.account_", "account"), p("error.fixedcost.category_", "category"), p("error.amount.", "amount"))),
            Map.entry("income", List.of(p("error.income.name_", "name"), p("error.income.invalid_kind", "kind"), p("error.income.kind_fixed", "kind"),
                    p("error.income.amount_", "amount"), p("error.income.invalid_rhythm", "rhythm"), p("error.income.first_due_", "firstDue"),
                    p("error.income.end_", "endedOn"), p("error.income.payer_", "payer"), p("error.account.iban_", "iban"))),
            Map.entry("goal", List.of(p("error.goal.name_", "name"), p("error.goal.target_", "target"), p("error.goal.date_", "date"), p("error.goal.share_", "share"),
                    p("error.goal.whole_balance_", "share"), p("error.goal.other_goal_has_whole_balance", "share"), p("error.goal.shares_exceed_balance", "share"))),
            Map.entry("budget", List.of(p("error.budget.not_found", "budget-category"), p("error.budget.business_only", "budget-category"),
                    p("error.budget.archived", "budget-category"), p("error.budget.limit_", "budget-amount"), p("error.budget.not_euro", "budget-amount"),
                    p("error.budget.month_", "budget-from"), p("error.amount.", "budget-amount"))),
            Map.entry("offer", List.of(p("error.rule.iban_invalid", "offer-iban"), p("error.rule.text_too_long.counterparty", "offer-counterparty"),
                    p("error.rule.text_too_long.hint", "offer-hint"), p("error.rule.direction", "offer-direction"))),
            Map.entry("merge", List.of(p("error.category.same_category", "target"), p("error.category.archived", "target"),
                    p("error.category.scope_conflict", "target"), p("error.rule.unknown_category", "target"))),
            Map.entry("write-off", List.of(p("error.writeoff.category", "writeoff-category"))),
            Map.entry("import", List.of(p("error.import.confirmation_required", "confirmDuplicates"))),
            Map.entry("import-upload", List.of(p("error.import.no_file", "file"), p("error.import.too_large", "file"),
                    p("error.import.unclosed_quote", "file"))));

    private FieldErrors() {
    }

    /** The id of the field of {@code form} the refusal belongs to, or null when it belongs to the form as a whole (or is not known). */
    static String field(String form, String errorKey) {
        if (errorKey == null) {
            return null;
        }
        for (Prefix entry : FORMS.getOrDefault(form, List.of())) {
            if (errorKey.startsWith(entry.start())) {
                return entry.field();
            }
        }
        return null;
    }

    /** An amount a form takes: its field id, what was typed, and whether it may stay empty. */
    record Amount(String field, String typed, boolean optional) {
    }

    /**
     * The field of an {@code error.amount.*} refusal on a form with several amount fields, which the exception does not name (issue #651): the first one, in
     * the order the controller reads them, that cannot be read as an amount.
     */
    static String firstBadAmount(Amount... amounts) {
        for (Amount amount : amounts) {
            if (amount.optional() && amount.typed().isBlank()) {
                continue;
            }
            try {
                finances.money.Money.parse(amount.typed());
            } catch (finances.money.AmountFormatException e) {
                return amount.field();
            }
        }
        return null;
    }

    /** The forms and every key start they name, for the test that each start matches a message. */
    static Map<String, List<String>> formStarts() {
        Map<String, List<String>> starts = new java.util.TreeMap<>();
        FORMS.forEach((form, entries) -> starts.put(form, entries.stream().map(Prefix::start).toList()));
        return starts;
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
