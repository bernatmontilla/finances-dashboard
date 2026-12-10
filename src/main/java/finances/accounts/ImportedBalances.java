package finances.accounts;

import finances.money.Money;
import java.time.LocalDate;

/**
 * What recording the end-of-day balances of an imported file did.
 *
 * @param newest what happened to the newest day (the last one given)
 * @param added how many days were added to the history
 * @param kept how many days were left alone because the history already had a balance on that date
 * @param completed how many days an earlier import had stored were replaced by the value of a file that holds the whole day (issue #533); they are not in {@code added} or {@code kept}
 * @param removed how many days were left out because the owner had removed what an earlier import stored for that date (issue #534); not in {@code kept}
 */
public record ImportedBalances(ImportedBalance newest, int added, int kept, int completed, int removed) {

    public ImportedBalances(ImportedBalance newest, int added, int kept) {
        this(newest, added, kept, 0, 0);
    }

    /**
     * The balance at the end of one booking date, as a file gave it.
     *
     * @param partial the file may hold only part of this day: it is the oldest or the newest date of the file (or nothing says it is not).
     *        Only a day that is not partial may replace what an earlier import stored for the date.
     */
    public record Day(Money amount, LocalDate date, boolean partial) {

        public Day(Money amount, LocalDate date) {
            this(amount, date, true);
        }
    }
}
