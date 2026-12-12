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
        /** A split (issue #99): fewer than 2 or more than 10 parts. */
        SPLIT_TOO_FEW,
        SPLIT_TOO_MANY,
        /** A typed minus sign: the sign of a part comes from the transaction. */
        SPLIT_NEGATIVE_AMOUNT,
        SPLIT_AMOUNT_INVALID,
        SPLIT_PART_ZERO,
        /** A row other than the last used one has no amount. */
        SPLIT_AMOUNT_MISSING,
        SPLIT_REMAINDER_ZERO,
        SPLIT_REMAINDER_NEGATIVE,
        /** Every row has an amount and they add up to less (more) than the transaction; {@link #count()} is the difference in cents. */
        SPLIT_SUM_SHORT,
        SPLIT_SUM_OVER,
        SPLIT_TRANSACTION_ZERO,
        SPLIT_NOTE_TOO_LONG,
        /** A row of a split has both a category and a person it is advanced for (issue #156). */
        SPLIT_PART_BOTH,
        /** The name a part is advanced for is longer than {@link SplitParts#MAX_PERSON_LENGTH} (issue #156). */
        ADVANCE_PERSON_TOO_LONG,
        /** An advanced part on a row that is not an outgoing, booked, non-transfer row of a private account that is not the bookkeeping one (issue #156). */
        ADVANCE_NOT_ALLOWED,
        /** An advance of the transaction has a repayment linked: unlink it before the split changes (issue #156). */
        ADVANCE_SETTLED,
        /** A split on a transaction that is linked as the repayment of an advance (issue #156). */
        REPAYMENT,
        /** A transfer between the owner's own accounts has no category (issue #96). */
        TRANSFER,
        /** Archiving a category a budget limit applies to this month (issue #119): the owner removes the budget first. */
        BUDGET_CURRENT,
        /** Deleting a category that has budget rows, a removed budget and past months included (issue #119). */
        BUDGET_HISTORY,
        /** Setting one category on several inbox rows of a counterparty (issue #147): none chosen, more than a page, or a row of another counterparty. */
        NOTHING_CHOSEN,
        TOO_MANY_CHOSEN,
        NOT_SAME_COUNTERPARTY
    }

    private final Reason reason;
    private final String field;
    private final long count;
    private final int row;

    public CategoryException(Reason reason) {
        this(reason, null, 0);
    }

    public CategoryException(Reason reason, String field) {
        this(reason, field, 0);
    }

    public CategoryException(Reason reason, String field, long count) {
        this(reason, field, count, 0);
    }

    /** A refusal about one row of a repeated form (issue #708): {@code row} is the row as numbered on the page, from 1. The message does not change. */
    public CategoryException(Reason reason, String field, long count, int row) {
        super("refused: " + reason + (field == null ? "" : " (" + field + ")"));
        this.reason = reason;
        this.field = field;
        this.count = count;
        this.row = row;
    }

    public Reason reason() {
        return reason;
    }

    /** The form field the reason is about ({@code counterparty}, {@code iban}, {@code words}, {@code account}, {@code scope}, {@code category}), or null. */
    public String field() {
        return field;
    }

    /** How many rules or transactions stand in the way, or the difference in cents of a split that does not add up. Never in the message. */
    public long count() {
        return count;
    }

    /**
     * The row of a repeated form (the split) the refusal is about, as numbered on the page and counted from 1 (issue #708), or 0 when it is about the
     * whole form or the form has no rows. Never in the message.
     */
    public int row() {
        return row;
    }
}
