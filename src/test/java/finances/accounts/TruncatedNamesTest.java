package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The pure rule that completes a cut-off counterparty name from the other names of the same IBAN. Fictional data only. */
class TruncatedNamesTest {

    private static TruncatedNames.Row row(long id, String date, String name) {
        return new TruncatedNames.Row(id, date, name);
    }

    @Test
    void aNameThatIsThePrefixOfOneLongerNameBecomesIt() {
        Map<Long, String> targets = TruncatedNames.targets(List.of(row(1, "2026-06-01", "Example Gy"), row(2, "2026-06-02", "Example Gym")));

        assertThat(targets).containsEntry(1L, "Example Gym").containsEntry(2L, "Example Gym");
    }

    @Test
    void caseAndSpacingAreIgnored() {
        Map<Long, String> targets = TruncatedNames.targets(List.of(row(1, "2026-06-01", "EXAMPLE  gy"), row(2, "2026-06-02", "Example Gym")));

        assertThat(targets.get(1L)).isEqualTo("Example Gym");
    }

    @Test
    void equalNamesAfterNormalisingAreNotLonger() {
        Map<Long, String> targets = TruncatedNames.targets(List.of(row(1, "2026-06-01", "Example Gym"), row(2, "2026-06-02", "example  gym")));

        assertThat(targets).containsEntry(1L, "Example Gym").containsEntry(2L, "example  gym");
    }

    @Test
    void twoDifferentLongerNamesLeaveTheNameAlone() {
        Map<Long, String> targets = TruncatedNames.targets(List.of(row(1, "2026-06-01", "Example"), row(2, "2026-06-02", "Example Gym"),
                row(3, "2026-06-03", "Example Energy")));

        assertThat(targets).containsEntry(1L, "Example").containsEntry(2L, "Example Gym").containsEntry(3L, "Example Energy");
    }

    @Test
    void aChainOfPrefixesResolvesToItsLongestMember() {
        Map<Long, String> targets = TruncatedNames.targets(List.of(row(1, "2026-06-01", "Example G"), row(2, "2026-06-02", "Example Gy"),
                row(3, "2026-06-03", "Example Gym")));

        assertThat(targets).containsEntry(1L, "Example Gym").containsEntry(2L, "Example Gym").containsEntry(3L, "Example Gym");
    }

    @Test
    void candidatesThatDifferOnlyInCaseGiveTheTextOfTheNewestRow() {
        Map<Long, String> targets = TruncatedNames.targets(List.of(row(1, "2026-06-01", "Example Gy"), row(2, "2026-06-02", "Example Gym"),
                row(3, "2026-06-02", "EXAMPLE GYM"), row(4, "2026-06-01", "example gym")));

        assertThat(targets.get(1L)).as("same date as row 2, higher id wins").isEqualTo("EXAMPLE GYM");
        assertThat(TruncatedNames.targets(List.of(row(1, "2026-06-01", "Example Gy"), row(2, "2026-06-05", "Example Gym"),
                row(3, "2026-06-02", "EXAMPLE GYM"))).get(1L)).as("later date wins").isEqualTo("Example Gym");
    }

    @Test
    void aMissingOrBlankNameIsNeverEvidenceAndNeverRepairedButTheOnlyNameOfItsIbanFillsIt() {
        // Issue #201 changes what used to stay empty: the one name of the IBAN is now given to a row that has none.
        Map<Long, String> targets = TruncatedNames.targets(List.of(row(1, "2026-06-01", null), row(2, "2026-06-02", "  "),
                row(3, "2026-06-03", "Example Gym")));

        assertThat(targets.get(1L)).isEqualTo("Example Gym");
        assertThat(targets.get(2L)).isEqualTo("Example Gym");
        assertThat(targets.get(3L)).isEqualTo("Example Gym");
    }

    @Test
    void rowsWithoutAnyNameStayWithoutOneWhenTheIbanHasNoNameOrTwoDifferentOnes() {
        Map<Long, String> none = TruncatedNames.targets(List.of(row(1, "2026-06-01", null), row(2, "2026-06-02", "  ")));
        assertThat(none.get(1L)).isNull();
        assertThat(none.get(2L)).isEqualTo("  ");

        Map<Long, String> two = TruncatedNames.targets(List.of(row(1, "2026-06-01", null), row(2, "2026-06-02", "Example Gym"),
                row(3, "2026-06-03", "Example Energy")));
        assertThat(two.get(1L)).isNull();
        assertThat(two).containsEntry(2L, "Example Gym").containsEntry(3L, "Example Energy");
    }

    @Test
    void aMissingNameTakesTheRepairedNameOfAChainAndTheTextOfItsNewestRow() {
        Map<Long, String> chain = TruncatedNames.targets(List.of(row(1, "2026-06-01", null), row(2, "2026-06-02", "Example G"),
                row(3, "2026-06-03", "Example Gym")));
        assertThat(chain.get(1L)).isEqualTo("Example Gym");

        Map<Long, String> spelling = TruncatedNames.targets(List.of(row(1, "2026-06-01", "example  gym"), row(2, "2026-06-05", "Example Gym"),
                row(3, "2026-06-06", null)));
        assertThat(spelling.get(3L)).isEqualTo("Example Gym");
    }

    @Test
    void aSingleRowIsEvidenceOnlyForOthers() {
        assertThat(TruncatedNames.targets(List.of(row(1, "2026-06-01", "Example Gym via Example Pay"))))
                .containsEntry(1L, "Example Gym via Example Pay");
    }
}
