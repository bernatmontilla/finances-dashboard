package finances.accounts;

import finances.money.ChargeSchedule;
import finances.money.Money;
import finances.money.Rhythm;
import java.time.Instant;
import java.time.LocalDate;

/**
 * An income source as stored (issue #118): kept by hand, never changed by a sync, an import or a restore. A repeating source has
 * {@code amount}, {@code rhythm} and {@code firstDue} (and maybe {@code endedOn}, the last day it may pay); an irregular one has none of
 * them, its expected amounts are per month. The payer ({@code counterpartyName}, {@code counterpartyIban}, the IBAN compact and upper
 * case) is optional: a source without one is linked by hand, and the first hand link gives it the payer of that transaction
 * (unless another source's payer already matches it).
 */
public record IncomeSource(long id, String name, IncomeKind kind, Money amount, Rhythm rhythm, LocalDate firstDue, LocalDate endedOn,
        String counterpartyName, String counterpartyIban, Instant createdAt, Instant changedAt) {

    public boolean isRepeating() {
        return kind == IncomeKind.REPEATING;
    }

    /** When a repeating source pays; null for an irregular one. */
    public ChargeSchedule schedule() {
        return isRepeating() ? new ChargeSchedule(firstDue, rhythm, endedOn) : null;
    }

    public boolean hasPayer() {
        return counterpartyIban != null || (counterpartyName != null && !counterpartyName.isBlank());
    }
}
