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
    void oneWithOddGapsIsMaskedToo() {
        for (String written : new String[] {"NL51 XMPL 0000000001", "NL51-XMPL-0000-0000-01", "NL51.XMPL.0000.0000.01", "NL51  XMPL  0000  0000  01", "NL51XMPL 0000000001",
                "NL 51 XMPL 0000 0000 01", "NL51\u00a0XMPL\u00a00000\u00a00000\u00a001", "nl51 xmpl 0000 000 001"}) {
            assertThat(IbanText.mask("From " + written + ", thanks")).as(written).isEqualTo("From [account number], thanks");
            assertThat(IbanText.isIn("From " + written)).as(written).isTrue();
        }
    }

    @Test
    void oneSplitOverLinesOrTabsOrFollowedByLettersIsMaskedToo() {
        for (String written : new String[] {"NL51 XMPL\n0000 0000 01", "NL51\tXMPL\t0000\t0000\t01", "NL51\r\nXMPL 0000000001", "NL51-XMPL-0000-0000-01EUR"}) {
            assertThat(IbanText.mask("From " + written)).as(written).doesNotContain("XMPL").doesNotContain("0000").contains("[account number]");
            assertThat(IbanText.isIn(written)).as(written).isTrue();
        }
    }

    /** "no 12 ..." and "BE 68 ..." read as the start of an IBAN that ends inside the real one. */
    @Test
    void whatStandsBeforeANumberDoesNotHideTheRestOfIt() {
        for (String text : new String[] {"Policy no 12 1234567 NL51 XMPL 0000 0000 01", "ref BE 68 12345678 NL51 XMPL 0000 0000 01",
                "NL51XMPL0000000001 NL24XMPL0000000002"}) {
            assertThat(IbanText.mask(text)).as(text).doesNotContain("XMPL").doesNotContain("0000").contains("[account number]");
        }
    }

    @Test
    void theWordsBehindANumberStay() {
        for (String written : new String[] {"NL51 XMPL 0000 0000 01", "NL51XMPL0000000001", "NL51 XMPL 0000000001", "NL51-XMPL-0000-0000-01", "NL51 XMPL 0000 \r\n   0000 01"}) {
            assertThat(IbanText.mask(written + ", paid for Corner Grocery")).as(written).isEqualTo("[account number], paid for Corner Grocery");
        }
        assertThat(IbanText.mask("NL51 XMPL 0000 0000 01 paid for Corner Grocery")).startsWith("[account number]").endsWith("for Corner Grocery");
    }

    @Test
    void anOrdinaryTextStaysAsItIs() {
        for (String text : new String[] {"", "Corner Grocery 12.34", "AB12 OVER THEN THAT", "2026-12-29", "Order 1234567890", "Paid at 12 December 2026 100.00", "Card 29.12.2026 10:15 no 12 345 678"}) {
            assertThat(IbanText.mask(text)).isEqualTo(text);
            assertThat(IbanText.isIn(text)).isFalse();
        }
        assertThat(IbanText.mask(null)).isNull();
    }
}
