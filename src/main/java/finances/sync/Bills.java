package finances.sync;

import finances.accounts.FixedCostService;
import finances.accounts.ReservationService;
import java.time.YearMonth;
import java.util.HashSet;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Which transactions are bills and not everyday spending (docs/decisions/everyday-spending.md): the ones that pay a fixed cost, matched to it or
 * only arrived in the window of a charge (issue #504), and the ones a reservation was closed against. The one rule for the forecast, which knows
 * the bills as events of their own, and for the pages about spending. Read only; nothing here logs.
 */
@Component
class Bills {

    private final FixedCostService fixedCosts;
    private final ReservationService reservations;

    Bills(FixedCostService fixedCosts, ReservationService reservations) {
        this.fixedCosts = fixedCosts;
        this.reservations = reservations;
    }

    /** The ids of the bills booked in the months {@code from} to {@code to}; ids of other months may be among them. */
    Set<Long> between(YearMonth from, YearMonth to) {
        Set<Long> bills = new HashSet<>(fixedCosts.matchedTransactions());
        bills.addAll(reservations.linkedPayments());
        bills.addAll(fixedCosts.arrivedPayments(from, to));
        return bills;
    }
}
