package finances.accounts;

import finances.money.Money;
import finances.money.Rhythm;
import java.time.Instant;
import java.time.LocalDate;

/**
 * A stored fixed cost proposal as it is in the table (issue #212), including one that a fixed cost or a rejection now hides and its
 * detection moment. {@link FixedCostProposal} is the open one the page shows.
 */
public record StoredProposal(long id, Scope scope, String name, String counterpartyName, String counterpartyIban, Money amount,
        Rhythm rhythm, LocalDate firstDue, LocalDate latestBooked, Instant detectedAt) {
}
