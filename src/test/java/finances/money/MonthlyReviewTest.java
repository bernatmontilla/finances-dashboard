package finances.money;

import static org.assertj.core.api.Assertions.assertThat;

import finances.money.MonthlyReview.AccountFacts;
import finances.money.MonthlyReview.CategoryFacts;
import finances.money.MonthlyReview.Facts;
import finances.money.MonthlyReview.Result;
import finances.money.MonthlyReview.Why;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

/** The calculations of the monthly review without a clock, a database or the web layer (issue #120). Fictional data only. */
class MonthlyReviewTest {

    private static final YearMonth MONTH = YearMonth.of(2026, 11);
    private static final ZoneId ZONE = ZoneId.of("Europe/Amsterdam");
    private static final Instant AFTER_MONTH = Instant.parse("2026-12-02T08:00:00Z");

    private static CategoryFacts category(long id, String name, Map<YearMonth, Long> spent) {
        return new CategoryFacts(id, name, false, spent);
    }

    private static CategoryFacts none() {
        return new CategoryFacts(null, "No category", false, Map.of());
    }

    /** The same spending in each of the given months back from {@link #MONTH}, plus this month's. */
    private static Map<YearMonth, Long> spent(long thisMonth, long... before) {
        Map<YearMonth, Long> spent = new HashMap<>();
        spent.put(MONTH, thisMonth);
        for (int i = 0; i < before.length; i++) {
            spent.put(MONTH.minusMonths(i + 1), before[i]);
        }
        return spent;
    }

    private static AccountFacts current() {
        return new AccountFacts(1, "Everyday", Optional.empty(), Optional.of(AFTER_MONTH), Optional.of(LocalDate.of(2025, 1, 3)));
    }

    private static Facts facts(Optional<YearMonth> historyStart, long income, List<CategoryFacts> categories) {
        return new Facts(MONTH, historyStart, categories, none(), income, List.of(current()), ZONE);
    }

    private static Result review(YearMonth start, long income, CategoryFacts... categories) {
        return MonthlyReview.review(facts(Optional.of(start), income, List.of(categories)));
    }

    // ----- averages

    @Test
    void withFourteenMonthsOfHistoryTheAverageIsOverTwelve() {
        assertThat(MonthlyReview.averageMonths(MONTH, Optional.of(MONTH.minusMonths(14)))).isEqualTo(12);
        assertThat(MonthlyReview.averageMonths(MONTH, Optional.of(MONTH.minusMonths(12)))).isEqualTo(12);
        assertThat(MonthlyReview.averageMonths(MONTH, Optional.of(MONTH.minusMonths(13)))).isEqualTo(12);
    }

    @Test
    void historyStartingFiveMonthsBackGivesAnAverageOverFive() {
        Result result = review(MONTH.minusMonths(5), 0, category(1, "Groceries", spent(300_00, 100_00, 100_00, 100_00, 100_00, 100_00)));

        assertThat(result.averageMonths()).isEqualTo(5);
        assertThat(result.lines().getFirst().averageCents()).hasValue(100_00);
        assertThat(result.lines().getFirst().differenceCents()).hasValue(200_00);
    }

    @Test
    void aMonthWithoutSpendingInTheCategoryCountsAsZeroInTheAverage() {
        Result result = review(MONTH.minusMonths(4), 0, category(1, "Groceries", spent(0, 100_00, 100_00)));

        assertThat(result.averageMonths()).isEqualTo(4);
        assertThat(result.lines().getFirst().averageCents()).hasValue(50_00);
        assertThat(result.lines().getFirst().differenceCents()).hasValue(-50_00);
    }

    @Test
    void historyStartingInTheMonthOrLaterOrMissingGivesNoAverageAndNoBiggestChanges() {
        CategoryFacts eatingOut = category(1, "Eating out", spent(120_00));
        for (Optional<YearMonth> start : List.of(Optional.of(MONTH), Optional.of(MONTH.plusMonths(2)), Optional.<YearMonth>empty())) {
            Result result = MonthlyReview.review(facts(start, 0, List.of(eatingOut)));

            assertThat(result.averageMonths()).isZero();
            assertThat(result.hasAverage()).isFalse();
            assertThat(result.lines().getFirst().averageCents()).isEmpty();
            assertThat(result.lines().getFirst().differenceCents()).isEmpty();
            assertThat(result.changes()).isEmpty();
            assertThat(result.lines().getFirst().spentCents()).as("the spending is still shown").isEqualTo(120_00);
        }
    }

    @Test
    void theAverageRoundsHalfAwayFromZero() {
        assertThat(MonthlyReview.average(100_02, 3)).as("100.00 + 0.01 + 0.01 over 3 months").isEqualTo(33_34);
        assertThat(MonthlyReview.average(-5, 2)).as("-0.05 over 2 months").isEqualTo(-3);
        assertThat(MonthlyReview.average(5, 2)).isEqualTo(3);
        assertThat(MonthlyReview.average(4, 3)).as("below a half").isEqualTo(1);
        assertThat(MonthlyReview.average(-4, 3)).isEqualTo(-1);
        assertThat(MonthlyReview.average(1, 3)).isZero();
        assertThat(MonthlyReview.average(-1, 3)).isZero();
        assertThat(MonthlyReview.average(0, 12)).isZero();
    }

    @Test
    void theAverageOfSeveralMonthsIsRoundedOnTheSumNotOnEachMonth() {
        Result result = review(MONTH.minusMonths(3), 0, category(1, "Groceries", spent(0, 100_00, 1, 1)));

        assertThat(result.lines().getFirst().averageCents()).hasValue(33_34);
    }

    // ----- the lines

    @Test
    void linesAreTheCategoriesWithSpendingOrAnAverageLargestFirstThenByName() {
        Result result = review(MONTH.minusMonths(2), 0,
                category(1, "Shopping", spent(50_00, 0, 0)),
                category(2, "Groceries", spent(50_00, 0, 0)),
                category(3, "Rent", spent(900_00, 900_00, 900_00)),
                category(4, "Hobby", spent(0, 30_00, 30_00)),
                category(5, "Unused", spent(0, 0, 0)),
                category(6, "Refunded", spent(-12_34, 0, 0)));

        assertThat(result.lines()).extracting(MonthlyReview.Line::name).containsExactly("Rent", "Groceries", "Shopping", "Hobby", "Refunded");
        assertThat(result.lines().getLast().spentCents()).as("a refund shows below zero").isEqualTo(-12_34);
    }

    @Test
    void theTotalIsTheSumOfAllTheLinesIncludingNoCategory() {
        CategoryFacts noCategory = new CategoryFacts(null, "No category", false, Map.of(MONTH, 70_01L));
        Result result = MonthlyReview.review(new Facts(MONTH, Optional.of(MONTH.minusMonths(2)),
                List.of(category(1, "Groceries", spent(100_00)), category(2, "Refunded", spent(-12_34))), noCategory, 0,
                List.of(current()), ZONE));

        assertThat(result.noCategory().spentCents()).isEqualTo(70_01);
        assertThat(result.totalSpentCents()).isEqualTo(100_00 - 12_34 + 70_01);
    }

    // ----- biggest changes

    @Test
    void biggestChangesAreAtMostFiveByAbsoluteDifferenceThenByName() {
        Result result = review(MONTH.minusMonths(1), 0,
                category(1, "Zeta", spent(100_00, 0)),
                category(2, "Alpha", spent(100_00, 0)),
                category(3, "Beta", spent(0, 90_00)),
                category(4, "Gamma", spent(10_00, 0)),
                category(5, "Delta", spent(20_00, 0)),
                category(6, "Epsilon", spent(30_00, 0)),
                category(7, "Eta", spent(1, 0)));

        assertThat(result.changes()).extracting(MonthlyReview.Change::name).containsExactly("Alpha", "Zeta", "Beta", "Epsilon", "Delta");
        assertThat(result.changes().get(2).above()).isFalse();
        assertThat(result.changes().get(0).above()).isTrue();
        assertThat(result.changes().get(2).differenceCents()).isEqualTo(-90_00);
    }

    @Test
    void aDifferenceOfZeroIsLeftOutAndNoCategoryIsNeverListed() {
        CategoryFacts noCategory = new CategoryFacts(null, "No category", false, Map.of(MONTH, 500_00L));
        Result result = MonthlyReview.review(new Facts(MONTH, Optional.of(MONTH.minusMonths(1)),
                List.of(category(1, "Rent", spent(900_00, 900_00)), category(2, "Eating out", spent(120_00, 0))), noCategory, 0,
                List.of(current()), ZONE));

        assertThat(result.changes()).extracting(MonthlyReview.Change::name).containsExactly("Eating out");
        assertThat(result.noCategory().differenceCents()).hasValue(500_00);
    }

    // ----- savings rate

    @Test
    void incomeOfAThousandAndSpendingOfSevenFiftyIsTwoFiftyAndTwentyFivePercent() {
        Result result = review(MONTH.minusMonths(1), 1000_00, category(1, "Rent", spent(750_00, 750_00)));

        assertThat(result.savingsCents()).isEqualTo(250_00);
        assertThat(result.savingsPercent()).isEqualTo(OptionalLong.of(25));
        assertThat(result.hasIncome()).isTrue();
    }

    @Test
    void spendingAboveIncomeIsANegativeSavingsShownAsItIsAndTheShareTruncatesTowardZero() {
        Result result = review(MONTH.minusMonths(1), 1000_00, category(1, "Rent", spent(1234_56, 0)));

        assertThat(result.savingsCents()).isEqualTo(-234_56);
        assertThat(result.savingsPercent()).isEqualTo(OptionalLong.of(-23));
    }

    @Test
    void noIncomeGivesTheAmountWithoutAPercentage() {
        Result result = review(MONTH.minusMonths(1), 0, category(1, "Rent", spent(100_00, 0)));

        assertThat(result.savingsCents()).isEqualTo(-100_00);
        assertThat(result.savingsPercent()).isEmpty();
        assertThat(result.hasIncome()).isFalse();
    }

    // ----- completeness

    private static Result withAccounts(AccountFacts... accounts) {
        return MonthlyReview.review(new Facts(MONTH, Optional.of(MONTH.minusMonths(3)), List.of(), none(), 0, List.of(accounts), ZONE));
    }

    @Test
    void accountsThatAreCurrentAndCoverTheMonthLeaveNoBlock() {
        assertThat(withAccounts(current()).incomplete()).isFalse();
        assertThat(withAccounts().incomplete()).as("no account with transactions: nothing to be incomplete").isFalse();
    }

    @Test
    void aStaleAccountMarksTheMonthIncompleteWithItsReason() {
        Freshness.Stale stale = new Freshness.Stale(Freshness.Reason.SYNC_OLD, Duration.ofHours(60), null);
        Result result = withAccounts(new AccountFacts(1, "Everyday", Optional.of(stale), Optional.of(AFTER_MONTH), Optional.of(LocalDate.of(2025, 1, 3))));

        assertThat(result.incomplete()).isTrue();
        assertThat(result.gaps()).singleElement().satisfies(gap -> {
            assertThat(gap.why()).isEqualTo(Why.STALE);
            assertThat(gap.accountName()).isEqualTo("Everyday");
            assertThat(gap.stale()).hasValue(stale);
        });
    }

    @Test
    void anAccountLastDeliveredOnTheTwentiethOfTheMonthMarksItIncomplete() {
        Instant twentieth = Instant.parse("2026-11-20T10:00:00Z");
        Result result = withAccounts(new AccountFacts(1, "Everyday", Optional.empty(), Optional.of(twentieth), Optional.of(LocalDate.of(2025, 1, 3))));

        assertThat(result.gaps()).singleElement().satisfies(gap -> {
            assertThat(gap.why()).isEqualTo(Why.DELIVERED_BEFORE_END);
            assertThat(gap.delivered()).hasValue(twentieth);
        });
    }

    @Test
    void aDeliveryOnTheLastDayOfTheMonthIsNotEnoughButOneAfterItsEndIsInTheZoneOfTheApplication() {
        // 30 November 23:30 UTC is already 1 December 00:30 in Amsterdam: the whole month has been delivered.
        Instant justAfter = Instant.parse("2026-11-30T23:30:00Z");
        Instant justBefore = Instant.parse("2026-11-30T22:30:00Z");

        assertThat(withAccounts(new AccountFacts(1, "Everyday", Optional.empty(), Optional.of(justAfter), Optional.empty())).incomplete())
                .isFalse();
        assertThat(withAccounts(new AccountFacts(1, "Everyday", Optional.empty(), Optional.of(justBefore), Optional.empty())).incomplete())
                .isTrue();
    }

    @Test
    void anAccountThatWasNeverDeliveredMarksTheMonthIncomplete() {
        Result result = withAccounts(new AccountFacts(1, "Everyday", Optional.empty(), Optional.empty(), Optional.empty()));

        assertThat(result.gaps()).singleElement().extracting(MonthlyReview.Gap::why).isEqualTo(Why.DELIVERED_BEFORE_END);
    }

    @Test
    void anAccountWhoseFirstBookedRowIsAfterTheFirstOfTheMonthMarksItIncomplete() {
        Result result = withAccounts(
                new AccountFacts(1, "Everyday", Optional.empty(), Optional.of(AFTER_MONTH), Optional.of(LocalDate.of(2026, 11, 2))),
                new AccountFacts(2, "Sample", Optional.empty(), Optional.of(AFTER_MONTH), Optional.of(LocalDate.of(2026, 11, 1))));

        assertThat(result.gaps()).singleElement().satisfies(gap -> {
            assertThat(gap.why()).isEqualTo(Why.STARTS_LATE);
            assertThat(gap.accountId()).isEqualTo(1);
            assertThat(gap.firstBooked()).hasValue(LocalDate.of(2026, 11, 2));
        });
    }

    @Test
    void anAccountCanGiveSeveralReasonsAndEachIsNamed() {
        Freshness.Stale stale = new Freshness.Stale(Freshness.Reason.CONSENT_EXPIRED, Duration.ZERO, null);
        Result result = withAccounts(new AccountFacts(1, "Everyday", Optional.of(stale), Optional.of(Instant.parse("2026-11-05T10:00:00Z")),
                Optional.of(LocalDate.of(2026, 11, 9))));

        assertThat(result.gaps()).extracting(MonthlyReview.Gap::why).containsExactly(Why.STALE, Why.DELIVERED_BEFORE_END, Why.STARTS_LATE);
    }

    // ----- the range form used by the yearly review (#121)

    @Test
    void theRangeFormChecksTheEndOfTheLastMonthAndTheStartOfTheFirst() {
        YearMonth from = YearMonth.of(2026, 3);
        YearMonth to = YearMonth.of(2026, 11);
        AccountFacts delivered = new AccountFacts(1, "Everyday", Optional.empty(), Optional.of(Instant.parse("2026-11-20T08:00:00Z")),
                Optional.of(LocalDate.of(2026, 3, 1)));
        AccountFacts late = new AccountFacts(2, "Savings", Optional.empty(), Optional.of(AFTER_MONTH), Optional.of(LocalDate.of(2026, 5, 4)));
        AccountFacts ok = new AccountFacts(3, "Business", Optional.empty(), Optional.of(AFTER_MONTH), Optional.of(LocalDate.of(2026, 3, 1)));

        List<MonthlyReview.Gap> gaps = MonthlyReview.gaps(from, to, List.of(delivered, late, ok), ZONE);

        assertThat(gaps).extracting(MonthlyReview.Gap::accountName, MonthlyReview.Gap::why)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("Everyday", Why.DELIVERED_BEFORE_END),
                        org.assertj.core.groups.Tuple.tuple("Savings", Why.STARTS_LATE));
    }

    @Test
    void theRangeFormOfOneMonthIsTheMonthsOwnCheck() {
        AccountFacts late = new AccountFacts(2, "Savings", Optional.empty(), Optional.empty(), Optional.of(LocalDate.of(2026, 11, 4)));

        assertThat(MonthlyReview.gaps(MONTH, MONTH, List.of(late), ZONE))
                .isEqualTo(MonthlyReview.review(new Facts(MONTH, Optional.empty(), List.of(), none(), 0, List.of(late), ZONE)).gaps());
    }

    // ----- this month so far, and the counterparties behind a change (docs/decisions/spending-this-month.md)

    @Test
    void theRunningMonthIsComparedUpToTodayAndAWholeMonthWithWholeMonths() {
        assertThat(MonthlyReview.comparedThrough(MONTH, LocalDate.of(2026, 11, 1))).isEqualTo(1);
        assertThat(MonthlyReview.comparedThrough(MONTH, LocalDate.of(2026, 11, 29))).isEqualTo(29);
        assertThat(MonthlyReview.comparedThrough(MONTH, LocalDate.of(2026, 11, 30))).as("the last day: also the 31st of October counts")
                .isEqualTo(MonthlyReview.WHOLE_MONTH);
        assertThat(MonthlyReview.comparedThrough(MONTH, LocalDate.of(2026, 12, 5))).isEqualTo(MonthlyReview.WHOLE_MONTH);
        assertThat(MonthlyReview.comparedThrough(YearMonth.of(2027, 2), LocalDate.of(2027, 2, 28))).isEqualTo(MonthlyReview.WHOLE_MONTH);
        assertThat(MonthlyReview.comparedThrough(YearMonth.of(2028, 2), LocalDate.of(2028, 2, 28))).as("a leap year has a day left").isEqualTo(28);
    }

    @Test
    void theUsualTotalIsTheAverageOfTheTotalsNotTheSumOfRoundedLines() {
        // Two months of 1 cent in one of them: each line rounds up to 1 cent, the total of both is 2 cents over 2 months, 1 cent.
        MonthlyReview.Spending spending = MonthlyReview.spending(MONTH, Optional.of(MONTH.minusMonths(2)),
                List.of(category(1, "Groceries", spent(500, 1, 0)), category(2, "Shopping", spent(300, 0, 1))), none());

        assertThat(spending.totalCents()).isEqualTo(800);
        assertThat(spending.totalAverageCents()).hasValue(1);
        assertThat(spending.totalDifferenceCents()).hasValue(799);
        assertThat(spending.lines()).extracting(MonthlyReview.Line::name).containsExactly("Groceries", "Shopping");
    }

    @Test
    void theFirstMonthHasNoUsual() {
        MonthlyReview.Spending spending = MonthlyReview.spending(MONTH, Optional.of(MONTH), List.of(category(1, "Groceries", spent(500))), none());

        assertThat(spending.hasAverage()).isFalse();
        assertThat(spending.totalAverageCents()).isEmpty();
        assertThat(spending.totalDifferenceCents()).isEmpty();
    }

    @Test
    void theLargestCategoriesAreShownAndTheOthersAddUpToOneLine() {
        MonthlyReview.Spending spending = MonthlyReview.spending(MONTH, Optional.of(MONTH.minusMonths(1)),
                List.of(category(1, "Groceries", spent(500)), category(2, "Shopping", spent(400)), category(3, "Eating out", spent(300)),
                        category(4, "Housing", spent(-100)), category(5, "Transport", spent(0, 900))), none());

        MonthlyReview.Largest largest = MonthlyReview.largest(spending, 2);

        assertThat(largest.lines()).extracting(MonthlyReview.Line::name).containsExactly("Groceries", "Shopping");
        assertThat(largest.otherCount()).as("a refund counts, a category without spending does not").isEqualTo(2);
        assertThat(largest.otherCents()).isEqualTo(200);
        assertThat(largest.lines().stream().mapToLong(MonthlyReview.Line::spentCents).sum() + largest.otherCents()).isEqualTo(spending.totalCents());
        assertThat(MonthlyReview.largest(spending, 3).otherCount()).as("the only other one is a refund, so it stays apart").isEqualTo(1);
    }

    @Test
    void aCategoryThatMustBeListedIsListedWhateverItsSizeAndLeavesTheOthers() {
        MonthlyReview.Spending spending = MonthlyReview.spending(MONTH, Optional.of(MONTH), List.of(category(1, "Groceries", spent(500)), category(2, "Shopping", spent(400)),
                category(3, "Eating out", spent(300)), category(4, "Transport", spent(200))), none());

        MonthlyReview.Largest largest = MonthlyReview.largest(spending, 1, java.util.Set.of(3L));

        assertThat(largest.lines()).extracting(MonthlyReview.Line::name).containsExactly("Groceries", "Eating out");
        assertThat(largest.otherCount()).isEqualTo(2);
        assertThat(largest.otherCents()).isEqualTo(600);
    }

    @Test
    void aSingleOtherCategoryIsNamed() {
        MonthlyReview.Spending spending = MonthlyReview.spending(MONTH, Optional.of(MONTH),
                List.of(category(1, "Groceries", spent(500)), category(2, "Shopping", spent(400)), category(3, "Eating out", spent(300))), none());

        assertThat(MonthlyReview.largest(spending, 2).lines()).hasSize(3);
        assertThat(MonthlyReview.largest(spending, 2).otherCount()).isZero();
        assertThat(MonthlyReview.largest(spending, 1).otherCount()).isEqualTo(2);
    }

    @Test
    void theCounterpartiesBehindAChangeMovedTheSameWayAndAreLargeEnoughToExplainIt() {
        List<MonthlyReview.PayeeLine> payees = MonthlyReview.payees(List.of(new MonthlyReview.PayeeFacts("Corner Grocery", spent(9000, 1000)),
                new MonthlyReview.PayeeFacts("Example Gym", spent(0, 5000)), new MonthlyReview.PayeeFacts("Alex Sample", spent(500)),
                new MonthlyReview.PayeeFacts("", spent(499)), new MonthlyReview.PayeeFacts("Example Telecom", spent(700, 700))), MONTH, 1);

        assertThat(payees).extracting(MonthlyReview.PayeeLine::name).containsExactly("Corner Grocery", "Example Telecom", "Alex Sample", "", "Example Gym");
        assertThat(MonthlyReview.behind(5000, payees)).extracting(MonthlyReview.PayeeLine::name).as("a tenth counts, just under does not")
                .containsExactly("Corner Grocery", "Alex Sample");
        assertThat(MonthlyReview.behind(-5000, payees)).as("the one that was not paid this month").extracting(MonthlyReview.PayeeLine::name)
                .containsExactly("Example Gym");
        assertThat(MonthlyReview.behind(0, payees)).isEmpty();
    }

    @Test
    void atMostThreeCounterpartiesAreNamed() {
        List<MonthlyReview.PayeeFacts> facts = List.of("a", "b", "c", "d").stream().map(name -> new MonthlyReview.PayeeFacts(name, spent(1000))).toList();

        assertThat(MonthlyReview.behind(4000, MonthlyReview.payees(facts, MONTH, 1))).extracting(MonthlyReview.PayeeLine::name)
                .containsExactly("a", "b", "c");
    }

    @Test
    void aRunningMonthIsIncompleteOnlyForADeliveryMoreThanTwoDaysAgo() {
        AccountFacts early = new AccountFacts(1, "Everyday", Optional.empty(), Optional.of(Instant.parse("2026-11-12T08:00:00Z")),
                Optional.of(LocalDate.of(2025, 1, 3)));
        Facts facts = new Facts(MONTH, Optional.of(MONTH.minusMonths(1)), List.of(), none(), 0, List.of(early), ZONE);

        assertThat(MonthlyReview.review(facts, Optional.of(LocalDate.of(2026, 11, 14))).gaps()).isEmpty();
        assertThat(MonthlyReview.review(facts, Optional.of(LocalDate.of(2026, 11, 15))).gaps()).as("three days are missing, and nothing else says so")
                .extracting(MonthlyReview.Gap::why).containsExactly(MonthlyReview.Why.DELIVERED_BEFORE_END);
        assertThat(MonthlyReview.review(facts).gaps()).hasSize(1);
        AccountFacts never = new AccountFacts(2, "Savings", Optional.empty(), Optional.empty(), Optional.of(LocalDate.of(2025, 1, 3)));
        assertThat(MonthlyReview.gaps(MONTH, List.of(never), ZONE, Optional.of(LocalDate.of(2026, 11, 14)))).hasSize(1);
    }

    // ----- how often, and month by month (docs/decisions/everyday-spending.md)

    @Test
    void howOftenIsAnAverageInTenthsAndSaysNothingWithoutEarlierPayments() {
        YearMonth month = YearMonth.of(2026, 12);
        Map<YearMonth, MonthlyReview.Paid> paid = Map.of(month, new MonthlyReview.Paid(3, 1_000), month.minusMonths(1), new MonthlyReview.Paid(1, 400),
                month.minusMonths(3), new MonthlyReview.Paid(1, 201), month.minusMonths(4), new MonthlyReview.Paid(9, 9_999));

        assertThat(MonthlyReview.often(paid, month, 3)).as("333.33 cents each; 2 times in 3 months is 0.7; the fourth month back is not asked for")
                .isEqualTo(new MonthlyReview.Often(3, OptionalLong.of(333), OptionalLong.of(7), OptionalLong.of(301)));
        assertThat(MonthlyReview.often(Map.of(), month, 3)).isEqualTo(new MonthlyReview.Often(0, OptionalLong.empty(), OptionalLong.empty(), OptionalLong.empty()));
        assertThat(MonthlyReview.often(paid, month, 0).usualTimesTenths()).isEmpty();
    }

    @Test
    void theMonthsRunFromTwelveBeforeAndAreEmptyBeforeTheHistory() {
        YearMonth month = YearMonth.of(2026, 12);

        MonthlyReview.Months months = MonthlyReview.months(month, Optional.of(YearMonth.of(2026, 10)), Map.of(YearMonth.of(2026, 10), 300L, month, 50L));

        assertThat(months.months()).hasSize(13).first().isEqualTo(new MonthlyReview.MonthSpent(YearMonth.of(2025, 12), OptionalLong.empty()));
        assertThat(months.months().subList(10, 13)).extracting(MonthlyReview.MonthSpent::spentCents)
                .containsExactly(OptionalLong.of(300), OptionalLong.of(0), OptionalLong.of(50));
        assertThat(months.usualCents()).as("the month itself is not in its own usual").hasValue(150);
        assertThat(MonthlyReview.months(month, Optional.empty(), Map.of()).usualCents()).isEmpty();
    }
}
