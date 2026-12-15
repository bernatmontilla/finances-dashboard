package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** When the small figures beside the headline number have a panel at all (issue #845): an empty panel is an empty dark bar. */
class HeadlineSideTest {

    private static HeadlineViews.Block block(boolean stillToCome, boolean accounts, boolean runway) {
        FixedCostViews.Coming coming = stillToCome ? new FixedCostViews.Coming("private", "k", "€0.00", List.of(), null) : null;
        WealthViews.Glance wealth = new WealthViews.Glance(null, null, false, accounts, List.of());
        RunwayViews.Page runwayPage = runway ? new RunwayViews.Page(true, false, null, null, null, null, null, 0, null, null, List.of(), null, List.of(), null,
                List.of(), List.of(), null) : null;
        return new HeadlineViews.Block("private", "k", null, false, null, false, false, null, List.of(), "k", List.of(), coming, wealth, runwayPage);
    }

    @Test
    void noFigureMeansNoPanel() {
        assertThat(block(false, false, false).hasSide()).isFalse();
    }

    @Test
    void anyOneOfTheThreeFiguresGivesThePanel() {
        assertThat(block(true, false, false).hasSide()).as("still to come").isTrue();
        assertThat(block(false, true, false).hasSide()).as("net worth").isTrue();
        assertThat(block(false, false, true).hasSide()).as("runway").isTrue();
    }
}
