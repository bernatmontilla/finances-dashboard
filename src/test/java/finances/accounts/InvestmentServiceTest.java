package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.accounts.InvestmentException.Reason;
import finances.accounts.InvestmentFlow.Direction;
import finances.money.Money;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** The deposits and withdrawals of an investment account on a real, migrated SQLite file, without the web layer. */
class InvestmentServiceTest {

    private static final Clock NOW = Clock.fixed(Instant.parse("2026-06-15T10:00:00Z"), ZoneOffset.UTC);
    private static final LocalDate TODAY = LocalDate.of(2026, 6, 15);

    private AccountService accounts;
    private InvestmentService investments;
    private JdbcClient jdbc;
    private Account fund;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        accounts = new AccountService(jdbc, NOW);
        investments = new InvestmentService(jdbc, NOW, accounts);
        fund = accounts.addManual("Investments", Scope.PRIVATE, Kind.INVESTMENT, "");
    }

    private static Money eur(String typed) {
        return Money.parse(typed);
    }

    private static long total(List<InvestmentFlow> flows) {
        return flows.stream().mapToLong(f -> f.amount().cents()).sum();
    }

    @Test
    void aDepositAndAWithdrawalAreStoredSignedAndTheirSumIsTheAmountPutIn() {
        investments.addFlow(fund.id(), Direction.DEPOSIT, eur("1000.00"), TODAY.minusDays(30));
        InvestmentFlow out = investments.addFlow(fund.id(), Direction.WITHDRAWAL, eur("200.00"), TODAY.minusDays(10));

        assertThat(out.amount().cents()).isEqualTo(-20_000);
        assertThat(out.direction()).isEqualTo(Direction.WITHDRAWAL);
        assertThat(total(investments.flows(fund.id()))).isEqualTo(80_000);
        assertThat(investments.flows(fund.id())).extracting(InvestmentFlow::date).containsExactly(TODAY.minusDays(30), TODAY.minusDays(10));
    }

    @Test
    void aFlowIsRefusedWithItsReason() {
        Account savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "");
        Account archived = accounts.addManual("Old fund", Scope.PRIVATE, Kind.INVESTMENT, "");
        accounts.archive(archived.id());
        Account bookkeeping = accounts.ensureBookkeepingAccount();

        assertRefused(Reason.AMOUNT_ZERO, () -> investments.addFlow(fund.id(), Direction.DEPOSIT, Money.zero(), TODAY));
        assertRefused(Reason.AMOUNT_SIGNED, () -> investments.addFlow(fund.id(), Direction.DEPOSIT, eur("-5.00"), TODAY));
        assertRefused(Reason.DATE_IN_FUTURE, () -> investments.addFlow(fund.id(), Direction.DEPOSIT, eur("5.00"), TODAY.plusDays(1)));
        assertRefused(Reason.DATE_REQUIRED, () -> investments.addFlow(fund.id(), Direction.DEPOSIT, eur("5.00"), null));
        assertRefused(Reason.ARCHIVED, () -> investments.addFlow(archived.id(), Direction.DEPOSIT, eur("5.00"), TODAY));
        assertRefused(Reason.NOT_INVESTMENT, () -> investments.addFlow(savings.id(), Direction.DEPOSIT, eur("5.00"), TODAY));
        assertRefused(Reason.BOOKKEEPING, () -> investments.addFlow(bookkeeping.id(), Direction.DEPOSIT, eur("5.00"), TODAY));
        assertRefused(Reason.NOT_FOUND, () -> investments.addFlow(9_999, Direction.DEPOSIT, eur("5.00"), TODAY));
        assertThat(investments.flowBatch(null, 100)).isEmpty();
    }

    @Test
    void theTypedAmountHasNoSignAndIsNotZero() {
        assertThat(InvestmentService.parseTyped("1.234,56").cents()).isEqualTo(123_456);
        assertRefused(Reason.AMOUNT_SIGNED, () -> InvestmentService.parseTyped("-5"));
        assertRefused(Reason.AMOUNT_SIGNED, () -> InvestmentService.parseTyped("+5"));
        assertRefused(Reason.AMOUNT_ZERO, () -> InvestmentService.parseTyped("0,00"));
        assertRefused(Reason.DATE_INVALID, () -> InvestmentService.parseDate("tomorrow"));
        assertThat(InvestmentService.parseDate("")).isNull();
    }

    @Test
    void aBankFedInvestmentAccountTakesFlowsToo() {
        Account bank = accounts.addFromBank("Fund at Example Bank", Scope.PRIVATE, Kind.INVESTMENT, "");

        investments.addFlow(bank.id(), Direction.DEPOSIT, eur("10.00"), TODAY);

        assertThat(investments.flows(bank.id())).hasSize(1);
    }

    @Test
    void aFlowCanBeCorrectedAndRemovedAndOnlyThroughItsOwnAccount() {
        Account other = accounts.addManual("Other fund", Scope.PRIVATE, Kind.INVESTMENT, "");
        InvestmentFlow flow = investments.addFlow(fund.id(), Direction.DEPOSIT, eur("100.00"), TODAY.minusDays(5));

        InvestmentFlow corrected = investments.correctFlow(fund.id(), flow.id(), Direction.WITHDRAWAL, eur("40.00"), TODAY.minusDays(4));
        assertThat(corrected.amount().cents()).isEqualTo(-4_000);
        assertThat(corrected.date()).isEqualTo(TODAY.minusDays(4));

        assertRefused(Reason.NOT_FOUND, () -> investments.getFlow(other.id(), flow.id()));
        assertRefused(Reason.NOT_FOUND, () -> investments.correctFlow(other.id(), flow.id(), Direction.DEPOSIT, eur("1.00"), TODAY));
        assertRefused(Reason.NOT_FOUND, () -> investments.removeFlow(other.id(), flow.id()));
        assertThat(investments.flows(fund.id())).hasSize(1);

        investments.removeFlow(fund.id(), flow.id());
        assertThat(investments.flows(fund.id())).isEmpty();
    }

    @Test
    void aTotalThatDoesNotFitIsRefusedNotWrapped() {
        long half = Long.MAX_VALUE / 200; // in cents, still a valid amount
        investments.addFlow(fund.id(), Direction.DEPOSIT, Money.eur(half * 100), TODAY);
        investments.addFlow(fund.id(), Direction.DEPOSIT, Money.eur(Long.MAX_VALUE / 2 - half * 100), TODAY);

        assertRefused(Reason.TOTAL_TOO_LARGE, () -> investments.addFlow(fund.id(), Direction.DEPOSIT, Money.eur(Long.MAX_VALUE / 2 + 1_000), TODAY));
        assertThat(investments.flows(fund.id())).hasSize(2);
    }

    @Test
    void aTotalOfLongMinValueIsRefusedToo() {
        investments.addFlow(fund.id(), Direction.WITHDRAWAL, Money.eur(1L << 62), TODAY);

        assertRefused(Reason.TOTAL_TOO_LARGE, () -> investments.addFlow(fund.id(), Direction.WITHDRAWAL, Money.eur(1L << 62), TODAY));
        assertThat(investments.flows(fund.id())).hasSize(1);
    }

    @Test
    void flowBatchReadsEveryFlowInIdOrderAfterTheGivenId() {
        investments.addFlow(fund.id(), Direction.DEPOSIT, eur("1.00"), TODAY.minusDays(3));
        investments.addFlow(fund.id(), Direction.DEPOSIT, eur("2.00"), TODAY.minusDays(9)); // older date, later id
        investments.addFlow(fund.id(), Direction.WITHDRAWAL, eur("3.00"), TODAY.minusDays(1));

        List<InvestmentFlow> first = investments.flowBatch(null, 2);
        List<InvestmentFlow> rest = investments.flowBatch(first.get(1).id(), 2);

        assertThat(first).extracting(f -> f.amount().cents()).containsExactly(100L, 200L);
        assertThat(rest).extracting(f -> f.amount().cents()).containsExactly(-300L);
        assertThat(investments.flowBatch(rest.get(0).id(), 2)).isEmpty();
    }

    @Test
    void aKindCannotChangeAwayFromInvestmentWhileTheAccountHasFlows() {
        Account plain = accounts.addManual("Plain fund", Scope.PRIVATE, Kind.INVESTMENT, "");
        investments.addFlow(fund.id(), Direction.DEPOSIT, eur("10.00"), TODAY);

        assertThatThrownBy(() -> accounts.update(fund.id(), "Investments", Scope.PRIVATE, Kind.SAVINGS, ""))
                .isInstanceOfSatisfying(AccountException.class, e -> assertThat(e.reason()).isEqualTo(AccountException.Reason.KIND_CHANGE_HAS_PUT_IN));
        assertThat(accounts.get(fund.id()).kind()).isEqualTo(Kind.INVESTMENT);
        assertThat(accounts.update(fund.id(), "Renamed", Scope.PRIVATE, Kind.INVESTMENT, "").name()).isEqualTo("Renamed");
        assertThat(accounts.update(plain.id(), "Plain fund", Scope.PRIVATE, Kind.SAVINGS, "").kind()).isEqualTo(Kind.SAVINGS);
    }

    @Test
    void theErrorMessageNeverHoldsAnAmount() {
        assertThatThrownBy(() -> investments.addFlow(fund.id(), Direction.DEPOSIT, eur("12345.67"), TODAY.plusDays(1)))
                .hasMessageNotContaining("12345").hasMessageContaining("DATE_IN_FUTURE");
    }

    private static void assertRefused(Reason reason, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(InvestmentException.class, e -> assertThat(e.reason()).isEqualTo(reason));
    }
}
