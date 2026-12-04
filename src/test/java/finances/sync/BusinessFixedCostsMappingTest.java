package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.Rhythm;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** What a 200 answer of the business-fixed-costs source is worth (issue #175): pure rules, no database, no web layer. Fictional data only. */
class BusinessFixedCostsMappingTest {

    private static final Instant NOW = Instant.parse("2026-01-15T12:00:00Z");
    private static final String GOOD = "{\"id\": \"fc-1\", \"name\": \"Office rent\", \"amount_cents\": 100000, \"rhythm\": \"monthly\", \"next_due\": \"2026-02-01\"}";

    private static String answer(String fields) {
        return "{\"contract_version\": 1, \"as_of\": \"2026-01-15T06:00:00Z\", \"currency\": \"EUR\"" + fields + "}";
    }

    private static String list(String... costs) {
        return ", \"fixed_costs\": [" + String.join(",", costs) + "]";
    }

    private static BusinessFixedCostsMapping.Result parse(String body) {
        return BusinessFixedCostsMapping.parse(body.getBytes(StandardCharsets.UTF_8), NOW);
    }

    private static void refused(String body, BusinessFixedCostsReason reason, String field) {
        BusinessFixedCostsMapping.Result result = parse(body);
        assertThat(result.valid()).as(body).isFalse();
        assertThat(result.refusal().reason()).as(body).isEqualTo(reason);
        assertThat(result.refusal().field()).as(body).isEqualTo(field);
    }

    private static String cost(String id, String name, String amount, String rhythm, String nextDue) {
        return "{\"id\": \"" + id + "\", \"name\": \"" + name + "\", \"amount_cents\": " + amount + ", \"rhythm\": \"" + rhythm + "\", \"next_due\": \""
                + nextDue + "\"}";
    }

    @Test
    void theContractsExampleIsAValidAnswerAndUnknownFieldsAreIgnored() {
        String example = "{\"contract_version\": 1, \"as_of\": \"2026-01-15T06:00:00Z\", \"currency\": \"EUR\", \"extra\": {\"a\": 1}, \"fixed_costs\": ["
                + "{\"id\": \"fc-0007\", \"name\": \"Office rent\", \"amount_cents\": 100000, \"rhythm\": \"monthly\", \"next_due\": \"2026-02-01\", "
                + "\"counterparty\": \"Example Landlord\", \"something_new\": [1, 2]}]}";

        BusinessFixedCostsMapping.Result result = parse(example);

        assertThat(result.valid()).isTrue();
        assertThat(result.answer().asOf()).isEqualTo(Instant.parse("2026-01-15T06:00:00Z"));
        assertThat(result.answer().costs()).containsExactly(new BusinessFixedCost("fc-0007", "Office rent", 100000, Rhythm.MONTHLY,
                LocalDate.parse("2026-02-01"), "Example Landlord"));
    }

    @Test
    void anEmptyListIsValidAndAFixedCostWithoutACounterpartyOrWithAZeroAmountToo() {
        assertThat(parse(answer(list())).answer().costs()).isEmpty();

        BusinessFixedCostsMapping.Result result = parse(answer(list(cost("a", "Free month", "0", "yearly", "2026-03-01"))));

        assertThat(result.answer().costs()).singleElement().satisfies(cost -> {
            assertThat(cost.amountCents()).isZero();
            assertThat(cost.counterparty()).isNull();
        });
    }

    @Test
    void everyRhythmCodeOfTheOwnersFixedCostsIsKnown() {
        for (Rhythm rhythm : Rhythm.values()) {
            assertThat(parse(answer(list(cost("a", "Thing", "5", rhythm.code(), "2026-03-01")))).answer().costs().getFirst().rhythm()).isEqualTo(rhythm);
        }
    }

    @Test
    void anOffsetAsOfIsConvertedAndOneWithoutAnOffsetIsRefused() {
        assertThat(parse(answer(list()).replace("2026-01-15T06:00:00Z", "2026-01-15T07:00:00+01:00")).answer().asOf())
                .isEqualTo(Instant.parse("2026-01-15T06:00:00Z"));
        refused(answer(list()).replace("2026-01-15T06:00:00Z", "2026-01-15T06:00:00"), BusinessFixedCostsReason.INVALID_FIELD, "as_of");
    }

    @Test
    void anAsOfFiveMinutesAheadIsAcceptedAndOneSecondMoreIsRefused() {
        assertThat(parse(answer(list()).replace("2026-01-15T06:00:00Z", "2026-01-15T12:05:00Z")).valid()).isTrue();
        refused(answer(list()).replace("2026-01-15T06:00:00Z", "2026-01-15T12:05:01Z"), BusinessFixedCostsReason.AS_OF_IN_FUTURE, "as_of");
    }

    @Test
    void theAnswerAsAWholeIsRefusedWithItsCodeAndField() {
        refused("this is not json", BusinessFixedCostsReason.NOT_JSON, null);
        refused("[]", BusinessFixedCostsReason.NOT_JSON, null);
        refused("{\"contract_version\": 1, \"contract_version\": 1}", BusinessFixedCostsReason.NOT_JSON, null);
        refused(answer(list()) + " {}", BusinessFixedCostsReason.NOT_JSON, null);
        refused("{\"as_of\": \"2026-01-15T06:00:00Z\", \"currency\": \"EUR\"" + list() + "}", BusinessFixedCostsReason.MISSING_FIELD, "contract_version");
        refused(answer(list()).replace("\"contract_version\": 1", "\"contract_version\": 2"), BusinessFixedCostsReason.VERSION, "contract_version");
        refused(answer(list()).replace("\"contract_version\": 1", "\"contract_version\": \"1\""), BusinessFixedCostsReason.VERSION, "contract_version");
        refused("{\"contract_version\": 1, \"currency\": \"EUR\"" + list() + "}", BusinessFixedCostsReason.MISSING_FIELD, "as_of");
        refused("{\"contract_version\": 1, \"as_of\": \"2026-01-15T06:00:00Z\"" + list() + "}", BusinessFixedCostsReason.MISSING_FIELD, "currency");
        refused(answer(list()).replace("EUR", "USD"), BusinessFixedCostsReason.CURRENCY, "currency");
        refused(answer(""), BusinessFixedCostsReason.MISSING_FIELD, "fixed_costs");
        refused(answer(", \"fixed_costs\": null"), BusinessFixedCostsReason.MISSING_FIELD, "fixed_costs");
        refused(answer(", \"fixed_costs\": {}"), BusinessFixedCostsReason.INVALID_FIELD, "fixed_costs");
        refused(answer(", \"fixed_costs\": [5]"), BusinessFixedCostsReason.INVALID_FIELD, "fixed_costs");
    }

    @Test
    void aFixedCostThatBreaksARuleRefusesTheWholeAnswerWithItsField() {
        refused(answer(list(cost("a", "Rent", "-1", "monthly", "2026-02-01"))), BusinessFixedCostsReason.NEGATIVE_AMOUNT, "amount_cents");
        refused(answer(list(cost("a", "Rent", "12.34", "monthly", "2026-02-01"))), BusinessFixedCostsReason.NOT_AN_INTEGER, "amount_cents");
        refused(answer(list(cost("a", "Rent", "\"1234\"", "monthly", "2026-02-01"))), BusinessFixedCostsReason.NOT_AN_INTEGER, "amount_cents");
        refused(answer(list(cost("a", "Rent", "1e3", "monthly", "2026-02-01"))), BusinessFixedCostsReason.NOT_AN_INTEGER, "amount_cents");
        refused(answer(list(cost("a", "Rent", "9007199254740992", "monthly", "2026-02-01"))), BusinessFixedCostsReason.NOT_AN_INTEGER, "amount_cents");
        refused(answer(list(cost("a", "Rent", "-9007199254740992", "monthly", "2026-02-01"))), BusinessFixedCostsReason.NOT_AN_INTEGER, "amount_cents");
        refused(answer(list(cost("a", "Rent", "100", "weekly", "2026-02-01"))), BusinessFixedCostsReason.RHYTHM, "rhythm");
        refused(answer(list(cost("a", "Rent", "100", "Monthly", "2026-02-01"))), BusinessFixedCostsReason.RHYTHM, "rhythm");
        refused(answer(list(cost("a", "Rent", "100", "monthly", "next month"))), BusinessFixedCostsReason.INVALID_FIELD, "next_due");
        refused(answer(list(cost("a", "Rent", "100", "monthly", "2026-02-30"))), BusinessFixedCostsReason.INVALID_FIELD, "next_due");
        refused(answer(list(cost("a", " ", "100", "monthly", "2026-02-01"))), BusinessFixedCostsReason.INVALID_FIELD, "name");
        refused(answer(list(cost("a", "Rent", "100", "monthly", "2026-02-01"), cost("a", "Other", "5", "yearly", "2026-03-01"))),
                BusinessFixedCostsReason.DUPLICATE_ID, "id");
        refused(answer(list(cost("x".repeat(101), "Rent", "100", "monthly", "2026-02-01"))), BusinessFixedCostsReason.ID_TOO_LONG, "id");
        refused(answer(list(cost(" a", "Rent", "100", "monthly", "2026-02-01"))), BusinessFixedCostsReason.INVALID_FIELD, "id");
        refused(answer(list("{\"id\": 7, \"name\": \"Rent\", \"amount_cents\": 1, \"rhythm\": \"monthly\", \"next_due\": \"2026-02-01\"}")),
                BusinessFixedCostsReason.INVALID_FIELD, "id");
        refused(answer(list(GOOD.replace("}", ", \"counterparty\": 5}"))), BusinessFixedCostsReason.INVALID_FIELD, "counterparty");
    }

    @Test
    void everyMissingFieldOfAFixedCostIsNamed() {
        refusedItem("{\"name\": \"Rent\", \"amount_cents\": 1, \"rhythm\": \"monthly\", \"next_due\": \"2026-02-01\"}", "id");
        refusedItem("{\"id\": \"a\", \"amount_cents\": 1, \"rhythm\": \"monthly\", \"next_due\": \"2026-02-01\"}", "name");
        refusedItem("{\"id\": \"a\", \"name\": \"Rent\", \"rhythm\": \"monthly\", \"next_due\": \"2026-02-01\"}", "amount_cents");
        refusedItem("{\"id\": \"a\", \"name\": \"Rent\", \"amount_cents\": 1, \"next_due\": \"2026-02-01\"}", "rhythm");
        refusedItem("{\"id\": \"a\", \"name\": \"Rent\", \"amount_cents\": 1, \"rhythm\": \"monthly\"}", "next_due");
        refusedItem("{\"id\": \"a\", \"name\": null, \"amount_cents\": 1, \"rhythm\": \"monthly\", \"next_due\": \"2026-02-01\"}", "name");
    }

    private static void refusedItem(String item, String field) {
        refused(answer(list(item)), BusinessFixedCostsReason.MISSING_FIELD, field);
    }

    @Test
    void aListWhoseYearDoesNotFitALongIsRefusedAndOneThatFitsIsAccepted() {
        String big = "9007199254740991";
        String[] many = new String[110];
        for (int i = 0; i < many.length; i++) {
            many[i] = cost("c" + i, "Thing", big, "monthly", "2026-02-01");
        }

        refused(answer(list(many)), BusinessFixedCostsReason.INVALID_FIELD, "amount_cents");
        assertThat(parse(answer(list(java.util.Arrays.copyOf(many, 50)))).valid()).as("50 x 12 x 2^53 fits").isTrue();
    }

    @Test
    void anIdOfOneHundredCharactersIsAccepted() {
        assertThat(parse(answer(list(cost("x".repeat(100), "Rent", "100", "monthly", "2026-02-01")))).valid()).isTrue();
    }

    @Test
    void nothingTheSourceSentIsInARefusal() {
        BusinessFixedCostsMapping.Result result = parse(answer(list(cost("leaky-id", "Leaky Name", "12.5", "monthly", "2026-02-01"))));

        assertThat(result.refusal().toString()).doesNotContain("leaky").doesNotContain("Leaky").doesNotContain("12.5");
    }
}
