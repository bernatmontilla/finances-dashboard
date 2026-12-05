package finances.money;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.DebtSchedule.Balance;
import finances.money.DebtSchedule.Outcome;
import finances.money.DebtSchedule.Projection;
import finances.money.DebtSchedule.Terms;
import finances.money.DebtSchedule.YearInterest;
import finances.money.DebtTotal.FreeStatus;
import finances.money.DebtTotal.Item;
import finances.money.DebtTotal.Reason;
import finances.money.DebtTotal.Status;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * The debt figures over all debts (issue #289) without the web layer. The per-debt figures are the hand calculations of
 * {@code docs/decisions/125-debt-terms.md}. Fictional, round amounts.
 */
class DebtTotalTest {

    private static LocalDate day(String iso) {
        return LocalDate.parse(iso);
    }

    private static final Balance LOAN = new Balance(day("2026-01-31"), 1_000_000);
    private static final List<Terms> LOAN_TERMS = List.of(new Terms(day("2026-01-01"), 6_000, 20_000));
    private static final LocalDate LOAN_TODAY = day("2026-04-30");

    private static final Balance STUDENT = new Balance(day("2025-12-31"), 600_000);
    private static final List<Terms> STUDENT_TERMS = List.of(new Terms(day("2025-01-01"), 2_400, 10_000), new Terms(day("2027-01-01"), 3_600, 10_000),
            new Terms(day("2027-04-01"), 3_600, 0), new Terms(day("2027-07-01"), 3_600, 10_000));
    private static final LocalDate STUDENT_TODAY = day("2027-07-15");

    /** What the net worth service does for a debt that has a balance and terms. */
    private static Item item(long id, String name, Balance balance, List<Terms> terms, LocalDate today) {
        List<Balance> balances = List.of(balance);
        return new Item(id, name, true, true, DebtSchedule.interestInYear(balances, terms, today.getYear(), today),
                DebtSchedule.interestInYear(balances, terms, today.getYear() - 1, today), DebtSchedule.project(balance, terms, today));
    }

    private static Item loan() {
        return item(1, "Loan", LOAN, LOAN_TERMS, LOAN_TODAY);
    }

    private static Item student() {
        return item(2, "Student loan", STUDENT, STUDENT_TERMS, STUDENT_TODAY);
    }

    private static Item withProjection(long id, Projection projection) {
        return new Item(id, "Debt " + id, true, true, Optional.of(new YearInterest(false, 1_000, YearMonth.of(2027, 1))), Optional.empty(), projection);
    }

    private static Item withInterest(long id, Optional<YearInterest> year) {
        return new Item(id, "Debt " + id, true, true, year, Optional.empty(), new Projection(Outcome.PAID_OFF, day("2030-11-30"), 0));
    }

    @Test
    void addsTheInterestOfTheYearAndTakesTheLatestPayoffMonthAsDebtFree() {
        DebtTotal.Outcome outcome = DebtTotal.of(List.of(loan(), student()));

        assertThat(outcome.debts().get(0).thisYear().cents()).isEqualTo(14_775); // 50.00 + 49.25 + 48.50
        assertThat(outcome.debts().get(0).payoff().month()).isEqualTo(YearMonth.of(2030, 11));
        assertThat(outcome.debts().get(1).thisYear().cents()).isEqualTo(8_583);
        assertThat(outcome.debts().get(1).payoff().month()).isEqualTo(YearMonth.of(2031, 9));
        assertThat(outcome.thisYear().status()).isEqualTo(Status.KNOWN);
        assertThat(outcome.thisYear().cents()).isEqualTo(23_358);
        assertThat(outcome.thisYear().counted()).isEqualTo(2);
        assertThat(outcome.thisYear().debts()).isEqualTo(2);
        assertThat(outcome.thisYear().partial()).isFalse();
        assertThat(outcome.debtFree().status()).isEqualTo(FreeStatus.MONTH);
        assertThat(outcome.debtFree().month()).isEqualTo(YearMonth.of(2031, 9));
    }

    @Test
    void aDebtWithoutTermsIsLeftOutAndNamedAndTheDebtFreeMonthHasNoDate() {
        Item noTerms = new Item(3, "No terms", true, false, Optional.empty(), Optional.empty(), new Projection(Outcome.NO_TERMS, null, 0));

        DebtTotal.Outcome outcome = DebtTotal.of(List.of(student(), noTerms));

        assertThat(outcome.thisYear().status()).isEqualTo(Status.KNOWN);
        assertThat(outcome.thisYear().cents()).isEqualTo(8_583);
        assertThat(outcome.thisYear().counted()).isEqualTo(1);
        assertThat(outcome.thisYear().debts()).isEqualTo(2);
        assertThat(outcome.thisYear().partial()).isTrue();
        assertThat(outcome.debts().get(1).thisYear().reason()).isEqualTo(Reason.NO_TERMS);
        assertThat(outcome.debtFree().status()).isEqualTo(FreeStatus.NONE);
        assertThat(outcome.debtFree().month()).isNull();
        assertThat(outcome.debtFree().withoutEnd()).extracting(DebtTotal.Debt::name).containsExactly("No terms");
        assertThat(outcome.debtFree().withoutEnd().get(0).payoff().reason()).isEqualTo(Reason.NO_TERMS);
    }

    @Test
    void aDebtWithoutABalanceIsNamedWithThatReasonForBothFigures() {
        Item noBalance = new Item(3, "No balance", false, true, Optional.empty(), Optional.empty(), null);

        DebtTotal.Outcome outcome = DebtTotal.of(List.of(noBalance));

        assertThat(outcome.debts().get(0).thisYear().reason()).isEqualTo(Reason.NO_BALANCE);
        assertThat(outcome.debts().get(0).payoff().reason()).isEqualTo(Reason.NO_BALANCE);
        assertThat(outcome.debtFree().status()).isEqualTo(FreeStatus.NONE);
    }

    @Test
    void whenNoDebtHasAFigureForTheYearThereIsNoTotalAndNotZero() {
        Item none = withInterest(1, Optional.empty());

        DebtTotal.Outcome outcome = DebtTotal.of(List.of(none));

        assertThat(outcome.thisYear().status()).isEqualTo(Status.NONE);
        assertThat(outcome.thisYear().counted()).isZero();
        assertThat(outcome.thisYear().partial()).isFalse();
        assertThat(outcome.debts().get(0).thisYear().reason()).isEqualTo(Reason.NO_MONTH);
        assertThat(outcome.lastYear().status()).isEqualTo(Status.NONE);
    }

    @Test
    void lastYearIsAddedUpTheSameWay() {
        DebtTotal.Outcome outcome = DebtTotal.of(List.of(student()));

        assertThat(outcome.lastYear().status()).isEqualTo(Status.KNOWN);
        assertThat(outcome.lastYear().cents()).isEqualTo(13_229);
        assertThat(outcome.lastYear().missingMonths()).isFalse();
    }

    @Test
    void aDebtThatIsPaidOffAndOneWithAnEndGiveTheMonthOfTheOneWithAnEnd() {
        DebtTotal.Outcome outcome = DebtTotal.of(List.of(withProjection(1, new Projection(Outcome.ALREADY_PAID, null, 0)),
                withProjection(2, new Projection(Outcome.PAID_OFF, day("2030-11-30"), 0))));

        assertThat(outcome.debtFree().status()).isEqualTo(FreeStatus.MONTH);
        assertThat(outcome.debtFree().month()).isEqualTo(YearMonth.of(2030, 11));
    }

    @Test
    void whenEveryDebtIsAlreadyPaidNothingIsOwedAndThereIsNoMonth() {
        DebtTotal.Outcome outcome = DebtTotal.of(List.of(withProjection(1, new Projection(Outcome.ALREADY_PAID, null, 0)),
                withProjection(2, new Projection(Outcome.ALREADY_PAID, null, 0))));

        assertThat(outcome.debtFree().status()).isEqualTo(FreeStatus.NOTHING_OWED);
        assertThat(outcome.debtFree().month()).isNull();
        assertThat(outcome.debtFree().withoutEnd()).isEmpty();
    }

    @Test
    void everyProjectionWithoutAnEndGivesNoDateAndNamesItsOwnReason() {
        record Case(Outcome outcome, Reason reason) {
        }
        for (Case c : List.of(new Case(Outcome.DOES_NOT_COVER, Reason.DOES_NOT_COVER), new Case(Outcome.PAUSED_NO_END, Reason.PAUSED_NO_END),
                new Case(Outcome.TOO_LONG, Reason.TOO_LONG), new Case(Outcome.TOO_LARGE, Reason.TOO_LARGE))) {
            DebtTotal.Outcome outcome = DebtTotal.of(List.of(withProjection(1, new Projection(Outcome.PAID_OFF, day("2030-11-30"), 0)),
                    withProjection(2, new Projection(c.outcome(), null, 0))));

            assertThat(outcome.debtFree().status()).as(c.outcome().name()).isEqualTo(FreeStatus.NONE);
            assertThat(outcome.debtFree().withoutEnd()).extracting(DebtTotal.Debt::id).containsExactly(2L);
            assertThat(outcome.debtFree().withoutEnd().get(0).payoff().reason()).isEqualTo(c.reason());
        }
    }

    @Test
    void aYearThatIsTooLargeToWorkOutIsLeftOutWithThatReason() {
        DebtTotal.Outcome outcome = DebtTotal.of(List.of(withInterest(1, Optional.of(new YearInterest(true, 0, null))),
                withInterest(2, Optional.of(new YearInterest(false, 500, YearMonth.of(2027, 1))))));

        assertThat(outcome.debts().get(0).thisYear().reason()).isEqualTo(Reason.TOO_LARGE);
        assertThat(outcome.thisYear().cents()).isEqualTo(500);
        assertThat(outcome.thisYear().counted()).isEqualTo(1);
    }

    @Test
    void twoAmountsThatDoNotFitALongTogetherAreTooLargeNotWrapped() {
        DebtTotal.Outcome outcome = DebtTotal.of(List.of(withInterest(1, Optional.of(new YearInterest(false, Long.MAX_VALUE, YearMonth.of(2027, 1)))),
                withInterest(2, Optional.of(new YearInterest(false, 1, YearMonth.of(2027, 1))))));

        assertThat(outcome.thisYear().status()).isEqualTo(Status.TOO_LARGE);
        assertThat(outcome.thisYear().counted()).isEqualTo(2);
    }

    @Test
    void aCountedDebtWhoseYearStartsInMarchIsReportedWithThatMonth() {
        Item march = withInterest(1, Optional.of(new YearInterest(false, 2_000, YearMonth.of(2027, 3))));

        DebtTotal.Outcome outcome = DebtTotal.of(List.of(march, withInterest(2, Optional.of(new YearInterest(false, 500, YearMonth.of(2027, 1))))));

        assertThat(outcome.debts().get(0).thisYear().from()).isEqualTo(YearMonth.of(2027, 3));
        assertThat(outcome.debts().get(0).thisYear().startsLate()).isTrue();
        assertThat(outcome.debts().get(1).thisYear().startsLate()).isFalse();
        assertThat(outcome.thisYear().missingMonths()).isTrue();
        assertThat(outcome.thisYear().cents()).isEqualTo(2_500);
    }

    @Test
    void theInterestStillToPayIsAddedUpOverTheDebtsWithAnEnd() {
        DebtTotal.Outcome outcome = DebtTotal.of(List.of(loan(), student()));

        long loanToPay = DebtSchedule.project(LOAN, LOAN_TERMS, LOAN_TODAY).interestToPay();
        long studentToPay = DebtSchedule.project(STUDENT, STUDENT_TERMS, STUDENT_TODAY).interestToPay();
        assertThat(loanToPay).isPositive();
        assertThat(studentToPay).isPositive();
        assertThat(outcome.debts().get(0).payoff().interestToPay()).isEqualTo(loanToPay);
        assertThat(outcome.toPay().status()).isEqualTo(Status.KNOWN);
        assertThat(outcome.toPay().cents()).isEqualTo(loanToPay + studentToPay);
        assertThat(outcome.toPay().counted()).isEqualTo(2);
        assertThat(outcome.toPay().partial()).isFalse();
    }

    @Test
    void aDebtWithoutAPayoffMonthIsLeftOutOfTheInterestStillToPayAndTheFigureIsPartial() {
        Item noTerms = new Item(3, "No terms", true, false, Optional.empty(), Optional.empty(), new Projection(Outcome.NO_TERMS, null, 0));

        DebtTotal.Outcome outcome = DebtTotal.of(List.of(student(), noTerms));

        assertThat(outcome.toPay().status()).isEqualTo(Status.KNOWN);
        assertThat(outcome.toPay().cents()).isEqualTo(DebtSchedule.project(STUDENT, STUDENT_TERMS, STUDENT_TODAY).interestToPay());
        assertThat(outcome.toPay().counted()).isEqualTo(1);
        assertThat(outcome.toPay().debts()).isEqualTo(2);
        assertThat(outcome.toPay().partial()).isTrue();
        assertThat(outcome.debts().get(1).payoff().hasEnd()).isFalse();
    }

    @Test
    void aDebtThatIsPaidCountsZeroAndWhenNoDebtHasAnEndThereIsNoFigureNotZero() {
        Item paid = new Item(1, "Paid", true, true, Optional.empty(), Optional.empty(), new Projection(Outcome.ALREADY_PAID, null, 0));
        Item doesNotCover = new Item(2, "Stuck", true, true, Optional.empty(), Optional.empty(), new Projection(Outcome.DOES_NOT_COVER, null, 0));

        DebtTotal.Outcome withPaid = DebtTotal.of(List.of(paid));
        DebtTotal.Outcome none = DebtTotal.of(List.of(doesNotCover));

        assertThat(withPaid.toPay().status()).isEqualTo(Status.KNOWN);
        assertThat(withPaid.toPay().cents()).isZero();
        assertThat(none.toPay().status()).isEqualTo(Status.NONE);
        assertThat(none.toPay().counted()).isZero();
    }

    @Test
    void interestStillToPayThatDoesNotFitALongTogetherIsTooLargeNotWrapped() {
        Item one = new Item(1, "One", true, true, Optional.empty(), Optional.empty(), new Projection(Outcome.PAID_OFF, day("2030-11-30"), Long.MAX_VALUE));
        Item two = new Item(2, "Two", true, true, Optional.empty(), Optional.empty(), new Projection(Outcome.PAID_OFF, day("2030-11-30"), 1));

        assertThat(DebtTotal.of(List.of(one, two)).toPay().status()).isEqualTo(Status.TOO_LARGE);
    }
}
