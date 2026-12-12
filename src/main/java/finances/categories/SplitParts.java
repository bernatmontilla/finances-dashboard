package finances.categories;

import static finances.categories.CategoryException.Reason;

import finances.money.AmountFormatException;
import finances.money.Money;
import java.util.ArrayList;
import java.util.List;

/**
 * Checks and builds the parts of a split from what the form posted (issue #99, docs/decisions/99-splits.md). Pure: it does not touch the
 * database, so it does not know whether a category exists; {@link CategoryService#setSplit} checks that. All amounts are integer cents through
 * {@link Money#parse}. Amounts are typed as sizes without a sign; the sign of the parts is the sign of the transaction. A refusal carries a
 * reason and never a value in its message (hard rule 11); the difference of a sum that does not add up is in {@link CategoryException#count()}.
 */
public final class SplitParts {

    public static final int MIN_PARTS = 2;
    public static final int MAX_PARTS = 10;
    public static final int MAX_NOTE_LENGTH = 200;
    /** The value of the category choice that makes a part "no category" by hand (issue #258), as for a whole transaction (issue #144). */
    public static final String NO_CATEGORY = "none";
    /** The longest name a part can be advanced for (issue #156); the same limit as the database check. */
    public static final int MAX_PERSON_LENGTH = 100;

    private SplitParts() {
    }

    /**
     * One row of the form as typed: the category id, or the name of the person the part is advanced for (issue #156), the size of the part and
     * an optional note.
     */
    public record Row(String category, String person, String amount, String note) {

        public Row {
            category = category == null ? "" : category.strip();
            person = person == null ? "" : person.strip();
            amount = amount == null ? "" : amount.strip();
            note = note == null ? "" : note.strip();
        }

        /** A row for a category only, as the form was before advances. */
        public Row(String category, String amount, String note) {
            this(category, "", amount, note);
        }

        /** A row with no category, no person and no amount is ignored (a note alone does not make it a part). */
        boolean used() {
            return !category.isEmpty() || !person.isEmpty() || !amount.isEmpty();
        }
    }

    /**
     * A part ready to be stored: exactly one of {@code categoryId}, {@code person} and {@code noCategory} is set. A part with a person is advanced
     * for that person and counts in no category (issue #156); a part with {@code noCategory} is the owner's spending that has no category by hand
     * (issue #258).
     *
     * @param categoryId null for an advanced part and for a no-category part
     * @param person the stripped name the part is advanced for, null for the others
     * @param noCategory the owner chose "no category" for this part
     * @param amountCents signed like the transaction, never 0
     * @param note null when there is none
     * @param row the row of the form it came from, as numbered on the page from 1 (issue #708); 0 when it did not come from a form
     */
    public record Part(Long categoryId, String person, boolean noCategory, long amountCents, String note, int row) {

        public Part {
            if ((categoryId != null ? 1 : 0) + (person != null ? 1 : 0) + (noCategory ? 1 : 0) != 1) {
                throw new IllegalArgumentException("a part has a category, a person or no category: one of them");
            }
        }

        /** A part that did not come from a form row. */
        public Part(Long categoryId, String person, boolean noCategory, long amountCents, String note) {
            this(categoryId, person, noCategory, amountCents, note, 0);
        }

        /** A part with a category or a person, as before no-category parts. */
        public Part(Long categoryId, String person, long amountCents, String note) {
            this(categoryId, person, false, amountCents, note);
        }

        public boolean isAdvance() {
            return person != null;
        }

        public boolean isNoCategory() {
            return noCategory;
        }
    }

    /**
     * Builds the parts of a transaction of {@code transactionCents} from the rows of the form. The last used row may leave its amount empty and
     * then takes the remainder; when every row has an amount they must add up to the size of the transaction exactly.
     *
     * @throws CategoryException the reason is one of the {@code SPLIT_*} ones, {@code ADVANCE_PERSON_TOO_LONG} for a name over
     *     {@link #MAX_PERSON_LENGTH}, or {@code UNKNOWN_CATEGORY} for a row that has no person and whose category is missing or not a number
     */
    public static List<Part> build(long transactionCents, List<Row> rows) {
        if (transactionCents == 0) {
            throw new CategoryException(Reason.SPLIT_TRANSACTION_ZERO);
        }
        // The row of a refusal is its place in the list the form posted, not among the rows that are used: that is the number on the page (issue #708).
        List<Row> used = new ArrayList<>();
        List<Integer> numbers = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).used()) {
                used.add(rows.get(i));
                numbers.add(i + 1);
            }
        }
        if (used.size() < MIN_PARTS) {
            throw new CategoryException(Reason.SPLIT_TOO_FEW);
        }
        if (used.size() > MAX_PARTS) {
            throw new CategoryException(Reason.SPLIT_TOO_MANY);
        }
        long size = Math.abs(transactionCents);
        long sign = Long.signum(transactionCents);
        long[] sizes = new long[used.size()];
        Long[] categories = new Long[used.size()];
        String[] people = new String[used.size()];
        boolean[] none = new boolean[used.size()];
        long others = 0;
        boolean remainder = false;
        for (int i = 0; i < used.size(); i++) {
            Row row = used.get(i);
            int number = numbers.get(i);
            if (!row.category().isEmpty() && !row.person().isEmpty()) {
                throw new CategoryException(Reason.SPLIT_PART_BOTH, "person", 0, number);
            }
            if (row.person().isEmpty() && row.category().equals(NO_CATEGORY)) {
                none[i] = true;
            } else if (row.person().isEmpty()) {
                categories[i] = category(row.category(), number);
            } else if (row.person().length() > MAX_PERSON_LENGTH) {
                throw new CategoryException(Reason.ADVANCE_PERSON_TOO_LONG, "person", 0, number);
            } else {
                people[i] = row.person();
            }
            if (row.note().length() > MAX_NOTE_LENGTH) {
                throw new CategoryException(Reason.SPLIT_NOTE_TOO_LONG, "note", 0, number);
            }
            if (row.amount().isEmpty()) {
                if (i != used.size() - 1) {
                    throw new CategoryException(Reason.SPLIT_AMOUNT_MISSING, "amount", 0, number);
                }
                remainder = true;
                continue;
            }
            sizes[i] = size(row.amount(), number);
            try {
                others = Math.addExact(others, sizes[i]);
            } catch (ArithmeticException e) {
                throw new CategoryException(Reason.SPLIT_AMOUNT_INVALID, "amount", 0, number);
            }
        }
        int last = used.size() - 1;
        if (remainder) {
            long left = size - others;
            if (left == 0) {
                throw new CategoryException(Reason.SPLIT_REMAINDER_ZERO, "amount");
            }
            if (left < 0) {
                throw new CategoryException(Reason.SPLIT_REMAINDER_NEGATIVE, "amount");
            }
            sizes[last] = left;
        } else if (others != size) {
            throw new CategoryException(others < size ? Reason.SPLIT_SUM_SHORT : Reason.SPLIT_SUM_OVER, "amount", Math.abs(size - others));
        }
        List<Part> parts = new ArrayList<>();
        for (int i = 0; i < used.size(); i++) {
            String note = used.get(i).note();
            parts.add(new Part(categories[i], people[i], none[i], sign * sizes[i], note.isEmpty() ? null : note, numbers.get(i)));
        }
        return List.copyOf(parts);
    }

    private static long category(String text, int number) {
        try {
            long id = Long.parseLong(text);
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException e) {
            // falls through to the refusal
        }
        throw new CategoryException(Reason.UNKNOWN_CATEGORY, "category", 0, number);
    }

    /** The size of a part in cents: more than zero, read by {@link Money#parse}, no sign typed. */
    private static long size(String text, int number) {
        if (text.charAt(0) == '-') {
            throw new CategoryException(Reason.SPLIT_NEGATIVE_AMOUNT, "amount", 0, number);
        }
        if (text.charAt(0) == '+') {
            throw new CategoryException(Reason.SPLIT_AMOUNT_INVALID, "amount", 0, number);
        }
        long cents;
        try {
            cents = Money.parse(text).cents();
        } catch (AmountFormatException e) {
            throw new CategoryException(Reason.SPLIT_AMOUNT_INVALID, "amount", 0, number);
        }
        if (cents == 0) {
            throw new CategoryException(Reason.SPLIT_PART_ZERO, "amount", 0, number);
        }
        return cents;
    }
}
