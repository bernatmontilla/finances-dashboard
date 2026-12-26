package finances.sync;

import finances.money.Regional;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a 200 answer of the private-expenses source is worth: pure rules from the body to a list of expenses or one refusal, as
 * {@code docs/contracts/private-expenses-source.md} says (version 1) plus the decisions of {@code docs/decisions/117-private-expenses.md}.
 * The body is read as a token stream, one expense at a time, so a large answer is never a tree in memory. Nothing is repaired or guessed:
 * an amount that is not a JSON integer within the safe range is refused, not rounded. No exception or code here holds anything the
 * source sent (hard rule 11): a refusal is a code and the name of a contract field from a fixed list.
 */
public final class PrivateExpensesMapping {

    /** The largest amount a JSON number carries exactly (2^53 - 1). */
    static final long SAFE_LIMIT = 9_007_199_254_740_991L;
    /** How far ahead of our own clock an {@code as_of} may be (clock skew between two machines). */
    static final Duration FUTURE_ALLOWANCE = Duration.ofMinutes(5);
    /** The longest {@code id} (in characters); a longer one refuses the answer, it is never cut. */
    static final int MAX_ID_LENGTH = 100;

    /** Trailing tokens are expected here: the values are read one at a time from a stream, and the end of the answer is checked by hand. */
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final BigInteger SAFE = BigInteger.valueOf(SAFE_LIMIT);

    private PrivateExpensesMapping() {
    }

    /** The answer as it is worth keeping: when the source calculated it and every expense it lists. */
    public record Answer(Instant asOf, List<PrivateExpense> expenses) {
    }

    /** Why an answer was refused: the rule, and the contract field it concerns (null when it concerns the body as a whole). */
    public record Refusal(PrivateExpensesReason reason, String field) {
    }

    /** An answer, or the reason it was refused. */
    public record Result(Answer answer, Refusal refusal) {
        public boolean valid() {
            return answer != null;
        }
    }

    private static final class Refused extends RuntimeException {
        private final transient Refusal refusal;

        Refused(PrivateExpensesReason reason, String field) {
            super(reason.code(), null, false, false);
            this.refusal = new Refusal(reason, field);
        }
    }

    /**
     * @param body the 200 answer
     * @param from the booking date that was asked for
     * @param now the dashboard's own clock, for an {@code as_of} in the future
     */
    public static Result parse(byte[] body, LocalDate from, Instant now) {
        try {
            return new Result(answer(body, from, now), null);
        } catch (Refused refused) {
            return new Result(null, refused.refusal);
        }
    }

    private static Answer answer(byte[] body, LocalDate from, Instant now) {
        JsonNode version = null;
        JsonNode asOf = null;
        JsonNode currency = null;
        JsonNode echoed = null;
        boolean sawExpenses = false;
        boolean expensesNull = false;
        boolean expensesArray = false;
        Refusal expenseRefusal = null;
        List<PrivateExpense> expenses = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        try (JsonParser parser = JSON.createParser(body)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw new Refused(PrivateExpensesReason.NOT_JSON, null);
            }
            while (parser.nextToken() == JsonToken.PROPERTY_NAME) {
                String name = parser.currentName();
                JsonToken value = parser.nextToken();
                switch (name) {
                    case "contract_version" -> version = JSON.readTree(parser);
                    case "as_of" -> asOf = JSON.readTree(parser);
                    case "currency" -> currency = JSON.readTree(parser);
                    case "from" -> echoed = JSON.readTree(parser);
                    case "expenses" -> {
                        sawExpenses = true;
                        if (value == JsonToken.VALUE_NULL) {
                            expensesNull = true;
                        } else if (value != JsonToken.START_ARRAY) {
                            parser.skipChildren();
                        } else {
                            expensesArray = true;
                            while (parser.nextToken() != JsonToken.END_ARRAY) {
                                if (expenseRefusal != null) {
                                    parser.skipChildren(); // already refused: only the well-formedness of the rest is still checked
                                    continue;
                                }
                                try {
                                    expenses.add(expense(parser.currentToken() == JsonToken.START_OBJECT ? JSON.readTree(parser) : skipped(parser), from, ids));
                                } catch (Refused refused) {
                                    expenseRefusal = refused.refusal;
                                }
                            }
                        }
                    }
                    default -> parser.skipChildren(); // an unknown extra field is ignored
                }
            }
            if (parser.currentToken() != JsonToken.END_OBJECT || parser.nextToken() != null) {
                throw new Refused(PrivateExpensesReason.NOT_JSON, null);
            }
        } catch (Refused refused) {
            throw refused;
        } catch (RuntimeException e) {
            // A duplicate key, malformed text and a number too long to read end here; the message could quote the body.
            throw new Refused(PrivateExpensesReason.NOT_JSON, null);
        }
        // The answer as a whole first, in the order of the contract's table; the expenses last.
        if (version == null || version.isNull()) {
            throw new Refused(PrivateExpensesReason.MISSING_FIELD, "contract_version");
        }
        if (!(version.isIntegralNumber() && version.canConvertToInt() && version.intValue() == 1)) {
            throw new Refused(PrivateExpensesReason.VERSION, "contract_version");
        }
        Instant moment = asOf(asOf, now);
        if (currency == null || currency.isNull()) {
            throw new Refused(PrivateExpensesReason.MISSING_FIELD, "currency");
        }
        if (!currency.isString() || !Regional.currency().equals(currency.stringValue())) {
            throw new Refused(PrivateExpensesReason.CURRENCY, "currency");
        }
        if (echoed != null && !echoed.isNull()) {
            LocalDate echo = date(echoed, "from");
            if (!echo.equals(from)) {
                throw new Refused(PrivateExpensesReason.FROM_MISMATCH, "from");
            }
        }
        if (!sawExpenses || expensesNull) {
            throw new Refused(PrivateExpensesReason.MISSING_FIELD, "expenses");
        }
        if (!expensesArray) {
            throw new Refused(PrivateExpensesReason.INVALID_FIELD, "expenses");
        }
        if (expenseRefusal != null) {
            throw new Refused(expenseRefusal.reason(), expenseRefusal.field());
        }
        return new Answer(moment, List.copyOf(expenses));
    }

    /** An element of the list that is not an object: refused as invalid (the parser has already moved past it for scalars). */
    private static JsonNode skipped(JsonParser parser) {
        parser.skipChildren();
        throw new Refused(PrivateExpensesReason.INVALID_FIELD, "expenses");
    }

    /** ISO 8601 with an offset or {@code Z}; a time without an offset is refused, and so is one more than five minutes ahead. */
    private static Instant asOf(JsonNode node, Instant now) {
        if (node == null || node.isNull()) {
            throw new Refused(PrivateExpensesReason.MISSING_FIELD, "as_of");
        }
        if (!node.isString()) {
            throw new Refused(PrivateExpensesReason.INVALID_FIELD, "as_of");
        }
        Instant asOf;
        try {
            asOf = OffsetDateTime.parse(node.stringValue()).toInstant();
        } catch (DateTimeParseException e) {
            throw new Refused(PrivateExpensesReason.INVALID_FIELD, "as_of");
        }
        if (asOf.isAfter(now.plus(FUTURE_ALLOWANCE))) {
            throw new Refused(PrivateExpensesReason.AS_OF_IN_FUTURE, "as_of");
        }
        return asOf;
    }

    private static LocalDate date(JsonNode node, String field) {
        if (!node.isString()) {
            throw new Refused(PrivateExpensesReason.INVALID_FIELD, field);
        }
        try {
            return LocalDate.parse(node.stringValue());
        } catch (DateTimeParseException e) {
            throw new Refused(PrivateExpensesReason.INVALID_FIELD, field);
        }
    }

    private static PrivateExpense expense(JsonNode node, LocalDate from, Set<String> ids) {
        JsonNode idNode = present(node, "id");
        if (idNode == null) {
            throw new Refused(PrivateExpensesReason.MISSING_FIELD, "id");
        }
        // An id with white space at its ends would be stored stripped (the reference) and so collapse into another expense: refused.
        if (!idNode.isString() || idNode.stringValue().isBlank() || !idNode.stringValue().equals(idNode.stringValue().strip())) {
            throw new Refused(PrivateExpensesReason.INVALID_FIELD, "id");
        }
        String id = idNode.stringValue();
        if (id.codePointCount(0, id.length()) > MAX_ID_LENGTH) {
            throw new Refused(PrivateExpensesReason.ID_TOO_LONG, "id");
        }
        if (!ids.add(id)) {
            throw new Refused(PrivateExpensesReason.DUPLICATE_ID, "id");
        }
        JsonNode dateNode = present(node, "booking_date");
        if (dateNode == null) {
            throw new Refused(PrivateExpensesReason.MISSING_FIELD, "booking_date");
        }
        LocalDate bookingDate = date(dateNode, "booking_date");
        if (bookingDate.isBefore(from)) {
            throw new Refused(PrivateExpensesReason.BEFORE_FROM, "booking_date");
        }
        JsonNode amountNode = present(node, "amount_cents");
        if (amountNode == null) {
            throw new Refused(PrivateExpensesReason.MISSING_FIELD, "amount_cents");
        }
        long amount = amount(amountNode);
        return new PrivateExpense(id, bookingDate, amount, text(node, "counterparty"), text(node, "counterparty_iban"),
                text(node, "description"), text(node, "category_hint"), node.toString());
    }

    /** A field of an expense; absent and {@code null} are the same. */
    private static JsonNode present(JsonNode node, String name) {
        JsonNode value = node.get(name);
        return value == null || value.isNull() || value.isMissingNode() ? null : value;
    }

    /** An optional text: absent or null is no text; present but not a string refuses the answer. */
    private static String text(JsonNode node, String name) {
        JsonNode value = present(node, name);
        if (value == null) {
            return null;
        }
        if (!value.isString()) {
            throw new Refused(PrivateExpensesReason.INVALID_FIELD, name);
        }
        return value.stringValue();
    }

    /** A JSON integer literal within the safe range: not a decimal, an exponent, a string or a boolean. */
    private static long amount(JsonNode node) {
        if (!node.isIntegralNumber()) {
            throw new Refused(PrivateExpensesReason.NOT_AN_INTEGER, "amount_cents");
        }
        BigInteger value = node.bigIntegerValue();
        if (value.abs().compareTo(SAFE) > 0) {
            throw new Refused(PrivateExpensesReason.NOT_AN_INTEGER, "amount_cents");
        }
        return value.longValueExact();
    }
}
