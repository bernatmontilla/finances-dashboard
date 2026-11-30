package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.Money;
import org.junit.jupiter.api.Test;

/** Which way money moves is decided here, never in a template (issue #78). */
class TransactionViewsTest {

    @Test
    void moneyComingInIsIncoming() {
        assertThat(TransactionViews.isIncoming(Money.eur(1234))).isTrue();
    }

    @Test
    void moneyGoingOutIsNot() {
        assertThat(TransactionViews.isIncoming(Money.eur(-1234))).isFalse();
    }

    @Test
    void zeroIsNeither() {
        assertThat(TransactionViews.isIncoming(Money.eur(0))).isFalse();
    }
}
