package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Masking what is shaped like an IBAN (docs/decisions/ai-assistant.md); that it is found is covered by the notification tests. Fictional numbers only. */
class IbanTextTest {

    @Test
    void everyAccountNumberInATextIsMasked() {
        assertThat(IbanText.mask("Paid NL10SHOP0000000101 and nl80 shop 0000 0001 02.")).isEqualTo("Paid [account number] and [account number].");
        assertThat(IbanText.mask("NL10SHOP0000000101")).isEqualTo("[account number]");
        assertThat(IbanText.mask("refNL10SHOP0000000101")).as("glued to other text").doesNotContain("0000000101");
    }

    @Test
    void anOrdinaryTextStaysAsItIs() {
        for (String text : new String[] {"", "Corner Grocery 12.34", "AB12 OVER THEN THAT", "2026-12-29", "Order 1234567890"}) {
            assertThat(IbanText.mask(text)).isEqualTo(text);
            assertThat(IbanText.isIn(text)).isFalse();
        }
        assertThat(IbanText.mask(null)).isNull();
    }
}
