package finances.money;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.InvestmentTotal.Item;
import finances.money.InvestmentTotal.Reason;
import finances.money.InvestmentTotal.Status;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The total gain or loss over investment accounts (issue #281) without the web layer. Fictional, round amounts. */
class InvestmentTotalTest {

    private static final LocalDate DAY = LocalDate.parse("2026-09-30");

    private static Item item(long id, String name, long value, long putIn) {
        return new Item(id, name, true, InvestmentResult.of(List.of(new InvestmentResult.Flow(DAY.minusDays(10), putIn)),
                new InvestmentResult.Value(DAY, value)));
    }

    @Test
    void addsTheGainsAndMeasuresThemAgainstWhatWasPutInAtEachValue() {
        InvestmentTotal.Outcome outcome = InvestmentTotal.of(List.of(item(1, "A", 123_456, 100_000), item(2, "B", 90_000, 100_000)));

        assertThat(outcome.status()).isEqualTo(Status.KNOWN);
        assertThat(outcome.gain()).isEqualTo(13_456);
        assertThat(outcome.putIn()).hasValue(200_000);
        assertThat(outcome.tenthsOfPercent()).hasValue(67);
        assertThat(InvestmentResult.percent(67)).isEqualTo("6.7%");
        assertThat(outcome.counted()).containsExactly(1L, 2L);
        assertThat(outcome.leftOut()).isEmpty();
        assertThat(outcome.accounts()).isEqualTo(2);
    }

    @Test
    void aLossOffsetsAGain() {
        InvestmentTotal.Outcome outcome = InvestmentTotal.of(List.of(item(1, "A", 110_000, 100_000), item(2, "B", 75_000, 100_000)));

        assertThat(outcome.gain()).isEqualTo(-15_000);
        assertThat(outcome.tenthsOfPercent()).hasValue(-75);
    }

    @Test
    void aDepositAfterTheValueDayDoesNotChangeTheTotal() {
        Item later = new Item(1, "A", true, InvestmentResult.of(
                List.of(new InvestmentResult.Flow(DAY.minusDays(10), 100_000), new InvestmentResult.Flow(DAY.plusDays(5), 50_000)),
                new InvestmentResult.Value(DAY, 110_000)));

        InvestmentTotal.Outcome outcome = InvestmentTotal.of(List.of(later));

        assertThat(outcome.gain()).isEqualTo(10_000);
        assertThat(outcome.putIn()).hasValue(100_000);
    }

    @Test
    void anAccountWithoutAGainIsLeftOutWithItsReason() {
        Item noValue = new Item(1, "No value", false, InvestmentResult.of(List.of(new InvestmentResult.Flow(DAY, 100)), null));
        Item laterOnly = new Item(2, "Later", true, InvestmentResult.of(List.of(new InvestmentResult.Flow(DAY.plusDays(1), 100)),
                new InvestmentResult.Value(DAY, 500)));
        Item huge = new Item(3, "Huge", true, InvestmentResult.of(List.of(new InvestmentResult.Flow(DAY, Long.MIN_VALUE + 1)),
                new InvestmentResult.Value(DAY, Long.MAX_VALUE)));

        InvestmentTotal.Outcome outcome = InvestmentTotal.of(List.of(item(4, "Counted", 20_000, 10_000), noValue, laterOnly, huge));

        assertThat(outcome.counted()).containsExactly(4L);
        assertThat(outcome.accounts()).isEqualTo(4);
        assertThat(outcome.leftOut()).extracting(InvestmentTotal.LeftOut::reason).containsExactly(Reason.NO_VALUE, Reason.NO_PUT_IN, Reason.TOO_LARGE);
        assertThat(outcome.gain()).isEqualTo(10_000);
    }

    @Test
    void withNoAccountCountedThereIsNoTotalNotAZero() {
        InvestmentTotal.Outcome outcome = InvestmentTotal.of(List.of(
                new Item(1, "No value", false, InvestmentResult.of(List.of(), null))));

        assertThat(outcome.status()).isEqualTo(Status.NONE);
        assertThat(outcome.leftOut()).hasSize(1);
        assertThat(InvestmentTotal.of(List.of()).status()).isEqualTo(Status.NONE);
    }

    @Test
    void gainsThatDoNotAddUpInALongAreTooLargeNotWrapped() {
        Item a = new Item(1, "A", true, InvestmentResult.of(List.of(new InvestmentResult.Flow(DAY, 1)), new InvestmentResult.Value(DAY, Long.MAX_VALUE)));
        Item b = new Item(2, "B", true, InvestmentResult.of(List.of(new InvestmentResult.Flow(DAY, 1)), new InvestmentResult.Value(DAY, Long.MAX_VALUE)));

        InvestmentTotal.Outcome outcome = InvestmentTotal.of(List.of(a, b));

        assertThat(outcome.status()).isEqualTo(Status.TOO_LARGE);
        assertThat(outcome.putIn()).isEmpty();
        assertThat(outcome.tenthsOfPercent()).isEmpty();
    }

    @Test
    void aTotalPutInOfZeroOrLessShowsTheGainButNoReturn() {
        Item a = new Item(1, "A", true, InvestmentResult.of(List.of(new InvestmentResult.Flow(DAY, 10_000), new InvestmentResult.Flow(DAY, -10_000)),
                new InvestmentResult.Value(DAY, 5_000)));

        InvestmentTotal.Outcome outcome = InvestmentTotal.of(List.of(a));

        assertThat(outcome.status()).isEqualTo(Status.KNOWN);
        assertThat(outcome.gain()).isEqualTo(5_000);
        assertThat(outcome.putIn()).hasValue(0);
        assertThat(outcome.tenthsOfPercent()).isEmpty();
    }

    @Test
    void aReturnThatOverflowsIsEmptyButTheGainStays() {
        Item a = new Item(1, "A", true, InvestmentResult.of(List.of(new InvestmentResult.Flow(DAY, 1)), new InvestmentResult.Value(DAY, Long.MAX_VALUE / 100)));

        InvestmentTotal.Outcome outcome = InvestmentTotal.of(List.of(a));

        assertThat(outcome.status()).isEqualTo(Status.KNOWN);
        assertThat(outcome.tenthsOfPercent()).isEmpty();
    }

    @Test
    void whatWasPutInAfterTheValuesIsAddedUpOverTheAccountsCounted() {
        Item a = new Item(1, "A", true, InvestmentResult.of(
                List.of(new InvestmentResult.Flow(DAY.minusDays(10), 100_000), new InvestmentResult.Flow(DAY.plusDays(5), 50_000)),
                new InvestmentResult.Value(DAY, 110_000)));
        Item b = new Item(2, "B", true, InvestmentResult.of(
                List.of(new InvestmentResult.Flow(DAY.minusDays(10), 100_000), new InvestmentResult.Flow(DAY.plusDays(1), 20_000),
                        new InvestmentResult.Flow(DAY.plusDays(2), -5_000)),
                new InvestmentResult.Value(DAY, 90_000)));
        Item noValue = new Item(3, "C", false, InvestmentResult.of(List.of(new InvestmentResult.Flow(DAY.plusDays(1), 70_000)), null));

        InvestmentTotal.Outcome outcome = InvestmentTotal.of(List.of(a, b, noValue));

        assertThat(outcome.putInSince()).as("50.00 + (20.00 - 5.00); the account without a value adds nothing").hasValue(65_000);
        assertThat(outcome.counted()).containsExactly(1L, 2L);
    }

    @Test
    void nothingPutInAfterTheValuesIsZeroAndAnEmptyOutcomeHasNoFigure() {
        assertThat(InvestmentTotal.of(List.of(item(1, "A", 110_000, 100_000))).putInSince()).hasValue(0);
        assertThat(InvestmentTotal.of(List.of()).putInSince()).isEmpty();
    }

    @Test
    void putInAfterTheValuesThatDoesNotFitALongIsEmptyNotWrapped() {
        Item a = new Item(1, "A", true, InvestmentResult.of(
                List.of(new InvestmentResult.Flow(DAY.minusDays(10), 100), new InvestmentResult.Flow(DAY.plusDays(1), Long.MAX_VALUE)),
                new InvestmentResult.Value(DAY, 110)));
        Item b = new Item(2, "B", true, InvestmentResult.of(
                List.of(new InvestmentResult.Flow(DAY.minusDays(10), 100), new InvestmentResult.Flow(DAY.plusDays(1), 1)),
                new InvestmentResult.Value(DAY, 110)));

        InvestmentTotal.Outcome outcome = InvestmentTotal.of(List.of(a, b));

        assertThat(outcome.status()).isEqualTo(Status.KNOWN);
        assertThat(outcome.putInSince()).isEmpty();
    }
}
