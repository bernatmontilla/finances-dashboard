package finances.accounts;

import java.util.List;

/**
 * One page of the payments found by {@link ReservationService#searchPayments} (issue #54), newest first. {@code page} counts from 0;
 * there is no total, only whether more follow. Shaped like {@link TransactionPage}.
 */
public record PaymentCandidatePage(List<PaymentCandidate> items, int page, boolean hasNext) {

    public boolean hasPrevious() {
        return page > 0;
    }
}
