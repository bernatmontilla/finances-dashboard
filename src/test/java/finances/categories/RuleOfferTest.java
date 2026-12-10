package finances.categories;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.TransactionFilter;
import org.junit.jupiter.api.Test;

/** What a rule offered after a hand choice holds and when it is too broad: pure, no database. Fictional data only. */
class RuleOfferTest {

    @Test
    void aRowWithAnIbanOffersTheIbanAndNotTheCounterpartyAndTheDirectionOfTheAmount() {
        RuleOffer out = RuleOffer.of("Example Energy", "NL10SHOP0000000101", -8000, 7).orElseThrow();
        assertThat(out.iban()).isEqualTo("NL10SHOP0000000101");
        assertThat(out.counterparty()).isNull();
        assertThat(out.direction()).isEqualTo(TransactionFilter.Direction.OUT);
        assertThat(out.categoryId()).isEqualTo(7);

        RuleOffer in = RuleOffer.of("Example Client BV", "nl10 shop 0000 0001 01".replace(" ", ""), 250000, 9).orElseThrow();
        assertThat(in.direction()).isEqualTo(TransactionFilter.Direction.IN);
        assertThat(in.iban()).isEqualTo("NL10SHOP0000000101");
    }

    @Test
    void aRowWithoutAnIbanOffersTheWholeCounterpartyAsShown() {
        RuleOffer offer = RuleOffer.of("  Corner   Grocery ", null, -1234, 3).orElseThrow();
        assertThat(offer.counterparty()).isEqualTo("Corner Grocery");
        assertThat(offer.iban()).isNull();
        assertThat(RuleOffer.of("Corner Grocery", "  ", -1234, 3).orElseThrow().iban()).isNull();
    }

    @Test
    void anIbanThatARuleWouldRefuseFallsBackToTheCounterparty() {
        RuleOffer offer = RuleOffer.of("Corner Grocery", "NOT AN IBAN", -1234, 3).orElseThrow();
        assertThat(offer.iban()).isNull();
        assertThat(offer.counterparty()).isEqualTo("Corner Grocery");
        assertThat(RuleOffer.of(null, "NOT AN IBAN", -1234, 3)).isEmpty();
    }

    @Test
    void aRowWithNeitherCounterpartyNorIbanGetsNoOffer() {
        assertThat(RuleOffer.of(null, null, -100, 1)).isEmpty();
        assertThat(RuleOffer.of("   ", "", -100, 1)).isEmpty();
    }

    @Test
    void aZeroAmountOffersNoDirection() {
        assertThat(RuleOffer.of("Corner Grocery", null, 0, 1).orElseThrow().direction()).isNull();
    }

    @Test
    void aCounterpartyWithFewerThanThreeLettersLeftAfterTheGenericWordsIsTooBroad() {
        assertThat(RuleOffer.tooBroad("Pin")).isTrue();
        assertThat(RuleOffer.tooBroad("PIN BETALING")).isTrue();
        assertThat(RuleOffer.tooBroad("BETAALAUTOMAAT 12")).isTrue();
        assertThat(RuleOffer.tooBroad("SEPA Incasso")).isTrue();
        assertThat(RuleOffer.tooBroad("pos-terminal 7")).isTrue();
        assertThat(RuleOffer.tooBroad("ab")).isTrue();
        assertThat(RuleOffer.tooBroad("12 34")).isTrue();
        assertThat(RuleOffer.tooBroad("")).isTrue();
        assertThat(RuleOffer.tooBroad(null)).isTrue();
    }

    @Test
    void aCounterpartyWithAtLeastThreeOwnLettersIsNotTooBroadEvenNextToAGenericWord() {
        assertThat(RuleOffer.tooBroad("Corner Grocery")).isFalse();
        assertThat(RuleOffer.tooBroad("Pin Corner Grocery")).isFalse();
        assertThat(RuleOffer.tooBroad("abc")).isFalse();
        assertThat(RuleOffer.tooBroad("Example Gym 12")).isFalse();
    }

    @Test
    void theOfferBecomesARuleInputWithOnlyTheOfferedParts() {
        CategoryService.RuleInput input = RuleOffer.of("Corner Grocery", null, -1234, 3).orElseThrow().toInput();
        assertThat(input.counterparty()).isEqualTo("Corner Grocery");
        assertThat(input.iban()).isNull();
        assertThat(input.words()).isNull();
        assertThat(input.accountId()).isNull();
        assertThat(input.scope()).isNull();
        assertThat(input.direction()).isEqualTo(TransactionFilter.Direction.OUT);
        assertThat(input.categoryId()).isEqualTo(3);
    }
    @Test
    void aHintIsOfferedAsTheToolWroteItAndOnlyWhenARuleCanTakeIt() {
        assertThat(RuleOffer.of("Corner Grocery", null, -1234, 3, "  Fresh Food ").orElseThrow().hint()).isEqualTo("Fresh Food");
        assertThat(RuleOffer.of("Corner Grocery", null, -1234, 3, "   ").orElseThrow().hint()).isNull();
        assertThat(RuleOffer.of("Corner Grocery", null, -1234, 3, null).orElseThrow().hint()).isNull();
        assertThat(RuleOffer.of("Corner Grocery", null, -1234, 3, "x".repeat(CategoryService.MAX_TEXT_LENGTH + 1)).orElseThrow().hint()).isNull();
        assertThat(RuleOffer.of("Corner Grocery", null, -1234, 3).orElseThrow().hint()).isNull();
    }

    @Test
    void theHintGoesIntoTheRuleInputBesideTheCounterparty() {
        CategoryService.RuleInput input = RuleOffer.of("Corner Grocery", null, -1234, 3, "groceries").orElseThrow().toInput();
        assertThat(input.hint()).isEqualTo("groceries");
        assertThat(input.counterparty()).isEqualTo("Corner Grocery");
    }
}
