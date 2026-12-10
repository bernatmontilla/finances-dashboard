package finances.sync;

import finances.outbound.PrivateExpensesException;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Why a fetch of the private-expenses source changed nothing (or, for {@link #OLDER_THAN_KNOWN}, was a valid answer that wrote nothing):
 * the fixed short codes that are stored and shown through {@code privateexpenses.reason.<code>}. Never a text from the source
 * (hard rule 11). A refusal of the answer's content also names the contract field it concerns, from a fixed list
 * ({@link PrivateExpensesMapping.Refusal}); the rule is the code.
 */
public enum PrivateExpensesReason {
    UNREACHABLE("unreachable"),
    TIMEOUT("timeout"),
    STATUS("status"),
    TOO_LARGE("too_large"),
    TOKEN_UNREADABLE("token_unreadable"),
    NOT_JSON("not_json"),
    MISSING_FIELD("missing_field"),
    INVALID_FIELD("invalid_field"),
    NOT_AN_INTEGER("not_an_integer"),
    CURRENCY("currency"),
    VERSION("version"),
    FROM_MISMATCH("from_mismatch"),
    DUPLICATE_ID("duplicate_id"),
    ID_TOO_LONG("id_too_long"),
    BEFORE_FROM("before_from"),
    AS_OF_IN_FUTURE("as_of_in_future"),
    STORE_FAILED("store_failed"),
    /** The answer would mark too many stored expenses removed and was not applied until the owner confirms (the fetch is recorded as guarded). */
    WOULD_REMOVE("would_remove"),
    /** The address of the source changed and the owner has not answered yet: nothing is fetched (the source shows as stale, issue #681). */
    SOURCE_CHANGED("source_changed"),
    /** Not a failure: a valid answer whose moment is older than the newest applied one, so it wrote nothing. */
    OLDER_THAN_KNOWN("older_than_known");

    /** The codes of this source that the after-tax source does not have: a stale mark of another page needs to know them apart. */
    public static final Set<String> OWN_CODES = Arrays.stream(new PrivateExpensesReason[] {FROM_MISMATCH, DUPLICATE_ID, ID_TOO_LONG, BEFORE_FROM,
            WOULD_REMOVE, SOURCE_CHANGED}).map(PrivateExpensesReason::code).collect(Collectors.toUnmodifiableSet());

    private final String code;

    PrivateExpensesReason(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    /** The reason for a code read back from the database, or null for any text this application does not name. */
    public static PrivateExpensesReason ofCode(String code) {
        return Arrays.stream(values()).filter(reason -> reason.code.equals(code)).findFirst().orElse(null);
    }

    static PrivateExpensesReason of(PrivateExpensesException.Reason reason) {
        return switch (reason) {
            case UNREACHABLE -> UNREACHABLE;
            case TIMEOUT -> TIMEOUT;
            case STATUS -> STATUS;
            case TOO_LARGE -> TOO_LARGE;
            case TOKEN_UNREADABLE -> TOKEN_UNREADABLE;
        };
    }
}
