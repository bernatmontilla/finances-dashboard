package finances.categories;

/**
 * What applying the rules to the existing transactions would change, counted without writing anything (issue #88).
 * Transactions with a category set by hand are not in any of the changing counts.
 *
 * @param added transactions that have no category from a rule and would get one
 * @param changed transactions whose category from a rule would be another one
 * @param removed transactions whose category from a rule would be gone
 * @param otherRule transactions that keep the category but would be set by another rule
 * @param keptByHand transactions with a category set by hand, left alone
 * @param fingerprint of the ordered rules; applying with another one means the rules changed since this preview
 */
public record ApplyPreview(long added, long changed, long removed, long otherRule, long keptByHand, String fingerprint) {

    public long total() {
        return added + changed + removed + otherRule;
    }
}
