package finances.money;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.DebtSchedule.Balance;
import finances.money.DebtSchedule.Outcome;
import finances.money.DebtSchedule.Projection;
import finances.money.DebtSchedule.Step;
import finances.money.DebtSchedule.Terms;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The debt calculation against hand calculations (issue #125): fictional loans, whole cents only, no web layer. The hand calculations
 * are in {@code docs/decisions/125-debt-terms.md}; the expected figures here were worked out apart from the code, with integer
 * arithmetic only.
 */
class DebtScheduleTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 2, 15);

    private static LocalDate day(String iso) {
        return LocalDate.parse(iso);
    }

    private static Terms terms(String from, long rateThousandths, long paymentCents) {
        return new Terms(day(from), rateThousandths, paymentCents);
    }

    // ----- a fictional general loan: 10,000.00 on 2026-01-31, 6.000%, 200.00 a month

    private static final Balance LOAN = new Balance(day("2026-01-31"), 1_000_000);
    private static final List<Terms> LOAN_TERMS = List.of(terms("2026-01-01", 6_000, 20_000));

    @Test
    void theFirstThreeStepsOfTheGeneralLoanMatchTheHandCalculation() {
        List<Step> steps = DebtSchedule.steps(LOAN, LOAN_TERMS, day("2026-04-30"));

        // Feb: 1,000,000 x 6% / 12 = 5,000 -> owed 1,005,000, pay 20,000 -> 985,000
        assertThat(steps.get(0)).isEqualTo(new Step(day("2026-02-28"), 5_000, 20_000, 985_000));
        // Mar: 985,000 x 0.5% = 4,925 -> 969,925
        assertThat(steps.get(1)).isEqualTo(new Step(day("2026-03-31"), 4_925, 20_000, 969_925));
        // Apr: 969,925 x 0.5% = 4,849.625 -> half up 4,850 -> 954,775
        assertThat(steps.get(2)).isEqualTo(new Step(day("2026-04-30"), 4_850, 20_000, 954_775));
        assertThat(steps).hasSize(3);
    }

    @Test
    void theRoundingRuleIsHalfUpToTheCent() {
        assertThat(DebtSchedule.interest(969_925, 6_000)).isEqualTo(4_850); // 4,849.625
        assertThat(DebtSchedule.interest(100, 6_000)).isEqualTo(1); // exactly 0.5 goes up
        assertThat(DebtSchedule.interest(99, 6_000)).isZero(); // 0.495
        assertThat(DebtSchedule.interest(1_000_000, 0)).isZero();
        assertThat(DebtSchedule.interest(1_000_000, 2_565)).isEqualTo(2_138); // 2,137.5 exactly
    }

    @Test
    void theGeneralLoanEndsOnTheHandCalculatedMonthWithASmallerLastPaymentAndNothingOwed() {
        List<Step> steps = DebtSchedule.steps(LOAN, LOAN_TERMS, day("2100-12-31"));

        assertThat(steps).hasSize(58);
        Step last = steps.getLast();
        assertThat(last).isEqualTo(new Step(day("2030-11-30"), 68, 13_616, 0));
        assertThat(last.paymentCents()).isLessThan(20_000);
        assertThat(steps.stream().mapToLong(Step::interestCents).sum()).isEqualTo(153_616);

        Projection projection = DebtSchedule.project(LOAN, LOAN_TERMS, TODAY);
        assertThat(projection.outcome()).isEqualTo(Outcome.PAID_OFF);
        assertThat(projection.payoff()).isEqualTo(day("2030-11-30"));
        assertThat(projection.interestToPay()).isEqualTo(153_616); // every step is after today
    }

    @Test
    void interestStillToPayLeavesOutTheStepsUpToToday() {
        Projection projection = DebtSchedule.project(LOAN, LOAN_TERMS, day("2026-04-30"));

        // the Feb, Mar and Apr steps (5,000 + 4,925 + 4,850) are not after the day, so not "still to pay"
        assertThat(projection.interestToPay()).isEqualTo(153_616 - 5_000 - 4_925 - 4_850);
    }

    // ----- a fictional student loan: a rate change and a three-month pause

    private static final Balance STUDENT = new Balance(day("2025-12-31"), 600_000);
    private static final List<Terms> STUDENT_TERMS = List.of(
            terms("2025-01-01", 2_400, 10_000),
            terms("2027-01-01", 3_600, 10_000), // the yearly rate change
            terms("2027-04-01", 3_600, 0), // pause: April, May and June, the interest still counts
            terms("2027-07-01", 3_600, 10_000));
    private static final List<Terms> STUDENT_TERMS_PAUSE_FREE = List.of(
            terms("2025-01-01", 2_400, 10_000),
            terms("2027-01-01", 3_600, 10_000),
            terms("2027-04-01", 0, 0), // the terms say no interest during the pause
            terms("2027-07-01", 3_600, 10_000));
    private static final LocalDate STUDENT_TODAY = day("2027-07-15");

    @Test
    void theStudentLoanChangesRateOnTheFirstOfJanuaryAndAddsInterestInThePause() {
        List<Step> steps = DebtSchedule.steps(STUDENT, STUDENT_TERMS, day("2027-07-31"));

        assertThat(steps.get(0)).isEqualTo(new Step(day("2026-01-31"), 1_200, 10_000, 591_200)); // 600,000 x 0.2%
        assertThat(steps.get(11)).isEqualTo(new Step(day("2026-12-31"), 1_004, 10_000, 493_229));
        assertThat(steps.get(12)).isEqualTo(new Step(day("2027-01-31"), 1_480, 10_000, 484_709)); // 493,229 x 0.3%
        assertThat(steps.get(14)).isEqualTo(new Step(day("2027-03-31"), 1_428, 10_000, 467_591));
        // the pause: nothing paid, the interest is added to what is owed
        assertThat(steps.get(15)).isEqualTo(new Step(day("2027-04-30"), 1_403, 0, 468_994));
        assertThat(steps.get(16)).isEqualTo(new Step(day("2027-05-31"), 1_407, 0, 470_401));
        assertThat(steps.get(17)).isEqualTo(new Step(day("2027-06-30"), 1_411, 0, 471_812));
        // the old payment again
        assertThat(steps.get(18)).isEqualTo(new Step(day("2027-07-31"), 1_415, 10_000, 463_227));
    }

    @Test
    void theStudentLoanFiguresMatchTheHandCalculation() {
        List<Balance> balances = List.of(STUDENT);

        assertThat(DebtSchedule.interestInYear(balances, STUDENT_TERMS, 2026, STUDENT_TODAY))
                .hasValueSatisfying(y -> {
                    assertThat(y.cents()).isEqualTo(13_229);
                    assertThat(y.from()).isEqualTo(YearMonth.of(2026, 1));
                });
        assertThat(DebtSchedule.interestInYear(balances, STUDENT_TERMS, 2027, STUDENT_TODAY))
                .hasValueSatisfying(y -> assertThat(y.cents()).isEqualTo(8_583)); // January to June, the steps up to today

        Projection projection = DebtSchedule.project(STUDENT, STUDENT_TERMS, STUDENT_TODAY);
        assertThat(projection.outcome()).isEqualTo(Outcome.PAID_OFF);
        assertThat(projection.payoff()).isEqualTo(day("2031-09-30"));
        assertThat(projection.interestToPay()).isEqualTo(37_684);
    }

    @Test
    void withRateZeroDuringThePauseThoseThreeMonthsAddNoInterest() {
        List<Step> steps = DebtSchedule.steps(STUDENT, STUDENT_TERMS_PAUSE_FREE, day("2027-07-31"));

        for (int i = 15; i <= 17; i++) {
            assertThat(steps.get(i).interestCents()).as("pause month %d", i).isZero();
            assertThat(steps.get(i).paymentCents()).isZero();
            assertThat(steps.get(i).balanceCents()).isEqualTo(467_591);
        }
        assertThat(DebtSchedule.interestInYear(List.of(STUDENT), STUDENT_TERMS_PAUSE_FREE, 2027, STUDENT_TODAY))
                .hasValueSatisfying(y -> assertThat(y.cents()).isEqualTo(4_362)); // 1,480 + 1,454 + 1,428, nothing in April to June
        Projection projection = DebtSchedule.project(STUDENT, STUDENT_TERMS_PAUSE_FREE, STUDENT_TODAY);
        assertThat(projection.payoff()).isEqualTo(day("2031-09-30"));
        assertThat(projection.interestToPay()).isEqualTo(36_987);
    }

    // ----- the lender wins

    @Test
    void aBalanceEnteredBetweenStepsStartsTheCalculationAgain() {
        // the lender says 9,800.00 on 2026-03-31 (the calculation expected 9,699.25 from the balance of January)
        List<Balance> balances = List.of(LOAN, new Balance(day("2026-03-31"), 980_000));

        assertThat(DebtSchedule.difference(balances, LOAN_TERMS)).hasValueSatisfying(d -> {
            assertThat(d.tooLarge()).isFalse();
            assertThat(d.cents()).isEqualTo(980_000 - 969_925); // +100.75: the lender's figure is higher
        });

        // from the lender's balance the April step is 980,000 x 0.5% = 4,900, not the 4,850 of the old calculation
        assertThat(DebtSchedule.interestInYear(balances, LOAN_TERMS, 2026, day("2026-04-30")))
                .hasValueSatisfying(y -> assertThat(y.cents()).isEqualTo(5_000 + 4_925 + 4_900));
        Projection projection = DebtSchedule.project(balances.getLast(), LOAN_TERMS, day("2026-04-30"));
        assertThat(projection.outcome()).isEqualTo(Outcome.PAID_OFF);
    }

    @Test
    void aLowerBalanceFromTheLenderGivesANegativeDifferenceAndAnEqualOneIsZero() {
        assertThat(DebtSchedule.difference(List.of(LOAN, new Balance(day("2026-03-31"), 960_000)), LOAN_TERMS))
                .hasValueSatisfying(d -> assertThat(d.cents()).isEqualTo(960_000 - 969_925));
        assertThat(DebtSchedule.difference(List.of(LOAN, new Balance(day("2026-03-31"), 969_925)), LOAN_TERMS))
                .hasValueSatisfying(d -> assertThat(d.cents()).isZero());
    }

    @Test
    void noDifferenceIsShownWithOneBalanceOrWhenNoStepFallsBetweenTwo() {
        assertThat(DebtSchedule.difference(List.of(LOAN), LOAN_TERMS)).isEmpty();
        assertThat(DebtSchedule.difference(List.of(LOAN, new Balance(day("2026-02-10"), 1_000_000)), LOAN_TERMS)).isEmpty();
        assertThat(DebtSchedule.difference(List.of(LOAN, new Balance(day("2026-03-31"), 969_925)), List.of())).isEmpty();
    }

    // ----- the month-end rule

    @Test
    void termsDatedMidMonthApplyToThatMonthsStepAndABalanceOnAMonthEndIncludesItsStep() {
        // a balance on 2026-02-10 has not had the February step; terms from 15 March apply to the March step (31 March), not to February
        List<Terms> later = List.of(terms("2026-03-15", 6_000, 20_000));
        List<Step> steps = DebtSchedule.steps(new Balance(day("2026-02-10"), 1_000_000), later, day("2026-04-30"));
        assertThat(steps).extracting(Step::day).containsExactly(day("2026-03-31"), day("2026-04-30"));

        // a balance on 2026-02-28 includes the February step: the first step after it is March
        assertThat(DebtSchedule.steps(new Balance(day("2026-02-28"), 1_000_000), LOAN_TERMS, day("2026-04-30")))
                .extracting(Step::day).containsExactly(day("2026-03-31"), day("2026-04-30"));
        // a balance on 2026-02-27 has not
        assertThat(DebtSchedule.steps(new Balance(day("2026-02-27"), 1_000_000), LOAN_TERMS, day("2026-03-31")))
                .extracting(Step::day).containsExactly(day("2026-02-28"), day("2026-03-31"));
    }

    @Test
    void aYearWhoseFirstCountedStepIsAfterJanuaryNamesTheMonthItCountsFrom() {
        // terms from 15 March: the first step of the year is March
        List<Terms> later = List.of(terms("2026-03-15", 6_000, 20_000));
        List<Balance> balances = List.of(new Balance(day("2026-01-10"), 1_000_000));

        assertThat(DebtSchedule.interestInYear(balances, later, 2026, day("2026-05-31"))).hasValueSatisfying(y -> {
            assertThat(y.from()).isEqualTo(YearMonth.of(2026, 3));
            assertThat(y.cents()).isEqualTo(5_000 + 4_925 + 4_850); // March, April, May: January and February have no terms yet
        });
        // no step in a year before the balance: no figure, and no zero
        assertThat(DebtSchedule.interestInYear(balances, later, 2025, day("2026-05-31"))).isEmpty();
    }

    // ----- where no date or no figure is shown

    @Test
    void aBalanceOfZeroIsPaidOffAndNoTermsOrNoBalanceGiveNoProjection() {
        assertThat(DebtSchedule.project(new Balance(day("2026-01-31"), 0), LOAN_TERMS, TODAY).outcome()).isEqualTo(Outcome.ALREADY_PAID);
        assertThat(DebtSchedule.project(LOAN, List.of(), TODAY).outcome()).isEqualTo(Outcome.NO_TERMS);
        assertThat(DebtSchedule.steps(new Balance(day("2026-01-31"), 0), LOAN_TERMS, day("2026-12-31"))).isEmpty();
        assertThat(DebtSchedule.interestInYear(List.of(), LOAN_TERMS, 2026, TODAY)).isEmpty();
    }

    @Test
    void aPaymentThatDoesNotCoverTheInterestShowsNoDate() {
        // 10,000.00 at 6%: the interest is 50.00 a month; 40.00 and exactly 50.00 never bring it down
        assertThat(DebtSchedule.project(LOAN, List.of(terms("2026-01-01", 6_000, 4_000)), TODAY).outcome()).isEqualTo(Outcome.DOES_NOT_COVER);
        Projection equal = DebtSchedule.project(LOAN, List.of(terms("2026-01-01", 6_000, 5_000)), TODAY);
        assertThat(equal.outcome()).isEqualTo(Outcome.DOES_NOT_COVER);
        assertThat(equal.payoff()).isNull();
    }

    @Test
    void aPaymentThatDoesNotCoverTheInterestIsNotFinalWhileLaterTermsAreEntered() {
        List<Terms> raised = List.of(terms("2026-01-01", 6_000, 4_000), terms("2027-01-01", 6_000, 50_000));

        assertThat(DebtSchedule.project(LOAN, raised, TODAY).outcome()).isEqualTo(Outcome.PAID_OFF);
    }

    @Test
    void lastTermsThatArePausedWithNoEndShowNoDate() {
        Projection projection = DebtSchedule.project(LOAN, List.of(terms("2026-01-01", 6_000, 20_000), terms("2026-06-01", 6_000, 0)), TODAY);

        assertThat(projection.outcome()).isEqualTo(Outcome.PAUSED_NO_END);
        assertThat(projection.payoff()).isNull();
        assertThat(DebtSchedule.project(LOAN, List.of(terms("2026-01-01", 0, 0)), TODAY).outcome()).isEqualTo(Outcome.PAUSED_NO_END);
    }

    @Test
    void aPayoffLaterThanThirtyFiveYearsIsNotShownAsADate() {
        // 100,000.00 at 6% costs 500.00 a month in interest; 500.01 takes the balance down by one cent a month
        Projection projection = DebtSchedule.project(new Balance(day("2026-01-31"), 10_000_000), List.of(terms("2026-01-01", 6_000, 50_001)), TODAY);

        assertThat(projection.outcome()).isEqualTo(Outcome.TOO_LONG);
        assertThat(projection.payoff()).isNull();
    }

    @Test
    void anOverflowIsReportedAndNeverWrapped() {
        Balance huge = new Balance(day("2026-01-31"), Long.MAX_VALUE / 2);
        List<Terms> terms = List.of(terms("2026-01-01", 100_000, 1));

        assertThat(DebtSchedule.project(huge, terms, TODAY).outcome()).isEqualTo(Outcome.TOO_LARGE);
        assertThat(DebtSchedule.interestInYear(List.of(huge), terms, 2026, day("2026-12-31")))
                .hasValueSatisfying(y -> assertThat(y.tooLarge()).isTrue());
        assertThat(DebtSchedule.difference(List.of(huge, new Balance(day("2026-03-31"), 1)), terms))
                .hasValueSatisfying(d -> assertThat(d.tooLarge()).isTrue());
    }

    // ----- linked payments (issue #287): what was really paid between the lender's balances

    private static final LocalDate LINKED_TODAY = day("2026-05-04");

    private static DebtSchedule.Paid paid(String booked, long cents) {
        return new DebtSchedule.Paid(day(booked), cents);
    }

    /** 21,000 on 2026-03-02 and 19,000 on 2026-05-03 are linked; April has no link. */
    private static final List<DebtSchedule.Paid> LINKS = List.of(paid("2026-03-02", 21_000), paid("2026-05-03", 19_000));

    @Test
    void aMonthWithALinkTakesTheLinkedAmountAndAnyOtherMonthTheTermsAmount() {
        List<Step> steps = DebtSchedule.steps(LOAN, LOAN_TERMS, day("2026-04-30"), LINKS);

        // Feb: no link, the terms: 5,000 interest, 20,000 -> 985,000
        assertThat(steps.get(0)).isEqualTo(new Step(day("2026-02-28"), 5_000, 20_000, 985_000));
        // Mar: 4,925 interest, the linked 21,000 -> 968,925
        assertThat(steps.get(1)).isEqualTo(new Step(day("2026-03-31"), 4_925, 21_000, 968_925));
        // Apr: no link, the terms: 968,925 x 0.5% = 4,844.625 -> 4,845; 20,000 -> 953,770
        assertThat(steps.get(2)).isEqualTo(new Step(day("2026-04-30"), 4_845, 20_000, 953_770));
    }

    @Test
    void withoutLinksEverythingIsAsBefore() {
        assertThat(DebtSchedule.steps(LOAN, LOAN_TERMS, day("2026-04-30"), List.of())).isEqualTo(DebtSchedule.steps(LOAN, LOAN_TERMS, day("2026-04-30")));
        assertThat(DebtSchedule.interestInYear(List.of(LOAN), LOAN_TERMS, 2026, LINKED_TODAY, List.of()))
                .isEqualTo(DebtSchedule.interestInYear(List.of(LOAN), LOAN_TERMS, 2026, LINKED_TODAY));
        assertThat(DebtSchedule.balanceToday(List.of(LOAN), LOAN_TERMS, List.of(), LINKED_TODAY)).isEmpty();
        assertThat(DebtSchedule.assumedMonths(List.of(LOAN), LOAN_TERMS, List.of(), LINKED_TODAY)).isEmpty();
    }

    @Test
    void theInterestOfTheYearFollowsTheLinkedPayments() {
        // 50.00 + 49.25 + 48.45 = 147.70 (without links 147.75)
        assertThat(DebtSchedule.interestInYear(List.of(LOAN), LOAN_TERMS, 2026, LINKED_TODAY, LINKS))
                .hasValueSatisfying(y -> {
                    assertThat(y.cents()).isEqualTo(14_770);
                    assertThat(y.tooLarge()).isFalse();
                });
        assertThat(DebtSchedule.interestInYear(List.of(LOAN), LOAN_TERMS, 2026, LINKED_TODAY))
                .hasValueSatisfying(y -> assertThat(y.cents()).isEqualTo(14_775));
    }

    @Test
    void theBalanceForTodayTakesTheLinksAfterTheLastMonthEndOffWithoutTheMonthsInterest() {
        // 953,770 after April, minus the 190.00 booked 2026-05-03
        assertThat(DebtSchedule.balanceToday(List.of(LOAN), LOAN_TERMS, LINKS, LINKED_TODAY)).hasValueSatisfying(t -> {
            assertThat(t.tooLarge()).isFalse();
            assertThat(t.cents()).isEqualTo(934_770);
            assertThat(t.newestPaid()).isEqualTo(day("2026-05-03"));
        });
    }

    @Test
    void theBalanceForTodayIsEmptyWhenNoLinkIsBookedAfterTheNewestBalance() {
        assertThat(DebtSchedule.balanceToday(List.of(LOAN), LOAN_TERMS, List.of(paid("2026-01-31", 20_000)), LINKED_TODAY)).isEmpty();
        assertThat(DebtSchedule.balanceToday(List.of(LOAN), LOAN_TERMS, List.of(paid("2026-05-09", 20_000)), LINKED_TODAY)).isEmpty();
        assertThat(DebtSchedule.balanceToday(List.of(), LOAN_TERMS, LINKS, LINKED_TODAY)).isEmpty();
        assertThat(DebtSchedule.balanceToday(List.of(LOAN), List.of(), LINKS, LINKED_TODAY)).isEmpty();
    }

    @Test
    void theMonthsWithoutALinkFromTheFirstLinkOnAreAssumedFromTheTerms() {
        // Feb is before the first linked month (March): not named
        assertThat(DebtSchedule.assumedMonths(List.of(LOAN), LOAN_TERMS, LINKS, LINKED_TODAY)).containsExactly(YearMonth.of(2026, 4));
    }

    @Test
    void aLinkBeforeAMidMonthBalanceIsInItAndTheMonthTakesNothingMoreAndIsNotAssumed() {
        List<Balance> balances = List.of(LOAN, new Balance(day("2026-03-15"), 970_000));

        // the lender's 9,700.00 against the 9,850.00 expected after February
        assertThat(DebtSchedule.difference(balances, LOAN_TERMS, LINKS)).hasValueSatisfying(d -> assertThat(d.cents()).isEqualTo(-15_000));
        List<Step> steps = DebtSchedule.steps(balances.get(1), LOAN_TERMS, day("2026-04-30"), LINKS);
        // Mar: the 03-02 link is before the balance of 03-15: 4,850 interest, nothing taken -> 974,850
        assertThat(steps.get(0)).isEqualTo(new Step(day("2026-03-31"), 4_850, 0, 974_850));
        // Apr: 974,850 / 200 = 4,874.25 -> 4,874; the terms 20,000 -> 959,724
        assertThat(steps.get(1)).isEqualTo(new Step(day("2026-04-30"), 4_874, 20_000, 959_724));
        assertThat(DebtSchedule.assumedMonths(balances, LOAN_TERMS, LINKS, LINKED_TODAY)).containsExactly(YearMonth.of(2026, 4));
        assertThat(DebtSchedule.balanceToday(balances, LOAN_TERMS, LINKS, LINKED_TODAY)).hasValueSatisfying(t -> assertThat(t.cents()).isEqualTo(940_724));
        assertThat(DebtSchedule.interestInYear(balances, LOAN_TERMS, 2026, LINKED_TODAY, LINKS)).hasValueSatisfying(y -> assertThat(y.cents()).isEqualTo(14_724));
    }

    @Test
    void aLinkOnTheDayOfABalanceIsNotCountedAgain() {
        List<Step> steps = DebtSchedule.steps(new Balance(day("2026-02-10"), 1_000_000), LOAN_TERMS, day("2026-02-28"), List.of(paid("2026-02-10", 50_000)));

        // the link of the 10th is in the balance of the 10th; the month has a link, so the terms amount does not apply either
        assertThat(steps).hasSize(1);
        assertThat(steps.getFirst().paymentCents()).isZero();
    }

    @Test
    void twoLinksInOneMonthAreAdded() {
        List<Step> steps = DebtSchedule.steps(LOAN, LOAN_TERMS, day("2026-02-28"), List.of(paid("2026-02-03", 10_000), paid("2026-02-20", 15_000)));

        assertThat(steps.getFirst().paymentCents()).isEqualTo(25_000);
        assertThat(steps.getFirst().balanceCents()).isEqualTo(1_005_000 - 25_000);
    }

    @Test
    void aLinkLargerThanWhatIsOwedLeavesExactlyZero() {
        List<Step> steps = DebtSchedule.steps(new Balance(day("2026-01-31"), 10_000), LOAN_TERMS, day("2026-06-30"), List.of(paid("2026-02-03", 999_999)));

        assertThat(steps).hasSize(1);
        assertThat(steps.getFirst().balanceCents()).isZero();
        assertThat(steps.getFirst().paymentCents()).isEqualTo(10_050); // 100.00 + 0.50 interest
        assertThat(DebtSchedule.balanceToday(List.of(new Balance(day("2026-01-31"), 10_000)), LOAN_TERMS, List.of(paid("2026-06-03", 999_999)),
                day("2026-06-10"))).hasValueSatisfying(t -> assertThat(t.cents()).isZero());
    }

    @Test
    void anUnlinkedPauseMonthAfterTheFirstLinkIsNamedAndTakesNothing() {
        List<Terms> paused = List.of(terms("2026-01-01", 6_000, 20_000), terms("2026-04-01", 6_000, 0));

        assertThat(DebtSchedule.assumedMonths(List.of(LOAN), paused, LINKS, LINKED_TODAY)).containsExactly(YearMonth.of(2026, 4));
        assertThat(DebtSchedule.steps(LOAN, paused, day("2026-04-30"), LINKS).get(2).paymentCents()).isZero();
    }

    @Test
    void anOverflowOfTheLinkedFiguresIsReportedAndNeverWrapped() {
        Balance huge = new Balance(day("2026-01-31"), Long.MAX_VALUE / 2);
        List<Terms> terms = List.of(terms("2026-01-01", 100_000, 1));
        List<DebtSchedule.Paid> links = List.of(paid("2026-02-02", 1), paid("2026-07-02", 1));

        assertThat(DebtSchedule.balanceToday(List.of(huge), terms, links, day("2026-07-10"))).hasValueSatisfying(t -> assertThat(t.tooLarge()).isTrue());
    }
}
