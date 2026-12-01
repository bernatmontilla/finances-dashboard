package finances.accounts;

import finances.money.Money;
import java.time.Instant;
import java.time.LocalDate;

/**
 * The terms of a debt from a day on (issue #125), as the owner entered them: the yearly interest rate in thousandths of a percent
 * ({@code 2565} is 2.565%) and the monthly payment. A payment of zero is a pause.
 */
public record DebtTerms(long id, long accountId, LocalDate appliesFrom, long rateThousandths, Money payment, Instant enteredAt) {

    public boolean isPause() {
        return payment.isZero();
    }

    /** The rate as typed back: {@code 2.565}, always three decimals. */
    public String rateText() {
        return rateThousandths / 1000 + "." + String.format("%03d", rateThousandths % 1000);
    }
}
