package finances.importing;

import java.util.List;

/**
 * What an import did: the rows read, what the store did with them (added, updated, already known,
 * refused), the refused rows with their reasons (the first {@value #LISTED} are listed, the count is
 * complete), and what happened to the balance: the result for the newest day, and how many days of the file's
 * balances were added to the history, how many were left alone because the history already had a balance on that date, and how many
 * days an earlier file had stored were completed by a file that holds the whole day, and how many were left out because the owner removed that imported day.
 * {@code balanceDaysLeftOut} names the days (oldest first, at most {@value #LISTED}) that were not stored because a row of that day was refused;
 * {@code balanceDaysUnplaced} says that no day was stored because a refused row's date could not be read (issue #535).
 */
public record ImportReport(int rows, int added, int updated, int known, int refused, List<RefusedRow> refusedRows,
        BalanceResult balance, int balanceDaysAdded, int balanceDaysKept, int balanceDaysCompleted, int balanceDaysRemoved,
        List<java.time.LocalDate> balanceDaysLeftOut, boolean balanceDaysUnplaced) {

    public static final int LISTED = 200;

    /** The file held rows but none could be imported: nothing was stored. */
    public boolean everyRowFailed() {
        return rows > 0 && refused == rows;
    }

    /** The file held no data rows at all (only a header, or nothing). */
    public boolean noRows() {
        return rows == 0;
    }

    public boolean hasRefusedRows() {
        return !refusedRows.isEmpty();
    }
}
