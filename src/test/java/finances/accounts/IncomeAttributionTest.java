package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.IncomeAttribution.Choice;
import finances.accounts.IncomeAttribution.Payer;
import finances.accounts.IncomeAttribution.Result;
import finances.accounts.IncomeAttribution.Row;
import finances.money.ChargeSchedule;
import finances.money.Rhythm;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Which source and month a row counts for, without a database or a clock. Fictional data only. */
class IncomeAttributionTest {

    private static final String SUBSIDY_IBAN = "NL10SHOP0000000101";
    private static final String ALLOWANCE_IBAN = "NL80SHOP0000000102";

    private static LocalDate date(String day) {
        return LocalDate.parse(day);
    }

    private static Payer monthly(long id, String iban, String name, String firstDue, String endedOn) {
        return new Payer(id, iban, name, new ChargeSchedule(date(firstDue), Rhythm.MONTHLY, endedOn == null ? null : date(endedOn)));
    }

    private static Row row(String booked, String iban, String name) {
        return new Row(1, date(booked), iban, name);
    }

    private static Result attribute(Row row, Payer... payers) {
        return IncomeAttribution.attribute(row, Optional.empty(), List.of(payers));
    }

    @Test
    void aRowBookedJustAfterTheMonthEndCountsForTheMonthItWasMeantFor() {
        Payer subsidy = monthly(1, SUBSIDY_IBAN, "", "2026-01-28", null);

        Result result = attribute(row("2026-06-02", SUBSIDY_IBAN, ""), subsidy);

        assertThat(result.sourceId()).isEqualTo(1L);
        assertThat(result.month()).as("due 28 May, paid 2 June").isEqualTo(YearMonth.of(2026, 5));
        assertThat(result.byHand()).isFalse();
    }

    @Test
    void aRowBookedJustBeforeTheMonthStartCountsForTheNextMonth() {
        Payer subsidy = monthly(1, SUBSIDY_IBAN, "", "2026-01-01", null);

        assertThat(attribute(row("2026-05-27", SUBSIDY_IBAN, ""), subsidy).month()).as("due 1 June, paid 27 May")
                .isEqualTo(YearMonth.of(2026, 6));
    }

    @Test
    void sevenDaysOffStillMatchesAndEightDaysCountForTheBookingMonth() {
        Payer lateInMonth = monthly(1, SUBSIDY_IBAN, "", "2026-01-28", null);
        assertThat(attribute(row("2026-06-04", SUBSIDY_IBAN, ""), lateInMonth).month()).as("28 May + 7 days").isEqualTo(YearMonth.of(2026, 5));
        assertThat(attribute(row("2026-06-05", SUBSIDY_IBAN, ""), lateInMonth).month()).as("28 May + 8 days: the booking month")
                .isEqualTo(YearMonth.of(2026, 6));

        Payer onTheFirst = monthly(1, SUBSIDY_IBAN, "", "2026-01-01", null);
        assertThat(attribute(row("2026-05-25", SUBSIDY_IBAN, ""), onTheFirst).month()).as("1 June - 7 days").isEqualTo(YearMonth.of(2026, 6));
        assertThat(attribute(row("2026-05-24", SUBSIDY_IBAN, ""), onTheFirst).month()).as("1 June - 8 days: the booking month")
                .isEqualTo(YearMonth.of(2026, 5));
    }

    @Test
    void nothingMatchesBeforeTheFirstDateOrAfterTheEnd() {
        Payer subsidy = monthly(1, SUBSIDY_IBAN, "", "2026-03-28", "2026-08-31");

        Result before = attribute(row("2026-03-02", SUBSIDY_IBAN, ""), subsidy);
        assertThat(before.sourceId()).as("still the source's payer").isEqualTo(1L);
        assertThat(before.month()).as("no expected date before March: the booking month").isEqualTo(YearMonth.of(2026, 3));
        assertThat(attribute(row("2026-10-02", SUBSIDY_IBAN, ""), subsidy).month()).as("after the end date").isEqualTo(YearMonth.of(2026, 10));
    }

    @Test
    void theAmountPlaysNoPartSoAChangedSubsidyIsStillReceived() {
        Payer subsidy = monthly(1, SUBSIDY_IBAN, "", "2026-01-15", null);

        // The row carries no amount at all: attribution cannot depend on it.
        assertThat(attribute(row("2026-06-15", SUBSIDY_IBAN, ""), subsidy).sourceId()).isEqualTo(1L);
    }

    @Test
    void anIbanPayerBeatsANamePayerForTheSameRow() {
        Payer byName = new Payer(2, null, "example client bv", null);
        Payer byIban = new Payer(3, "NL53SHOP0000000103", "", null);

        assertThat(attribute(row("2026-06-15", "NL53SHOP0000000103", "example client bv"), byName, byIban).sourceId()).isEqualTo(3L);
        assertThat(attribute(row("2026-06-15", null, "example client bv"), byName, byIban).sourceId()).isEqualTo(2L);
    }

    @Test
    void aSourceWithAnIbanIsMatchedOnTheIbanOnly() {
        Payer subsidy = new Payer(1, SUBSIDY_IBAN, "example client bv", null);

        assertThat(attribute(row("2026-06-15", null, "example client bv"), subsidy).isOther()).isTrue();
        assertThat(attribute(row("2026-06-15", ALLOWANCE_IBAN, ""), subsidy).isOther()).isTrue();
    }

    @Test
    void aRowWithNoPayerAtAllIsOtherIncomeInItsBookingMonth() {
        Payer byName = new Payer(2, null, "example client bv", null);

        Result result = attribute(row("2026-06-15", null, ""), byName);

        assertThat(result.isOther()).isTrue();
        assertThat(result.month()).isEqualTo(YearMonth.of(2026, 6));
    }

    @Test
    void anIrregularSourceCountsInTheBookingMonth() {
        Payer irregular = new Payer(2, "NL53SHOP0000000103", "", null);

        assertThat(attribute(row("2026-06-30", "NL53SHOP0000000103", ""), irregular).month()).isEqualTo(YearMonth.of(2026, 6));
    }

    @Test
    void aHandChoiceBeatsAPayerMatchAndNoSourceStaysOtherIncome() {
        Payer subsidy = monthly(1, SUBSIDY_IBAN, "", "2026-01-15", null);
        Row paid = row("2026-06-15", SUBSIDY_IBAN, "");

        Result moved = IncomeAttribution.attribute(paid, Optional.of(new Choice(2L, YearMonth.of(2026, 7))), List.of(subsidy));
        Result unlinked = IncomeAttribution.attribute(paid, Optional.of(new Choice(null, null)), List.of(subsidy));

        assertThat(moved.sourceId()).isEqualTo(2L);
        assertThat(moved.month()).isEqualTo(YearMonth.of(2026, 7));
        assertThat(moved.byHand()).isTrue();
        assertThat(unlinked.isOther()).as("the payer matches, the owner said no").isTrue();
        assertThat(unlinked.month()).isEqualTo(YearMonth.of(2026, 6));
        assertThat(unlinked.byHand()).isTrue();
        assertThat(attribute(paid, subsidy).sourceId()).as("without the choice the payer decides again").isEqualTo(1L);
    }

    @Test
    void aDueDateOnTheLastDayOfAShortMonthIsTheClosestToABookingOnTheFirst() {
        Payer endOfMonth = monthly(1, SUBSIDY_IBAN, "", "2026-01-31", null);

        assertThat(attribute(row("2026-06-01", SUBSIDY_IBAN, ""), endOfMonth).month()).as("31 May is 1 day off, 30 June is 29")
                .isEqualTo(YearMonth.of(2026, 5));
        assertThat(attribute(row("2026-06-30", SUBSIDY_IBAN, ""), endOfMonth).month()).as("30 June is the due date of June")
                .isEqualTo(YearMonth.of(2026, 6));
    }
}
