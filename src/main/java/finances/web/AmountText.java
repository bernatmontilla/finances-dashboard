package finances.web;

import finances.money.Money;

/**
 * An amount with the sign rules of docs/product/DESIGN.md (issue #722): money in is {@code + €12.50}, money out {@code − €43.21} (U+2212 and a space,
 * the sign carries it, not red), zero is {@code €0.00}. The digits come from {@link Money#format()}; nothing here calculates (hard rule 8).
 */
final class AmountText {

    /** U+2212 MINUS SIGN: a real minus, as wide as the plus. */
    private static final String MINUS = "−";

    private AmountText() {
    }

    static String signed(Money amount) {
        if (amount.isZero()) {
            return amount.format();
        }
        if (amount.isNegative()) {
            return MINUS + " " + amount.format().substring(1);
        }
        return "+ " + amount.format();
    }
}
