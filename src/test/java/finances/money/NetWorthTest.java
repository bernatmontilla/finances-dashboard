package finances.money;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.BalanceSeries.DayValue;
import finances.money.BalanceSeries.Segment;
import finances.money.BalanceSeries.Step;
import finances.money.NetWorth.Item;
import finances.money.NetWorth.Line;
import java.time.LocalDate;
import java.util.List;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

/** The rules of net worth (issue #265), without the web layer or a database. Fictional amounts only. */
class NetWorthTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 3, 1);

    private static Item item(long id, String name, String kind, String scope, long cents) {
        return new Item(id, name, kind, scope, kind.equals("debt"), OptionalLong.of(cents));
    }

    private static Item unknown(long id, String name, String kind, String scope) {
        return new Item(id, name, kind, scope, kind.equals("debt"), OptionalLong.empty());
    }

    private static DayValue day(String date, long cents) {
        return new DayValue(LocalDate.parse(date), cents);
    }

    private static Line line(boolean debt, int limit, DayValue... values) {
        return new Line(debt, BalanceSeries.of(List.of(values), TODAY, limit));
    }

    // ----- today

    @Test
    void debtIsSubtractedAndNeverAdded() {
        NetWorth.Today today = NetWorth.today(List.of(item(1, "Everyday", "current", "private", 123_456), item(2, "Rainy day", "savings", "private", 10_000),
                item(3, "Funds", "investment", "private", 1_234), item(4, "Student loan", "debt", "private", 10_000)));

        assertThat(today.total().known()).isTrue();
        assertThat(today.total().cents()).isEqualTo(124_690);
        assertThat(today.kinds()).extracting(NetWorth.Part::key).containsExactly("current", "savings", "investment", "debt");
        assertThat(today.kinds().getLast().figure().cents()).as("the amount owed, positive").isEqualTo(10_000);
        assertThat(today.scopes()).hasSize(1);
        assertThat(today.scopes().getFirst().figure().cents()).isEqualTo(124_690);
    }

    @Test
    void aDebtLargerThanTheAssetsGivesANegativeNetWorth() {
        NetWorth.Today today = NetWorth.today(List.of(item(1, "Everyday", "current", "private", 10_000), item(2, "Mortgage", "debt", "private", 25_000)));

        assertThat(today.total().cents()).isEqualTo(-15_000);
    }

    @Test
    void anAccountWithoutABalanceMeansNoTotalAndOnlyItsPartsHaveNoFigure() {
        NetWorth.Today today = NetWorth.today(List.of(item(1, "Everyday", "current", "private", 10_000), unknown(2, "Rainy day", "savings", "private"),
                item(3, "Business", "current", "business", 5_000)));

        assertThat(today.total().status()).isEqualTo(NetWorth.Status.UNKNOWN);
        assertThat(today.unknown()).containsExactly("Rainy day");
        assertThat(today.kinds()).extracting(p -> p.figure().status()).containsExactly(NetWorth.Status.KNOWN, NetWorth.Status.UNKNOWN);
        assertThat(today.scopes()).extracting(NetWorth.Part::key).containsExactly("private", "business");
        assertThat(today.scopes().get(0).figure().status()).isEqualTo(NetWorth.Status.UNKNOWN);
        assertThat(today.scopes().get(1).figure().cents()).as("the other part still shows").isEqualTo(5_000);
    }

    @Test
    void aSumThatDoesNotFitIsTooLargeNeverWrapped() {
        NetWorth.Today today = NetWorth.today(List.of(item(1, "A", "current", "private", Long.MAX_VALUE), item(2, "B", "savings", "private", 1)));

        assertThat(today.total().status()).isEqualTo(NetWorth.Status.TOO_LARGE);
        assertThat(today.kinds()).extracting(p -> p.figure().status()).containsExactly(NetWorth.Status.KNOWN, NetWorth.Status.KNOWN);
    }

    @Test
    void aBusinessAccountCountsInItsScopeAndInTheTotal() {
        NetWorth.Today today = NetWorth.today(List.of(item(1, "Everyday", "current", "private", 10_000), item(2, "Business", "current", "business", 5_000),
                item(3, "Business loan", "debt", "business", 2_000)));

        assertThat(today.total().cents()).isEqualTo(13_000);
        assertThat(today.scopes().get(1).figure().cents()).isEqualTo(3_000);
    }

    // ----- over time

    @Test
    void daysWhereEveryAccountHasAValueFormOneLineAndANewBalanceReplacesTheOldOnItsDay() {
        NetWorth.History history = NetWorth.overTime(List.of(line(false, 30, day("2026-01-01", 10_000), day("2026-01-11", 12_000)),
                line(true, 30, day("2026-01-01", 4_000))));

        assertThat(history.segments()).hasSize(1);
        List<Step> steps = history.segments().getFirst().steps();
        assertThat(steps.get(0)).isEqualTo(new Step(LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-11"), 6_000));
        assertThat(steps.get(1).from()).isEqualTo(LocalDate.parse("2026-01-11"));
        assertThat(steps.get(1).cents()).as("the new balance on its own day").isEqualTo(8_000);
    }

    @Test
    void aDayWithoutAValueForOneAccountIsABreakNeverAZero() {
        // the second account has a value only from 11 January and for 5 days after its last one: nothing is drawn before or after
        NetWorth.History history = NetWorth.overTime(List.of(line(false, 10, day("2026-01-01", 10_000), day("2026-01-10", 12_000)),
                line(false, 5, day("2026-01-11", 500), day("2026-01-14", 600))));

        assertThat(history.segments()).hasSize(1);
        assertThat(history.segments().getFirst().from()).isEqualTo(LocalDate.parse("2026-01-11"));
        assertThat(history.segments().getFirst().to()).isEqualTo(LocalDate.parse("2026-01-19"));
        assertThat(history.completeDays()).isEqualTo(9);
        assertThat(history.segments().stream().flatMap(s -> s.steps().stream()).mapToLong(Step::cents)).doesNotContain(0L);
    }

    @Test
    void aBreakInOneAccountSplitsTheLine() {
        // account two is missing from 6 to 9 January (limit 3 days): two stretches, nothing between
        NetWorth.History history = NetWorth.overTime(List.of(line(false, 30, day("2026-01-01", 1_000)),
                line(false, 3, day("2026-01-01", 100), day("2026-01-10", 200))));

        assertThat(history.segments()).hasSize(2);
        assertThat(history.segments().get(0).to()).isEqualTo(LocalDate.parse("2026-01-04"));
        assertThat(history.segments().get(1).from()).isEqualTo(LocalDate.parse("2026-01-10"));
        assertThat(history.completeDays()).isEqualTo(4 + 4);
    }

    @Test
    void anAccountWithNoValuesGivesNoHistory() {
        NetWorth.History history = NetWorth.overTime(List.of(line(false, 30, day("2026-01-01", 1_000)), new Line(false, List.of())));

        assertThat(history.segments()).isEmpty();
        assertThat(history.completeDays()).isZero();
        assertThat(NetWorth.overTime(List.of()).completeDays()).isZero();
    }

    @Test
    void aDayWhoseSumDoesNotFitIsABreakNotAWrappedNumber() {
        NetWorth.History history = NetWorth.overTime(List.of(line(false, 30, day("2026-01-01", Long.MAX_VALUE)),
                line(false, 30, day("2026-01-01", 1), day("2026-01-03", Long.MIN_VALUE + 1))));

        assertThat(history.segments().stream().flatMap(s -> s.steps().stream()).map(Step::cents)).doesNotContain(Long.MIN_VALUE);
        assertThat(history.completeDays()).isLessThan(30);
    }

    @Test
    void theHistoryAgreesWithValueOnDayByDay() {
        List<Line> lines = List.of(line(false, 4, day("2026-01-01", 1_000), day("2026-01-04", 1_500), day("2026-01-20", 2_000)),
                line(true, 6, day("2026-01-02", 300), day("2026-01-12", 100)));
        NetWorth.History history = NetWorth.overTime(lines);

        for (LocalDate d = LocalDate.parse("2025-12-30"); d.isBefore(TODAY); d = d.plusDays(1)) {
            OptionalLong a = BalanceSeries.valueOn(lines.get(0).segments(), d);
            OptionalLong b = BalanceSeries.valueOn(lines.get(1).segments(), d);
            OptionalLong expected = a.isPresent() && b.isPresent() ? OptionalLong.of(a.getAsLong() - b.getAsLong()) : OptionalLong.empty();
            assertThat(BalanceSeries.valueOn(history.segments(), d)).as(d.toString()).isEqualTo(expected);
        }
    }

    // ----- archived accounts in the past (issue #328)

    private static Line archived(LocalDate until, boolean debt, int limit, DayValue... values) {
        return new Line(debt, BalanceSeries.of(List.of(values), TODAY, limit), until);
    }

    @Test
    void anArchivedAccountCountsOnTheDaysBeforeItsArchiveDateAndNotOnOrAfterIt() {
        Line active = line(false, 60, day("2026-01-01", 10_000));
        Line old = archived(LocalDate.parse("2026-01-06"), false, 60, day("2026-01-01", 5_000));

        NetWorth.History history = NetWorth.overTime(List.of(active, old));

        List<Step> steps = history.segments().getFirst().steps();
        assertThat(history.segments()).hasSize(1);
        assertThat(steps).extracting(Step::cents).containsExactly(15_000L, 10_000L);
        assertThat(steps.get(0).to()).isEqualTo(LocalDate.parse("2026-01-06")); // the next step starts on the archive date
        assertThat(steps.get(1).from()).isEqualTo(LocalDate.parse("2026-01-06"));
        assertThat(history.segments().getFirst().to()).as("the line reaches the last day of the active accounts").isEqualTo(LocalDate.parse("2026-03-01"));
    }

    @Test
    void anArchivedDebtIsSubtractedBeforeItsDateAndAnArchivedAccountWithoutAnyBalanceIsIgnored() {
        Line active = line(false, 60, day("2026-01-01", 10_000));
        Line debt = archived(LocalDate.parse("2026-01-11"), true, 60, day("2026-01-01", 4_000));
        Line neverHadAValue = archived(LocalDate.parse("2026-01-11"), false, 60);

        NetWorth.History history = NetWorth.overTime(List.of(active, debt, neverHadAValue));

        assertThat(history.segments().getFirst().steps()).extracting(Step::cents).containsExactly(6_000L, 10_000L);
    }

    @Test
    void anArchivedAccountWithNoCurrentValueBeforeItsDateMakesThoseDaysABreakNotZero() {
        Line active = line(false, 60, day("2026-01-01", 10_000));
        Line old = archived(LocalDate.parse("2026-01-31"), false, 5, day("2026-01-01", 5_000));

        NetWorth.History history = NetWorth.overTime(List.of(active, old));

        assertThat(history.segments()).hasSize(2);
        assertThat(history.segments().get(0).to()).isEqualTo(LocalDate.parse("2026-01-06")); // the value counts for 5 days
        assertThat(history.segments().get(1).from()).isEqualTo(LocalDate.parse("2026-01-31"));
        assertThat(history.segments().get(1).steps()).extracting(Step::cents).containsExactly(10_000L);
    }

    @Test
    void withNoActiveAccountThereIsNoHistory() {
        Line old = archived(LocalDate.parse("2026-01-06"), false, 60, day("2026-01-01", 5_000));

        assertThat(NetWorth.overTime(List.of(old)).segments()).isEmpty();
        assertThat(NetWorth.overTime(List.of(old)).completeDays()).isZero();
    }
}
