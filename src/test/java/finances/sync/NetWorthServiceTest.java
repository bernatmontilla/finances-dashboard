package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.Account;
import finances.accounts.InvestmentFlow;
import finances.accounts.InvestmentService;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.money.BalanceSeries;
import finances.money.Freshness;
import finances.money.InvestmentTotal;
import finances.money.Money;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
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

    @BeforeEach
    void open() throws Exception {
        h = new BankHarness(folder.resolve("data"), false);
        h.clock.set(Instant.parse("2027-03-10T12:00:00Z"));
        FreshnessService freshness = new FreshnessService(h.accounts, h.status, h.sessions, h.privateExpenses, Freshness.Limits.defaults(), h.clock);
        investments = new InvestmentService(h.jdbc, h.clock, h.accounts);
        netWorth = new NetWorthService(h.accounts, freshness, investments);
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
}
