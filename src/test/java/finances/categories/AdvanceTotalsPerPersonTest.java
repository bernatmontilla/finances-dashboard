package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** What each person owes, worked out from advances without a database (issue #520). Fictional names and round amounts. */
class AdvanceTotalsPerPersonTest {

    private static Advance advance(long id, String person, long size, long open) {
        return new Advance(id, 1, 1, LocalDate.of(2026, 12, 1), person, null, "Corner Grocery", size, open, true, List.of());
    }

    @Test
    void theOpenRestsAreAddedPerPersonLargestFirstAndTheSumsAddUpToTheTotal() {
        List<Advance> advances = List.of(advance(1, "Robin Example", 3000, 3000), advance(2, "Alex Sample", 5000, 2000),
                advance(3, "Robin Example", 1000, 500), advance(4, "Alex Sample", 4000, 4000));

        List<AdvanceService.PersonTotal> totals = AdvanceService.totalsPerPerson(advances);

        assertThat(totals).extracting(AdvanceService.PersonTotal::person).containsExactly("Alex Sample", "Robin Example");
        assertThat(totals).extracting(AdvanceService.PersonTotal::openCents).containsExactly(6000L, 3500L);
        assertThat(totals).extracting(AdvanceService.PersonTotal::advances).containsExactly(2, 2);
        assertThat(totals.stream().mapToLong(AdvanceService.PersonTotal::openCents).sum()).isEqualTo(AdvanceService.totalOwed(advances));
    }

    @Test
    void aPersonWithNothingOpenIsLeftOutAndNamesThatDifferOnlyInCaseAreOnePerson() {
        List<Advance> advances = List.of(advance(1, "Robin Example", 3000, 0), advance(2, "Alex Sample", 1000, 1000),
                advance(3, "alex sample", 500, 500));

        List<AdvanceService.PersonTotal> totals = AdvanceService.totalsPerPerson(advances);

        assertThat(totals).hasSize(1);
        assertThat(totals.get(0).person()).as("the first spelling is shown").isEqualTo("Alex Sample");
        assertThat(totals.get(0).openCents()).isEqualTo(1500);
        assertThat(totals.get(0).advances()).isEqualTo(2);
        assertThat(AdvanceService.totalsPerPerson(List.of())).isEmpty();
    }

    @Test
    void equalTotalsAreOrderedByName() {
        List<AdvanceService.PersonTotal> totals = AdvanceService.totalsPerPerson(
                List.of(advance(1, "Robin Example", 1000, 1000), advance(2, "Alex Sample", 1000, 1000)));

        assertThat(totals).extracting(AdvanceService.PersonTotal::person).containsExactly("Alex Sample", "Robin Example");
    }
}
