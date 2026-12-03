package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The share of a reservation that is reserved so far (issue #313): the whole percent the page's bar shows. No database, no web layer. */
class ReservationStandingTest {

    private static ReservationStanding standing(String amount, String reserved) {
        Reservation reservation = new Reservation(1, "Example Insurance premium", Scope.PRIVATE, Money.parse(amount), LocalDate.of(2026, 12, 31), false,
                LocalDate.of(2026, 1, 1), Money.parse(reserved), null, Instant.EPOCH, Instant.EPOCH, null, null);
        return new ReservationStanding(reservation, Money.parse(reserved), Optional.empty(), false);
    }

    @Test
    void noneReservedIsZeroPercentHalfIsFiftyAndAllIsOneHundred() {
        assertThat(standing("100.00", "0.00").percent()).hasValue(0);
        assertThat(standing("100.00", "50.00").percent()).hasValue(50);
        assertThat(standing("100.00", "100.00").percent()).hasValue(100);
    }

    @Test
    void thePercentIsTruncatedNeverRoundedUp() {
        assertThat(standing("3.00", "1.00").percent()).hasValue(33);
        assertThat(standing("3.00", "2.00").percent()).hasValue(66);
    }
}
