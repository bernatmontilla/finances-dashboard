package finances.accounts;

/**
 * What one delivery of the private-expenses source did (issue #117). When {@code applied} is false the guard held the answer back:
 * nothing was written and {@code wouldRemove} says how many expenses it would have marked removed. Otherwise {@code removed} is how many
 * stored expenses it marked removed and {@code restored} how many removed ones it brought back; {@code delivery} counts the answer's
 * own expenses (added, updated, known).
 */
public record BookkeepingDeliveryReport(DeliveryReport delivery, int removed, int restored, int wouldRemove, boolean applied) {

    static BookkeepingDeliveryReport held(int wouldRemove) {
        return new BookkeepingDeliveryReport(new DeliveryReport(0, 0, 0, 0), 0, 0, wouldRemove, false);
    }
}
