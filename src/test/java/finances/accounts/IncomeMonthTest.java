package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.Money;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The share of what was expected that was received (issue #313): the whole percent the page's bar shows. No database, no web layer. */
class IncomeMonthTest {

    private static IncomeMonth.SourceMonth month(Optional<Money> expected, String received) {
        IncomeSource source = new IncomeSource(1, "Monthly subsidy", IncomeKind.IRREGULAR, null, null, null, null, null, null, Instant.EPOCH, Instant.EPOCH,
                false);
        Money got = Money.parse(received);
        return new IncomeMonth.SourceMonth(source, expected, got, got.minus(expected.orElse(Money.parse("0.00"))), List.of());
    }

    @Test
    void nothingExpectedAndZeroExpectedHaveNoPercent() {
        assertThat(month(Optional.empty(), "50.00").percent()).isEmpty();
        assertThat(month(Optional.of(Money.parse("0.00")), "50.00").percent()).isEmpty();
    }

    @Test
    void receivedAgainstExpectedIsAWholeTruncatedPercentAndCanGoAboveOneHundred() {
        assertThat(month(Optional.of(Money.parse("100.00")), "0.00").percent()).hasValue(0);
        assertThat(month(Optional.of(Money.parse("100.00")), "50.00").percent()).hasValue(50);
        assertThat(month(Optional.of(Money.parse("100.00")), "100.00").percent()).hasValue(100);
        assertThat(month(Optional.of(Money.parse("100.00")), "250.00").percent()).hasValue(250);
        assertThat(month(Optional.of(Money.parse("3.00")), "1.00").percent()).hasValue(33);
    }
}
