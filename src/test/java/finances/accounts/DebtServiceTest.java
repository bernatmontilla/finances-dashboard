package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.accounts.DebtException.Reason;
import finances.money.Money;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** The kind and the terms of a debt account on a real, migrated SQLite file, without the web layer. */
class DebtServiceTest {

    private static final Clock NOW = Clock.fixed(Instant.parse("2026-06-15T10:00:00Z"), ZoneOffset.UTC);
    private static final LocalDate TODAY = LocalDate.of(2026, 6, 15);
    private static final LocalDate JAN_1 = LocalDate.of(2026, 1, 1);

    private AccountService accounts;
    private DebtService debts;
    private Account loan;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        accounts = new AccountService(jdbc, NOW);
        debts = new DebtService(jdbc, NOW, accounts);
        loan = accounts.addManual("Student loan", Scope.PRIVATE, Kind.DEBT, "");
    }

    private static Money eur(String typed) {
        return Money.parse(typed);
    }

    // ----- what is typed

    @Test
    void aRateWithADotOrACommaIsStoredInThousandthsOfAPercent() {
        assertThat(DebtService.parseRate("2,565")).isEqualTo(2_565);
        assertThat(DebtService.parseRate("2.565")).isEqualTo(2_565);
        assertThat(DebtService.parseRate("6")).isEqualTo(6_000);
        assertThat(DebtService.parseRate("6.5")).isEqualTo(6_500);
        assertThat(DebtService.parseRate(" 0 ")).isZero();
        assertThat(DebtService.parseRate("0.001")).isEqualTo(1);
        assertThat(DebtService.parseRate("007.250")).isEqualTo(7_250);
        assertThat(DebtService.parseRate("100")).isEqualTo(100_000);
        assertThat(DebtService.parseRate("100.000")).isEqualTo(100_000);
    }

    @Test
    void aBadRateIsRefusedWithItsReason() {
        assertRefused(Reason.RATE_SIGNED, () -> DebtService.parseRate("-2"));
        assertRefused(Reason.RATE_SIGNED, () -> DebtService.parseRate("+2"));
        assertRefused(Reason.RATE_DECIMALS, () -> DebtService.parseRate("2.5655"));
        assertRefused(Reason.RATE_TOO_HIGH, () -> DebtService.parseRate("100.001"));
        assertRefused(Reason.RATE_TOO_HIGH, () -> DebtService.parseRate("101"));
        assertRefused(Reason.RATE_TOO_HIGH, () -> DebtService.parseRate("99999999999999999999"));
        assertRefused(Reason.RATE_REQUIRED, () -> DebtService.parseRate(""));
        assertRefused(Reason.RATE_REQUIRED, () -> DebtService.parseRate("   "));
        assertRefused(Reason.RATE_INVALID, () -> DebtService.parseRate("2%"));
        assertRefused(Reason.RATE_INVALID, () -> DebtService.parseRate("2.5.5"));
        assertRefused(Reason.RATE_INVALID, () -> DebtService.parseRate(".5"));
        assertRefused(Reason.RATE_INVALID, () -> DebtService.parseRate("1 000"));
    }

    @Test
    void aTypedDateIsReadOrRefused() {
        assertThat(DebtService.parseDate("2026-03-15")).isEqualTo(LocalDate.of(2026, 3, 15));
        assertThat(DebtService.parseDate("")).isNull();
        assertRefused(Reason.DATE_INVALID, () -> DebtService.parseDate("tomorrow"));
    }

    // ----- terms

    @Test
    void theFirstTermsChooseTheKindAndAreStoredWithTheRateInThousandths() {
        assertThat(debts.kind(loan.id())).isEmpty();

        DebtTerms terms = debts.addTerms(loan.id(), DebtKind.STUDENT, JAN_1, DebtService.parseRate("2,565"), eur("100.00"));

        assertThat(debts.kind(loan.id())).contains(DebtKind.STUDENT);
        assertThat(terms.rateThousandths()).isEqualTo(2_565);
        assertThat(terms.rateText()).isEqualTo("2.565");
        assertThat(terms.payment().cents()).isEqualTo(10_000);
        assertThat(terms.enteredAt()).isEqualTo(NOW.instant());
        assertThat(debts.terms(loan.id())).containsExactly(terms);
    }

    @Test
    void theKindOfLaterTermsIsTheStoredOneAndTheOneInTheFormIsIgnored() {
        debts.addTerms(loan.id(), DebtKind.STUDENT, JAN_1, 2_000, eur("100.00"));

        debts.addTerms(loan.id(), DebtKind.GENERAL, JAN_1.plusMonths(3), 2_000, Money.zero());

        assertThat(debts.kind(loan.id())).contains(DebtKind.STUDENT); // a pause is allowed: the kind stayed
    }

    @Test
    void aFutureDayIsAcceptedAndTermsComeOutOldestFirst() {
        debts.addTerms(loan.id(), DebtKind.GENERAL, TODAY.plusMonths(6), 3_000, eur("120.00"));
        debts.addTerms(loan.id(), null, JAN_1, 2_000, eur("100.00"));

        assertThat(debts.terms(loan.id())).extracting(DebtTerms::appliesFrom).containsExactly(JAN_1, TODAY.plusMonths(6));
    }

    @Test
    void termsAreRefusedWithTheirReason() {
        Account general = accounts.addManual("Car loan", Scope.PRIVATE, Kind.DEBT, "");
        Account savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "");
        Account archived = accounts.addManual("Old loan", Scope.PRIVATE, Kind.DEBT, "");
        accounts.archive(archived.id());
        Account bookkeeping = accounts.ensureBookkeepingAccount();
        debts.addTerms(general.id(), DebtKind.GENERAL, JAN_1, 5_000, eur("200.00"));
        debts.addTerms(loan.id(), DebtKind.STUDENT, JAN_1, 2_000, eur("100.00"));

        assertRefused(Reason.PAYMENT_NEGATIVE, () -> debts.addTerms(loan.id(), null, JAN_1.plusDays(1), 2_000, eur("-1.00")));
        assertRefused(Reason.PAUSE_NOT_GENERAL, () -> debts.addTerms(general.id(), null, JAN_1.plusDays(1), 5_000, Money.zero()));
        assertRefused(Reason.DATE_TAKEN, () -> debts.addTerms(loan.id(), null, JAN_1, 2_500, eur("90.00")));
        assertRefused(Reason.DATE_REQUIRED, () -> debts.addTerms(loan.id(), null, null, 2_500, eur("90.00")));
        assertRefused(Reason.KIND_REQUIRED, () -> debts.addTerms(accounts.addManual("New loan", Scope.PRIVATE, Kind.DEBT, "").id(), null, JAN_1, 1, eur("1.00")));
        assertRefused(Reason.ARCHIVED, () -> debts.addTerms(archived.id(), DebtKind.GENERAL, JAN_1, 1_000, eur("1.00")));
        assertRefused(Reason.NOT_DEBT, () -> debts.addTerms(savings.id(), DebtKind.GENERAL, JAN_1, 1_000, eur("1.00")));
        assertRefused(Reason.BOOKKEEPING, () -> debts.addTerms(bookkeeping.id(), DebtKind.GENERAL, JAN_1, 1_000, eur("1.00")));
        assertRefused(Reason.NOT_FOUND, () -> debts.addTerms(9_999, DebtKind.GENERAL, JAN_1, 1_000, eur("1.00")));
        assertThat(debts.terms(loan.id())).hasSize(1);
        assertThat(debts.kind(savings.id())).isEmpty();
    }

    @Test
    void aRefusedFirstTermsStoreNoKindEither() {
        Account fresh = accounts.addManual("Fresh loan", Scope.PRIVATE, Kind.DEBT, "");

        assertRefused(Reason.PAUSE_NOT_GENERAL, () -> debts.addTerms(fresh.id(), DebtKind.GENERAL, JAN_1, 1_000, Money.zero()));

        assertThat(debts.kind(fresh.id())).isEmpty();
        assertThat(debts.storedDebts()).isEmpty();
    }

    @Test
    void theKindCannotChangeToGeneralWhileAPauseIsEnteredButToStudentAlwaysCan() {
        debts.addTerms(loan.id(), DebtKind.STUDENT, JAN_1, 2_000, eur("100.00"));
        DebtTerms pause = debts.addTerms(loan.id(), null, JAN_1.plusMonths(3), 2_000, Money.zero());

        assertRefused(Reason.KIND_HAS_PAUSE, () -> debts.setKind(loan.id(), DebtKind.GENERAL));
        assertThat(debts.kind(loan.id())).contains(DebtKind.STUDENT);

        debts.removeTerms(loan.id(), pause.id());
        debts.setKind(loan.id(), DebtKind.GENERAL);
        assertThat(debts.kind(loan.id())).contains(DebtKind.GENERAL);
        debts.setKind(loan.id(), DebtKind.STUDENT);
        assertThat(debts.kind(loan.id())).contains(DebtKind.STUDENT);
        assertRefused(Reason.KIND_REQUIRED, () -> debts.setKind(loan.id(), null));
    }

    @Test
    void aGeneralLoanCannotBeCorrectedToAPause() {
        DebtTerms terms = debts.addTerms(loan.id(), DebtKind.GENERAL, JAN_1, 2_000, eur("100.00"));

        assertRefused(Reason.PAUSE_NOT_GENERAL, () -> debts.correctTerms(loan.id(), terms.id(), JAN_1, 2_000, Money.zero()));
    }

    @Test
    void termsCanBeCorrectedAndRemovedAndOnlyThroughTheirOwnAccount() {
        Account other = accounts.addManual("Other loan", Scope.PRIVATE, Kind.DEBT, "");
        DebtTerms first = debts.addTerms(loan.id(), DebtKind.STUDENT, JAN_1, 2_000, eur("100.00"));
        DebtTerms second = debts.addTerms(loan.id(), null, JAN_1.plusMonths(6), 3_000, eur("100.00"));

        DebtTerms corrected = debts.correctTerms(loan.id(), first.id(), JAN_1.plusDays(1), 2_100, eur("110.00"));
        assertThat(corrected.rateThousandths()).isEqualTo(2_100);
        assertThat(corrected.payment().cents()).isEqualTo(11_000);
        assertThat(corrected.appliesFrom()).isEqualTo(JAN_1.plusDays(1));
        assertRefused(Reason.DATE_TAKEN, () -> debts.correctTerms(loan.id(), first.id(), second.appliesFrom(), 2_100, eur("110.00")));
        debts.correctTerms(loan.id(), second.id(), second.appliesFrom(), 3_500, eur("100.00")); // the same day is its own

        assertRefused(Reason.NOT_FOUND, () -> debts.getTerms(other.id(), first.id()));
        assertRefused(Reason.NOT_FOUND, () -> debts.correctTerms(other.id(), first.id(), JAN_1, 1, eur("1.00")));
        assertRefused(Reason.NOT_FOUND, () -> debts.removeTerms(other.id(), first.id()));
        assertThat(debts.terms(loan.id())).hasSize(2);

        debts.removeTerms(loan.id(), first.id());
        assertThat(debts.terms(loan.id())).extracting(DebtTerms::id).containsExactly(second.id());
        assertThat(debts.kind(loan.id())).as("the kind stays when every terms row is gone").contains(DebtKind.STUDENT);
    }

    @Test
    void aDebtWithTermsCannotChangeKindButOneWithoutCan() {
        Account plain = accounts.addManual("Plain loan", Scope.PRIVATE, Kind.DEBT, "");
        debts.addTerms(loan.id(), DebtKind.STUDENT, JAN_1, 2_000, eur("100.00"));

        assertThatThrownBy(() -> accounts.update(loan.id(), "Student loan", Scope.PRIVATE, Kind.SAVINGS, ""))
                .isInstanceOfSatisfying(AccountException.class, e -> assertThat(e.reason()).isEqualTo(AccountException.Reason.KIND_CHANGE_HAS_TERMS));
        assertThat(accounts.get(loan.id()).kind()).isEqualTo(Kind.DEBT);
        assertThat(accounts.update(loan.id(), "Renamed", Scope.PRIVATE, Kind.DEBT, "").name()).isEqualTo("Renamed");
        assertThat(accounts.update(plain.id(), "Plain loan", Scope.PRIVATE, Kind.SAVINGS, "").kind()).isEqualTo(Kind.SAVINGS);
    }

    @Test
    void aDebtWhoseTermsAreAllRemovedKeepsItsKindAndSoCannotLeaveTheDebtKind() {
        DebtTerms terms = debts.addTerms(loan.id(), DebtKind.GENERAL, JAN_1, 2_000, eur("100.00"));
        debts.removeTerms(loan.id(), terms.id());

        assertThatThrownBy(() -> accounts.update(loan.id(), "Student loan", Scope.PRIVATE, Kind.SAVINGS, ""))
                .isInstanceOfSatisfying(AccountException.class, e -> assertThat(e.reason()).isEqualTo(AccountException.Reason.KIND_CHANGE_HAS_TERMS));
        assertThat(debts.storedDebts()).hasSize(1);
    }

    @Test
    void termsBatchReadsEveryRowInIdOrderAfterTheGivenId() {
        debts.addTerms(loan.id(), DebtKind.STUDENT, JAN_1.plusMonths(2), 1_000, eur("1.00"));
        debts.addTerms(loan.id(), null, JAN_1, 2_000, eur("2.00")); // older day, later id
        debts.addTerms(loan.id(), null, JAN_1.plusMonths(4), 3_000, eur("3.00"));

        List<DebtTerms> first = debts.termsBatch(null, 2);
        List<DebtTerms> rest = debts.termsBatch(first.get(1).id(), 2);

        assertThat(first).extracting(t -> t.payment().cents()).containsExactly(100L, 200L);
        assertThat(rest).extracting(t -> t.payment().cents()).containsExactly(300L);
        assertThat(debts.termsBatch(rest.get(0).id(), 2)).isEmpty();
        assertThat(debts.storedDebts()).extracting(StoredDebt::accountId).containsExactly(loan.id());
    }

    @Test
    void everyReasonHasAMessageAndTheErrorMessageNeverHoldsAValue() throws IOException {
        Properties messages = new Properties();
        try (InputStream in = getClass().getResourceAsStream("/messages.properties")) {
            messages.load(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
        }
        for (Reason reason : Reason.values()) {
            assertThat(messages).as(reason.name()).containsKey("error.debt." + reason.name().toLowerCase(Locale.ROOT));
        }
        assertThat(messages).containsKey("error.account.kind_change_has_terms");
        assertThatThrownBy(() -> debts.addTerms(loan.id(), DebtKind.STUDENT, JAN_1, 2_000, eur("12345.67").negate()))
                .hasMessageNotContaining("12345").hasMessageContaining("PAYMENT_NEGATIVE");
    }

    private static void assertRefused(Reason reason, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(DebtException.class, e -> assertThat(e.reason()).isEqualTo(reason));
    }
}
