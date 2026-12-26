package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AsOfBasis;
import finances.accounts.BalanceEntry;
import finances.accounts.BankBalanceInfo;
import finances.money.Freshness;
import finances.money.Money;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ResourceBundle;
import org.junit.jupiter.api.Test;

/** A bank balance is never shown as more than it is (hard rule 9). */
class AccountViewsTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 26);
    private static final Instant FETCHED = Instant.parse("2026-11-26T12:00:00Z");
    private static final BalanceEntry ENTRY = new BalanceEntry(1, 1, Money.eur(123456), TODAY, FETCHED);

    private static AccountViews.BalanceView view(BankBalanceInfo bank) {
        return AccountViews.balance(ENTRY, TODAY, bank, ZoneOffset.UTC);
    }

    @Test
    void aBookedBalanceWithTheBanksOwnTimeNeedsNoNote() {
        assertThat(view(new BankBalanceInfo(Money.eur(123456), TODAY, "CLBD", FETCHED, AsOfBasis.BANK_TIME)).hasNote()).isFalse();
        assertThat(view(null).hasNote()).isFalse();
    }

    @Test
    void aTypeThatIsNotBookedSaysWhichTypeItIs() {
        AccountViews.BalanceView shown = view(new BankBalanceInfo(Money.eur(123456), TODAY, "ITAV", FETCHED, AsOfBasis.FETCHED));

        assertThat(shown.noteKey()).isEqualTo("bank.balance.note.other");
        assertThat(shown.noteArg()).isEqualTo("ITAV");
    }

    @Test
    void aBookedBalanceWithoutAnAgeFromTheBankSaysItWasFetched() {
        AccountViews.BalanceView shown = view(new BankBalanceInfo(Money.eur(123456), TODAY, "CLBD", FETCHED, AsOfBasis.FETCHED));

        assertThat(shown.noteKey()).isEqualTo("bank.balance.note.fetched");
        assertThat(shown.noteArg()).isEqualTo("26 November 2026, 12:00");
    }

    @Test
    void aBankBalanceThatIsNotTheHeadlineEntryAddsNoNote() {
        assertThat(view(new BankBalanceInfo(Money.eur(1), TODAY, "ITAV", FETCHED, AsOfBasis.FETCHED)).hasNote()).isFalse();
    }

    // ----- the reason of a stale figure is only ever a key this application names (issue #19, review finding of #47)

    private static AccountViews.StaleView failed(Freshness.Reason reason, String detail) {
        return AccountViews.stale(new Freshness.Stale(reason, Duration.ZERO, detail));
    }

    @Test
    void aFailedSyncNamesItsReasonWhenTheCodeIsOneTheApplicationKnows() {
        AccountViews.StaleView shown = failed(Freshness.Reason.SYNC_FAILED, "rate_limited");

        assertThat(shown.key()).isEqualTo("stale.reason.sync_failed");
        assertThat(shown.detailKey()).isEqualTo("bank.reason.rate_limited");
    }

    @Test
    void aFailedSyncWithACodeThatIsNotKnownShowsAGeneralStaleTextNeverARawKey() {
        for (String made : new String[] {"made_up", "rate_limited.x", "", "../x", "<b>"}) {
            AccountViews.StaleView shown = failed(Freshness.Reason.SYNC_FAILED, made);

            assertThat(shown.key()).as(made).isEqualTo("stale.reason.unknown");
            assertThat(shown.hasDetail()).as(made).isFalse();
        }
    }

    @Test
    void aFailedSourceFetchWithACodeThatIsNotKnownShowsAGeneralStaleText() {
        assertThat(failed(Freshness.Reason.SOURCE_FAILED, "timeout").detailKey()).isEqualTo("aftertax.reason.timeout");
        assertThat(failed(Freshness.Reason.SOURCE_FAILED, "made_up").key()).isEqualTo("stale.reason.unknown");
        assertThat(failed(Freshness.Reason.SOURCE_FAILED, "rate_limited").key())
                .as("a bank code is not a source code").isEqualTo("stale.reason.unknown");
    }

    @Test
    void aMissingCodeStillMeansUnexpected() {
        assertThat(failed(Freshness.Reason.SYNC_FAILED, null).detailKey()).isEqualTo("bank.reason.unexpected");
        assertThat(failed(Freshness.Reason.SOURCE_FAILED, null).detailKey()).isEqualTo("aftertax.reason.unexpected");
    }

    @Test
    void everyKnownCodeAndTheGeneralTextHaveAMessage() {
        ResourceBundle messages = ResourceBundle.getBundle("messages", java.util.Locale.ROOT);

        for (String code : AccountViews.BANK_REASON_CODES) {
            assertThat(messages.containsKey("bank.reason." + code)).as("bank.reason." + code).isTrue();
        }
        for (String code : AccountViews.SOURCE_REASON_CODES) {
            assertThat(messages.containsKey("aftertax.reason." + code)).as("aftertax.reason." + code).isTrue();
        }
        assertThat(messages.containsKey("stale.reason.unknown")).isTrue();
    }

    @Test
    void theNoteThatSaysWhereTheAgeComesFromBelongsWithTheAgeAndTheTypeNoteStaysBesideTheAmount() {
        AccountViews.BalanceView fetched = view(new BankBalanceInfo(Money.eur(123456), TODAY, "CLBD", FETCHED, AsOfBasis.FETCHED));
        AccountViews.BalanceView other = view(new BankBalanceInfo(Money.eur(123456), TODAY, "ITAV", FETCHED, AsOfBasis.FETCHED));

        assertThat(fetched.hasAgeNote()).isTrue();
        assertThat(fetched.hasTypeNote()).isFalse();
        assertThat(other.hasAgeNote()).isFalse();
        assertThat(other.hasTypeNote()).isTrue();
        assertThat(view(null).hasAgeNote()).isFalse();
        assertThat(view(null).hasTypeNote()).isFalse();
    }

    @Test
    void aDeliveryIsAgedInDaysWithTodayAndYesterdayAsEdges() {
        // Issue #160: today and yesterday carry the time of day ("today 08:00"), an older one counts days.
        AccountViews.DeliveryView today = AccountViews.delivery(Instant.parse("2026-11-26T08:00:00Z"), ZoneOffset.UTC, TODAY);
        assertThat(today.ageKey()).isEqualTo("age.todayAt");
        assertThat(today.ageArg()).isEqualTo("08:00");
        AccountViews.DeliveryView yesterday = AccountViews.delivery(Instant.parse("2026-11-25T23:05:00Z"), ZoneOffset.UTC, TODAY);
        assertThat(yesterday.ageKey()).isEqualTo("age.yesterdayAt");
        assertThat(yesterday.ageArg()).isEqualTo("23:05");
        AccountViews.DeliveryView old = AccountViews.delivery(Instant.parse("2026-11-23T08:00:00Z"), ZoneOffset.UTC, TODAY);
        assertThat(old.ageKey()).isEqualTo("age.days");
        assertThat(old.ageDays()).isEqualTo(3);
        assertThat(old.ageArg()).isEqualTo(3L);
        assertThat(old.time()).isNull();
        assertThat(old.date()).isEqualTo("23 November 2026");
    }

    @Test
    void theTimeOfADeliveryIsTheTimeInTheZoneOfTheInstallation() {
        java.time.ZoneId amsterdam = java.time.ZoneId.of("Europe/Amsterdam");
        // 23:30 UTC on 25 November is 00:30 on 26 November there: today, at half past midnight.
        AccountViews.DeliveryView late = AccountViews.delivery(Instant.parse("2026-11-25T23:30:00Z"), amsterdam, TODAY);

        assertThat(late.date()).isEqualTo("26 November 2026");
        assertThat(late.ageKey()).isEqualTo("age.todayAt");
        assertThat(late.ageArg()).isEqualTo("00:30");
    }

    @Test
    void theBadgeShowsTheAgeInAWordOrTwo() {
        BalanceEntry old = new BalanceEntry(1, 1, Money.eur(123456), TODAY.minusDays(3), FETCHED);

        AccountViews.BalanceView shown = AccountViews.balance(old, TODAY);

        assertThat(shown.shortAge()).isEqualTo(new ShortAge("age.short.days", 3));
    }

    @Test
    void aBankTimeOfTodayIsTodayInTheBadgeAndKeepsItsTimeInTheLongPhrase() {
        Instant morning = Instant.parse("2026-11-26T07:10:00Z");
        AccountViews.BalanceView shown = view(new BankBalanceInfo(Money.eur(123456), TODAY, "CLBD", morning, AsOfBasis.BANK_TIME));

        assertThat(shown.shortAge()).isEqualTo(new ShortAge("age.short.today", 0));
        assertThat(shown.ageKey()).isEqualTo("age.todayAt");
        assertThat(shown.ageArg()).isEqualTo("07:10");
    }

    @Test
    void aDeliveryHasTheSameBadgeAndNoNoteAboutItsAge() {
        AccountViews.DeliveryView delivery = AccountViews.delivery(Instant.parse("2026-11-25T08:00:00Z"), ZoneOffset.UTC, TODAY);

        assertThat(delivery.shortAge()).isEqualTo(new ShortAge("age.short.yesterday", 1));
        assertThat(delivery.ageArg()).isEqualTo("08:00");
        assertThat(delivery.hasAgeNote()).isFalse();
    }

    @Test
    void theAgeOfThePrivateExpensesListCountsDaysForTheBadge() {
        ZoneOffset utc = ZoneOffset.UTC;

        assertThat(PrivateExpensesViews.age(Instant.parse("2026-11-26T06:00:00Z"), TODAY, utc).ageDays()).isZero();
        assertThat(PrivateExpensesViews.age(Instant.parse("2026-11-25T06:00:00Z"), TODAY, utc).ageDays()).isEqualTo(1);
        PrivateExpensesViews.AgeView old = PrivateExpensesViews.age(Instant.parse("2026-11-16T06:00:00Z"), TODAY, utc);
        assertThat(old.ageDays()).isEqualTo(10);
        assertThat(old.shortAge()).isEqualTo(new ShortAge("age.short.days", 10));
        assertThat(old.hasAgeNote()).isFalse();
    }

    // ----- the accounts list groups by scope, then by kind (issue #315)

    private static finances.accounts.AccountSummary summary(long id, finances.accounts.Scope scope, finances.accounts.Kind kind) {
        var account = new finances.accounts.Account(id, "Account " + id, scope, kind, finances.accounts.Source.MANUAL, null, false);
        return new finances.accounts.AccountSummary(account, java.util.Optional.empty());
    }

    @Test
    void kindGroupsKeepTheOrderOfScopesAndKindsAndLeaveOutWhatIsEmpty() {
        var summaries = java.util.List.of(
                summary(1, finances.accounts.Scope.BUSINESS, finances.accounts.Kind.CURRENT),
                summary(2, finances.accounts.Scope.PRIVATE, finances.accounts.Kind.DEBT),
                summary(3, finances.accounts.Scope.PRIVATE, finances.accounts.Kind.CURRENT),
                summary(4, finances.accounts.Scope.PRIVATE, finances.accounts.Kind.CURRENT));

        var groups = AccountViews.kindGroups(summaries, TODAY, java.util.Map.of(), ZoneOffset.UTC, java.util.Map.of(), java.util.Map.of());

        assertThat(groups).extracting(AccountViews.ScopeGroup::labelKey).containsExactly("scope.private", "scope.business");
        assertThat(groups.get(0).kinds()).extracting(AccountViews.Group::labelKey).containsExactly("kind.current", "kind.debt");
        assertThat(groups.get(0).kinds().get(0).rows()).extracting(AccountViews.AccountRow::id).containsExactly(3L, 4L);
        assertThat(groups.get(0).kinds().get(1).rows().get(0).debt()).isTrue();
        assertThat(groups.get(1).kinds()).extracting(AccountViews.Group::labelKey).containsExactly("kind.current");
    }

    @Test
    void kindGroupsOfNoAccountsAreEmptyAndOneScopeOnlyGivesOneGroup() {
        assertThat(AccountViews.kindGroups(java.util.List.of(), TODAY, java.util.Map.of(), ZoneOffset.UTC, java.util.Map.of(), java.util.Map.of())).isEmpty();
        var only = AccountViews.kindGroups(java.util.List.of(summary(1, finances.accounts.Scope.BUSINESS, finances.accounts.Kind.SAVINGS)), TODAY,
                java.util.Map.of(), ZoneOffset.UTC, java.util.Map.of(), java.util.Map.of());
        assertThat(only).hasSize(1);
        assertThat(only.get(0).labelKey()).isEqualTo("scope.business");
    }
}
