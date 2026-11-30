package finances.categories;

/** A rule of the categories that refused something. The message names the reason and the field only, never a value. */
public class CategoryException extends RuntimeException {

    public enum Reason {
        NOT_FOUND,
        NAME_REQUIRED,
        NAME_TOO_LONG,
        NAME_TAKEN,
        /** Archiving or deleting a category that a rule sets (or that transactions have). */
        IN_USE,
        ARCHIVED,
        SCOPE_CONFLICT,
        SAME_CATEGORY,
        NO_MATCH_FIELD,
        TEXT_TOO_LONG,
        IBAN_INVALID,
        UNKNOWN_ACCOUNT,
        UNKNOWN_CATEGORY,
        /** A rule offered from a correction whose counterparty text is too general to match only that counterparty (issue #92). */
        TOO_BROAD,
        /** A rule offered from a correction that no longer matches the transaction it was made from (issue #92). */
        NOT_MATCHING_SOURCE,
        /** Leaving a transaction out of the review inbox that is pending or already has a category (issue #92). */
        NOT_SKIPPABLE,
        /** A transfer between the owner's own accounts has no category (issue #96). */
        TRANSFER
    }

    private final Reason reason;
    private final String field;
    private final long count;

    public CategoryException(Reason reason) {
        this(reason, null, 0);
    }

    public CategoryException(Reason reason, String field) {
        this(reason, field, 0);
    }

    public CategoryException(Reason reason, String field, long count) {
        super("refused: " + reason + (field == null ? "" : " (" + field + ")"));
        this.reason = reason;
        this.field = field;
        this.count = count;
    }

    public Reason reason() {
        return reason;
    }

    /** The form field the reason is about ({@code counterparty}, {@code iban}, {@code words}, {@code account}, {@code scope}, {@code category}), or null. */
    public String field() {
        return field;
    }

    /** How many rules or transactions stand in the way, when that is what the reason is about. */
    public long count() {
        return count;
    }
}
