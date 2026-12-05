package finances.accounts;

/**
 * A booked payment the owner may choose for a fixed cost's charge of this month (issue #68). {@code likely} says that it is the
 * counterparty's or that its amount and date are close to the fixed cost's; {@code current} that it is the one linked now;
 * {@code marksOther} that it already marks another fixed cost's month, so it cannot be chosen. All decided by
 * {@link FixedCostService#paymentChoices}, never in a view.
 */
public record PaymentChoice(Transaction transaction, boolean likely, boolean current, boolean marksOther) {
}
