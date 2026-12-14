package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** The decisions of the reservations page (issue #747), worked out without the web layer. */
class ReservationViewsTest {

    private static ReservationViews.CandidateRow proposal() {
        return new ReservationViews.CandidateRow(9, "2026-01-01", "Everyday", "Example Insurance", "", "100.00", true, false);
    }

    private static ReservationViews.Row row(long id, boolean withProposal) {
        return new ReservationViews.Row(id, "Reservation " + id, "100.00", "2026-02-01", "10.00", "5.00", false, false, 10,
                withProposal ? proposal() : null);
    }

    private static ReservationViews.Group group(String slug, ReservationViews.Row... rows) {
        return new ReservationViews.Group(slug, "scope." + slug, null, List.of(rows), List.of(), false);
    }

    @Test
    void noGroupsAndNoProposalsGiveNoDecisions() {
        assertThat(ReservationViews.decisions(List.of())).isEmpty();
        assertThat(ReservationViews.decisions(List.of(group("private", row(1, false)), group("business", row(2, false))))).isEmpty();
    }

    @Test
    void proposalsInTwoScopesComeInScopeOrderAndThenRowOrder() {
        var groups = List.of(group("private", row(1, true), row(2, false), row(3, true)), group("business", row(4, true)));

        assertThat(ReservationViews.decisions(groups)).extracting(ReservationViews.Row::id).containsExactly(1L, 3L, 4L);
    }
}
