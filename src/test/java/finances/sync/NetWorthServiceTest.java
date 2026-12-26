package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.Account;
import finances.accounts.DebtKind;
import finances.accounts.DebtService;
import finances.accounts.InvestmentFlow;
import finances.accounts.InvestmentService;
import finances.accounts.Kind;
import finances.accounts.ReservationService;
import finances.accounts.Scope;
import finances.money.BalanceSeries;
import finances.money.DebtSchedule;
import finances.money.DebtTotal;
import finances.money.Freshness;
import finances.money.InvestmentTotal;
import finances.money.Money;
import finances.money.NetWorth;
import finances.outbound.AfterTaxClient;
import finances.outbound.AfterTaxToken;
import finances.settings.BusinessInNetWorth;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Which facts feed net worth (issue #265), on a real, migrated SQLite file and the clock moved to a fixed day (10 March 2027); the
 * rules are {@code NetWorthTest}. Fictional data only.
 */
class NetWorthServiceTest {

    @TempDir
    Path folder;

    BankHarness h;
    NetWorthService netWorth;
    InvestmentService investments;
    DebtService debts;
    ReservationService reservations;
    BusinessInNetWorth choice;
    AfterTaxService afterTax;
    BusinessAvailableHistory history;

    @BeforeEach
    void open() throws Exception {
        h = new BankHarness(folder.resolve("data"), false);
        h.clock.set(Instant.parse("2027-03-10T12:00:00Z"));
        investments = new InvestmentService(h.jdbc, h.clock, h.accounts);
        debts = new DebtService(h.jdbc, h.clock, h.accounts);
        reservations = new ReservationService(h.jdbc, h.clock, h.accounts, h.transactions);
        choice = new BusinessInNetWorth(h.jdbc);
        netWorth = netWorthWith("");
    }

    /** The service with this address of the after-tax source; empty is no source. */
    private NetWorthService netWorthWith(String url) {
        FreshnessService freshness = new FreshnessService(h.accounts, h.status, h.sessions, h.privateExpenses, Freshness.Limits.defaults(), h.clock);
        afterTax = h.own(new AfterTaxService(new AfterTaxClient(new AfterTaxToken(h.dataFolder), url, Duration.ofSeconds(5)), new AfterTaxStore(h.jdbc),
                Freshness.Limits.defaults(), h.clock, h.manager));
        HeadlineService headlines = new HeadlineService(h.accounts, freshness, afterTax, reservations);
        history = new BusinessAvailableHistory(h.jdbc, headlines, h.accounts, h.clock);
        return new NetWorthService(h.accounts, freshness, investments, debts, headlines, history, afterTax, choice);
    }

    @AfterEach
    void close() throws Exception {
        h.close();
    }

    private Account account(String name, Scope scope, Kind kind, String iban) {
        return h.accounts.addManual(name, scope, kind, iban);
    }

    private void balance(Account account, String amount, String day) {
        h.accounts.addBalance(account.id(), Money.parse(amount), LocalDate.parse(day));
    }

    @Test
    void theLightTodayGivesTheSameFiguresAsTheWealthPage() {
        balance(account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001"), "1234.56", "2027-03-10");
        balance(account("Sample Savings Bank savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002"), "100.00", "2027-01-20");
        balance(account("Example loan", Scope.PRIVATE, Kind.DEBT, "NL67XMPL0000000004"), "100.00", "2027-03-10");

        NetWorthService.Glance glance = netWorth.today();
        NetWorthService.Wealth wealth = netWorth.wealth();

        assertThat(glance.today()).isEqualTo(wealth.today());
        assertThat(glance.figures()).isEqualTo(wealth.figures());
        assertThat(glance.figures().total().cents()).isEqualTo(123_456);
        assertThat(glance.lines()).isEqualTo(wealth.lines());
        assertThat(glance.oldest()).isEqualTo(wealth.oldest()).contains(LocalDate.parse("2027-01-20"));
        assertThat(glance.anyStale()).isEqualTo(wealth.anyStale());
    }

    @Test
    void everyActiveAccountOfBothScopesCountsAndDebtIsSubtracted() {
        balance(account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001"), "1234.56", "2027-03-10");
        balance(account("Sample Savings Bank savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002"), "100.00", "2027-03-10");
        balance(account("Example Bank business", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003"), "12.34", "2027-03-10");
        balance(account("Example loan", Scope.PRIVATE, Kind.DEBT, "NL67XMPL0000000004"), "100.00", "2027-03-10");

        NetWorthService.Wealth wealth = netWorth.wealth();

        assertThat(wealth.lines()).hasSize(4);
        assertThat(wealth.figures().total().cents()).isEqualTo(124_690);
        assertThat(wealth.figures().scopes()).extracting(p -> p.key() + ":" + p.figure().cents()).containsExactly("private:123456", "business:1234");
        assertThat(wealth.anyStale()).isFalse();
        assertThat(wealth.oldest()).contains(LocalDate.parse("2027-03-10"));
    }

    @Test
    void anArchivedAccountDoesNotCountToday() {
        Account everyday = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        balance(everyday, "100.00", "2027-03-10");
        Account old = account("Old savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        balance(old, "900.00", "2027-03-10");
        h.accounts.archive(old.id());

        NetWorthService.Wealth wealth = netWorth.wealth();

        assertThat(wealth.lines()).extracting(line -> line.account().name()).containsExactly("Example Bank current");
        assertThat(wealth.figures().total().cents()).isEqualTo(10_000);
    }

    @Test
    void anAccountWithoutABalanceMeansNoTotalAndIsNamed() {
        balance(account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001"), "100.00", "2027-03-10");
        account("Sample Savings Bank savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");

        NetWorthService.Wealth wealth = netWorth.wealth();

        assertThat(wealth.figures().total().known()).isFalse();
        assertThat(wealth.figures().unknown()).containsExactly("Sample Savings Bank savings");
        assertThat(wealth.history().segments()).isEmpty();
    }

    @Test
    void aStaleAccountKeepsItsFigureWithItsReasonAndTheChartEndsBeforeToday() {
        Account everyday = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        for (String day : new String[] {"2027-01-10", "2027-01-24", "2027-02-07", "2027-02-21", "2027-03-07", "2027-03-10"}) {
            balance(everyday, "100.00", day);
        }
        Account savings = account("Sample Savings Bank savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        balance(savings, "500.00", "2027-01-01");
        balance(savings, "510.00", "2027-01-20");

        NetWorthService.Wealth wealth = netWorth.wealth();

        assertThat(wealth.figures().total().cents()).as("the newest balances, stale or not").isEqualTo(61_000);
        assertThat(wealth.anyStale()).isTrue();
        assertThat(wealth.lines().stream().filter(l -> l.stale().isPresent()).map(l -> l.account().name())).containsExactly("Sample Savings Bank savings");
        assertThat(wealth.oldest()).contains(LocalDate.parse("2027-01-20"));
        LocalDate last = wealth.history().segments().getLast().to();
        assertThat(last).isBefore(LocalDate.parse("2027-03-10"));
        assertThat(BalanceSeries.valueOn(wealth.history().segments(), LocalDate.parse("2027-03-10"))).isEmpty();
    }

    @Test
    void theHistoryNeedsEveryAccountToHaveAValueAndASecondBalanceReplacesTheFirstOnItsDay() {
        Account everyday = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        balance(everyday, "100.00", "2027-03-01");
        balance(everyday, "150.00", "2027-03-05");
        Account loan = account("Example loan", Scope.PRIVATE, Kind.DEBT, "NL67XMPL0000000004");
        balance(loan, "40.00", "2027-03-03");

        NetWorthService.Wealth wealth = netWorth.wealth();

        assertThat(wealth.history().completeDays()).isEqualTo(8);
        assertThat(BalanceSeries.valueOn(wealth.history().segments(), LocalDate.parse("2027-03-02"))).as("the loan has no value yet").isEmpty();
        assertThat(BalanceSeries.valueOn(wealth.history().segments(), LocalDate.parse("2027-03-04")).getAsLong()).isEqualTo(6_000);
        assertThat(BalanceSeries.valueOn(wealth.history().segments(), LocalDate.parse("2027-03-05")).getAsLong()).isEqualTo(11_000);
    }

    @Test
    void aDebtGetsTheSameInterestAndPayoffAsTheScheduleGivesForTheSameInputs() {
        Account loan = account("Example loan", Scope.PRIVATE, Kind.DEBT, "NL67XMPL0000000004");
        balance(loan, "1000.00", "2026-10-31");
        balance(loan, "700.00", "2027-01-31");
        debts.addTerms(loan.id(), DebtKind.GENERAL, LocalDate.parse("2026-01-01"), 6_000, Money.parse("200.00"));
        List<DebtSchedule.Balance> balances = List.of(new DebtSchedule.Balance(LocalDate.parse("2026-10-31"), 100_000),
                new DebtSchedule.Balance(LocalDate.parse("2027-01-31"), 70_000));
        List<DebtSchedule.Terms> terms = List.of(new DebtSchedule.Terms(LocalDate.parse("2026-01-01"), 6_000, 20_000));
        LocalDate today = LocalDate.parse("2027-03-10");

        DebtTotal.Outcome outcome = netWorth.wealth().debts();

        assertThat(outcome.debts()).hasSize(1);
        DebtTotal.Debt debt = outcome.debts().getFirst();
        DebtSchedule.YearInterest thisYear = DebtSchedule.interestInYear(balances, terms, 2027, today).orElseThrow();
        DebtSchedule.YearInterest lastYear = DebtSchedule.interestInYear(balances, terms, 2026, today).orElseThrow();
        assertThat(debt.thisYear().cents()).isEqualTo(thisYear.cents()).isPositive();
        assertThat(debt.thisYear().from()).isEqualTo(thisYear.from());
        assertThat(debt.lastYear().cents()).isEqualTo(lastYear.cents()).isPositive();
        assertThat(debt.payoff().month()).isEqualTo(java.time.YearMonth.from(DebtSchedule.project(balances.getLast(), terms, today).payoff()));
        assertThat(outcome.thisYear().cents()).isEqualTo(thisYear.cents());
        assertThat(outcome.debtFree().status()).isEqualTo(DebtTotal.FreeStatus.MONTH);
    }

    @Test
    void theInterestFollowsTheLinkedPaymentsAsThePageOfTheDebtDoesAndTheOwedBalanceStaysTheEnteredOne() {
        h.clock.set(Instant.parse("2027-05-10T12:00:00Z"));
        Account loan = account("Example loan", Scope.PRIVATE, Kind.DEBT, "NL67XMPL0000000004");
        Account everyday = account("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        balance(loan, "1000.00", "2026-10-31");
        balance(loan, "700.00", "2027-01-31");
        debts.addTerms(loan.id(), DebtKind.GENERAL, LocalDate.parse("2026-01-01"), 6_000, Money.parse("200.00"));
        h.transactions.deliver(everyday.id(), finances.accounts.Source.CSV, List.of(new finances.accounts.DeliveredTransaction(LocalDate.parse("2027-02-26"), null,
                -19_000, "EUR", "Example Bank", "NL67XMPL0000000004", "Fictional", finances.accounts.TransactionStatus.BOOKED, "P1", "raw")));
        long row = h.jdbc.sql("select id from transactions where reference = 'P1'").query(Long.class).single();
        List<DebtSchedule.Balance> balances = List.of(new DebtSchedule.Balance(LocalDate.parse("2026-10-31"), 100_000),
                new DebtSchedule.Balance(LocalDate.parse("2027-01-31"), 70_000));
        List<DebtSchedule.Terms> terms = List.of(new DebtSchedule.Terms(LocalDate.parse("2026-01-01"), 6_000, 20_000));
        LocalDate today = LocalDate.parse("2027-05-10");
        long without = DebtSchedule.interestInYear(balances, terms, 2027, today).orElseThrow().cents();
        assertThat(netWorth.wealth().debtsLinked()).isFalse();
        assertThat(netWorth.wealth().debtsAssumed()).as("nothing is assumed while no payment is linked").isEmpty();

        debts.link(loan.id(), row);

        NetWorthService.Wealth wealth = netWorth.wealth();
        List<DebtSchedule.Paid> paid = debts.paid(loan.id());
        assertThat(paid).containsExactly(new DebtSchedule.Paid(LocalDate.parse("2027-02-26"), 19_000));
        DebtSchedule.YearInterest expected = DebtSchedule.interestInYear(balances, terms, 2027, today, paid).orElseThrow();
        assertThat(wealth.debtsLinked()).isTrue();
        // the months the account page names (issue #563): after the link of February, March and April took the terms; May has no month-end yet
        assertThat(wealth.debtsAssumed()).containsOnlyKeys(loan.id());
        assertThat(wealth.debtsAssumed().get(loan.id())).containsExactly(java.time.YearMonth.of(2027, 3), java.time.YearMonth.of(2027, 4))
                .isEqualTo(DebtSchedule.assumedMonths(balances, terms, paid, today));
        assertThat(wealth.debts().debts().getFirst().thisYear().cents()).isEqualTo(expected.cents()).isNotEqualTo(without);
        assertThat(wealth.debts().thisYear().cents()).isEqualTo(expected.cents());
        // what is owed in net worth is the balance the lender gave, never the calculated one
        assertThat(wealth.lines()).filteredOn(line -> line.account().id() == loan.id()).singleElement()
                .satisfies(line -> assertThat(line.balance()).isEqualTo(Money.parse("700.00")));
    }

    @Test
    void aDebtWithoutTermsOrWithoutABalanceIsNamedWithWhatIsMissing() {
        Account noTerms = account("No terms", Scope.PRIVATE, Kind.DEBT, "NL67XMPL0000000004");
        balance(noTerms, "100.00", "2027-03-10");
        account("No balance", Scope.PRIVATE, Kind.DEBT, null);

        DebtTotal.Outcome outcome = netWorth.wealth().debts();

        assertThat(outcome.debts()).extracting(DebtTotal.Debt::name, d -> d.thisYear().reason())
                .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple("No terms", DebtTotal.Reason.NO_TERMS),
                        org.assertj.core.groups.Tuple.tuple("No balance", DebtTotal.Reason.NO_BALANCE));
        assertThat(outcome.thisYear().status()).isEqualTo(DebtTotal.Status.NONE);
    }

    @Test
    void anArchivedDebtAndTheBookkeepingAccountAddNothingToTheDebtFigures() {
        Account old = account("Old loan", Scope.PRIVATE, Kind.DEBT, "NL67XMPL0000000004");
        balance(old, "1000.00", "2027-01-31");
        debts.addTerms(old.id(), DebtKind.GENERAL, LocalDate.parse("2027-01-01"), 6_000, Money.parse("200.00"));
        h.accounts.archive(old.id());
        h.accounts.bookkeepingAccount();

        DebtTotal.Outcome outcome = netWorth.wealth().debts();

        assertThat(outcome.debts()).isEmpty();
    }

    private void deposit(Account account, String amount, String day) {
        investments.addFlow(account.id(), InvestmentFlow.Direction.DEPOSIT, Money.parse(amount), LocalDate.parse(day));
    }

    @Test
    void theTotalGainAddsTheInvestmentAccountsWithTheirOwnGainAndNamesTheOnesLeftOut() {
        Account a = account("Investments A", Scope.PRIVATE, Kind.INVESTMENT, null);
        deposit(a, "1000.00", "2027-01-05");
        balance(a, "1234.56", "2027-03-01");
        deposit(a, "500.00", "2027-03-05");
        Account b = account("Investments B", Scope.BUSINESS, Kind.INVESTMENT, null);
        deposit(b, "1000.00", "2027-01-05");
        balance(b, "900.00", "2027-03-02");
        Account none = account("Investments without value", Scope.PRIVATE, Kind.INVESTMENT, null);
        deposit(none, "100.00", "2027-01-05");
        Account later = account("Investments late deposit", Scope.PRIVATE, Kind.INVESTMENT, null);
        balance(later, "50.00", "2027-03-01");
        deposit(later, "50.00", "2027-03-02");
        balance(account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001"), "10.00", "2027-03-10");

        InvestmentTotal.Outcome total = netWorth.wealth().investments();

        assertThat(total.accounts()).isEqualTo(4);
        assertThat(total.counted()).containsExactlyInAnyOrder(a.id(), b.id());
        assertThat(total.gain()).as("a deposit after the day of a value does not count").isEqualTo(13_456);
        assertThat(total.putIn()).hasValue(200_000);
        assertThat(total.leftOut()).extracting(InvestmentTotal.LeftOut::name, InvestmentTotal.LeftOut::reason).containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple("Investments without value", InvestmentTotal.Reason.NO_VALUE),
                org.assertj.core.groups.Tuple.tuple("Investments late deposit", InvestmentTotal.Reason.NO_PUT_IN));
    }

    @Test
    void anArchivedInvestmentAccountIsNeitherCountedNorNamedAndWithoutAnyTheTotalHasNoAccounts() {
        Account old = account("Old investments", Scope.PRIVATE, Kind.INVESTMENT, null);
        deposit(old, "100.00", "2027-01-05");
        balance(old, "120.00", "2027-03-01");
        h.accounts.archive(old.id());
        balance(account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001"), "10.00", "2027-03-10");

        InvestmentTotal.Outcome total = netWorth.wealth().investments();

        assertThat(total.accounts()).isZero();
        assertThat(total.leftOut()).isEmpty();
    }

    @Test
    void theGainIsAlsoWorkedOutPerScopeAndAScopeWithoutAnInvestmentAccountHasNoLine() {
        Account a = account("Investments A", Scope.PRIVATE, Kind.INVESTMENT, null);
        deposit(a, "1000.00", "2027-01-05");
        balance(a, "1234.56", "2027-03-01");
        Account b = account("Investments B", Scope.BUSINESS, Kind.INVESTMENT, null);
        deposit(b, "1000.00", "2027-01-05");
        balance(b, "900.00", "2027-03-02");
        Account noValue = account("Investments C", Scope.BUSINESS, Kind.INVESTMENT, null);
        deposit(noValue, "100.00", "2027-01-05");

        List<NetWorthService.ScopeInvestments> byScope = netWorth.wealth().investmentsByScope();

        assertThat(byScope).extracting(NetWorthService.ScopeInvestments::scope).containsExactly(Scope.PRIVATE, Scope.BUSINESS);
        assertThat(byScope.get(0).outcome().gain()).isEqualTo(23_456);
        assertThat(byScope.get(0).outcome().counted()).containsExactly(a.id());
        assertThat(byScope.get(1).outcome().gain()).isEqualTo(-10_000);
        assertThat(byScope.get(1).outcome().accounts()).isEqualTo(2);
        assertThat(byScope.get(1).outcome().leftOut()).extracting(InvestmentTotal.LeftOut::name).containsExactly("Investments C");
        assertThat(netWorth.wealth().investments().gain()).as("the total is the sum of the scopes").isEqualTo(13_456);

        h.accounts.archive(b.id());
        h.accounts.archive(noValue.id());
        assertThat(netWorth.wealth().investmentsByScope()).extracting(NetWorthService.ScopeInvestments::scope).containsExactly(Scope.PRIVATE);
    }

    @Test
    void theInvestmentAccountsTogetherHaveAValueLineAndAPutInLine() {
        Account a = account("Investments A", Scope.PRIVATE, Kind.INVESTMENT, null);
        deposit(a, "1000.00", "2027-01-05");
        balance(a, "1000.00", "2027-01-05");
        balance(a, "1100.00", "2027-03-01");
        Account b = account("Investments B", Scope.BUSINESS, Kind.INVESTMENT, null);
        deposit(b, "500.00", "2027-02-01");
        balance(b, "500.00", "2027-02-01");
        balance(account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001"), "10.00", "2027-01-01");

        NetWorthService.InvestmentsOverTime over = netWorth.wealth().investmentsOverTime();

        assertThat(over.value().completeDays()).as("only the days on which both accounts had a value").isPositive();
        var firstStep = over.value().segments().getFirst().steps().getFirst();
        assertThat(firstStep.from()).isEqualTo(LocalDate.parse("2027-02-01"));
        assertThat(firstStep.cents()).as("the current account is not in it").isEqualTo(150_000);
        var steps = over.putIn().orElseThrow().steps();
        assertThat(steps).extracting(step -> step.from().toString(), step -> step.cents()).containsExactly(
                org.assertj.core.groups.Tuple.tuple("2027-01-05", 100_000L), org.assertj.core.groups.Tuple.tuple("2027-02-01", 150_000L));
    }

    @Test
    void withoutInvestmentAccountsThereIsNoInvestmentLine() {
        balance(account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001"), "10.00", "2027-03-10");

        NetWorthService.InvestmentsOverTime over = netWorth.wealth().investmentsOverTime();

        assertThat(over.value().completeDays()).isZero();
        assertThat(over.putIn()).isEmpty();
    }

    @Test
    void pastNetWorthCountsAnAccountThatWasArchivedUntilItsArchiveDateAndTodayNever() {
        Account everyday = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        balance(everyday, "1000.00", "2027-03-01");
        Account old = account("Old savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        balance(old, "500.00", "2027-03-01");
        h.clock.set(Instant.parse("2027-03-05T12:00:00Z"));
        h.accounts.archive(old.id());
        h.clock.set(Instant.parse("2027-03-10T12:00:00Z"));

        NetWorthService.Wealth wealth = netWorth.wealth();

        assertThat(wealth.figures().total().cents()).as("today does not count it").isEqualTo(100_000);
        var steps = wealth.history().segments().getFirst().steps();
        assertThat(steps).extracting(step -> step.from().toString(), step -> step.cents()).containsExactly(
                org.assertj.core.groups.Tuple.tuple("2027-03-01", 150_000L), org.assertj.core.groups.Tuple.tuple("2027-03-05", 100_000L));
    }

    @Test
    void anAccountArchivedBeforeTheDateWasStoredStaysOutOfThePast() {
        Account everyday = account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        balance(everyday, "1000.00", "2027-03-01");
        Account old = account("Old savings", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002");
        balance(old, "500.00", "2027-03-01");
        h.jdbc.sql("update account set archived = 1 where id = ?").param(old.id()).update();

        NetWorthService.Wealth wealth = netWorth.wealth();

        assertThat(wealth.history().segments().getFirst().steps()).extracting(step -> step.cents()).containsExactly(100_000L);
    }

    // ----- how the business counts (docs/decisions/business-in-net-worth.md)

    /** 1,000.00 private; business: 500.00 current, 300.00 savings, 200.00 invested, 50.00 owed. */
    private void privateAndBusiness() {
        balance(account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001"), "1000.00", "2027-03-08");
        balance(account("Business current", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003"), "500.00", "2027-03-08");
        balance(account("Business savings", Scope.BUSINESS, Kind.SAVINGS, null), "300.00", "2027-03-08");
        balance(account("Business investments", Scope.BUSINESS, Kind.INVESTMENT, null), "200.00", "2027-03-08");
        balance(account("Business loan", Scope.BUSINESS, Kind.DEBT, null), "50.00", "2027-03-08");
    }

    private static List<String> counted(List<NetWorthService.Line> lines) {
        return lines.stream().filter(NetWorthService.Line::counted).map(line -> line.account().name()).toList();
    }

    @Test
    void withASourceBusinessAvailableCountsInsteadOfTheBusinessCurrentAndSavingsAccountsAndNeverBesideThem() throws Exception {
        try (FakeAfterTaxSource source = new FakeAfterTaxSource()) {
            netWorth = netWorthWith(source.url());
            privateAndBusiness();
            source.answer(FakeAfterTaxSource.available(Instant.parse("2027-03-10T06:00:00Z"), 40_000));
            assertThat(afterTax.test()).isEqualTo(AfterTaxService.TestResult.OK);
            reservations.create("Accountant", Scope.BUSINESS, Money.eur(10_000), LocalDate.parse("2027-03-10"), false, Money.eur(10_000));

            NetWorthService.Wealth wealth = netWorth.wealth();

            assertThat(wealth.business().how()).isEqualTo(BusinessInNetWorth.Choice.AVAILABLE);
            assertThat(wealth.business().available().orElseThrow().amount()).as("the headline number, its reservations taken off").isEqualTo(Money.eur(30_000));
            assertThat(counted(wealth.lines())).containsExactly("Business investments", "Business loan", "Example Bank current");
            assertThat(wealth.figures().total().cents()).isEqualTo(100_000 + 30_000 + 20_000 - 5_000);
            assertThat(wealth.figures().kinds()).extracting(p -> p.key() + ":" + p.figure().cents())
                    .containsExactly("current:100000", "investment:20000", "available:30000", "debt:5000");
            assertThat(wealth.figures().scopes()).extracting(p -> p.key() + ":" + p.figure().cents()).containsExactly("private:100000", "business:45000");
            assertThat(netWorth.today().figures()).as("Today shows the same").isEqualTo(wealth.figures());
        }
    }

    @Test
    void theAgeAndTheStaleMarkFollowWhatCounts() throws Exception {
        try (FakeAfterTaxSource source = new FakeAfterTaxSource()) {
            netWorth = netWorthWith(source.url());
            balance(account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001"), "1000.00", "2027-03-10");
            balance(account("Business current", Scope.BUSINESS, Kind.CURRENT, "NL94XMPL0000000003"), "500.00", "2027-01-01");
            source.answer(FakeAfterTaxSource.available(Instant.parse("2027-03-09T12:00:00Z"), 40_000));
            afterTax.test();

            assertThat(netWorth.today().anyStale()).as("the stale business account does not count").isFalse();
            assertThat(netWorth.today().oldest()).contains(LocalDate.parse("2027-03-09"));

            h.clock.set(Instant.parse("2027-03-12T12:00:00Z"));
            NetWorthService.Wealth later = netWorth.wealth();
            assertThat(later.anyStale()).isTrue();
            assertThat(later.business().available().orElseThrow().stale().orElseThrow().reason()).isEqualTo(Freshness.Reason.SOURCE_OLD);
            assertThat(later.figures().total().cents()).as("the last good value stays").isEqualTo(140_000);
        }
    }

    @Test
    void aSourceThatNeverAnsweredMeansNoNetWorthNotOneWithoutTheBusiness() throws Exception {
        try (FakeAfterTaxSource source = new FakeAfterTaxSource()) {
            netWorth = netWorthWith(source.url());
            privateAndBusiness();

            NetWorthService.Wealth wealth = netWorth.wealth();

            assertThat(wealth.figures().total().status()).isEqualTo(NetWorth.Status.UNKNOWN);
            assertThat(wealth.figures().unknown()).as("no account is to blame").isEmpty();
            assertThat(wealth.business().available().orElseThrow().known()).isFalse();
            assertThat(wealth.history().segments()).isEmpty();
        }
    }

    @Test
    void withoutASourceTheDefaultCountsTheBalancesAsBefore() {
        privateAndBusiness();

        NetWorthService.Wealth wealth = netWorth.wealth();

        assertThat(choice.choice()).isEqualTo(BusinessInNetWorth.Choice.AVAILABLE);
        assertThat(wealth.business().how()).isEqualTo(BusinessInNetWorth.Choice.ACCOUNTS);
        assertThat(wealth.business().available()).isEmpty();
        assertThat(wealth.figures().total().cents()).isEqualTo(195_000);
    }

    @Test
    void theOwnerCanCountTheBalancesOrLeaveTheBusinessOutThoughThereIsASource() throws Exception {
        try (FakeAfterTaxSource source = new FakeAfterTaxSource()) {
            netWorth = netWorthWith(source.url());
            privateAndBusiness();
            source.answer(FakeAfterTaxSource.available(Instant.parse("2027-03-10T06:00:00Z"), 40_000));
            afterTax.test();

            choice.choose(BusinessInNetWorth.Choice.ACCOUNTS);
            assertThat(netWorth.wealth().figures().total().cents()).isEqualTo(195_000);
            assertThat(netWorth.wealth().history().segments().getLast().steps().getLast().cents()).isEqualTo(195_000);

            choice.choose(BusinessInNetWorth.Choice.NONE);
            NetWorthService.Wealth without = netWorth.wealth();
            assertThat(without.figures().total().cents()).isEqualTo(100_000);
            assertThat(without.figures().scopes()).extracting(NetWorth.Part::key).containsExactly("private");
            assertThat(without.history().segments().getLast().steps().getLast().cents()).as("the chart too").isEqualTo(100_000);
            assertThat(without.lines()).as("the accounts are still listed, and the investment card still covers them").hasSize(5);
            assertThat(without.investments().accounts()).isEqualTo(1);
        }
    }

    @Test
    void thePastCountsTheBalancesUntilBusinessAvailableHasItsFirstDayAndNoDayCountsBoth() throws Exception {
        try (FakeAfterTaxSource source = new FakeAfterTaxSource()) {
            netWorth = netWorthWith(source.url());
            privateAndBusiness();
            Account old = account("Old business current", Scope.BUSINESS, Kind.CURRENT, null);
            balance(old, "900.00", "2027-03-08");
            h.accounts.archive(old.id());
            source.answer(FakeAfterTaxSource.available(Instant.parse("2027-03-10T06:00:00Z"), 40_000));
            afterTax.test();
            history.record();
            h.clock.set(Instant.parse("2027-03-11T12:00:00Z"));
            source.answer(FakeAfterTaxSource.available(Instant.parse("2027-03-11T06:00:00Z"), 60_000));
            afterTax.test();

            NetWorthService.Wealth wealth = netWorth.wealth();

            assertThat(wealth.availableSince()).contains(LocalDate.parse("2027-03-10"));
            assertThat(BalanceSeries.valueOn(wealth.history().segments(), LocalDate.parse("2027-03-09"))).as("the balances, the archived account too")
                    .hasValue(195_000 + 90_000);
            assertThat(BalanceSeries.valueOn(wealth.history().segments(), LocalDate.parse("2027-03-10"))).hasValue(155_000);
            assertThat(BalanceSeries.valueOn(wealth.history().segments(), LocalDate.parse("2027-03-11"))).as("not recorded yet today: the figure shown")
                    .hasValue(wealth.figures().total().cents()).hasValue(175_000);
            assertThat(wealth.history().segments()).as("no break where the one takes over from the other").hasSize(1);

            choice.choose(BusinessInNetWorth.Choice.NONE);
            assertThat(BalanceSeries.valueOn(netWorth.wealth().history().segments(), LocalDate.parse("2027-03-09"))).as("left out of the past too").hasValue(100_000);
        }
    }

    @Test
    void aReplacedAccountWithoutABalanceBeforeThatDayStartsTheLineThereAndIsNeverCountedAsZero() throws Exception {
        try (FakeAfterTaxSource source = new FakeAfterTaxSource()) {
            netWorth = netWorthWith(source.url());
            privateAndBusiness();
            source.answer(FakeAfterTaxSource.available(Instant.parse("2027-03-10T06:00:00Z"), 40_000));
            afterTax.test();
            history.record();
            h.clock.set(Instant.parse("2027-03-11T12:00:00Z"));
            Account later = account("Later business savings", Scope.BUSINESS, Kind.SAVINGS, null);

            for (boolean withBalance : new boolean[] {false, true}) {
                if (withBalance) {
                    balance(later, "70.00", "2027-03-11");
                }
                NetWorthService.Wealth wealth = netWorth.wealth();

                assertThat(BalanceSeries.valueOn(wealth.history().segments(), LocalDate.parse("2027-03-09"))).as("the business was not known").isEmpty();
                assertThat(BalanceSeries.valueOn(wealth.history().segments(), LocalDate.parse("2027-03-10"))).hasValue(155_000);
                assertThat(BalanceSeries.valueOn(wealth.history().segments(), LocalDate.parse("2027-03-11"))).hasValue(155_000);
            }
        }
    }

    @Test
    void withoutBusinessAccountsThePastStaysAndIsMarkedAsWithoutTheBusinessAndTodayEndsAtTheFigureShown() throws Exception {
        try (FakeAfterTaxSource source = new FakeAfterTaxSource()) {
            netWorth = netWorthWith(source.url());
            balance(account("Example Bank current", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001"), "1000.00", "2027-03-08");
            source.answer(FakeAfterTaxSource.available(Instant.parse("2027-03-10T06:00:00Z"), 40_000));
            afterTax.test();
            history.record();
            source.answer(FakeAfterTaxSource.available(Instant.parse("2027-03-10T09:00:00Z"), 60_000));
            afterTax.test();

            NetWorthService.Wealth wealth = netWorth.wealth();

            assertThat(wealth.balancesBefore()).isFalse();
            assertThat(BalanceSeries.valueOn(wealth.history().segments(), LocalDate.parse("2027-03-09"))).hasValue(100_000);
            assertThat(BalanceSeries.valueOn(wealth.history().segments(), LocalDate.parse("2027-03-10"))).as("newer than the row of today")
                    .hasValue(wealth.figures().total().cents()).hasValue(160_000);
        }
    }

    @Test
    void aDayWithoutACurrentBusinessAvailableIsABreakNotADayWithTheBalances() throws Exception {
        try (FakeAfterTaxSource source = new FakeAfterTaxSource()) {
            netWorth = netWorthWith(source.url());
            privateAndBusiness();
            source.answer(FakeAfterTaxSource.available(Instant.parse("2027-03-10T06:00:00Z"), 40_000));
            afterTax.test();
            history.record();
            h.clock.set(Instant.parse("2027-03-15T12:00:00Z"));

            NetWorthService.Wealth wealth = netWorth.wealth();

            assertThat(wealth.history().segments().getLast().to()).as("two days, the limit of the source").isEqualTo(LocalDate.parse("2027-03-12"));
            assertThat(wealth.anyStale()).isTrue();
        }
    }
}
