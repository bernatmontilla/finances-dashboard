package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The texts of Spanish banks, read through {@link CleanText} as every source is. Fictional data only. */
class SpanishTextTest {

    private static Cleaned derive(String description) {
        return CleanText.derive(null, null, description);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "COMPRA EN CORNER GROCERY, EXAMPLETOWN, TARJETA 1234XXXXXXXX5678 , COMISION 0,00",
            "COMPRA EN CORNER GROCERY, EXAMPLETOWN ES, TARJ. :*123456",
            "PAGO MOVIL EN CORNER GROCERY, EXAMPLETOWN ES, TARJ. :*123456",
            "PAGO MÓVIL EN CORNER GROCERY, EXAMPLETOWN ES, TARJ. :*123456",
            "COMPRA INTERNET EN CORNER GROCERY, EXAMPLETOWN ES, TARJ. :*123456",
            "TRANSACCION CONTACTLESS EN CORNER GROCERY, EXAMPLETOWN, TARJ. :*123456",
            "PAGO CON TARJETA EN CORNER GROCERY",
            "PAGO MOVIL EN CORNER GROCERY",
            "COMPRA TARJ. 1234XXXXXXXX5678 CORNER GROCERY-EXAMPLETOWN",
            "COMPRA TARJ. 1234XXXXXXXX5678 12.09 CORNER GROCERY-EXAMPLETOWN",
            "COMPRA EN CORNER GROCERY, EXAMPLETOWN, CON LA TARJETA : 1234XXXXXXXX5678 EL 12/09",
            "COMPRA TARJ. XXXXXXXXXXXX5678 CORNER GROCERY-EXAMPLETOWN",
            "COMPRA TARJ. 1234 XXXX XXXX 5678 CORNER GROCERY-EXAMPLETOWN",
            "COMPRA TARJ. *1234 CORNER GROCERY",
            "COMPRA TARJ. CORNER GROCERY",
            "COMPRA TARJETA 1234XXXXXXXX5678 CORNER GROCERY"})
    void aCardPaymentGetsTheShopWithoutTheTownAndTheCardNumber(String text) {
        assertThat(derive(text)).isEqualTo(new Cleaned("CORNER GROCERY", null, text, "es-card"));
    }

    @Test
    void theLettersOfTheShopStayAsTheBankWroteThem() {
        assertThat(derive("Pago Movil En E.s. Corner Grocery, Exampletown Es, Tarj. :*123456").counterparty()).isEqualTo("E.s. Corner Grocery");
    }

    @Test
    void aCommaInTheShopNameIsKeptWhenTheTownCanBeToldApart() {
        assertThat(derive("COMPRA EN EXAMPLE TELECOM, S.L., EXAMPLETOWN, TARJ. :*123456").counterparty()).isEqualTo("EXAMPLE TELECOM, S.L.");
    }

    @Test
    void aHyphenInAShopNameIsKeptWhereNoTownFollows() {
        assertThat(derive("COMPRA TARJ. CORNER-GROCERY").counterparty()).isEqualTo("CORNER-GROCERY");
        assertThat(derive("COMPRA TARJ. 1234XXXXXXXX5678 CORNER-GROCERY-EXAMPLETOWN").counterparty()).isEqualTo("CORNER-GROCERY");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "TRANSFERENCIA INMEDIATA A FAVOR DE ROBIN EXAMPLE CONCEPTO: Dinner | ROBIN EXAMPLE",
            "TRANSFERENCIA A FAVOR DE ROBIN EXAMPLE CONCEPTO Dinner | ROBIN EXAMPLE",
            "TRANSFERENCIA A FAVOR DE ROBIN EXAMPLE | ROBIN EXAMPLE",
            "TRANSFERENCIA DE EXAMPLE CLIENT BV, CONCEPTO Invoice 42 | EXAMPLE CLIENT BV",
            "TRANSFERENCIA DE EXAMPLE CLIENT BV, . | EXAMPLE CLIENT BV",
            "BIZUM A FAVOR DE ROBIN EXAMPLE CONCEPTO: Dinner | ROBIN EXAMPLE",
            "BIZUM A FAVOR DE ROBIN EXAMPLE CONCEPTO Sin concepto | ROBIN EXAMPLE",
            "BIZUM DE ROBIN EXAMPLE | ROBIN EXAMPLE",
            "BIZUM DE ROBIN EXAMPLE REF 0001 | ROBIN EXAMPLE",
            "BIZUM ENVIADO A ROBIN EXAMPLE | ROBIN EXAMPLE"})
    void aTransferGetsThePerson(String text, String counterparty) {
        assertThat(derive(text)).isEqualTo(new Cleaned(counterparty, null, text, "es-transfer"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "ADEUDO RECIBO EXAMPLE ENERGY | EXAMPLE ENERGY",
            "ADEUDO RECIBO EXAMPLE ENERGY Nº RECIBO 0001 REF. 0002 | EXAMPLE ENERGY",
            "ADEUDO RECIBO EXAMPLE ENERGY REF. MANDATO 0002 | EXAMPLE ENERGY",
            "RECIBO EXAMPLE ENERGY Nº RECIBO 0049 1234 ABC REF. MANDATO 0001 | EXAMPLE ENERGY",
            "RECIBO DE EXAMPLE ENERGY, N. RECIBO 0001 | EXAMPLE ENERGY"})
    void aDirectDebitGetsWhoCollectedIt(String text, String counterparty) {
        assertThat(derive(text)).isEqualTo(new Cleaned(counterparty, null, text, "es-debit"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"TRANSFERENCIA", "TRANSFERENCIA DE AHORRO", "TRANSFERENCIA A CUENTA", "TRANSFERENCIA DE AHORRO CONCEPTO Holiday", "TRANSFERENCIA A SU FAVOR, CONCEPTO Nomina",
            "BIZUM A SU FAVOR DE ROBIN EXAMPLE", "COMPRA EN CORNER GROCERY TARJ. :*123456", "COMPRA EN CORNER GROCERY 12/09", "COMPRA EN CORNER GROCERY, EXAMPLETOWN, COMISION 0,00", "COMPRA TARJ. 12345 *678 CORNER GROCERY", "BIZUM", "RECIBO", "RECIBO TARJETA", "COMPRA", "COMPRA EN",
            "COMPRA EN X, EXAMPLETOWN, TARJ. :*1", "COMPRA TARJ. 1234XXXXXXXX5678", "COMPRA TARJ. *1234", "ADEUDO RECIBO", "COMPRADOR EN EXAMPLETOWN", "RETIRADA DE EFECTIVO CON TARJETA",
            "COMISION DE MANTENIMIENTO", "Bizum and more"})
    void aTextThatNamesNobodyForSureIsLeftAsDelivered(String text) {
        assertThat(derive(text)).isEqualTo(new Cleaned(null, null, text, "none"));
    }

    @Test
    void aDeliveredNameAndIbanBeatTheText() {
        assertThat(CleanText.derive("Robin Example", "NL10SHOP0000000101", "TRANSFERENCIA A FAVOR DE R EXAMPLE CONCEPTO Dinner"))
                .isEqualTo(new Cleaned("Robin Example", "NL10SHOP0000000101", "TRANSFERENCIA A FAVOR DE R EXAMPLE CONCEPTO Dinner", "es-transfer"));
    }
}
