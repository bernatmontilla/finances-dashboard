package finances.accounts;

import finances.money.Money;
import finances.money.Rhythm;
import java.time.Instant;
import java.time.LocalDate;

/**
 * A stored income proposal as it is in the table (issue #528), including one that an income source or a rejection now hides and its
 * detection moment. {@link IncomeProposal} is the open one the page shows.
 */
public record StoredIncomeProposal(long id, String name, String counterpartyName, String counterpartyIban, Money amount, Rhythm rhythm,
        LocalDate firstDue, LocalDate latestBooked, Instant detectedAt) {
}
