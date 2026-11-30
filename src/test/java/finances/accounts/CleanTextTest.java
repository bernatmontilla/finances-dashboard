package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import org.junit.jupiter.api.Test;

/** The patterns that clean what a bank delivered: pure code, no database, no web layer. Fictional data only. */
class CleanTextTest {

    private static final String LANDLORD_IBAN = "NL10SHOP0000000101";

    private static final String CARD = "BEA, Example Pay*Corner Grocery NR:XX123456, 01.01.26/12:00 Exampletown KAARTNUMMER: **1234";
    private static final String CARD_PLAIN = "BEA, Corner Grocery NR:XX123456, 01.01.26/12:00 Exampletown KAARTNUMMER: **1234";
    private static final String CASH = "GEA, Example Bank NR:XX654321, 02.01.26/09:30 Exampletown KAARTNUMMER: **1234";
    private static final String TRANSFER = "SEPA Overboeking IBAN: NL10SHOP0000000101 BIC: XMPLNL2A Naam: Example Landlord "
            + "Omschrijving: Rent January Kenmerk: NOTPROVIDED";
    private static final String IDEAL = "SEPA iDEAL IBAN: NL80SHOP0000000102 BIC: XMPLNL2A Naam: Example Telecom "
            + "Omschrijving: Invoice 42 Kenmerk: 01-01-2026 12:00 0012345678";
    private static final String DEBIT = "SEPA Incasso algemeen doorlopend Incassant: NL00ZZZ000000000000 Naam: Example Energy "
            + "Machtiging: EX-0001 Omschrijving: Advance January IBAN: NL53SHOP0000000103 Kenmerk: EX-REF-1";
    private static final String SLASH = "/TRTP/SEPA OVERBOEKING/IBAN/NL10SHOP0000000101/BIC/XMPLNL2A/NAME/Example Landlord"
            + "/REMI/Rent January/EREF/NOTPROVIDED";

    @Test
    void aCardPaymentGetsTheMerchantAfterTheProcessorAndNoDescription() {
        Cleaned c = CleanText.derive(null, null, CARD);

        assertThat(c).isEqualTo(new Cleaned("Corner Grocery", null, "", "card"));
    }

    @Test
    void aCardPaymentWithoutAProcessorGetsTheMerchant() {
        assertThat(CleanText.derive("", "", CARD_PLAIN).counterparty()).isEqualTo("Corner Grocery");
    }

    @Test
    void aCardPaymentWithoutAReferenceMarkerIsLeftAsDelivered() {
        Cleaned c = CleanText.derive(null, null, "BEA, Corner Grocery");

        assertThat(c).isEqualTo(new Cleaned(null, null, "BEA, Corner Grocery", "none"));
    }

    @Test
    void aCardPaymentWhoseMerchantIsMissingOrTooShortIsLeftAsDelivered() {
        assertThat(CleanText.derive(null, null, "BEA, NR:XX1, 01.01.26/12:00 Exampletown").pattern()).isEqualTo("none");
        assertThat(CleanText.derive(null, null, "BEA, Example Pay*X NR:XX1, 01.01.26/12:00").pattern()).isEqualTo("none");
    }

    @Test
    void aCashWithdrawalGetsTheOperatorAndNoDescription() {
        assertThat(CleanText.derive(null, null, CASH)).isEqualTo(new Cleaned("Example Bank", null, "", "cash"));
    }

    @Test
    void aTransferGetsNameIbanAndTheDescriptionAfterItsLabel() {
        assertThat(CleanText.derive(null, null, TRANSFER))
                .isEqualTo(new Cleaned("Example Landlord", LANDLORD_IBAN, "Rent January", "sepa-labelled"));
    }

    @Test
    void anIdealPaymentGetsNameIbanAndDescription() {
        assertThat(CleanText.derive(null, null, IDEAL))
                .isEqualTo(new Cleaned("Example Telecom", "NL80SHOP0000000102", "Invoice 42", "sepa-labelled"));
    }

    @Test
    void aDirectDebitGetsNameIbanAndDescriptionWhateverTheOrderOfTheLabels() {
        assertThat(CleanText.derive(null, null, DEBIT))
                .isEqualTo(new Cleaned("Example Energy", "NL53SHOP0000000103", "Advance January", "sepa-labelled"));
    }

    @Test
    void theSlashFormatGivesTheSameAsALabelledTransfer() {
        assertThat(CleanText.derive(null, null, SLASH))
                .isEqualTo(new Cleaned("Example Landlord", LANDLORD_IBAN, "Rent January", "sepa-slash"));
    }

    @Test
    void aDeliveredCounterpartyAlwaysBeatsTheOneInTheText() {
        Cleaned c = CleanText.derive("Example Insurance", null, "SEPA Overboeking Naam: Example Gym Omschrijving: Premium");

        assertThat(c.counterparty()).isEqualTo("Example Insurance");
        assertThat(c.description()).isEqualTo("Premium");
    }

    @Test
    void aDeliveredIbanBeatsAnIbanLabel() {
        assertThat(CleanText.derive("Example Landlord", "NL80SHOP0000000102", TRANSFER).counterpartyIban())
                .isEqualTo("NL80SHOP0000000102");
    }

    @Test
    void anIbanLabelThatIsNotAnIbanIsIgnored() {
        assertThat(CleanText.derive(null, null, "SEPA Overboeking IBAN: NOT-AN-IBAN Naam: Example Landlord Omschrijving: Rent").counterpartyIban())
                .isNull();
        assertThat(CleanText.derive(null, LANDLORD_IBAN, "SEPA Overboeking IBAN: NOT-AN-IBAN Naam: Example Landlord Omschrijving: Rent")
                .counterpartyIban()).isEqualTo(LANDLORD_IBAN);
    }

    @Test
    void anEmptyNameLabelFallsBackToTheDeliveredCounterpartyOrNothing() {
        assertThat(CleanText.derive(null, null, "SEPA Overboeking Naam: Omschrijving: Rent").counterparty()).isNull();
        assertThat(CleanText.derive("Example Landlord", null, "SEPA Overboeking Naam: Omschrijving: Rent").counterparty())
                .isEqualTo("Example Landlord");
    }

    @Test
    void aMissingDescriptionLabelGivesAnEmptyDescription() {
        assertThat(CleanText.derive(null, null, "SEPA Overboeking IBAN: NL10SHOP0000000101 Naam: Example Landlord").description()).isEmpty();
    }

    @Test
    void theProcessorAfterViaIsDroppedFromACounterparty() {
        assertThat(CleanText.derive("Example Gym via Example Pay", null, "Membership").counterparty()).isEqualTo("Example Gym");
        assertThat(CleanText.derive("A via Example Pay", null, "Membership").counterparty()).isEqualTo("A via Example Pay");
    }

    @Test
    void plainTextIsLeftAsDelivered() {
        assertThat(CleanText.derive("Example Landlord", LANDLORD_IBAN, "Rent January"))
                .isEqualTo(new Cleaned("Example Landlord", LANDLORD_IBAN, "Rent January", "none"));
    }

    @Test
    void whitespaceIsCollapsedAndAnythingMayBeNullOrBlank() {
        assertThat(CleanText.derive(" Example  Gym ", null, "  Gym \n fee ")).isEqualTo(new Cleaned("Example Gym", null, "Gym fee", "none"));
        assertThatCode(() -> CleanText.derive(null, null, null)).doesNotThrowAnyException();
        assertThat(CleanText.derive("", " ", "")).isEqualTo(new Cleaned(null, null, "", "none"));
    }
}
