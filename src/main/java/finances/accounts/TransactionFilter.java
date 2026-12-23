package finances.accounts;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * What narrows the list of transactions (issue #84); every part that is null does not narrow. The parts combine with AND.
 *
 * @param text a phrase searched in the clean and the delivered counterparty and description, ignoring accents and the case of any letter (issue #135, {@link SearchText}); a phrase
 *     that reads as the start of an IBAN (issue #136, see {@link #ibanPhrase()}) is searched in the counterparty IBAN as well
 * @param accountId one account, archived ones included
 * @param scope the scope of the account
 * @param from the first booking day, included
 * @param to the last booking day, included
 * @param direction incoming (above zero) or outgoing (below zero)
 * @param minCents the smallest size of an amount in cents (the sign is ignored), included
 * @param maxCents the largest size of an amount in cents, included
 * @param categoryId the category a transaction has (the owner's choice, else what a rule gave it, issue #88), or {@link #NO_CATEGORY}
 *     for the ones that have none, or {@link #TRANSFERS} for the transfers between own accounts (issue #96), which have no category, or {@link #FILED} for the ones filed automatically
 * @param accountIds several accounts (issue #136), archived ones included; a row of any of them matches. Together with {@code accountId}
 *     a row of any of the accounts of both matches. The page sets {@code accountId} for one account and this for two or more.
 * @param incomeRows the rows of one income source (issue #248), already worked out by {@link IncomeService#rowsOfSource}, or the rows of other
 *     income (issue #671, {@link IncomeService#otherIncomeRows}): only those rows match
 * @param hint the {@code category_hint} of a private expense from the bookkeeping tool (issue #590), compared whole and without the case of
 *     an ASCII letter, like the hint of a rule; only a row that has this hint matches, so every other row is left out
 */
public record TransactionFilter(String text, Long accountId, Scope scope, LocalDate from, LocalDate to, Direction direction,
        Long minCents, Long maxCents, Long categoryId, List<Long> accountIds, IncomeRows incomeRows, String hint) {

    /**
     * The incoming rows an income source counts (issue #248), as {@link IncomeAttribution} gives them: the source and the ids of its rows.
     * The attribution is Java code, not SQL, so the ids are read once by the caller and the filter only holds them.
     */
    public record IncomeRows(long sourceId, List<Long> rowIds) {

        /** What {@code sourceId} is for other income (issue #671): the rows counted for no source; a real source id is always above zero. */
        public static final long OTHER = 0L;

        public IncomeRows {
            rowIds = List.copyOf(rowIds);
        }

        /** The rows of other income, as {@link IncomeService#otherIncomeRows} gives them. */
        public static IncomeRows other(List<Long> rowIds) {
            return new IncomeRows(OTHER, rowIds);
        }

        public boolean isOther() {
            return sourceId == OTHER;
        }
    }

    /** What reads as the start of an IBAN: two letters and two digits, then letters and digits (spaces are taken out first). */
    private static final Pattern IBAN_START = Pattern.compile("[A-Za-z]{2}[0-9]{2}[A-Za-z0-9]*");

    /** The longest search phrase; a longer one is cut. */
    public static final int MAX_TEXT_LENGTH = 100;

    /** What {@code categoryId} is for "no category" (a real id is never negative). */
    public static final long NO_CATEGORY = -1L;

    /** What {@code categoryId} is for "the transfers between own accounts": only those are listed. */
    public static final long TRANSFERS = -2L;

    /** What {@code categoryId} is for "filed automatically", whatever the category. */
    public static final long FILED = -3L;

    public enum Direction {
        IN,
        OUT
    }

    /** A filter without a category part. */
    public TransactionFilter(String text, Long accountId, Scope scope, LocalDate from, LocalDate to, Direction direction, Long minCents,
            Long maxCents) {
        this(text, accountId, scope, from, to, direction, minCents, maxCents, null, List.of());
    }

    /** A filter without a part for an income source. */
    public TransactionFilter(String text, Long accountId, Scope scope, LocalDate from, LocalDate to, Direction direction, Long minCents,
            Long maxCents, Long categoryId, List<Long> accountIds) {
        this(text, accountId, scope, from, to, direction, minCents, maxCents, categoryId, accountIds, null);
    }

    /** A filter without a part for a category hint. */
    public TransactionFilter(String text, Long accountId, Scope scope, LocalDate from, LocalDate to, Direction direction, Long minCents,
            Long maxCents, Long categoryId, List<Long> accountIds, IncomeRows incomeRows) {
        this(text, accountId, scope, from, to, direction, minCents, maxCents, categoryId, accountIds, incomeRows, null);
    }

    /** A filter for one account at most. */
    public TransactionFilter(String text, Long accountId, Scope scope, LocalDate from, LocalDate to, Direction direction, Long minCents,
            Long maxCents, Long categoryId) {
        this(text, accountId, scope, from, to, direction, minCents, maxCents, categoryId, List.of());
    }

    public TransactionFilter {
        accountIds = accountIds == null ? List.of() : List.copyOf(accountIds);
        text = text == null ? null : cut(text.strip());
        if (text != null && text.isEmpty()) {
            text = null;
        }
        hint = hint == null ? null : cut(hint.strip());
        if (hint != null && hint.isEmpty()) {
            hint = null;
        }
    }

    /** The same filter that lists only the rows of an income source (issue #248). */
    public TransactionFilter withIncomeRows(IncomeRows rows) {
        return new TransactionFilter(text, accountId, scope, from, to, direction, minCents, maxCents, categoryId, accountIds, rows, hint);
    }

    /** The same filter that lists only the rows with this bookkeeping category hint (issue #590); null or blank does not narrow. */
    public TransactionFilter withHint(String hint) {
        return new TransactionFilter(text, accountId, scope, from, to, direction, minCents, maxCents, categoryId, accountIds, incomeRows, hint);
    }

    public static TransactionFilter none() {
        return new TransactionFilter(null, null, null, null, null, null, null, null, null);
    }

    /**
     * The phrase as an IBAN to look for (issue #136), or null when it does not read as the start of one: spaces taken out, at least four
     * characters, two letters and two digits first. A shorter or any other phrase never reaches the IBAN column, so searching "nl" or a
     * word does not list every Dutch counterparty.
     */
    public String ibanPhrase() {
        if (text == null) {
            return null;
        }
        String compact = text.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        return compact.length() >= 4 && IBAN_START.matcher(compact).matches() ? compact : null;
    }

    public boolean isEmpty() {
        return text == null && accountId == null && accountIds.isEmpty() && incomeRows == null && hint == null && scope == null && from == null && to == null && direction == null
                && minCents == null && maxCents == null && categoryId == null;
    }

    private static String cut(String text) {
        return text.length() <= MAX_TEXT_LENGTH ? text : text.substring(0, MAX_TEXT_LENGTH).strip();
    }
}
