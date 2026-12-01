package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import finances.sync.PrivateExpensesMapping.Refusal;
import finances.sync.PrivateExpensesMapping.Result;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** What an answer of the private-expenses source is worth, as the contract says, without a network or a database. Fictional data only. */
class PrivateExpensesMappingTest {

    private static final LocalDate FROM = LocalDate.of(2026, 9, 1);
    private static final Instant NOW = Instant.parse("2026-11-26T12:00:00Z");

    private static String answer(String asOf, String expenses) {
        return """
                {"contract_version": 1, "as_of": "%s", "currency": "EUR", "from": "2026-09-01", "expenses": %s}
                """.formatted(asOf, expenses);
    }

    private static String expense(String id, String amount) {
        return """
                {"id": "%s", "booking_date": "2026-09-03", "amount_cents": %s, "counterparty": "Corner Grocery", "description": "Groceries",
                 "category_hint": "groceries", "something_new": {"nested": [1, 2]}}""".formatted(id, amount);
    }

    private static Result parse(String body) {
        return PrivateExpensesMapping.parse(body.getBytes(StandardCharsets.UTF_8), FROM, NOW);
    }

    private static Result parseWithExpenses(String expenses) {
        return parse(answer("2026-11-26T06:00:00Z", expenses));
    }

    private static void assertRefused(Result result, PrivateExpensesReason reason, String field) {
        assertThat(result.valid()).isFalse();
        assertThat(result.refusal()).isEqualTo(new Refusal(reason, field));
    }

    @Test
    void aValidAnswerWithAnUnknownExtraFieldIsAccepted() {
        Result result = parse("""
                {"contract_version": 1, "as_of": "2026-11-26T06:00:00Z", "currency": "EUR", "from": "2026-09-01", "generator": "tool 9",
                 "expenses": [%s, {"id": "exp-2", "booking_date": "2026-09-04", "amount_cents": -500}]}""".formatted(expense("exp-1", "1234")));

        assertThat(result.valid()).isTrue();
        assertThat(result.answer().asOf()).isEqualTo(Instant.parse("2026-11-26T06:00:00Z"));
        assertThat(result.answer().expenses()).hasSize(2);
        PrivateExpense first = result.answer().expenses().getFirst();
        assertThat(first.id()).isEqualTo("exp-1");
        assertThat(first.bookingDate()).isEqualTo(LocalDate.of(2026, 9, 3));
        assertThat(first.amountCents()).isEqualTo(1234);
        assertThat(first.counterparty()).isEqualTo("Corner Grocery");
        assertThat(first.description()).isEqualTo("Groceries");
        assertThat(first.categoryHint()).isEqualTo("groceries");
        assertThat(first.raw()).doesNotContain("\n").contains("\"category_hint\":\"groceries\"").contains("\"something_new\":{\"nested\":[1,2]}");
        PrivateExpense refund = result.answer().expenses().get(1);
        assertThat(refund.amountCents()).isEqualTo(-500);
        assertThat(refund.counterparty()).isNull();
        assertThat(refund.description()).isNull();
    }

    @Test
    void anEmptyListIsValidAndTheEchoedFromMayBeLeftOut() {
        assertThat(parseWithExpenses("[]").answer().expenses()).isEmpty();
        assertThat(parse("{\"contract_version\": 1, \"as_of\": \"2026-11-26T06:00:00Z\", \"currency\": \"EUR\", \"expenses\": []}").valid()).isTrue();
    }

    @Test
    void anOptionalFieldThatIsNullCountsAsAbsentButOneOfTheWrongTypeRefusesTheAnswer() {
        Result nulls = parseWithExpenses("[{\"id\": \"a\", \"booking_date\": \"2026-09-03\", \"amount_cents\": 5, \"counterparty\": null, "
                + "\"description\": null, \"category_hint\": null}]");

        assertThat(nulls.valid()).isTrue();
        assertThat(nulls.answer().expenses().getFirst().counterparty()).isNull();
        for (String field : new String[] {"counterparty", "description", "category_hint"}) {
            assertRefused(parseWithExpenses("[{\"id\": \"a\", \"booking_date\": \"2026-09-03\", \"amount_cents\": 5, \"" + field + "\": 7}]"),
                    PrivateExpensesReason.INVALID_FIELD, field);
        }
    }

    // ----- the counterparty IBAN (issue #296)

    @Test
    void theCounterpartyIbanIsReadAsTheSourceSentItAndIsOptional() {
        Result result = parseWithExpenses("[{\"id\": \"a\", \"booking_date\": \"2026-09-03\", \"amount_cents\": 5, \"counterparty_iban\": \"nl51 xmpl 0000 0000 01\"},"
                + " {\"id\": \"b\", \"booking_date\": \"2026-09-03\", \"amount_cents\": 5},"
                + " {\"id\": \"c\", \"booking_date\": \"2026-09-03\", \"amount_cents\": 5, \"counterparty_iban\": null}]");

        assertThat(result.valid()).isTrue();
        assertThat(result.answer().expenses()).extracting(PrivateExpense::counterpartyIban).containsExactly("nl51 xmpl 0000 0000 01", null, null);
    }

    @Test
    void aCounterpartyIbanThatIsNotAStringRefusesTheAnswer() {
        for (String wrong : new String[] {"7", "true", "[]", "{}"}) {
            assertRefused(parseWithExpenses("[{\"id\": \"a\", \"booking_date\": \"2026-09-03\", \"amount_cents\": 5, \"counterparty_iban\": " + wrong + "}]"),
                    PrivateExpensesReason.INVALID_FIELD, "counterparty_iban");
        }
    }

    // ----- amounts

    @ParameterizedTest
    @CsvSource({"1234,1234", "-500,-500", "0,0", "9007199254740991,9007199254740991", "-9007199254740991,-9007199254740991"})
    void anIntegerWithinTheSafeRangeIsAccepted(String typed, long cents) {
        assertThat(parseWithExpenses("[" + expense("a", typed) + "]").answer().expenses().getFirst().amountCents()).isEqualTo(cents);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"12.34", "\"1234\"", "9007199254740992", "-9007199254740992", "1e3", "1234.0", "true", "[1]",
            "99999999999999999999999"})
    void anythingButAnIntegerWithinTheSafeRangeIsRefused(String typed) {
        assertRefused(parseWithExpenses("[" + expense("a", typed) + "]"), PrivateExpensesReason.NOT_AN_INTEGER, "amount_cents");
    }

    // ----- identity

    @Test
    void anIdOfOneHundredCharactersIsAcceptedAndOneOfOneHundredAndOneIsRefusedNeverCut() {
        assertThat(parseWithExpenses("[" + expense("x".repeat(100), "1") + "]").valid()).isTrue();
        assertRefused(parseWithExpenses("[" + expense("x".repeat(101), "1") + "]"), PrivateExpensesReason.ID_TOO_LONG, "id");
    }

    @Test
    void aDuplicateIdIsRefused() {
        assertRefused(parseWithExpenses("[" + expense("a", "1") + "," + expense("b", "2") + "," + expense("a", "3") + "]"),
                PrivateExpensesReason.DUPLICATE_ID, "id");
    }

    @Test
    void aMissingOrEmptyOrNonTextIdIsRefused() {
        assertRefused(parseWithExpenses("[{\"booking_date\": \"2026-09-03\", \"amount_cents\": 5}]"), PrivateExpensesReason.MISSING_FIELD, "id");
        assertRefused(parseWithExpenses("[{\"id\": \" \", \"booking_date\": \"2026-09-03\", \"amount_cents\": 5}]"), PrivateExpensesReason.INVALID_FIELD, "id");
        assertRefused(parseWithExpenses("[{\"id\": 7, \"booking_date\": \"2026-09-03\", \"amount_cents\": 5}]"), PrivateExpensesReason.INVALID_FIELD, "id");
    }

    @Test
    void anIdWithLeadingOrTrailingWhiteSpaceIsRefusedBecauseTheStoreWouldReadItAsAnother() {
        for (String id : new String[] {" a", "a ", "\\ta", "a\\n"}) {
            assertRefused(parseWithExpenses("[{\"id\": \"" + id + "\", \"booking_date\": \"2026-09-03\", \"amount_cents\": 5}]"),
                    PrivateExpensesReason.INVALID_FIELD, "id");
        }
        assertThat(parseWithExpenses("[{\"id\": \"a b\", \"booking_date\": \"2026-09-03\", \"amount_cents\": 5}]").valid()).isTrue();
    }

    // ----- dates

    @Test
    void aBookingDateBeforeFromIsRefusedAndOneOnFromAccepted() {
        assertRefused(parseWithExpenses("[{\"id\": \"a\", \"booking_date\": \"2026-08-31\", \"amount_cents\": 5}]"), PrivateExpensesReason.BEFORE_FROM,
                "booking_date");
        assertThat(parseWithExpenses("[{\"id\": \"a\", \"booking_date\": \"2026-09-01\", \"amount_cents\": 5}]").valid()).isTrue();
    }

    @Test
    void aBookingDateThatIsNotAnIsoDateOrIsMissingIsRefused() {
        assertRefused(parseWithExpenses("[{\"id\": \"a\", \"booking_date\": \"03-09-2026\", \"amount_cents\": 5}]"), PrivateExpensesReason.INVALID_FIELD,
                "booking_date");
        assertRefused(parseWithExpenses("[{\"id\": \"a\", \"booking_date\": \"2026-02-30\", \"amount_cents\": 5}]"), PrivateExpensesReason.INVALID_FIELD,
                "booking_date");
        assertRefused(parseWithExpenses("[{\"id\": \"a\", \"amount_cents\": 5}]"), PrivateExpensesReason.MISSING_FIELD, "booking_date");
        assertRefused(parseWithExpenses("[{\"id\": \"a\", \"booking_date\": \"2026-09-03\"}]"), PrivateExpensesReason.MISSING_FIELD, "amount_cents");
    }

    @Test
    void anAsOfUpToFiveMinutesAheadIsAcceptedAndOneSecondMoreIsRefused() {
        assertThat(parse(answer("2026-11-26T12:05:00Z", "[]")).valid()).isTrue();
        assertThat(parse(answer("2026-11-26T12:05:00Z", "[]")).answer().asOf()).isEqualTo(Instant.parse("2026-11-26T12:05:00Z"));
        assertRefused(parse(answer("2026-11-26T12:05:01Z", "[]")), PrivateExpensesReason.AS_OF_IN_FUTURE, "as_of");
        assertThat(parse(answer("2026-11-26T14:05:00+02:00", "[]")).valid()).isTrue();
        assertRefused(parse(answer("2026-11-26T14:05:01+02:00", "[]")), PrivateExpensesReason.AS_OF_IN_FUTURE, "as_of");
    }

    @Test
    void anAsOfWithoutAnOffsetOrThatIsNotATimeIsRefused() {
        assertRefused(parse(answer("2026-11-26T06:00:00", "[]")), PrivateExpensesReason.INVALID_FIELD, "as_of");
        assertRefused(parse(answer("yesterday", "[]")), PrivateExpensesReason.INVALID_FIELD, "as_of");
    }

    // ----- the answer as a whole

    @Test
    void aMissingRequiredFieldIsRefusedWithItsName() {
        assertRefused(parse("{\"contract_version\": 1, \"currency\": \"EUR\", \"expenses\": []}"), PrivateExpensesReason.MISSING_FIELD, "as_of");
        assertRefused(parse("{\"contract_version\": 1, \"as_of\": \"2026-11-26T06:00:00Z\", \"expenses\": []}"), PrivateExpensesReason.MISSING_FIELD,
                "currency");
        assertRefused(parse("{\"contract_version\": 1, \"as_of\": \"2026-11-26T06:00:00Z\", \"currency\": \"EUR\"}"), PrivateExpensesReason.MISSING_FIELD,
                "expenses");
        assertRefused(parse("{\"as_of\": \"2026-11-26T06:00:00Z\", \"currency\": \"EUR\", \"expenses\": []}"), PrivateExpensesReason.MISSING_FIELD,
                "contract_version");
        assertRefused(parse("{\"contract_version\": 1, \"as_of\": \"2026-11-26T06:00:00Z\", \"currency\": \"EUR\", \"expenses\": null}"),
                PrivateExpensesReason.MISSING_FIELD, "expenses");
    }

    @Test
    void expensesThatIsNotAListOrHoldsSomethingButObjectsIsRefused() {
        assertRefused(parseWithExpenses("{\"id\": \"a\"}"), PrivateExpensesReason.INVALID_FIELD, "expenses");
        assertRefused(parseWithExpenses("[5]"), PrivateExpensesReason.INVALID_FIELD, "expenses");
        assertRefused(parseWithExpenses("[\"a\"]"), PrivateExpensesReason.INVALID_FIELD, "expenses");
    }

    @Test
    void anotherCurrencyOrVersionIsRefused() {
        assertRefused(parse("{\"contract_version\": 1, \"as_of\": \"2026-11-26T06:00:00Z\", \"currency\": \"USD\", \"expenses\": []}"),
                PrivateExpensesReason.CURRENCY, "currency");
        assertRefused(parse("{\"contract_version\": 2, \"as_of\": \"2026-11-26T06:00:00Z\", \"currency\": \"EUR\", \"expenses\": []}"),
                PrivateExpensesReason.VERSION, "contract_version");
        assertRefused(parse("{\"contract_version\": \"1\", \"as_of\": \"2026-11-26T06:00:00Z\", \"currency\": \"EUR\", \"expenses\": []}"),
                PrivateExpensesReason.VERSION, "contract_version");
    }

    @Test
    void anEchoedFromThatDiffersIsRefused() {
        assertRefused(parse("{\"contract_version\": 1, \"as_of\": \"2026-11-26T06:00:00Z\", \"currency\": \"EUR\", \"from\": \"2026-08-01\", "
                + "\"expenses\": []}"), PrivateExpensesReason.FROM_MISMATCH, "from");
        assertRefused(parse("{\"contract_version\": 1, \"as_of\": \"2026-11-26T06:00:00Z\", \"currency\": \"EUR\", \"from\": 5, \"expenses\": []}"),
                PrivateExpensesReason.INVALID_FIELD, "from");
    }

    @Test
    void theAnswerAsAWholeIsJudgedBeforeItsExpenses() {
        assertRefused(parse("{\"contract_version\": 2, \"as_of\": \"2026-11-26T06:00:00Z\", \"currency\": \"EUR\", \"expenses\": [{\"id\": 1}]}"),
                PrivateExpensesReason.VERSION, "contract_version");
    }

    // ----- not JSON

    @Test
    void textThatIsNotAJsonObjectIsRefused() {
        for (String body : new String[] {"", "not json", "[]", "5", "{", "{\"contract_version\": 1,", "null"}) {
            assertRefused(parse(body), PrivateExpensesReason.NOT_JSON, null);
        }
    }

    @Test
    void aDuplicateKeyAnywhereRefusesTheAnswer() {
        assertRefused(parse("{\"contract_version\": 1, \"contract_version\": 1, \"as_of\": \"2026-11-26T06:00:00Z\", \"currency\": \"EUR\", "
                + "\"expenses\": []}"), PrivateExpensesReason.NOT_JSON, null);
        assertRefused(parseWithExpenses("[{\"id\": \"a\", \"id\": \"b\", \"booking_date\": \"2026-09-03\", \"amount_cents\": 5}]"),
                PrivateExpensesReason.NOT_JSON, null);
        assertRefused(parseWithExpenses("[{\"id\": \"a\", \"booking_date\": \"2026-09-03\", \"amount_cents\": 5, \"x\": {\"k\": 1, \"k\": 2}}]"),
                PrivateExpensesReason.NOT_JSON, null);
    }

    @Test
    void anythingAfterTheObjectRefusesTheAnswer() {
        assertRefused(parse(answer("2026-11-26T06:00:00Z", "[]") + " {}"), PrivateExpensesReason.NOT_JSON, null);
        assertRefused(parse(answer("2026-11-26T06:00:00Z", "[]") + " x"), PrivateExpensesReason.NOT_JSON, null);
    }

    @Test
    void aRefusalHoldsNothingOfTheAnswer() {
        Result result = parseWithExpenses("[" + expense("secret-id-777", "1") + "," + expense("secret-id-777", "2") + "]");

        assertThat(result.refusal().toString()).doesNotContain("secret").doesNotContain("Corner Grocery");
    }
}
