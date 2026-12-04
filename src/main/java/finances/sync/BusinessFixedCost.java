package finances.sync;

import finances.money.Rhythm;
import java.time.LocalDate;

/**
 * One fixed cost of a valid answer of the business-fixed-costs source ({@code docs/contracts/business-fixed-costs-source.md}): what the
 * dashboard keeps. {@code amountCents} is the cost of one charge, 0 or more; {@code nextDue} the next charge the tool has not seen paid;
 * {@code counterparty} is null when the source gave none.
 */
public record BusinessFixedCost(String id, String name, long amountCents, Rhythm rhythm, LocalDate nextDue, String counterparty) {
}
