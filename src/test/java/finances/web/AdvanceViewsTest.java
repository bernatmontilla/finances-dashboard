package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.Source;
import finances.accounts.Transaction;
import finances.accounts.TransactionStatus;
import finances.money.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The signs of the pay-back form (issue #849): the amount text carries its sign, the green cue is only for money in. */
class AdvanceViewsTest {

    private static Transaction transaction(long cents) {
        return new Transaction(1L, 1L, "Example Current", LocalDate.of(2026, 12, 14), null, Money.eur(cents), "Corner Grocery", "NL10SHOP0000000101",
                "Weekly shop", TransactionStatus.BOOKED, Source.MANUAL, null, Instant.parse("2026-12-14T10:00:00Z"), Instant.parse("2026-12-14T10:00:00Z"),
                false, null, null, null, null);
    }

    private static AdvanceViews.PaybackForm form(long cents) {
        return AdvanceViews.payback(transaction(cents), List.of(), List.of(), null, null, "", null, null, null);
    }

    @Test
    void incomingMoneyHasAPlusAndTheGreenCueAndTheSentenceFigureHasNoSign() {
        var form = form(750);

        assertThat(form.amount()).isEqualTo("+ €7.50");
        assertThat(form.incoming()).isTrue();
        assertThat(form.most()).isEqualTo("€7.50");
    }

    @Test
    void outgoingMoneyHasAMinusAndNoGreenCue() {
        var form = form(-750);

        assertThat(form.amount()).isEqualTo("− €7.50");
        assertThat(form.incoming()).isFalse();
    }

    @Test
    void zeroHasNoSignAndNoGreenCue() {
        var form = form(0);

        assertThat(form.amount()).isEqualTo("€0.00");
        assertThat(form.incoming()).isFalse();
    }
}
