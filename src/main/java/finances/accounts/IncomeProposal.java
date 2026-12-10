package finances.accounts;

import finances.money.Money;
import finances.money.Rhythm;
import java.time.LocalDate;

/**
 * An income source that incoming private money suggests (issue #167, #530), open until the owner adds it as a source or says it is not one.
 * A {@code REPEATING} proposal comes from payments that repeat on a rhythm: {@code amount} is the newest payment's amount, {@code firstDue}
 * the date the source starts at and {@code rhythm} the rhythm. An {@code IRREGULAR} one comes from a payer that paid in several recent
 * months on no rhythm: {@code amount} is the typical monthly total, {@code rhythm} and {@code firstDue} are null. {@code latestBooked} is
 * the booking date of the newest payment, shown as the age of the proposal (hard rule 9). {@code counterpartyIban} is null for a payer that
 * has none; {@code counterpartyName} is null when the payments carry no name. {@code charges} counts the payments it rests on.
 */
public record IncomeProposal(long id, String name, String counterpartyName, String counterpartyIban, String nameKey, IncomeKind kind,
        Money amount, Rhythm rhythm, LocalDate firstDue, LocalDate latestBooked, int charges) {
}
