package finances.money;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.BalanceSeries.Segment;
import finances.money.InvestmentResult.Flow;
import finances.money.InvestmentResult.Value;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The amount put in, the gain and the simple return, and the line of the amount put in: whole cents only, no web layer. */
class InvestmentResultTest {

    private static final LocalDate MARCH_31 = LocalDate.of(2026, 3, 31);

    private static Flow flow(String day, long cents) {
        return new Flow(LocalDate.parse(day), cents);
    }

    @Test
    void aDepositAndAWithdrawalGiveTheAmountPutIn() {
        InvestmentResult result = InvestmentResult.of(List.of(flow("2026-01-10", 100_000), flow("2026-02-10", -20_000)), null);

        assertThat(result.putIn()).hasValue(80_000);
        assertThat(result.gain()).isEmpty();
        assertThat(result.tenthsOfPercent()).isEmpty();
    }

    @Test
    void aValueAboveWhatWasPutInIsAGainWithAOneDecimalReturn() {
        InvestmentResult result = InvestmentResult.of(List.of(flow("2026-01-10", 100_000)), new Value(MARCH_31, 110_000));

        assertThat(result.gain()).hasValue(10_000);
        assertThat(result.tenthsOfPercent()).hasValue(100);
        assertThat(InvestmentResult.percent(100)).isEqualTo("10.0%");
    }

    @Test
    void aLaterLowerValueIsALossAndTheReturnTruncatesTowardZero() {
        List<Flow> flows = List.of(flow("2026-01-10", 100_000));

        InvestmentResult loss = InvestmentResult.of(flows, new Value(LocalDate.of(2026, 6, 30), 90_000));
        assertThat(loss.gain()).hasValue(-10_000);
        assertThat(loss.tenthsOfPercent()).hasValue(-100);
        assertThat(InvestmentResult.percent(-100)).isEqualTo("-10.0%");

        InvestmentResult small = InvestmentResult.of(List.of(flow("2026-01-10", 30_000)), new Value(MARCH_31, 30_100));
        assertThat(small.tenthsOfPercent()).hasValue(3); // 0.333...% shows as 0.3%
        assertThat(InvestmentResult.of(List.of(flow("2026-01-10", 30_000)), new Value(MARCH_31, 29_900)).tenthsOfPercent()).hasValue(-3);
        assertThat(InvestmentResult.percent(3)).isEqualTo("0.3%");
        assertThat(InvestmentResult.percent(-3)).isEqualTo("-0.3%");
        assertThat(InvestmentResult.percent(123)).isEqualTo("12.3%");
        assertThat(InvestmentResult.percent(0)).isEqualTo("0.0%");
    }

    @Test
    void aDepositAfterTheValueIsNotCountedInTheGainAndIsNamedApart() {
        InvestmentResult result = InvestmentResult.of(
                List.of(flow("2026-01-10", 100_000), flow("2026-04-15", 50_000)), new Value(MARCH_31, 110_000));

        assertThat(result.putIn()).hasValue(150_000);
        assertThat(result.putInAtValue()).hasValue(100_000);
        assertThat(result.putInSince()).hasValue(50_000);
        assertThat(result.gain()).hasValue(10_000); // not a loss of 40,000
    }

    @Test
    void aFlowOnTheDayOfTheValueCountsInTheGain() {
        InvestmentResult result = InvestmentResult.of(List.of(flow("2026-03-31", 100_000)), new Value(MARCH_31, 100_000));

        assertThat(result.putInAtValue()).hasValue(100_000);
        assertThat(result.putInSince()).hasValue(0);
        assertThat(result.gain()).hasValue(0);
        assertThat(result.tenthsOfPercent()).hasValue(0);
    }

    @Test
    void anAmountPutInOfZeroOrLessShowsTheGainInEurosAndNoReturn() {
        InvestmentResult zero = InvestmentResult.of(List.of(flow("2026-01-10", 100_000), flow("2026-02-10", -100_000)),
                new Value(MARCH_31, 5_000));
        assertThat(zero.gain()).hasValue(5_000);
        assertThat(zero.tenthsOfPercent()).isEmpty();

        InvestmentResult negative = InvestmentResult.of(List.of(flow("2026-01-10", 100_000), flow("2026-02-10", -150_000)),
                new Value(MARCH_31, 5_000));
        assertThat(negative.putInAtValue()).hasValue(-50_000);
        assertThat(negative.gain()).hasValue(55_000);
        assertThat(negative.tenthsOfPercent()).isEmpty();

    }

    @Test
    void aValueWithNothingPutInOnOrBeforeItsDayShowsNoGainAtAll() {
        InvestmentResult none = InvestmentResult.of(List.of(), new Value(MARCH_31, 500_000));
        assertThat(none.gain()).isEmpty();
        assertThat(none.tenthsOfPercent()).isEmpty();
        assertThat(none.putInBeforeValue()).isFalse();

        InvestmentResult onlyLater = InvestmentResult.of(List.of(flow("2026-04-15", 50_000)), new Value(MARCH_31, 500_000));
        assertThat(onlyLater.gain()).isEmpty();
        assertThat(onlyLater.putInSince()).hasValue(50_000);
        assertThat(onlyLater.putInBeforeValue()).isFalse();
    }

    @Test
    void aSumOrGainOfLongMinValueIsEmptyBecauseMoneyCannotHoldIt() {
        long half = 1L << 62;
        InvestmentResult sum = InvestmentResult.of(List.of(flow("2026-01-10", -half), flow("2026-02-10", -half)), new Value(MARCH_31, 1));
        assertThat(sum.putIn()).isEmpty();
        assertThat(sum.gain()).isEmpty();

        InvestmentResult gain = InvestmentResult.of(List.of(flow("2026-01-10", Long.MAX_VALUE)), new Value(MARCH_31, -1));
        assertThat(gain.putInAtValue()).hasValue(Long.MAX_VALUE);
        assertThat(gain.gain()).isEmpty();
    }

    @Test
    void aResultThatWouldOverflowIsEmptyNotWrapped() {
        long big = Long.MAX_VALUE / 2 + 1;
        InvestmentResult sums = InvestmentResult.of(List.of(flow("2026-01-10", big), flow("2026-02-10", big)), new Value(MARCH_31, 1));
        assertThat(sums.putIn()).isEmpty();
        assertThat(sums.gain()).isEmpty();
        assertThat(sums.tenthsOfPercent()).isEmpty();

        InvestmentResult difference = InvestmentResult.of(List.of(flow("2026-01-10", -big)), new Value(MARCH_31, big + 1000));
        assertThat(difference.gain()).isEmpty();

        InvestmentResult times1000 = InvestmentResult.of(List.of(flow("2026-01-10", 1_000)), new Value(MARCH_31, Long.MAX_VALUE / 10));
        assertThat(times1000.gain()).isPresent();
        assertThat(times1000.tenthsOfPercent()).isEmpty();
    }

    @Test
    void theAmountPutInIsAStepLineFromTheFirstFlowToTodayWithNoBreak() {
        Optional<Segment> line = PutInSeries.of(
                List.of(flow("2026-01-10", 100_000), flow("2026-01-10", 5_000), flow("2026-03-10", -20_000)), LocalDate.of(2026, 6, 1));

        assertThat(line).isPresent();
        assertThat(line.get().steps()).extracting(BalanceSeries.Step::from, BalanceSeries.Step::to, BalanceSeries.Step::cents)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(LocalDate.of(2026, 1, 10), LocalDate.of(2026, 3, 10), 105_000L),
                        org.assertj.core.groups.Tuple.tuple(LocalDate.of(2026, 3, 10), LocalDate.of(2026, 6, 1), 85_000L));
    }

    @Test
    void noFlowsAndAnOverflowingTotalGiveNoLine() {
        assertThat(PutInSeries.of(List.of(), LocalDate.of(2026, 6, 1))).isEmpty();
        long big = Long.MAX_VALUE / 2 + 1;
        assertThat(PutInSeries.of(List.of(flow("2026-01-10", big), flow("2026-02-10", big)), LocalDate.of(2026, 6, 1))).isEmpty();
    }
}
