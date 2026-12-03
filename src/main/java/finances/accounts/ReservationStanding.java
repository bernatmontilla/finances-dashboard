package finances.accounts;

import finances.money.Money;
import finances.money.Saving;
import java.util.Optional;
import java.util.OptionalInt;

/** An open reservation as of today: what is reserved so far, what to set aside per month (none once due), and whether it is overdue. */
public record ReservationStanding(Reservation reservation, Money reserved, Optional<Money> perMonth, boolean overdue) {

    /** Whole percent of the amount that is reserved so far, truncated (the page's bar); empty when it cannot be worked out. */
    public OptionalInt percent() {
        return Saving.percent(reservation.amount().cents(), reserved.cents());
    }
}
