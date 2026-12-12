package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Which accounts the age of a figure rests on (issue #703): the pure part, without the web layer. Fictional ids and dates. */
class FixedCostBasisTest {

    private static final Instant JUNE_10 = Instant.parse("2026-06-10T12:00:00Z");
    private static final Instant JUNE_12 = Instant.parse("2026-06-12T12:00:00Z");

    @Test
    void noCandidateMeansNoBasis() {
        assertThat(FixedCostBasis.of(Set.of(), Set.of(1L), Map.of(1L, JUNE_10))).isEmpty();
    }

    @Test
    void candidatesThatCannotDeliverAreLeftOutAndNothingCountsIsNotAnAge() {
        Optional<FixedCostBasis> basis = FixedCostBasis.of(Set.of(1L, 2L), Set.of(3L), Map.of(1L, JUNE_10));

        assertThat(basis).hasValueSatisfying(b -> {
            assertThat(b.accountIds()).isEmpty();
            assertThat(b.oldestDelivery()).isEmpty();
        });
    }

    @Test
    void anAccountThatCountsButNeverHadADeliveryLeavesTheAgeEmpty() {
        Optional<FixedCostBasis> basis = FixedCostBasis.of(Set.of(1L, 2L), Set.of(1L, 2L), Map.of(1L, JUNE_10));

        assertThat(basis).hasValueSatisfying(b -> {
            assertThat(b.accountIds()).containsExactlyInAnyOrder(1L, 2L);
            assertThat(b.oldestDelivery()).isEmpty();
        });
    }

    @Test
    void theAgeIsTheOldestDeliveryOfTheAccountsThatCountAndAnAccountThatCannotDeliverTakesNoPart() {
        Optional<FixedCostBasis> basis = FixedCostBasis.of(Set.of(1L, 2L, 3L), Set.of(1L, 2L), Map.of(1L, JUNE_12, 2L, JUNE_10));

        assertThat(basis).hasValueSatisfying(b -> {
            assertThat(b.accountIds()).containsExactlyInAnyOrder(1L, 2L);
            assertThat(b.oldestDelivery()).hasValue(JUNE_10);
        });
    }
}
