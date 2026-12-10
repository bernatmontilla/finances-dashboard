package finances.importing;

import finances.accounts.DeliveredTransaction;
import java.time.LocalDate;
import java.util.List;

/**
 * What reading a file with a mapping gave, before anything is stored: the transactions that can be
 * imported, the rows that cannot (with their reasons), the first records as they are in the file, and
 * the balance of its newest row when the mapping has a balance column.
 *
 * @param rows how many non-blank data rows the file holds (header and blank lines not counted)
 * @param head the first records of the file as read, the header row included
 * @param columns the most columns seen in the first records
 * @param balance the balance after the newest row, when there is one and it can be told which row that is
 * @param balanceUndeterminable the file has a balance column but which row is the newest one cannot be told: rows were refused, or its newest date holds rows with different balances in an order that cannot be told
 * @param dailyBalances the end-of-day balance of every booking date whose balance can be told, oldest day first (empty when a refused row's date could not be read); {@code balance} is the newest of them
 * @param balanceDaysLeftOut the booking dates, oldest first, that hold a balance but were left out because one of their rows was refused (issue #535)
 * @param balanceDaysUnplaced a row was refused whose date could not be read, so it is not known which day it belongs to and no day is used
 */
public record ParsedFile(int rows, List<DeliveredTransaction> transactions, List<RefusedRow> refused,
        List<List<String>> head, int columns, Balance balance, boolean balanceUndeterminable,
        List<Balance> dailyBalances, List<LocalDate> balanceDaysLeftOut, boolean balanceDaysUnplaced) {

    /**
     * The balance at the end of a booking date (the balance after its last row) and that date.
     *
     * @param partial the date is the oldest or the newest of the file, so the file may hold only part of that day
     */
    public record Balance(long cents, LocalDate date, boolean partial) {

        public Balance(long cents, LocalDate date) {
            this(cents, date, true);
        }
    }
}
