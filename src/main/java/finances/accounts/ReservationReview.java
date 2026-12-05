package finances.accounts;

import finances.money.Money;
import java.time.YearMonth;
import java.util.List;

/**
 * What happened to the reservations of one scope in one past month, for the monthly review (issue #243), worked out on read and never stored:
 * the open ones with what they built up in the month, and the ones closed in it with what was paid against what was reserved.
 *
 * <p>A reservation keeps only its latest anchor, so what it built up in an earlier month is known only while no edit has moved the anchor past that
 * month ({@link finances.money.Reserving#buildIn}); {@link Line#known} is false for the others, which are listed without a figure rather than with a
 * guess. Closing, reopening and removing leave no history either: a reservation that was closed and reopened is open again, and a removed one is gone.
 */
public record ReservationReview(YearMonth month, List<Line> openAtEnd, List<ClosedReservation> closed) {

    public ReservationReview {
        openAtEnd = List.copyOf(openAtEnd);
        closed = List.copyOf(closed);
    }

    /**
     * A reservation that was open at the end of the month. {@code builtUp}, {@code atStart} and {@code atEnd} are null unless {@code known}.
     * {@code atEnd} is what was reserved at the end of the month; {@code overdue} says that its due date had passed by then.
     */
    public record Line(Reservation reservation, boolean known, Money atStart, Money atEnd, Money builtUp, boolean overdue) {
    }

    public boolean hasOpen() {
        return !openAtEnd.isEmpty();
    }

    public boolean hasClosed() {
        return !closed.isEmpty();
    }

    public boolean isEmpty() {
        return openAtEnd.isEmpty() && closed.isEmpty();
    }
}
