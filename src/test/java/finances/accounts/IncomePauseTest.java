package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.accounts.IncomeException.Reason;
import finances.money.Money;
import finances.money.Rhythm;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/**
 * Pausing and resuming a repeating income source (issue #168) on a real, migrated SQLite file, with a clock the test moves: what a paused
 * source expects in which month, what stays, and what is refused. Fictional data only.
 */
class IncomePauseTest {

    private static final String ALLOWANCE_IBAN = "NL80SHOP0000000102";

    /** Midday UTC on the day it is set to. */
    private static final class MovingClock extends Clock {
        private Instant now = Instant.parse("2026-11-10T12:00:00Z");

        void set(String day) {
            now = LocalDate.parse(day).atTime(12, 0).toInstant(ZoneOffset.UTC);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private final MovingClock clock = new MovingClock();
    private JdbcClient jdbc;
    private IncomeService income;
    private TransactionService transactions;
    private Account everyday;
    private IncomeSource allowance;
    private int references;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        AccountService accounts = new AccountService(jdbc, clock);
        transactions = new TransactionService(jdbc, clock, new DataSourceTransactionManager(dataSource));
        income = new IncomeService(jdbc, clock, accounts, transactions);
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        allowance = income.create("Monthly allowance", IncomeKind.REPEATING, Money.parse("100.00"), Rhythm.MONTHLY, LocalDate.parse("2026-01-10"), null,
                null, ALLOWANCE_IBAN);
    }

    private static YearMonth month(String text) {
        return YearMonth.parse(text);
    }

    private IncomeMonth.SourceMonth row(String month) {
        return income.month(month(month)).sources().stream().filter(s -> s.source().id() == allowance.id()).findFirst().orElseThrow();
    }

    private long pay(String day, String amount) {
        String reference = "ref-" + (++references);
        transactions.deliver(everyday.id(), Source.CSV, List.of(new DeliveredTransaction(LocalDate.parse(day), null, Money.parse(amount).cents(), "EUR",
                "Robin Example", ALLOWANCE_IBAN, "Fictional payment", TransactionStatus.BOOKED, reference, "raw " + reference)));
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    private void refuse(Reason reason, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(IncomeException.class, e -> assertThat(e.reason()).isEqualTo(reason));
    }

    @Test
    void aPausedSourceExpectsNothingFromThisMonthOnAndKeepsEveryMonthBeforeIt() {
        income.pause(allowance.id());

        assertThat(row("2026-10").expected()).as("an earlier month keeps what it expected").isPresent();
        assertThat(row("2026-10").paused()).isFalse();
        for (String month : new String[] {"2026-11", "2026-12", "2027-03"}) {
            assertThat(row(month).expected()).as(month).isEmpty();
            assertThat(row(month).paused()).as(month).isTrue();
        }
        assertThat(income.isPaused(allowance.id())).isTrue();
        assertThat(income.month(month("2026-11")).expectedTotal()).isEqualTo(Money.zero());
    }

    @Test
    void resumingExpectsAgainFromThisMonthAndTheMonthsOfThePauseStayWithoutAnExpectation() {
        clock.set("2026-11-10");
        income.pause(allowance.id());
        clock.set("2027-02-03");
        income.resume(allowance.id());

        assertThat(income.isPaused(allowance.id())).isFalse();
        assertThat(row("2026-10").expected()).isPresent();
        for (String month : new String[] {"2026-11", "2026-12", "2027-01"}) {
            assertThat(row(month).expected()).as(month).isEmpty();
            assertThat(row(month).paused()).as(month).isTrue();
        }
        assertThat(row("2027-02").expected()).as("expected again in the month it was resumed").hasValueSatisfying(m -> assertThat(m.cents()).isEqualTo(10_000));
        assertThat(row("2027-02").paused()).isFalse();
        assertThat(row("2027-06").expected()).isPresent();
        assertThat(income.pauses()).singleElement().satisfies(p -> {
            assertThat(p.from()).isEqualTo(month("2026-11"));
            assertThat(p.until()).isEqualTo(month("2027-02"));
        });
    }

    @Test
    void aPauseThatIsResumedInTheSameMonthLeavesNoTraceAndASourceCanBePausedAgain() {
        income.pause(allowance.id());
        income.resume(allowance.id());

        assertThat(income.pauses()).isEmpty();
        assertThat(row("2026-11").expected()).isPresent();

        income.pause(allowance.id());
        clock.set("2026-12-02");
        income.resume(allowance.id());
        income.pause(allowance.id());
        clock.set("2027-01-05");
        income.resume(allowance.id());

        assertThat(income.pauses()).extracting(IncomeService.Pause::from, IncomeService.Pause::until)
                .containsExactly(org.assertj.core.api.Assertions.tuple(month("2026-11"), month("2026-12")),
                        org.assertj.core.api.Assertions.tuple(month("2026-12"), month("2027-01")));
        assertThat(row("2026-11").paused()).isTrue();
        assertThat(row("2026-12").paused()).isTrue();
        assertThat(row("2027-01").paused()).isFalse();
    }

    @Test
    void whatArrivesFromThePayerDuringAPauseStillCountsForTheSourceAndItsPayerStays() {
        income.pause(allowance.id());
        long payment = pay("2026-11-10", "100.00");

        IncomeMonth.SourceMonth november = row("2026-11");

        assertThat(november.received()).isEqualTo(Money.parse("100.00"));
        assertThat(november.rows()).extracting(IncomeMonth.Received::transactionId).containsExactly(payment);
        assertThat(november.expected()).isEmpty();
        assertThat(income.find(allowance.id()).orElseThrow().counterpartyIban()).isEqualTo(ALLOWANCE_IBAN);
    }

    @Test
    void anIrregularSourceTheBuiltInOneAndAPausedOneAreRefusedAndNothingIsStored() {
        IncomeSource irregular = income.create("Gifts", IncomeKind.IRREGULAR, null, null, null, null, null, null);
        income.ensureBusinessPaidSource();
        IncomeSource builtIn = income.sources().stream().filter(IncomeSource::builtIn).findFirst().orElseThrow();

        refuse(Reason.NOT_REPEATING, () -> income.pause(irregular.id()));
        refuse(Reason.BUILT_IN, () -> income.pause(builtIn.id()));
        refuse(Reason.NOT_FOUND, () -> income.pause(99_999));
        refuse(Reason.NOT_PAUSED, () -> income.resume(allowance.id()));
        income.pause(allowance.id());
        refuse(Reason.ALREADY_PAUSED, () -> income.pause(allowance.id()));
        assertThat(income.pauses()).hasSize(1);
    }

    @Test
    void removingASourceRemovesItsPausesAndOtherSourcesAreNotTouched() {
        IncomeSource other = income.create("Monthly subsidy", IncomeKind.REPEATING, Money.parse("1000.00"), Rhythm.MONTHLY, LocalDate.parse("2026-01-28"),
                null, null, "NL10SHOP0000000101");
        income.pause(allowance.id());

        assertThat(income.month(month("2026-11")).sources().stream().filter(s -> s.source().id() == other.id()).findFirst().orElseThrow().expected())
                .as("only the paused source is affected").isPresent();
        income.remove(allowance.id());

        assertThat(income.pauses()).isEmpty();
    }
}
