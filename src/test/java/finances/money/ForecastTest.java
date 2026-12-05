package finances.money;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.money.Forecast.Event;
import finances.money.Forecast.Kind;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The forecast rules on plain values (issue #122): no database, no web layer. Fictional amounts only. */
class ForecastTest {

    private static LocalDate day(String text) {
        return LocalDate.parse(text);
    }

    private static Money eur(String typed) {
        return Money.parse(typed);
    }

    private static Event in(String date, String label, String amount) {
        return new Event(day(date), Kind.INCOME, label, eur(amount), false);
    }

    private static Event out(String date, Kind kind, String label, String amount) {
        return new Event(day(date), kind, label, eur(amount).negate(), false);
    }

    private static List<LocalDate> ends(String... days) {
        return java.util.Arrays.stream(days).map(LocalDate::parse).toList();
    }

    @Test
    void theBalanceOfADayIsTheBalanceAtTheEndOfItWithAllItsEventsApplied() {
        Forecast.Result result = Forecast.of(day("2027-03-10"), eur("100.00"),
                List.of(out("2027-03-12", Kind.FIXED_COST, "Example Landlord", "150.00"), in("2027-03-12", "Monthly allowance", "100.00")),
                ends("2027-03-17"));

        assertThat(result.periods()).hasSize(1);
        assertThat(result.periods().getFirst().balance().format()).isEqualTo("€50.00");
        assertThat(result.lowest().amount().format()).as("the balance in the middle of a day is not known").isEqualTo("€50.00");
        assertThat(result.lowest().date()).isEqualTo(day("2027-03-12"));
    }

    @Test
    void theLowestPointIsTheEarliestDayOfATieAndTheStartBalanceCounts() {
        Forecast.Result tie = Forecast.of(day("2027-03-10"), eur("100.00"),
                List.of(out("2027-03-11", Kind.FIXED_COST, "Example Gym", "60.00"), in("2027-03-12", "Monthly allowance", "60.00"),
                        out("2027-03-13", Kind.FIXED_COST, "Example Gym", "60.00")),
                ends("2027-03-17"));
        assertThat(tie.lowest().date()).isEqualTo(day("2027-03-11"));
        assertThat(tie.lowest().amount().format()).isEqualTo("€40.00");

        Forecast.Result startIsLowest = Forecast.of(day("2027-03-10"), eur("10.00"), List.of(in("2027-03-10", "Monthly allowance", "90.00")),
                ends("2027-03-17"));
        assertThat(startIsLowest.lowest().date()).isEqualTo(day("2027-03-10"));
        assertThat(startIsLowest.lowest().amount().format()).isEqualTo("€10.00");
    }

    @Test
    void anEventBeforeTheStartCountsOnTheStartDayAndOneAfterTheLastDayCountsForNothing() {
        Forecast.Result result = Forecast.of(day("2027-03-10"), eur("100.00"),
                List.of(new Event(day("2027-03-01"), Kind.FIXED_COST, "Example Gym", eur("30.00").negate(), true),
                        out("2027-04-30", Kind.RESERVATION, "Holiday", "999.00")),
                ends("2027-03-17"));

        assertThat(result.periods().getFirst().balance().format()).isEqualTo("€70.00");
        assertThat(result.lowest().date()).isEqualTo(day("2027-03-10"));
        assertThat(result.periods().getFirst().events()).hasSize(1);
    }

    @Test
    void eachPeriodStartsWhereTheLastEndedAndItsLinesAddUpToItsEnd() {
        Forecast.Result result = Forecast.of(day("2027-03-10"), eur("1000.00"),
                List.of(in("2027-03-25", "Monthly allowance", "1500.00"), out("2027-04-01", Kind.FIXED_COST, "Example Landlord", "1200.00"),
                        out("2027-04-20", Kind.RESERVATION, "Holiday", "600.00")),
                ends("2027-03-17", "2027-03-24", "2027-03-31", "2027-04-30"));

        assertThat(result.periods()).extracting(p -> p.balance().format()).containsExactly("€1,000.00", "€1,000.00", "€2,500.00", "€700.00");
        for (int i = 1; i < result.periods().size(); i++) {
            assertThat(result.periods().get(i).start()).isEqualTo(result.periods().get(i - 1).balance());
        }
        for (Forecast.Period period : result.periods()) {
            long sum = period.lines().stream().mapToLong(l -> l.amount().cents()).sum();
            assertThat(period.start().cents() + sum).as("the lines of the period to " + period.end()).isEqualTo(period.balance().cents());
        }
        assertThat(result.periodOf(result.lowest().date()).end()).isEqualTo(day("2027-04-30"));
    }

    @Test
    void theEverydaySpendingOfACategoryIsOneLineForThePeriodButEveryDayCountsForTheLowestPoint() {
        List<Event> events = Forecast.spreadDaily(eur("30.00"), day("2027-03-10"), day("2027-03-12")).stream()
                .map(part -> new Event(day("2027-03-10"), Kind.BUDGET, "Groceries", part.negate(), false)).toList();
        Forecast.Result result = Forecast.of(day("2027-03-10"), eur("100.00"), events, ends("2027-03-12"));

        assertThat(result.periods().getFirst().lines()).hasSize(1);
        assertThat(result.periods().getFirst().lines().getFirst().amount().format()).isEqualTo("-€30.00");
        assertThat(result.periods().getFirst().balance().format()).isEqualTo("€70.00");
    }

    @Test
    void spreadingAnAmountOverDaysLosesAndAddsNoCent() {
        for (long cents : new long[] {0, 1, 3, 7, 100, 10_000, 99_999, 100_000_000_000L}) {
            for (int days : new int[] {1, 7, 28, 30, 31}) {
                LocalDate from = day("2027-03-01");
                List<Money> parts = Forecast.spreadDaily(Money.eur(cents), from, from.plusDays(days - 1));
                assertThat(parts).hasSize(days);
                assertThat(parts.stream().mapToLong(Money::cents).sum()).as(cents + " cents over " + days + " days").isEqualTo(cents);
                long smallest = parts.stream().mapToLong(Money::cents).min().orElseThrow();
                long largest = parts.stream().mapToLong(Money::cents).max().orElseThrow();
                assertThat(largest - smallest).as("no day gets more than a cent above another").isLessThanOrEqualTo(1);
            }
        }
        assertThat(Forecast.spreadDaily(eur("1.00"), day("2027-03-10"), day("2027-03-09"))).isEmpty();
        assertThatThrownBy(() -> Forecast.spreadDaily(eur("1.00").negate(), day("2027-03-10"), day("2027-03-12")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aSumThatDoesNotFitIsNotShownAndNeverWrapsAround() {
        Money big = Money.eur(Long.MAX_VALUE - 5);
        Forecast.Result result = Forecast.of(day("2027-03-10"), big, List.of(in("2027-03-11", "Monthly allowance", "100.00")), ends("2027-03-17"));

        assertThat(result.shown()).isFalse();
        assertThat(result.status()).isEqualTo(Forecast.Status.TOO_LARGE);
        assertThat(result.periods()).isEmpty();
        assertThat(result.lowest()).isNull();
    }

    @Test
    void periodEndsBeforeTheStartAreRefused() {
        assertThatThrownBy(() -> Forecast.of(day("2027-03-10"), eur("1.00"), List.of(), ends("2027-03-09")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Forecast.of(day("2027-03-10"), eur("1.00"), List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void severalPeriodEndsOnTheSameDayAreOnePeriod() {
        Forecast.Result result = Forecast.of(day("2027-03-10"), eur("1.00"), List.of(), ends("2027-03-10", "2027-03-10", "2027-03-31"));
        assertThat(result.periods()).extracting(Forecast.Period::end).containsExactly(day("2027-03-10"), day("2027-03-31"));
    }

    @Test
    void theDaysHaveOnePointForEveryDayAndTheLastOneIsTheLastBalance() {
        Forecast.Result result = Forecast.of(day("2027-03-10"), eur("100.00"), List.of(out("2027-03-12", Kind.FIXED_COST, "Example Gym", "30.00")),
                ends("2027-03-13", "2027-03-17"));

        assertThat(result.days()).hasSize(8);
        assertThat(result.days().getFirst().date()).isEqualTo(day("2027-03-10"));
        assertThat(result.days().getLast().date()).isEqualTo(day("2027-03-17"));
        assertThat(result.days().getLast().amount()).isEqualTo(result.periods().getLast().balance());
    }

    @Test
    void theSegmentStartsWithTheStartBalanceAndItsLowestValueIsTheLowestPoint() {
        Forecast.Result lowLater = Forecast.of(day("2027-03-10"), eur("100.00"), List.of(out("2027-03-12", Kind.FIXED_COST, "Example Gym", "30.00")),
                ends("2027-03-17"));
        List<BalanceSeries.Step> steps = lowLater.segment().steps();
        assertThat(steps.getFirst()).isEqualTo(new BalanceSeries.Step(day("2027-03-10"), day("2027-03-10"), 10_000));
        assertThat(steps.stream().mapToLong(BalanceSeries.Step::cents).min().orElseThrow()).isEqualTo(lowLater.lowest().amount().cents());
        assertThat(steps.getLast().to()).isEqualTo(day("2027-03-17"));
        for (int i = 1; i < steps.size(); i++) {
            assertThat(steps.get(i).from()).as("a step starts on the day the one before ends").isEqualTo(steps.get(i - 1).to());
        }

        Forecast.Result startIsLowest = Forecast.of(day("2027-03-10"), eur("10.00"), List.of(in("2027-03-10", "Monthly allowance", "90.00")),
                ends("2027-03-17"));
        assertThat(startIsLowest.segment().steps().stream().mapToLong(BalanceSeries.Step::cents).min().orElseThrow())
                .as("the start balance is inside the drawn range").isEqualTo(startIsLowest.lowest().amount().cents()).isEqualTo(1_000);
    }

    @Test
    void anAmountThatDoesNotFitGivesNoDaysAndNoSegment() {
        Forecast.Result result = Forecast.of(day("2027-03-10"), Money.eur(Long.MAX_VALUE),
                List.of(new Event(day("2027-03-11"), Kind.INCOME, "Example Client BV", Money.eur(1), false)), ends("2027-03-17"));
        assertThat(result.shown()).isFalse();
        assertThat(result.days()).isEmpty();
        assertThat(result.segment()).isNull();
    }

    @Test
    void theAverageOfACategoryIsOneLineAndStaysApartFromABudgetOfTheSameName() {
        List<Event> events = new java.util.ArrayList<>();
        for (Money part : Forecast.spreadDaily(eur("30.00"), day("2027-03-10"), day("2027-03-12"))) {
            events.add(new Event(day("2027-03-10"), Kind.AVERAGE, "Eating out", part.negate(), false));
            events.add(new Event(day("2027-03-10"), Kind.BUDGET, "Eating out", part.negate(), false));
        }
        Forecast.Result result = Forecast.of(day("2027-03-10"), eur("100.00"), events, ends("2027-03-12"));

        assertThat(result.periods().getFirst().lines()).extracting(Forecast.Line::kind, l -> l.amount().format())
                .containsExactlyInAnyOrder(org.assertj.core.api.Assertions.tuple(Kind.BUDGET, "-€30.00"),
                        org.assertj.core.api.Assertions.tuple(Kind.AVERAGE, "-€30.00"));
        assertThat(result.periods().getFirst().balance().format()).isEqualTo("€40.00");
    }

    @Test
    void freeToSpendIsTheBalanceMinusWhatAnOpenReservationHoldsBackUntilItsDueDate() {
        // 100.00 reserved on the 10th, building up 10.00 a day towards 200.00, which is due on the 20th.
        Forecast.Hold holiday = new Forecast.Hold(eur("200.00"), day("2027-03-20"), day("2027-03-10"), eur("100.00"));
        Forecast.Result result = Forecast.of(day("2027-03-10"), eur("500.00"), List.of(out("2027-03-20", Kind.RESERVATION, "Holiday", "200.00")),
                ends("2027-03-15", "2027-03-22"), List.of(holiday));

        assertThat(result.freeDays().getFirst().amount().format()).as("the first day holds back what is reserved today").isEqualTo("€400.00");
        assertThat(result.periods().getFirst().free().format()).as("half way, 150.00 is held").isEqualTo("€350.00");
        assertThat(result.freeDays().get(9).amount().format()).as("the day before it is due, almost all is held").isEqualTo("€310.00");
        assertThat(result.freeLowest().amount().format()).as("paying it is the lowest point: the money is gone").isEqualTo("€300.00");
        assertThat(result.freeLowest().date()).isEqualTo(day("2027-03-20"));
        assertThat(result.freeDays().get(10).amount().format()).as("on its due date it is paid and holds nothing").isEqualTo("€300.00");
        assertThat(result.periods().getLast().free()).isEqualTo(result.periods().getLast().balance());
    }

    @Test
    void anOverdueReservationHoldsNothingAndWithoutHoldsFreeToSpendIsTheBalance() {
        Forecast.Hold overdue = new Forecast.Hold(eur("200.00"), day("2027-03-01"), day("2027-02-01"), Money.zero());
        Forecast.Result withHold = Forecast.of(day("2027-03-10"), eur("500.00"), List.of(out("2027-03-10", Kind.RESERVATION, "Holiday", "200.00")),
                ends("2027-03-17"), List.of(overdue));
        assertThat(withHold.freeDays().getFirst().amount()).isEqualTo(withHold.days().getFirst().amount());

        Forecast.Result none = Forecast.of(day("2027-03-10"), eur("500.00"), List.of(), ends("2027-03-17"));
        assertThat(none.freeDays()).isEqualTo(none.days());
        assertThat(none.freeLowest()).isEqualTo(none.lowest());
    }
}
