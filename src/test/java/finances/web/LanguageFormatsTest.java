package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.InvestmentResult;
import finances.money.Language;
import finances.money.Money;
import finances.money.Regional;
import finances.sync.NotificationMessages;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** How each language writes an amount, a percentage and a date (docs/decisions/languages.md), without the web layer. A space before a sign never breaks. */
class LanguageFormatsTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 14);

    @AfterEach
    void backToTheDefault() {
        Regional.useLanguage(Language.ENGLISH);
        Regional.useCurrency(Regional.DEFAULT_CURRENCY);
    }

    private static List<String> amounts() {
        return List.of(Money.ofCents(123_456_789).format(), Money.ofCents(-1_234).format(), Money.ofCents(5).format(), AmountText.signed(Money.ofCents(-100_000)),
                AmountText.signed(Money.ofCents(1_250)), Money.ofCents(-123_456).typed());
    }

    @Test
    void anAmountIsWrittenTheWayOfTheLanguage() {
        assertThat(amounts()).containsExactly("€1,234,567.89", "-€12.34", "€0.05", "− €1,000.00", "+ €12.50", "-1234.56");
        Regional.useLanguage(Language.DUTCH);
        assertThat(amounts()).containsExactly("€\u00A01.234.567,89", "-€\u00A012,34", "€\u00A00,05", "− €\u00A01.000,00", "+ €\u00A012,50", "-1234,56");
        Regional.useLanguage(Language.SPANISH);
        assertThat(amounts()).containsExactly("1.234.567,89\u00A0€", "-12,34\u00A0€", "0,05\u00A0€", "− 1.000,00\u00A0€", "+ 12,50\u00A0€", "-1234,56");
        Regional.useCurrency("SEK");
        assertThat(Money.ofCents(123_456).format()).isEqualTo("1.234,56\u00A0SEK");
    }

    @Test
    void whatAFieldShowsIsReadBackAsTheSameAmountAndAFileKeepsThePoint() {
        for (Language language : Language.values()) {
            Regional.useLanguage(language);
            for (long cents : new long[] {0, 5, 123_456, 100_000_000}) {
                assertThat(Money.parse(Money.ofCents(cents).typed()).cents()).as(language + " " + cents).isEqualTo(cents);
            }
            assertThat(Money.ofCents(-123_456).plain()).isEqualTo("-1234.56");
        }
    }

    @Test
    void aPercentageHasTheDecimalSignOfTheLanguage() {
        Regional.useLanguage(Language.DUTCH);
        assertThat(InvestmentResult.percent(-45)).isEqualTo("-4,5%");
        Regional.useLanguage(Language.SPANISH);
        assertThat(InvestmentResult.percent(123)).isEqualTo("12,3\u00A0%");
    }

    private static List<String> dates() {
        LocalDate day = LocalDate.of(2027, 3, 5);
        return List.of(DateText.shortDate(LocalDate.of(2026, 3, 5), TODAY), DateText.shortDate(day, TODAY), DateText.longDate(day), DateText.dayAndMonth(day),
                DateText.moment(Instant.parse("2027-03-05T06:10:00Z"), ZoneId.of("Europe/Amsterdam")), DateText.tileMonth(day), DateText.monthName(YearMonth.of(2027, 3)),
                DateText.monthAndYear(YearMonth.of(2027, 3)), DateText.shortMonthAndYear(YearMonth.of(2027, 3)));
    }

    @Test
    void aDateIsWrittenTheWayOfTheLanguage() {
        assertThat(dates()).containsExactly("5 Mar", "5 Mar 2027", "5 March 2027", "5 March", "5 March 2027, 07:10", "Mar", "March", "March 2027", "Mar 2027");
        Regional.useLanguage(Language.DUTCH);
        assertThat(dates()).containsExactly("5 mrt", "5 mrt 2027", "5 maart 2027", "5 maart", "5 maart 2027, 07:10", "mrt", "maart", "maart 2027", "mrt 2027");
        Regional.useLanguage(Language.SPANISH);
        assertThat(dates()).containsExactly("5 mar", "5 mar 2027", "5 de marzo de 2027", "5 de marzo", "5 de marzo de 2027, 07:10", "mar", "marzo", "marzo de 2027",
                "mar 2027");
    }

    @Test
    void aNotificationAndANameOfJavaFollowTheLanguage() {
        Regional.useLanguage(Language.DUTCH);
        assertThat(NotificationMessages.test().title()).isEqualTo(Language.DUTCH.text("notification.test.title")).isNotEqualTo(Language.ENGLISH.text("notification.test.title"));
        assertThat(NotificationMessages.consentEnding(5, List.of(), false).text()).contains("5 dagen");
        assertThat(BankViews.countryName("ES")).isEqualTo("Spanje");
        Regional.useLanguage(Language.SPANISH);
        assertThat(BankViews.countryName("NL")).isEqualTo("Países Bajos");
    }

    /** Asked for English, Java would else take the file of the language of the machine. */
    @Test
    void englishStaysEnglishOnAMachineInAnotherLanguage() {
        java.util.Locale machine = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(java.util.Locale.of("nl", "NL"));
            java.util.ResourceBundle.clearCache();
            assertThat(Language.ENGLISH.text("nav.home")).isEqualTo("Today");
        } finally {
            java.util.Locale.setDefault(machine);
            java.util.ResourceBundle.clearCache();
        }
    }
}
