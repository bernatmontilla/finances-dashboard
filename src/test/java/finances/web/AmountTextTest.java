package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.Money;
import org.junit.jupiter.api.Test;

/** The sign rules of the amounts a page shows (issue #722, docs/product/DESIGN.md). */
class AmountTextTest {

    @Test
    void moneyInHasAPlusAndASpace() {
        assertThat(AmountText.signed(Money.eur(1250))).isEqualTo("+ €12.50");
        assertThat(AmountText.signed(Money.eur(1))).isEqualTo("+ €0.01");
        assertThat(AmountText.signed(Money.eur(123456))).isEqualTo("+ €1,234.56");
    }

    @Test
    void moneyOutHasARealMinusAndASpace() {
        assertThat(AmountText.signed(Money.eur(-4321))).isEqualTo("− €43.21");
        assertThat(AmountText.signed(Money.eur(-1500000))).isEqualTo("− €15,000.00");
    }

    @Test
    void zeroHasNoSign() {
        assertThat(AmountText.signed(Money.eur(0))).isEqualTo("€0.00");
    }
}
