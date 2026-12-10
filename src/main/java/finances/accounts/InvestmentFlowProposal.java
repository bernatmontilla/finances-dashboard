package finances.accounts;

import finances.money.Money;
import java.time.LocalDate;
import java.util.List;

/**
 * A transfer between an investment account and another of the owner's accounts, proposed as a deposit (money in) or a withdrawal (money
 * out) of that investment account (issue #279). Worked out when read, never stored; the owner confirms it, links it to a flow already
 * entered by hand, or rejects it.
 *
 * @param transactionId the transaction the flow would be linked to
 * @param accountId the investment account
 * @param amount signed as the investment account's amount put in: positive a deposit, negative a withdrawal
 * @param date the day the transaction was booked
 * @param otherAccountName the own account on the other side, when the transaction or its pair says which; null otherwise
 * @param matches the flows entered by hand that look like the same money (same amount, close in date, not linked yet), oldest first
 */
public record InvestmentFlowProposal(long transactionId, long accountId, Money amount, LocalDate date, String otherAccountName,
        List<InvestmentFlow> matches) {

    public InvestmentFlow.Direction direction() {
        return amount.isNegative() ? InvestmentFlow.Direction.WITHDRAWAL : InvestmentFlow.Direction.DEPOSIT;
    }
}
