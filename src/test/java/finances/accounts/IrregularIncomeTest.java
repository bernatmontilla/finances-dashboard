package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.RepeatingCharges.Charge;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The rule for an irregular income source (issue #530): plain values in, a result or nothing out. Fictional amounts. */
class IrregularIncomeTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 20);

    private long ids;

    private Charge pay(String day, long cents) {
        return new Charge(ids++, LocalDate.parse(day), cents);
    }

    private Optional<IrregularIncome.Found> find(Charge... charges) {
        List<Charge> sorted = new ArrayList<>(List.of(charges));
        sorted.sort(java.util.Comparator.comparing(Charge::booked).thenComparingLong(Charge::id));
        return IrregularIncome.find(sorted, TODAY);
    }

    @Test
    void threeDistinctMonthsWithTheNewestThisMonthGiveAResultButTwoDoNot() {
        assertThat(find(pay("2026-08-03", 10000), pay("2026-10-17", 30000), pay("2026-12-02", 20000))).isPresent();
        assertThat(find(pay("2026-10-17", 30000), pay("2026-12-02", 20000))).isEmpty();
    }

    @Test
    void twoPaymentsOfOneMonthCountAsOneMonthAndAreAddedTogether() {
        assertThat(find(pay("2026-10-01", 10000), pay("2026-10-20", 2340), pay("2026-12-02", 50000))).isEmpty();

        IrregularIncome.Found found = find(pay("2026-09-01", 99900), pay("2026-10-01", 10000), pay("2026-10-20", 2340),
                pay("2026-12-02", 50000)).orElseThrow();

        assertThat(found.months()).isEqualTo(3);
        assertThat(found.charges()).hasSize(4);
        // Totals 999.00, 123.40 and 500.00: the median is 500.00.
        assertThat(found.expectedCents()).isEqualTo(50000);
    }

    @Test
    void aPayerWhoseNewestPaymentIsMoreThanTwoMonthsOldHasStopped() {
        assertThat(find(pay("2026-06-02", 10000), pay("2026-07-02", 20000), pay("2026-09-30", 30000))).isEmpty();
        assertThat(find(pay("2026-06-02", 10000), pay("2026-07-02", 20000), pay("2026-10-01", 30000))).isPresent();
    }

    @Test
    void aPaymentTwelveMonthsBackIsOutsideTheWindowAndElevenMonthsBackInside() {
        assertThat(find(pay("2025-12-31", 10000), pay("2026-11-02", 20000), pay("2026-12-02", 30000))).isEmpty();
        IrregularIncome.Found found = find(pay("2026-01-01", 10000), pay("2026-11-02", 20000), pay("2026-12-02", 30000)).orElseThrow();
        assertThat(found.months()).isEqualTo(3);
    }

    @Test
    void theExpectedAmountIsTheMedianOfTheMonthlyTotalsAndTheLowerMiddleOneForAnEvenCount() {
        assertThat(find(pay("2026-10-02", 10000), pay("2026-11-02", 30000), pay("2026-12-02", 20000)).orElseThrow().expectedCents())
                .isEqualTo(20000);
        assertThat(find(pay("2026-09-02", 10000), pay("2026-10-02", 20000), pay("2026-11-02", 30000), pay("2026-12-02", 40000))
                .orElseThrow().expectedCents()).isEqualTo(20000);
    }

    @Test
    void thePaymentsAreKeptNewestFirst() {
        IrregularIncome.Found found = find(pay("2026-10-02", 10000), pay("2026-11-02", 30000), pay("2026-12-02", 20000)).orElseThrow();

        assertThat(found.charges()).extracting(Charge::booked)
                .containsExactly(LocalDate.of(2026, 12, 2), LocalDate.of(2026, 11, 2), LocalDate.of(2026, 10, 2));
        assertThat(found.newest().booked()).isEqualTo(LocalDate.of(2026, 12, 2));
    }
}
