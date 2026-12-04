package finances.accounts;

import finances.money.Money;
import java.time.LocalDate;

/**
 * What recording the end-of-day balances of an imported file did.
 *
 * @param newest what happened to the newest day (the last one given)
 * @param added how many days were added to the history
 * @param kept how many days were left alone because the history already had a balance on that date
 */
public record ImportedBalances(ImportedBalance newest, int added, int kept) {

    /** The balance at the end of one booking date, as a file gave it. */
    public record Day(Money amount, LocalDate date) {
    }
}
