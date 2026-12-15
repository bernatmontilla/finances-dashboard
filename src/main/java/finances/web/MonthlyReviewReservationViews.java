package finances.web;

import finances.accounts.ReservationReview;
import java.time.ZoneId;
import java.util.List;

/**
 * What the reservations section of the monthly review shows (issue #243): {@link ReservationReview} formatted. It decides nothing (what was built up
 * in a month, and whether that can be told, is {@code Reserving.buildIn}'s) and adds no amounts; the closed ones are the rows of the reservations page.
 * Nothing here logs.
 */
final class MonthlyReviewReservationViews {

    private MonthlyReviewReservationViews() {
    }

    /** An open reservation at the end of the month; {@code builtUp}, {@code reserved} are null unless {@code known}. */
    record OpenView(long id, String name, String amount, String dueDate, boolean known, String builtUp, String reserved, boolean overdue) {
    }

    record View(List<OpenView> open, List<ReservationViews.ClosedRow> closed) {

        public boolean hasAny() {
            return !open.isEmpty() || !closed.isEmpty();
        }

        public boolean hasOpen() {
            return !open.isEmpty();
        }

        public boolean hasClosed() {
            return !closed.isEmpty();
        }
    }

    static View view(ReservationReview review, ZoneId zone) {
        return new View(review.openAtEnd().stream().map(line -> {
            var r = line.reservation();
            return new OpenView(r.id(), r.name(), r.amount().format(), DateText.longDate(r.dueDate()), line.known(),
                    line.known() ? line.builtUp().format() : null, line.known() ? line.atEnd().format() : null, line.overdue());
        }).toList(), review.closed().stream().map(each -> ReservationViews.closedRow(each, zone)).toList());
    }
}
