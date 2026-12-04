package finances.accounts;

import finances.money.Money;
import finances.money.Rhythm;
import java.time.LocalDate;

/**
 * An income source that repeating incoming private money suggests (issue #167), open until the owner adds it as a source or says it is
 * not one. {@code amount} is the newest payment's amount, {@code firstDue} that payment's booking date and {@code latestBooked} the same
 * date, shown as the age of the proposal (hard rule 9). {@code counterpartyIban} is null for a payer that has none; {@code counterpartyName}
 * is null when the payments carry no name. {@code charges} counts the run.
 */
public record IncomeProposal(long id, String name, String counterpartyName, String counterpartyIban, String nameKey, Money amount,
        Rhythm rhythm, LocalDate firstDue, LocalDate latestBooked, int charges) {
}
