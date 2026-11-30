package finances.accounts;

import java.time.LocalDate;

/**
 * What narrows the list of transactions (issue #84); every part that is null does not narrow. The parts combine with AND.
 *
 * @param text a phrase searched in the clean and the delivered counterparty and description, any case (ASCII letters)
 * @param accountId one account, archived ones included
 * @param scope the scope of the account
 * @param from the first booking day, included
 * @param to the last booking day, included
 * @param direction incoming (above zero) or outgoing (below zero)
 * @param minCents the smallest size of an amount in cents (the sign is ignored), included
 * @param maxCents the largest size of an amount in cents, included
 * @param categoryId the category a transaction has (the owner's choice, else what a rule gave it, issue #88), or {@link #NO_CATEGORY}
 *     for the ones that have none, or {@link #TRANSFERS} for the transfers between own accounts (issue #96), which have no category
 */
public record TransactionFilter(String text, Long accountId, Scope scope, LocalDate from, LocalDate to, Direction direction,
        Long minCents, Long maxCents, Long categoryId) {

    /** The longest search phrase; a longer one is cut. */
    public static final int MAX_TEXT_LENGTH = 100;

    /** What {@code categoryId} is for "no category" (a real id is never negative). */
    public static final long NO_CATEGORY = -1L;

    /** What {@code categoryId} is for "the transfers between own accounts": only those are listed. */
    public static final long TRANSFERS = -2L;

    public enum Direction {
        IN,
        OUT
    }

    /** A filter without a category part. */
    public TransactionFilter(String text, Long accountId, Scope scope, LocalDate from, LocalDate to, Direction direction, Long minCents,
            Long maxCents) {
        this(text, accountId, scope, from, to, direction, minCents, maxCents, null);
    }

    public TransactionFilter {
        text = text == null ? null : cut(text.strip());
        if (text != null && text.isEmpty()) {
            text = null;
        }
    }

    public static TransactionFilter none() {
        return new TransactionFilter(null, null, null, null, null, null, null, null, null);
    }

    public boolean isEmpty() {
        return text == null && accountId == null && scope == null && from == null && to == null && direction == null
                && minCents == null && maxCents == null && categoryId == null;
    }

    private static String cut(String text) {
        return text.length() <= MAX_TEXT_LENGTH ? text : text.substring(0, MAX_TEXT_LENGTH).strip();
    }
}
