package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Which one group is offered above the card of the one-at-a-time inbox (issue #725). No database. */
class QueueGroupTest {

    @Test
    void rowsThatLookLikeTransfersWinWhenThereAreAtLeastTwo() {
        QueueGroup group = QueueGroup.pick(List.of(10L, 9L, 8L), Set.of(9L, 8L), Map.of(10L, 5L, 9L, 5L, 8L, 5L)).orElseThrow();

        assertThat(group.kind()).isEqualTo(QueueGroup.Kind.TRANSFERS);
        assertThat(group.count()).isEqualTo(2);
        assertThat(group.rowId()).isEqualTo(9L);
    }

    @Test
    void oneRowThatLooksLikeATransferIsNotAGroupSoTheCounterpartyIsLookedAt() {
        QueueGroup group = QueueGroup.pick(List.of(10L, 9L, 8L), Set.of(9L), Map.of(10L, 3L, 9L, 3L, 8L, 3L)).orElseThrow();

        assertThat(group.kind()).isEqualTo(QueueGroup.Kind.COUNTERPARTY);
    }

    @Test
    void otherwiseTheCounterpartyWithTheMostRowsIsPickedFromThreeUp() {
        QueueGroup group = QueueGroup.pick(List.of(10L, 9L, 8L, 7L), Set.of(), Map.of(10L, 3L, 9L, 3L, 8L, 5L, 7L, 5L)).orElseThrow();

        assertThat(group.kind()).isEqualTo(QueueGroup.Kind.COUNTERPARTY);
        assertThat(group.count()).isEqualTo(5);
        assertThat(group.rowId()).as("equal counts go to the newest row").isEqualTo(8L);
    }

    @Test
    void twoRowsOfOneCounterpartyAreNotAGroup() {
        assertThat(QueueGroup.pick(List.of(10L, 9L), Set.of(), Map.of(10L, 2L, 9L, 2L))).isEmpty();
    }

    @Test
    void nothingToLookAtGivesNoGroup() {
        assertThat(QueueGroup.pick(List.of(), Set.of(), Map.of())).isEmpty();
        assertThat(QueueGroup.pick(List.of(1L, 2L), Set.of(), Map.of())).isEmpty();
    }
}
