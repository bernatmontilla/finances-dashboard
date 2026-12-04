package finances.sync;

import finances.outbound.BusinessFixedCostsException;
import java.util.Arrays;

/**
 * Why a fetch of the business-fixed-costs source changed nothing (or, for {@link #OLDER_THAN_KNOWN}, was a valid answer that wrote nothing):
 * the fixed short codes that are stored and shown through {@code businessfixedcosts.reason.<code>}. Never a text from the source
 * (hard rule 11). A refusal of the answer's content also names the contract field it concerns, from a fixed list
 * ({@link BusinessFixedCostsMapping.Refusal}); the rule is the code.
 */
public enum BusinessFixedCostsReason {
    UNREACHABLE("unreachable"),
    TIMEOUT("timeout"),
    STATUS("status"),
    TOO_LARGE("too_large"),
    TOKEN_UNREADABLE("token_unreadable"),
    NOT_JSON("not_json"),
    MISSING_FIELD("missing_field"),
    INVALID_FIELD("invalid_field"),
    NOT_AN_INTEGER("not_an_integer"),
    NEGATIVE_AMOUNT("negative_amount"),
    CURRENCY("currency"),
    VERSION("version"),
    RHYTHM("rhythm"),
    DUPLICATE_ID("duplicate_id"),
    ID_TOO_LONG("id_too_long"),
    AS_OF_IN_FUTURE("as_of_in_future"),
    STORE_FAILED("store_failed"),
    /** Not a failure: a valid answer whose moment is older than the newest applied one, so it wrote nothing. */
    OLDER_THAN_KNOWN("older_than_known");

    private final String code;

    BusinessFixedCostsReason(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    /** The reason for a code read back from the database, or null for any text this application does not name. */
    public static BusinessFixedCostsReason ofCode(String code) {
        return Arrays.stream(values()).filter(reason -> reason.code.equals(code)).findFirst().orElse(null);
    }

    static BusinessFixedCostsReason of(BusinessFixedCostsException.Reason reason) {
        return switch (reason) {
            case UNREACHABLE -> UNREACHABLE;
            case TIMEOUT -> TIMEOUT;
            case STATUS -> STATUS;
            case TOO_LARGE -> TOO_LARGE;
            case TOKEN_UNREADABLE -> TOKEN_UNREADABLE;
        };
    }
}
