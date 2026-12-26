package finances.sync;

import finances.money.Regional;
import finances.money.Rhythm;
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
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a 200 answer of the business-fixed-costs source is worth: pure rules from the body to a list of fixed costs or one refusal, as
 * {@code docs/contracts/business-fixed-costs-source.md} says (version 1). The body has at most 256 KiB, so it is read as one small tree.
 * Nothing is repaired or guessed: an amount that is not a JSON integer within the safe range is refused, not rounded, and so is a negative
 * one. No exception or code here holds anything the source sent (hard rule 11): a refusal is a code and the name of a contract field from a
 * fixed list.
 */
public final class BusinessFixedCostsMapping {

    /** The largest amount a JSON number carries exactly (2^53 - 1). */
    static final long SAFE_LIMIT = 9_007_199_254_740_991L;
    /** How far ahead of our own clock an {@code as_of} may be (clock skew between two machines). */
    static final Duration FUTURE_ALLOWANCE = Duration.ofMinutes(5);
    /** The longest {@code id} (in characters); a longer one refuses the answer, it is never cut. */
    static final int MAX_ID_LENGTH = 100;

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
    private static final BigInteger SAFE = BigInteger.valueOf(SAFE_LIMIT);

    private BusinessFixedCostsMapping() {
    }

    /** The answer as it is worth keeping: when the source calculated it and every fixed cost it lists. */
    public record Answer(Instant asOf, List<BusinessFixedCost> costs) {
    }

    /** Why an answer was refused: the rule, and the contract field it concerns (null when it concerns the body as a whole). */
    public record Refusal(BusinessFixedCostsReason reason, String field) {
    }

    /** An answer, or the reason it was refused. */
    public record Result(Answer answer, Refusal refusal) {
        public boolean valid() {
            return answer != null;
        }
    }

    private static final class Refused extends RuntimeException {
        private final transient Refusal refusal;

        Refused(BusinessFixedCostsReason reason, String field) {
            super(reason.code(), null, false, false);
            this.refusal = new Refusal(reason, field);
        }
    }

    /**
     * @param body the 200 answer
     * @param now the dashboard's own clock, for an {@code as_of} in the future
     */
    public static Result parse(byte[] body, Instant now) {
        try {
            return new Result(answer(body, now), null);
        } catch (Refused refused) {
            return new Result(null, refused.refusal);
        }
    }

    private static Answer answer(byte[] body, Instant now) {
        JsonNode root;
        try {
            root = JSON.readTree(body);
        } catch (RuntimeException e) {
            // A duplicate key, a trailing token, malformed text and a number too long to read end here; the message could quote the body.
            throw new Refused(BusinessFixedCostsReason.NOT_JSON, null);
        }
        if (root == null || !root.isObject()) {
            throw new Refused(BusinessFixedCostsReason.NOT_JSON, null);
        }
        // The answer as a whole first, in the order of the contract's table; the costs last.
        JsonNode version = present(root, "contract_version");
        if (version == null) {
            throw new Refused(BusinessFixedCostsReason.MISSING_FIELD, "contract_version");
        }
        if (!(version.isIntegralNumber() && version.canConvertToInt() && version.intValue() == 1)) {
            throw new Refused(BusinessFixedCostsReason.VERSION, "contract_version");
        }
        Instant moment = asOf(present(root, "as_of"), now);
        JsonNode currency = present(root, "currency");
        if (currency == null) {
            throw new Refused(BusinessFixedCostsReason.MISSING_FIELD, "currency");
        }
        if (!currency.isString() || !Regional.currency().equals(currency.stringValue())) {
            throw new Refused(BusinessFixedCostsReason.CURRENCY, "currency");
        }
        JsonNode list = present(root, "fixed_costs");
        if (list == null) {
            throw new Refused(BusinessFixedCostsReason.MISSING_FIELD, "fixed_costs");
        }
        if (!list.isArray()) {
            throw new Refused(BusinessFixedCostsReason.INVALID_FIELD, "fixed_costs");
        }
        List<BusinessFixedCost> costs = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (JsonNode item : list) {
            if (!item.isObject()) {
                throw new Refused(BusinessFixedCostsReason.INVALID_FIELD, "fixed_costs");
            }
            costs.add(cost(item, ids));
        }
        // The pages add the costs up (per year, exactly): an answer whose year does not fit a long is refused here, not when a page is drawn.
        BigInteger perYear = BigInteger.ZERO;
        for (BusinessFixedCost cost : costs) {
            perYear = perYear.add(BigInteger.valueOf(cost.amountCents()).multiply(BigInteger.valueOf(cost.rhythm().perYear())));
        }
        if (perYear.bitLength() > 63) {
            throw new Refused(BusinessFixedCostsReason.INVALID_FIELD, "amount_cents");
        }
        return new Answer(moment, List.copyOf(costs));
    }

    /** ISO 8601 with an offset or {@code Z}; a time without an offset is refused, and so is one more than five minutes ahead. */
    private static Instant asOf(JsonNode node, Instant now) {
        if (node == null) {
            throw new Refused(BusinessFixedCostsReason.MISSING_FIELD, "as_of");
        }
        if (!node.isString()) {
            throw new Refused(BusinessFixedCostsReason.INVALID_FIELD, "as_of");
        }
        Instant asOf;
        try {
            asOf = OffsetDateTime.parse(node.stringValue()).toInstant();
        } catch (DateTimeParseException e) {
            throw new Refused(BusinessFixedCostsReason.INVALID_FIELD, "as_of");
        }
        if (asOf.isAfter(now.plus(FUTURE_ALLOWANCE))) {
            throw new Refused(BusinessFixedCostsReason.AS_OF_IN_FUTURE, "as_of");
        }
        return asOf;
    }

    private static BusinessFixedCost cost(JsonNode node, Set<String> ids) {
        JsonNode idNode = present(node, "id");
        if (idNode == null) {
            throw new Refused(BusinessFixedCostsReason.MISSING_FIELD, "id");
        }
        // An id with white space at its ends would be read as another one by a person: refused, not repaired.
        if (!idNode.isString() || idNode.stringValue().isBlank() || !idNode.stringValue().equals(idNode.stringValue().strip())) {
            throw new Refused(BusinessFixedCostsReason.INVALID_FIELD, "id");
        }
        String id = idNode.stringValue();
        if (id.codePointCount(0, id.length()) > MAX_ID_LENGTH) {
            throw new Refused(BusinessFixedCostsReason.ID_TOO_LONG, "id");
        }
        if (!ids.add(id)) {
            throw new Refused(BusinessFixedCostsReason.DUPLICATE_ID, "id");
        }
        JsonNode nameNode = present(node, "name");
        if (nameNode == null) {
            throw new Refused(BusinessFixedCostsReason.MISSING_FIELD, "name");
        }
        if (!nameNode.isString() || nameNode.stringValue().isBlank()) {
            throw new Refused(BusinessFixedCostsReason.INVALID_FIELD, "name");
        }
        JsonNode amountNode = present(node, "amount_cents");
        if (amountNode == null) {
            throw new Refused(BusinessFixedCostsReason.MISSING_FIELD, "amount_cents");
        }
        long amount = amount(amountNode);
        JsonNode rhythmNode = present(node, "rhythm");
        if (rhythmNode == null) {
            throw new Refused(BusinessFixedCostsReason.MISSING_FIELD, "rhythm");
        }
        if (!rhythmNode.isString()) {
            throw new Refused(BusinessFixedCostsReason.INVALID_FIELD, "rhythm");
        }
        Rhythm rhythm;
        try {
            rhythm = Rhythm.parse(rhythmNode.stringValue());
        } catch (IllegalArgumentException e) {
            throw new Refused(BusinessFixedCostsReason.RHYTHM, "rhythm");
        }
        JsonNode dueNode = present(node, "next_due");
        if (dueNode == null) {
            throw new Refused(BusinessFixedCostsReason.MISSING_FIELD, "next_due");
        }
        LocalDate nextDue;
        try {
            if (!dueNode.isString()) {
                throw new DateTimeParseException("not a text", "", 0);
            }
            nextDue = LocalDate.parse(dueNode.stringValue());
        } catch (DateTimeParseException e) {
            throw new Refused(BusinessFixedCostsReason.INVALID_FIELD, "next_due");
        }
        JsonNode counterparty = present(node, "counterparty");
        if (counterparty != null && !counterparty.isString()) {
            throw new Refused(BusinessFixedCostsReason.INVALID_FIELD, "counterparty");
        }
        return new BusinessFixedCost(id, nameNode.stringValue(), amount, rhythm, nextDue, counterparty == null ? null : counterparty.stringValue());
    }

    /** A field of an object; absent and {@code null} are the same. */
    private static JsonNode present(JsonNode node, String name) {
        JsonNode value = node.get(name);
        return value == null || value.isNull() || value.isMissingNode() ? null : value;
    }

    /** A JSON integer literal within the safe range and not negative: not a decimal, an exponent, a string or a boolean. */
    private static long amount(JsonNode node) {
        if (!node.isIntegralNumber()) {
            throw new Refused(BusinessFixedCostsReason.NOT_AN_INTEGER, "amount_cents");
        }
        BigInteger value = node.bigIntegerValue();
        if (value.abs().compareTo(SAFE) > 0) {
            throw new Refused(BusinessFixedCostsReason.NOT_AN_INTEGER, "amount_cents");
        }
        if (value.signum() < 0) {
            throw new Refused(BusinessFixedCostsReason.NEGATIVE_AMOUNT, "amount_cents");
        }
        return value.longValueExact();
    }
}
