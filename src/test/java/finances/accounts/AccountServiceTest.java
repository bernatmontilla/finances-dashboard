package finances.accounts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.accounts.AccountException.Reason;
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

/** The accounts rules on a real, migrated SQLite file, without the web layer. */
class AccountServiceTest {

    private static final Clock NOW = Clock.fixed(Instant.parse("2026-06-15T10:00:00Z"), ZoneOffset.UTC);
    private static final LocalDate TODAY = LocalDate.of(2026, 6, 15);

    private static final String PRIVATE_IBAN = "NL51XMPL0000000001";
    private static final String SAVINGS_IBAN = "NL24XMPL0000000002";

    private AccountService accounts;
    private JdbcClient jdbc;

    @BeforeEach
    void open(@TempDir Path folder) {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + folder.resolve("finances.db"));
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(dataSource);
        accounts = new AccountService(jdbc, NOW);
    }

    private static Money eur(String typed) {
        return Money.parse(typed);
    }

    @Test
    void dailyHistoryGivesTheLastRowOfEachDayOldestFirstAndKeepsAnArchivedAccountsDays() {
        Account saving = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, SAVINGS_IBAN);
        accounts.addBalance(saving.id(), Money.eur(30_000), TODAY.minusDays(1));
        accounts.addBalance(saving.id(), Money.eur(10_000), TODAY.minusDays(20));
        accounts.addBalance(saving.id(), Money.eur(11_000), TODAY.minusDays(20)); // typed later on the same day: it counts
        accounts.addBankBalance(saving.id(), Money.eur(12_000), TODAY.minusDays(20), "CLBD", Instant.parse("2026-05-26T08:00:00Z"),
                AsOfBasis.BANK_TIME); // a bank row on the same day, stored last: it wins

        assertThat(accounts.dailyHistory(saving.id())).extracting(BalanceEntry::date, e -> e.amount().cents())
                .containsExactly(org.assertj.core.groups.Tuple.tuple(TODAY.minusDays(20), 12_000L),
                        org.assertj.core.groups.Tuple.tuple(TODAY.minusDays(1), 30_000L));

        accounts.archive(saving.id());
        assertThat(accounts.dailyHistory(saving.id())).hasSize(2);
        assertThat(accounts.dailyHistory(accounts.addManual("Empty", Scope.PRIVATE, Kind.CURRENT, "").id())).isEmpty();
    }

    // ----- a bank account shows the bank's figure (code review of December 2026)

    private void bankReports(Account account, long cents, LocalDate day) {
        accounts.addBankBalance(account.id(), Money.eur(cents), day, "CLBD", null, AsOfBasis.BANK_DATE);
    }

    private Money shown(Account account) {
        Money latest = accounts.list(false).stream().filter(s -> s.account().id() == account.id()).findFirst().orElseThrow().latest().orElseThrow().amount();
        assertThat(accounts.history(account.id()).getFirst().amount()).isEqualTo(latest);
        assertThat(accounts.dailyHistory(account.id()).getLast().amount()).isEqualTo(latest);
        return latest;
    }

    @Test
    void aBalanceTypedBeforeTheBankWasLinkedDoesNotHideWhatTheBankReportsAfterwards() {
        Account current = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, PRIVATE_IBAN);
        accounts.addBalance(current.id(), Money.eur(8_000), TODAY.minusDays(9));
        accounts.addBalance(current.id(), Money.eur(10_000), TODAY);
        accounts.attachToBank(current.id());
        assertThat(shown(current)).isEqualTo(Money.eur(10_000)); // nothing from the bank yet

        bankReports(current, 12_300, TODAY.minusDays(1));

        assertThat(shown(current)).isEqualTo(Money.eur(12_300));
        // Nothing typed is lost: it stays in the list, right after the bank's figure.
        assertThat(accounts.history(current.id())).extracting(e -> e.amount().cents()).containsExactly(12_300L, 10_000L, 8_000L);

        // Once the bank reaches that day the typed one is an ordinary earlier day again.
        jdbc.sql("update balance set balance_date = ? where amount_cents = 10000").param(TODAY.minusDays(1).toString()).update();
        jdbc.sql("update balance set balance_date = ? where amount_cents = 12300").param(TODAY.minusDays(2).toString()).update();
        bankReports(current, 12_400, TODAY);
        assertThat(shown(current)).isEqualTo(Money.eur(12_400));
        assertThat(accounts.dailyHistory(current.id())).extracting(e -> e.amount().cents())
                .containsExactly(8_000L, 12_300L, 10_000L, 12_400L);
    }

    @Test
    void aBalanceTypedWhileTheBankWasDetachedCountsUntilTheBankReportsAgainAlsoTheSameFigure() {
        Account current = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, PRIVATE_IBAN);
        accounts.attachToBank(current.id());
        bankReports(current, 12_300, TODAY.minusDays(5));
        accounts.detachFromBank(current.id());
        accounts.addBalance(current.id(), Money.eur(10_000), TODAY.minusDays(1));
        assertThat(shown(current)).isEqualTo(Money.eur(10_000));
        accounts.attachToBank(current.id());
        assertThat(shown(current)).isEqualTo(Money.eur(10_000));

        bankReports(current, 12_300, TODAY.minusDays(5)); // nothing changed at the bank since
        assertThat(shown(current)).isEqualTo(Money.eur(12_300));
        int rows = accounts.history(current.id()).size();
        bankReports(current, 12_300, TODAY.minusDays(5));
        assertThat(accounts.history(current.id())).hasSize(rows); // read twice, stored once

        accounts.detachFromBank(current.id());
        assertThat(shown(current)).isEqualTo(Money.eur(10_000)); // by hand again: the newest date
    }

    @Test
    void aBalanceTypedForTheVeryDayOfTheBanksFigureDoesNotHideThatFigureWhenTheBankRepeatsIt() {
        Account current = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, PRIVATE_IBAN);
        accounts.attachToBank(current.id());
        bankReports(current, 12_300, TODAY.minusDays(5));
        accounts.detachFromBank(current.id());
        accounts.addBalance(current.id(), Money.eur(10_000), TODAY.minusDays(5));
        accounts.attachToBank(current.id());
        assertThat(shown(current)).isEqualTo(Money.eur(10_000));

        bankReports(current, 12_300, TODAY.minusDays(5));

        assertThat(shown(current)).isEqualTo(Money.eur(12_300));
    }

    @Test
    void thinningKeepsTheLastBankRowOfEachOlderDayAndNothingTheOwnerEnteredAndIsRepeatable() {
        Account current = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, PRIVATE_IBAN);
        Instant at = Instant.parse("2026-06-07T08:00:00Z");
        LocalDate old = TODAY.minusDays(8);
        for (long cents : new long[] {100, 200, 300}) {
            accounts.addBankBalance(current.id(), Money.eur(cents), old, "CLBD", at.plusSeconds(cents), AsOfBasis.BANK_TIME);
        }
        accounts.addBalance(current.id(), Money.eur(999), old); // typed, same old day: never touched
        accounts.addBankBalance(current.id(), Money.eur(400), TODAY, "CLBD", at, AsOfBasis.FETCHED);
        accounts.addBankBalance(current.id(), Money.eur(500), TODAY, "CLBD", at, AsOfBasis.FETCHED);
        BankBalanceInfo newestBefore = accounts.latestBankBalance(current.id()).orElseThrow();
        jdbc.sql("update account set source = 'bank' where id = ?").param(current.id()).update(); // a bank feeds it now

        assertThat(accounts.thinBankBalances(TODAY.minusDays(7))).isEqualTo(2);

        assertThat(accounts.history(current.id())).extracting(e -> e.amount().cents()).containsExactly(500L, 400L, 999L, 300L);
        assertThat(accounts.latestBankBalance(current.id())).contains(newestBefore);
        assertThat(accounts.thinBankBalances(TODAY.minusDays(7))).isZero();
    }

    @Test
    void thinningNeverTakesABalanceTheOwnerCorrectedOrOneOfAnAccountNoBankFeeds() {
        Account detached = accounts.addManual("Was linked", Scope.PRIVATE, Kind.CURRENT, PRIVATE_IBAN);
        Instant at = Instant.parse("2026-06-07T08:00:00Z");
        LocalDate old = TODAY.minusDays(9);
        accounts.addBankBalance(detached.id(), Money.eur(100), old, "CLBD", at, AsOfBasis.BANK_TIME);
        accounts.addBankBalance(detached.id(), Money.eur(200), old, "CLBD", at.plusSeconds(1), AsOfBasis.BANK_TIME);

        // No bank feeds it (it is manual): nothing of it is thinned.
        assertThat(accounts.thinBankBalances(TODAY.minusDays(7))).isZero();

        // The owner corrects the older of the two; the account is later fed by a bank again: the correction is theirs and stays.
        long lower = accounts.history(detached.id()).getLast().id();
        accounts.correctBalance(detached.id(), lower, Money.eur(150), old);
        jdbc.sql("update account set source = 'bank' where id = ?").param(detached.id()).update();

        assertThat(accounts.thinBankBalances(TODAY.minusDays(7))).isZero();
        assertThat(accounts.history(detached.id())).extracting(e -> e.amount().cents()).containsExactlyInAnyOrder(150L, 200L);
    }

    @Test
    void thinningNeverTakesABankRowStoredBeforeTheMigrationBecauseACorrectionOfThenKeptTheBankColumns() {
        Account detached = accounts.addManual("Was linked", Scope.PRIVATE, Kind.CURRENT, PRIVATE_IBAN);
        Instant at = Instant.parse("2026-06-07T08:00:00Z");
        LocalDate old = TODAY.minusDays(9);
        // Two rows of one old day, stored (and one of them corrected by the owner) before the thinning existed: the correction kept the bank columns.
        accounts.addBankBalance(detached.id(), Money.eur(100), old, "CLBD", at, AsOfBasis.BANK_TIME);
        accounts.addBankBalance(detached.id(), Money.eur(200), old, "CLBD", at.plusSeconds(1), AsOfBasis.BANK_TIME);
        jdbc.sql("update balance set amount_cents = 150 where account_id = ? and amount_cents = 100").param(detached.id()).update();
        jdbc.sql("update balance_thinning_floor set balance_id = (select max(id) from balance)").update(); // the migration has run
        jdbc.sql("update account set source = 'bank' where id = ?").param(detached.id()).update(); // attached again

        assertThat(accounts.thinBankBalances(TODAY.minusDays(7))).isZero();
        assertThat(accounts.history(detached.id())).extracting(e -> e.amount().cents()).containsExactlyInAnyOrder(150L, 200L);

        // Rows a bank brings after the migration are thinned as before.
        accounts.addBankBalance(detached.id(), Money.eur(300), old, "CLBD", at.plusSeconds(2), AsOfBasis.BANK_TIME);
        accounts.addBankBalance(detached.id(), Money.eur(400), old, "CLBD", at.plusSeconds(3), AsOfBasis.BANK_TIME);
        assertThat(accounts.thinBankBalances(TODAY.minusDays(7))).isEqualTo(1);
        assertThat(accounts.history(detached.id())).extracting(e -> e.amount().cents()).containsExactlyInAnyOrder(150L, 200L, 400L);
    }

    @Test
    void balanceBatchReadsEveryRowInIdOrderAfterTheGivenIdWithTheBankFieldsOnlyWhereTheyExist() {
        Account current = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        Instant at = Instant.parse("2026-06-15T08:00:00Z");
        accounts.addBalance(current.id(), Money.eur(123456), TODAY.minusDays(2));
        accounts.addBankBalance(current.id(), Money.eur(200000), TODAY, "CLBD", at, AsOfBasis.BANK_TIME);
        accounts.addBankBalance(current.id(), Money.eur(210000), TODAY, "ITAV", at, AsOfBasis.BANK_DATE);

        List<StoredBalance> all = accounts.balanceBatch(null, 100);

        assertThat(all).extracting(StoredBalance::id).isSorted().hasSize(3);
        assertThat(all.get(0).type()).isNull();
        assertThat(all.get(0).asOf()).isNull();
        assertThat(all.get(0).basis()).isNull();
        assertThat(all.get(0).amount()).isEqualTo(Money.eur(123456));
        assertThat(all.get(1).type()).isEqualTo("CLBD");
        assertThat(all.get(1).asOf()).isEqualTo(at);
        assertThat(all.get(1).basis()).isEqualTo(AsOfBasis.BANK_TIME);
        assertThat(all.get(2).asOf()).as("a bank date has no moment").isNull();
        assertThat(all.get(2).basis()).isEqualTo(AsOfBasis.BANK_DATE);

        List<StoredBalance> first = accounts.balanceBatch(null, 2);
        List<StoredBalance> rest = accounts.balanceBatch(first.get(1).id(), 2);
        assertThat(first).hasSize(2);
        assertThat(rest).extracting(StoredBalance::id).containsExactly(all.get(2).id());
        assertThat(accounts.balanceBatch(all.get(2).id(), 2)).isEmpty();
    }

    @Test
    void addsAManualAccountAndShowsItWithoutABalanceYet() {
        Account account = accounts.addManual("  Everyday  ", Scope.PRIVATE, Kind.CURRENT, "NL51 xmpl 0000 0000 01");

        assertThat(account.name()).isEqualTo("Everyday");
        assertThat(account.iban()).isEqualTo(PRIVATE_IBAN);
        assertThat(account.source()).isEqualTo(Source.MANUAL);
        assertThat(account.archived()).isFalse();
        assertThat(accounts.list(false)).singleElement().satisfies(summary -> {
            assertThat(summary.account()).isEqualTo(account);
            assertThat(summary.latest()).isEmpty();
        });
    }

    @Test
    void entersThreeBalancesCorrectsOneAndSeesTheHistoryAndTheLatest() {
        Account account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, PRIVATE_IBAN);
        BalanceEntry first = accounts.addBalance(account.id(), eur("100,00"), TODAY.minusDays(20));
        BalanceEntry second = accounts.addBalance(account.id(), eur("1.234,56"), TODAY.minusDays(10));
        BalanceEntry third = accounts.addBalance(account.id(), eur("-12,34"), TODAY);

        assertThat(accounts.history(account.id())).extracting(BalanceEntry::id)
                .containsExactly(third.id(), second.id(), first.id());
        assertThat(accounts.list(false).getFirst().latest()).hasValueSatisfying(latest -> {
            assertThat(latest.amount()).isEqualTo(Money.eur(-1234));
            assertThat(latest.date()).isEqualTo(TODAY);
        });

        BalanceEntry corrected = accounts.correctBalance(account.id(), second.id(), eur("1.300,00"), TODAY.minusDays(9));

        assertThat(corrected.id()).isEqualTo(second.id());
        assertThat(corrected.amount()).isEqualTo(Money.eur(130000));
        assertThat(corrected.date()).isEqualTo(TODAY.minusDays(9));
        assertThat(accounts.history(account.id())).extracting(BalanceEntry::amount)
                .containsExactly(Money.eur(-1234), Money.eur(130000), Money.eur(10000));
    }

    @Test
    void theLatestBalanceIsTheOneWithTheNewestDateNotTheLastTyped() {
        Account account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        accounts.addBalance(account.id(), eur("500"), TODAY);
        accounts.addBalance(account.id(), eur("400"), TODAY.minusDays(30));

        assertThat(accounts.list(false).getFirst().latest().orElseThrow().amount()).isEqualTo(Money.eur(50000));
    }

    @Test
    void twoBalancesOnTheSameDayBothAreKeptAndTheLastTypedIsTheLatest() {
        Account account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        accounts.addBalance(account.id(), eur("10"), TODAY);
        accounts.addBalance(account.id(), eur("20"), TODAY);

        assertThat(accounts.history(account.id())).hasSize(2);
        assertThat(accounts.list(false).getFirst().latest().orElseThrow().amount()).isEqualTo(Money.eur(2000));
    }

    @Test
    void removesABalanceEntry() {
        Account account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        BalanceEntry first = accounts.addBalance(account.id(), eur("10"), TODAY.minusDays(1));
        BalanceEntry second = accounts.addBalance(account.id(), eur("20"), TODAY);

        accounts.removeBalance(account.id(), second.id());

        assertThat(accounts.history(account.id())).extracting(BalanceEntry::id).containsExactly(first.id());
        assertThat(accounts.list(false).getFirst().latest().orElseThrow().id()).isEqualTo(first.id());
    }

    @Test
    void aBalanceInTheFutureIsRefusedOnEntryAndOnCorrection() {
        Account account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        BalanceEntry entry = accounts.addBalance(account.id(), eur("10"), TODAY);

        assertRefused(Reason.DATE_IN_FUTURE, () -> accounts.addBalance(account.id(), eur("10"), TODAY.plusDays(1)));
        assertRefused(Reason.DATE_IN_FUTURE, () -> accounts.correctBalance(account.id(), entry.id(), eur("10"), TODAY.plusDays(1)));
        assertRefused(Reason.DATE_REQUIRED, () -> accounts.addBalance(account.id(), eur("10"), null));
        assertThat(accounts.history(account.id())).hasSize(1);
        assertThat(accounts.addBalance(account.id(), eur("10"), TODAY)).isNotNull();
    }

    @Test
    void refusesTheSameIbanTwiceButNotTheSameNameTwice() {
        accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, PRIVATE_IBAN);

        assertRefused(Reason.IBAN_DUPLICATE, () -> accounts.addManual("Other", Scope.PRIVATE, Kind.CURRENT, "nl51xmpl0000000001"));
        assertThat(accounts.addManual("Everyday", Scope.BUSINESS, Kind.CURRENT, null)).isNotNull();
        assertThat(accounts.addManual("Everyday", Scope.BUSINESS, Kind.CURRENT, null)).isNotNull();
        assertThat(accounts.list(false)).hasSize(3);
    }

    private void ownIbanEntry(String iban) {
        jdbc.sql("insert into own_iban (iban, name, scope, created_at) values (?, 'Old savings', 'private', '2026-06-01T10:00:00Z')").param(iban).update();
    }

    @Test
    void aNewAccountCannotTakeAnIbanThatIsOnTheOwnIbansListAndNothingIsStored() {
        ownIbanEntry(SAVINGS_IBAN);

        assertRefused(Reason.IBAN_OWN_ENTRY, () -> accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "nl24 xmpl 0000 0000 02"));
        assertRefused(Reason.IBAN_OWN_ENTRY, () -> accounts.add("Savings", Scope.PRIVATE, Kind.SAVINGS, SAVINGS_IBAN, Source.CSV));

        assertThat(accounts.list(true)).isEmpty();
        assertThat(jdbc.sql("select count(*) from own_iban").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void anAccountCannotBeEditedToAnIbanOnTheOwnIbansListButKeepsOneItHasAlready() {
        Account account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, PRIVATE_IBAN);
        ownIbanEntry(SAVINGS_IBAN);

        assertRefused(Reason.IBAN_OWN_ENTRY, () -> accounts.update(account.id(), "Everyday", Scope.PRIVATE, Kind.CURRENT, SAVINGS_IBAN));
        assertThat(accounts.get(account.id()).iban()).isEqualTo(PRIVATE_IBAN);

        // The entry of the account's own IBAN (a bank link gave it after the entry was made, #149): the account can still be edited.
        ownIbanEntry(PRIVATE_IBAN);
        Account renamed = accounts.update(account.id(), "Daily", Scope.PRIVATE, Kind.CURRENT, "nl51 xmpl 0000 0000 01");
        assertThat(renamed.name()).isEqualTo("Daily");
        assertThat(renamed.iban()).isEqualTo(PRIVATE_IBAN);
    }

    @Test
    void anAccountFromABankIsNeverRefusedForAnEntryAndRemovingTheEntryFreesTheIban() {
        ownIbanEntry(SAVINGS_IBAN);

        assertThat(accounts.addFromBank("Savings", Scope.PRIVATE, Kind.SAVINGS, SAVINGS_IBAN).iban()).isEqualTo(SAVINGS_IBAN);

        jdbc.sql("delete from own_iban").update();
        assertThat(accounts.addManual("Other", Scope.PRIVATE, Kind.CURRENT, PRIVATE_IBAN).iban()).isEqualTo(PRIVATE_IBAN);
        ownIbanEntry("NL67XMPL0000000004");
        jdbc.sql("delete from own_iban").update();
        assertThat(accounts.addManual("Loan", Scope.PRIVATE, Kind.CURRENT, "NL67XMPL0000000004").iban()).isEqualTo("NL67XMPL0000000004");
    }

    @Test
    void anArchivedAccountStillHoldsItsIban() {
        Account account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, PRIVATE_IBAN);
        accounts.archive(account.id());

        assertRefused(Reason.IBAN_DUPLICATE, () -> accounts.addManual("Again", Scope.PRIVATE, Kind.CURRENT, PRIVATE_IBAN));
    }

    @Test
    void renamingAnAccountKeepingItsOwnIbanIsFine() {
        Account account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, PRIVATE_IBAN);
        Account other = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, SAVINGS_IBAN);

        Account renamed = accounts.update(account.id(), "Daily", Scope.BUSINESS, Kind.SAVINGS, PRIVATE_IBAN);

        assertThat(renamed.name()).isEqualTo("Daily");
        assertThat(renamed.scope()).isEqualTo(Scope.BUSINESS);
        assertThat(renamed.kind()).isEqualTo(Kind.SAVINGS);
        assertRefused(Reason.IBAN_DUPLICATE, () -> accounts.update(other.id(), "Savings", Scope.PRIVATE, Kind.SAVINGS, PRIVATE_IBAN));
    }

    @Test
    void archivingHidesTheAccountFromTheActiveListAndKeepsItsHistory() {
        Account account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        accounts.addBalance(account.id(), eur("10"), TODAY);

        accounts.archive(account.id());

        assertThat(accounts.list(false)).isEmpty();
        assertThat(accounts.list(true)).singleElement().satisfies(summary -> {
            assertThat(summary.account().archived()).isTrue();
            assertThat(summary.latest()).isPresent();
        });
        assertThat(accounts.history(account.id())).hasSize(1);
        assertRefused(Reason.ARCHIVED, () -> accounts.addBalance(account.id(), eur("20"), TODAY));

        accounts.unarchive(account.id());

        assertThat(accounts.list(false)).hasSize(1);
        assertThat(accounts.addBalance(account.id(), eur("20"), TODAY)).isNotNull();
    }

    @Test
    void thereIsNoWayToDeleteAnAccount() {
        assertThat(AccountService.class.getMethods()).extracting(method -> method.getName())
                .noneMatch(name -> name.startsWith("delete") || name.equals("remove"));
    }

    @Test
    void aDebtIsTheAmountOwedAndCannotBeNegative() {
        Account debt = accounts.addManual("Loan", Scope.PRIVATE, Kind.DEBT, null);

        assertThat(accounts.addBalance(debt.id(), eur("5.000,00"), TODAY).amount()).isEqualTo(Money.eur(500000));
        assertRefused(Reason.DEBT_NEGATIVE, () -> accounts.addBalance(debt.id(), eur("-5"), TODAY));
    }

    @Test
    void anAccountWithBalancesCannotMoveAcrossTheDebtLineInEitherDirection() {
        Account current = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        Account debt = accounts.addManual("Loan", Scope.PRIVATE, Kind.DEBT, null);
        accounts.addBalance(current.id(), eur("500"), TODAY);
        accounts.addBalance(debt.id(), eur("500"), TODAY);

        assertRefused(Reason.KIND_CHANGE_HAS_BALANCES, () -> accounts.update(current.id(), "Everyday", Scope.PRIVATE, Kind.DEBT, null));
        assertRefused(Reason.KIND_CHANGE_HAS_BALANCES, () -> accounts.update(debt.id(), "Loan", Scope.PRIVATE, Kind.CURRENT, null));
        assertThat(accounts.get(current.id()).kind()).isEqualTo(Kind.CURRENT);
        assertThat(accounts.get(debt.id()).kind()).isEqualTo(Kind.DEBT);
        // Other kind changes keep working, and an account without balances may become a debt.
        assertThat(accounts.update(current.id(), "Everyday", Scope.PRIVATE, Kind.SAVINGS, null).kind()).isEqualTo(Kind.SAVINGS);
        Account empty = accounts.addManual("Empty", Scope.PRIVATE, Kind.CURRENT, null);
        assertThat(accounts.update(empty.id(), "Empty", Scope.PRIVATE, Kind.DEBT, null).kind()).isEqualTo(Kind.DEBT);
    }

    @Test
    void balancesOfAnotherAccountCannotBeTouchedThroughThisOne() {
        Account one = accounts.addManual("One", Scope.PRIVATE, Kind.CURRENT, null);
        Account two = accounts.addManual("Two", Scope.PRIVATE, Kind.CURRENT, null);
        BalanceEntry entry = accounts.addBalance(two.id(), eur("10"), TODAY);

        assertRefused(Reason.NOT_FOUND, () -> accounts.correctBalance(one.id(), entry.id(), eur("99"), TODAY));
        assertRefused(Reason.NOT_FOUND, () -> accounts.removeBalance(one.id(), entry.id()));
        assertThat(accounts.history(two.id())).hasSize(1);
    }

    @Test
    void balancesCanOnlyBeTypedInForAManualAccount() {
        jdbc.sql("insert into account (name, scope, kind, source, created_at) values ('Bank', 'private', 'current', 'bank', '2026-06-01T00:00:00Z')").update();
        long id = jdbc.sql("select id from account").query(Long.class).single();

        assertRefused(Reason.NOT_MANUAL, () -> accounts.addBalance(id, eur("10"), TODAY));
    }

    @Test
    void refusesABadNameBadIbanAndUnknownAccount() {
        assertRefused(Reason.NAME_REQUIRED, () -> accounts.addManual("   ", Scope.PRIVATE, Kind.CURRENT, null));
        assertRefused(Reason.NAME_REQUIRED, () -> accounts.addManual(null, Scope.PRIVATE, Kind.CURRENT, null));
        assertRefused(Reason.NAME_TOO_LONG, () -> accounts.addManual("x".repeat(101), Scope.PRIVATE, Kind.CURRENT, null));
        assertRefused(Reason.IBAN_INVALID, () -> accounts.addManual("A", Scope.PRIVATE, Kind.CURRENT, "not an iban"));
        assertRefused(Reason.NOT_FOUND, () -> accounts.get(999));
        assertRefused(Reason.NOT_FOUND, () -> accounts.addBalance(999, eur("1"), TODAY));
        assertRefused(Reason.INVALID_SCOPE, () -> Scope.parse("shared"));
        assertRefused(Reason.INVALID_KIND, () -> Kind.parse("cash"));
        assertThat(accounts.list(false)).isEmpty();
    }

    @Test
    void listsByScopeThenKindThenName() {
        accounts.addManual("Zed", Scope.PRIVATE, Kind.CURRENT, null);
        accounts.addManual("alpha", Scope.PRIVATE, Kind.CURRENT, null);
        accounts.addManual("Loan", Scope.PRIVATE, Kind.DEBT, null);
        accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, null);
        accounts.addManual("Shop", Scope.BUSINESS, Kind.CURRENT, null);

        List<String> names = accounts.list(false).stream().map(s -> s.account().name()).toList();

        assertThat(names).containsExactly("alpha", "Zed", "Savings", "Loan", "Shop");
    }

    @Test
    void theSchemaItselfRefusesAnotherCurrencyAndASecondIban() {
        Account account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, PRIVATE_IBAN);

        assertThatThrownBy(() -> jdbc.sql("insert into balance (account_id, amount_cents, currency, balance_date, entered_at) values (?, 1, 'USD', '2026-06-01', '2026-06-01T00:00:00Z')")
                .param(account.id()).update()).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> jdbc.sql("insert into account (name, scope, kind, source, iban, created_at) values ('X', 'private', 'current', 'manual', ?, '2026-06-01T00:00:00Z')")
                .param(PRIVATE_IBAN).update()).isInstanceOf(Exception.class);
    }

    private static void assertRefused(Reason reason, Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(AccountException.class)
                .satisfies(e -> assertThat(((AccountException) e).reason()).isEqualTo(reason));
    }

    // ----- balances from a bank (issue #10)

    @Test
    void aBankBalanceKeepsItsSignOnACurrentAccountAndIsTheAmountOwedOnADebt() {
        Account current = accounts.addFromBank("Everyday", Scope.PRIVATE, Kind.CURRENT, PRIVATE_IBAN);
        Account loan = accounts.addFromBank("Loan", Scope.PRIVATE, Kind.DEBT, null);
        Instant at = Instant.parse("2026-06-15T08:00:00Z");

        accounts.addBankBalance(current.id(), Money.eur(-12345), TODAY, "CLBD", at, AsOfBasis.BANK_TIME);
        accounts.addBankBalance(loan.id(), Money.eur(-500000), TODAY, "CLBD", at, AsOfBasis.BANK_TIME);

        assertThat(accounts.latestBankBalance(current.id()).orElseThrow().amount()).isEqualTo(Money.eur(-12345));
        assertThat(accounts.latestBankBalance(loan.id()).orElseThrow().amount()).as("owed, not negative").isEqualTo(Money.eur(500000));
        assertThat(accounts.get(current.id()).source()).isEqualTo(Source.BANK);
    }

    @Test
    void theSameBankBalanceIsNotStoredTwiceButAFetchedOneAlwaysIsAndManualBalancesAreUntouched() {
        Account account = accounts.addFromBank("Everyday", Scope.PRIVATE, Kind.CURRENT, PRIVATE_IBAN);
        Instant at = Instant.parse("2026-06-15T08:00:00Z");

        assertThat(accounts.addBankBalance(account.id(), Money.eur(1000), TODAY, "CLBD", at, AsOfBasis.BANK_TIME)).isTrue();
        assertThat(accounts.addBankBalance(account.id(), Money.eur(1000), TODAY, "CLBD", at, AsOfBasis.BANK_TIME)).isFalse();
        assertThat(accounts.addBankBalance(account.id(), Money.eur(1000), TODAY, "CLBD", at.plusSeconds(60), AsOfBasis.BANK_TIME)).isTrue();
        assertThat(accounts.addBankBalance(account.id(), Money.eur(1000), TODAY, "CLBD", at, AsOfBasis.FETCHED)).isTrue();
        assertThat(accounts.addBankBalance(account.id(), Money.eur(1000), TODAY, "CLBD", at, AsOfBasis.FETCHED)).isTrue();
        assertThat(accounts.latestBankBalance(account.id()).orElseThrow().basis()).isEqualTo(AsOfBasis.FETCHED);

        Account manual = accounts.addManual("By hand", Scope.PRIVATE, Kind.SAVINGS, null);
        accounts.addBalance(manual.id(), Money.eur(5), TODAY);
        assertThat(accounts.latestBankBalance(manual.id())).as("a manual balance has no bank type").isEmpty();
        assertThat(accounts.history(manual.id())).singleElement().satisfies(e -> assertThat(e.amount()).isEqualTo(Money.eur(5)));
    }

    @Test
    void anAccountThatAlreadyHasABankLinkCannotBeAttachedAgainAndUnlinkingMakesItManual() {
        Account account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);

        accounts.attachToBank(account.id());
        assertThatThrownBy(() -> accounts.attachToBank(account.id()))
                .satisfies(e -> assertThat(((AccountException) e).reason()).isEqualTo(Reason.ALREADY_BANK));
        accounts.detachFromBank(account.id());

        assertThat(accounts.get(account.id()).source()).isEqualTo(Source.MANUAL);
    }

    @Test
    void importedDaysAreAddedOnlyWhereTheHistoryHasNoEntryOnThatDate() {
        Account csv = accounts.addCsv("Imported", Scope.PRIVATE, Kind.CURRENT, null);
        accounts.addBalance(csv.id(), Money.eur(50), LocalDate.of(2026, 6, 2));
        List<ImportedBalances.Day> days = List.of(new ImportedBalances.Day(Money.eur(10), LocalDate.of(2026, 6, 1)),
                new ImportedBalances.Day(Money.eur(20), LocalDate.of(2026, 6, 2)),
                new ImportedBalances.Day(Money.eur(30), LocalDate.of(2026, 6, 3)));

        ImportedBalances first = accounts.recordImportedBalances(csv.id(), days);
        assertThat(first).isEqualTo(new ImportedBalances(ImportedBalance.UPDATED, 2, 1));
        assertThat(accounts.dailyHistory(csv.id())).extracting(e -> e.amount().cents()).containsExactly(10L, 50L, 30L);

        assertThat(accounts.recordImportedBalances(csv.id(), days)).isEqualTo(new ImportedBalances(ImportedBalance.UNCHANGED, 0, 3));

        List<ImportedBalances.Day> other = List.of(new ImportedBalances.Day(Money.eur(31), LocalDate.of(2026, 6, 3)));
        assertThat(accounts.recordImportedBalances(csv.id(), other)).isEqualTo(new ImportedBalances(ImportedBalance.OLDER, 0, 1));
        assertThat(accounts.history(csv.id())).hasSize(3);
    }

    @Test
    void importedDaysAreRefusedAsAWholeWhenOneIsInTheFutureOrNegativeOnADebt() {
        Account csv = accounts.addCsv("Imported", Scope.PRIVATE, Kind.CURRENT, null);
        Account debt = accounts.addCsv("Loan", Scope.PRIVATE, Kind.DEBT, null);

        assertThat(accounts.recordImportedBalances(csv.id(), List.of(new ImportedBalances.Day(Money.eur(1), LocalDate.of(2026, 6, 1)),
                new ImportedBalances.Day(Money.eur(2), TODAY.plusDays(1))))).isEqualTo(new ImportedBalances(ImportedBalance.REFUSED, 0, 0));
        assertThat(accounts.recordImportedBalances(debt.id(), List.of(new ImportedBalances.Day(Money.eur(1), LocalDate.of(2026, 6, 1)),
                new ImportedBalances.Day(Money.eur(-2), LocalDate.of(2026, 6, 2))))).isEqualTo(new ImportedBalances(ImportedBalance.REFUSED, 0, 0));
        assertThat(accounts.history(csv.id())).isEmpty();
        assertThat(accounts.history(debt.id())).isEmpty();
    }

    @Test
    void archivingStoresTheDayAndUnarchivingClearsItAndArchivingAgainKeepsTheFirstDay() {
        Account account = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        Account other = accounts.addManual("Rainy day", Scope.PRIVATE, Kind.SAVINGS, null);
        assertThat(accounts.archiveDates()).isEmpty();

        accounts.archive(account.id());
        accounts.archive(account.id());

        assertThat(accounts.archiveDates()).containsOnlyKeys(account.id()).containsEntry(account.id(), LocalDate.now(NOW));
        accounts.unarchive(account.id());
        assertThat(accounts.archiveDates()).isEmpty();
        assertThat(other.id()).isNotEqualTo(account.id());
    }

    @Test
    void anAccountArchivedBeforeTheDateWasStoredHasNoDateAndNoneIsGuessed() {
        Account old = accounts.addManual("Old", Scope.PRIVATE, Kind.CURRENT, null);
        jdbc.sql("update account set archived = 1 where id = ?").param(old.id()).update();

        accounts.archive(old.id());

        assertThat(accounts.archiveDates()).as("it was archived already: its date stays none").isEmpty();
    }
}
