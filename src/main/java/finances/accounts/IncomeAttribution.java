package finances.accounts;

import finances.money.ChargeSchedule;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

/**
 * Which income source, and which month, an incoming transaction counts for (issue #118): the one place that says so. Pure rules on
 * plain values: nothing reads a clock or a database, nothing logs.
 *
 * <p>For one row, the first rule that applies:
 * <ol>
 *   <li>the owner's choice decides alone: a source and a month, or "no source" (other income in the booking month);</li>
 *   <li>the source whose payer is the row's counterparty. A source with an IBAN is matched on the IBAN only; one without on the
 *       normalised name only; an IBAN match beats a name match. A repeating source counts the row for the month of the expected date
 *       within {@link FixedCostService#MATCH_DAYS} days of the booking date (both ends included; the closest one, then the earlier one),
 *       else for the booking month; an irregular source counts it for the booking month. The amount plays no part: a changed
 *       subsidy is still received, and the difference shows the change;</li>
 *   <li>otherwise other income in the booking month.</li>
 * </ol>
 */
public final class IncomeAttribution {

    private IncomeAttribution() {
    }

    /** The payer of a source: {@code iban} compact upper case or null, {@code name} normalised ({@code ""} for none), and its schedule when repeating. */
    public record Payer(long sourceId, String iban, String name, ChargeSchedule schedule) {
    }

    /** An incoming row as attribution reads it: {@code iban} compact upper case or null, {@code name} normalised ({@code ""} for none). */
    public record Row(long id, LocalDate booked, String iban, String name) {
    }

    /** The owner's choice about a row: {@code sourceId} null means "no income of any source" (and then {@code month} is null). */
    public record Choice(Long sourceId, YearMonth month) {
    }

    /** {@code sourceId} is null for other income. */
    public record Result(Long sourceId, YearMonth month, boolean byHand) {

        public boolean isOther() {
            return sourceId == null;
        }
    }

    public static Result attribute(Row row, Optional<Choice> choice, List<Payer> payers) {
        YearMonth bookedIn = YearMonth.from(row.booked());
        if (choice.isPresent()) {
            Choice hand = choice.get();
            return hand.sourceId() == null ? new Result(null, bookedIn, true) : new Result(hand.sourceId(), hand.month(), true);
        }
        Optional<Payer> payer = payerOf(row, payers);
        if (payer.isEmpty()) {
            return new Result(null, bookedIn, false);
        }
        return new Result(payer.get().sourceId(), monthMeant(row.booked(), payer.get().schedule()), false);
    }

    /** The source whose payer paid this row: by IBAN first, then by name among the sources that have no IBAN. */
    static Optional<Payer> payerOf(Row row, List<Payer> payers) {
        if (row.iban() != null) {
            for (Payer payer : payers) {
                if (row.iban().equals(payer.iban())) {
                    return Optional.of(payer);
                }
            }
        }
        if (!row.name().isEmpty()) {
            for (Payer payer : payers) {
                if (payer.iban() == null && row.name().equals(payer.name())) {
                    return Optional.of(payer);
                }
            }
        }
        return Optional.empty();
    }

    /** The month of the expected date a booking belongs to, else its own month. */
    static YearMonth monthMeant(LocalDate booked, ChargeSchedule schedule) {
        YearMonth bookedIn = YearMonth.from(booked);
        if (schedule == null) {
            return bookedIn;
        }
        YearMonth best = null;
        long bestGap = Long.MAX_VALUE;
        LocalDate bestDate = null;
        for (int shift = -1; shift <= 1; shift++) {
            YearMonth candidate = bookedIn.plusMonths(shift);
            Optional<LocalDate> expected = schedule.chargeIn(candidate);
            if (expected.isEmpty()) {
                continue;
            }
            long gap = Math.abs(ChronoUnit.DAYS.between(booked, expected.get()));
            if (gap > FixedCostService.MATCH_DAYS) {
                continue;
            }
            if (gap < bestGap || (gap == bestGap && expected.get().isBefore(bestDate))) {
                best = candidate;
                bestGap = gap;
                bestDate = expected.get();
            }
        }
        return best == null ? bookedIn : best;
    }
}
