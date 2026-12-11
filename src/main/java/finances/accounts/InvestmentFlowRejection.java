package finances.accounts;

import finances.money.Money;
import java.time.Instant;
import java.time.LocalDate;

/** A transfer the owner said is no deposit or withdrawal of an investment account (issue #279), as the list of rejections shows it. */
public record InvestmentFlowRejection(long transactionId, long accountId, Money amount, LocalDate date, Instant rejectedAt) {
}
