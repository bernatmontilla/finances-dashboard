package finances.money;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The business fixed costs of the bookkeeping tool in short (issue #175): pure rules, no web layer. Fictional data only. */
class BusinessFixedCostsSummaryTest {

    private static final LocalDate TODAY = LocalDate.parse("2026-01-15");

    private static BusinessFixedCostsSummary.Cost cost(String id, long cents, Rhythm rhythm, String nextDue) {
        return new BusinessFixedCostsSummary.Cost(id, "Cost " + id, Money.eur(cents), rhythm, LocalDate.parse(nextDue), null);
    }

    @Test
    void perMonthAndPerYearFollowTheCeilRuleOfTheOwnersFixedCosts() {
        BusinessFixedCostsSummary.Summary summary = BusinessFixedCostsSummary.of(List.of(
                cost("a", 10000, Rhythm.MONTHLY, "2026-02-01"), cost("b", 123456, Rhythm.YEARLY, "2026-03-01")), TODAY);

        assertThat(summary.perYear()).isEqualTo(Money.eur(243456));
        // 243456 / 12 = 20288 exactly
        assertThat(summary.perMonth()).isEqualTo(Money.eur(20288));
    }

    @Test
    void aMonthIsAlwaysRoundedUp() {
        BusinessFixedCostsSummary.Summary summary = BusinessFixedCostsSummary.of(List.of(
                cost("a", 10000, Rhythm.MONTHLY, "2026-02-01"), cost("b", 123457, Rhythm.YEARLY, "2026-03-01")), TODAY);

        assertThat(summary.perYear()).isEqualTo(Money.eur(243457));
        assertThat(summary.perMonth()).as("20288.08 rounds up").isEqualTo(Money.eur(20289));
    }

    @Test
    void everyRhythmCountsItsChargesPerYear() {
        for (Rhythm rhythm : Rhythm.values()) {
            assertThat(BusinessFixedCostsSummary.of(List.of(cost("a", 100, rhythm, "2026-02-01")), TODAY).perYear()).isEqualTo(Money.eur(100L * rhythm.perYear()));
        }
    }

    @Test
    void stillToComeEdgesWithTodayTheFifteenthOfJanuary() {
        BusinessFixedCostsSummary.Summary summary = BusinessFixedCostsSummary.of(List.of(
                cost("end", 100, Rhythm.MONTHLY, "2026-01-31"), cost("past", 200, Rhythm.MONTHLY, "2026-01-10"),
                cost("old", 400, Rhythm.MONTHLY, "2025-12-01"), cost("next", 800, Rhythm.MONTHLY, "2026-02-01"),
                cost("today", 1600, Rhythm.MONTHLY, "2026-01-15")), TODAY);

        assertThat(entry(summary, "end")).isEqualTo(new boolean[] {true, false});
        assertThat(entry(summary, "past")).isEqualTo(new boolean[] {true, true});
        assertThat(entry(summary, "old")).isEqualTo(new boolean[] {true, true});
        assertThat(entry(summary, "next")).as("listed, but not still to come").isEqualTo(new boolean[] {false, false});
        assertThat(entry(summary, "today")).as("due today is not overdue").isEqualTo(new boolean[] {true, false});
        assertThat(summary.entries()).hasSize(5);
        assertThat(summary.stillToCome()).extracting(e -> e.cost().id()).containsExactly("old", "past", "today", "end");
        assertThat(summary.stillToComeTotal()).isEqualTo(Money.eur(100 + 200 + 400 + 1600));
    }

    private static boolean[] entry(BusinessFixedCostsSummary.Summary summary, String id) {
        BusinessFixedCostsSummary.Entry entry = summary.entries().stream().filter(e -> e.cost().id().equals(id)).findFirst().orElseThrow();
        return new boolean[] {entry.stillToCome(), entry.overdue()};
    }

    @Test
    void theLastDayOfAShortMonthAndOfALeapYearAreStillToCome() {
        BusinessFixedCostsSummary.Summary february = BusinessFixedCostsSummary.of(List.of(
                cost("a", 100, Rhythm.MONTHLY, "2026-02-28"), cost("b", 100, Rhythm.MONTHLY, "2026-03-01")), LocalDate.parse("2026-02-10"));
        BusinessFixedCostsSummary.Summary leap = BusinessFixedCostsSummary.of(List.of(
                cost("a", 100, Rhythm.MONTHLY, "2028-02-29"), cost("b", 100, Rhythm.MONTHLY, "2028-03-01")), LocalDate.parse("2028-02-10"));

        assertThat(february.stillToCome()).extracting(e -> e.cost().id()).containsExactly("a");
        assertThat(leap.stillToCome()).extracting(e -> e.cost().id()).containsExactly("a");
    }

    @Test
    void noCostsGiveZeroAndNothingStillToCome() {
        BusinessFixedCostsSummary.Summary summary = BusinessFixedCostsSummary.of(List.of(), TODAY);

        assertThat(summary.isEmpty()).isTrue();
        assertThat(summary.hasStillToCome()).isFalse();
        assertThat(summary.perMonth()).isEqualTo(Money.zero());
        assertThat(summary.perYear()).isEqualTo(Money.zero());
        assertThat(summary.stillToComeTotal()).isEqualTo(Money.zero());
    }

    @Test
    void theOrderIsTheNextDueDateThenTheNameThenTheId() {
        BusinessFixedCostsSummary.Summary summary = BusinessFixedCostsSummary.of(List.of(
                new BusinessFixedCostsSummary.Cost("2", "beta", Money.eur(1), Rhythm.MONTHLY, LocalDate.parse("2026-02-01"), null),
                new BusinessFixedCostsSummary.Cost("1", "Beta", Money.eur(1), Rhythm.MONTHLY, LocalDate.parse("2026-02-01"), null),
                new BusinessFixedCostsSummary.Cost("3", "Alpha", Money.eur(1), Rhythm.MONTHLY, LocalDate.parse("2026-02-02"), null)), TODAY);

        assertThat(summary.entries()).extracting(e -> e.cost().id()).containsExactly("1", "2", "3");
    }
}
