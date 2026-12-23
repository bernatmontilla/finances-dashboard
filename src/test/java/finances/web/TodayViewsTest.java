package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.sync.Needs;
import finances.sync.Needs.Kind;
import java.util.List;
import org.junit.jupiter.api.Test;

/** What Today makes of the needs (issue #724), on plain values: no web layer, no database. Fictional names only. */
class TodayViewsTest {

    private static final AccountViews.StaleView OLD = new AccountViews.StaleView("stale.reason.not_updated", 40L, null);

    @Test
    void nothingNeedingTheOwnerIsEmptyAndHasNoCardAndNoLink() {
        TodayViews.Today today = TodayViews.of(List.of(TodayViews.toCategorise(0), TodayViews.transfers(0), TodayViews.splits(-2)));

        assertThat(today.isEmpty()).isTrue();
        assertThat(today.total()).isZero();
        assertThat(today.cards()).isEmpty();
        assertThat(today.hasAlso()).isFalse();
    }

    @Test
    void aCauseIsApartAndTheFirstThreeOthersAreCardsInTheOrderOfUrgencyAndTheRestAreLinksThatKeepTheirIds() {
        TodayViews.Today today = TodayViews.of(List.of(TodayViews.splits(1), TodayViews.income(2), TodayViews.toCategorise(24),
                TodayViews.consentExpired(5, "Example Bank", List.of()), TodayViews.transfers(3)));

        assertThat(today.causes()).as("why figures are out of date is said in the banner only (issue #846)").extracting(TodayViews.Item::id).containsExactly("consent-expired-5");
        assertThat(today.total()).as("a cause is not counted a second time").isEqualTo(4);
        assertThat(today.cards()).extracting(TodayViews.Item::id).containsExactly("review-inbox", "transfer-proposals", "income-proposals");
        assertThat(today.also()).extracting(TodayViews.Item::id).containsExactly("split-review");
        assertThat(today.also()).extracting(TodayViews.Item::linkHref).containsExactly("/splits/review");
    }

    @Test
    void theTransfersAndIncomeNeedsLeadToTheirToDoTabsOnTheCardAndInTheLineOfLinks() {
        TodayViews.Item transfers = TodayViews.transfers(3).item();
        TodayViews.Item income = TodayViews.income(2).item();

        assertThat(transfers.href()).isEqualTo("/review/transfers");
        assertThat(transfers.linkHref()).isEqualTo("/review/transfers");
        assertThat(income.href()).isEqualTo("/review/income");
        assertThat(income.linkHref()).isEqualTo("/review/income");
    }

    @Test
    void aConsentHasTheRenewFormAndOneThatEndsSoonLeadsToItsPageInTheLineOfLinks() {
        TodayViews.Item ended = TodayViews.consentExpired(7, "Example Bank", List.of()).item();
        TodayViews.Item ends = TodayViews.consentEnds(9, "Sample Savings Bank", "2027-01-05", 10).item();

        assertThat(ended.renews()).isTrue();
        assertThat(ended.renewConsent()).isEqualTo(7);
        assertThat(ends.renews()).isTrue();
        assertThat(ends.linkHref()).isEqualTo("/settings/bank/consents/9");
        assertThat(ends.count()).as("the days left").isEqualTo(10);
        assertThat(ends.arg2()).isEqualTo(10L);
    }

    @Test
    void theConsentThatEndsFirstComesFirstAndEveryConsentCountsOnce() {
        TodayViews.Today today = TodayViews.of(List.of(TodayViews.consentEnds(2, "Sample Savings Bank", "2027-01-20", 12),
                TodayViews.consentEnds(1, "Example Bank", "2027-01-11", 3)));

        assertThat(today.total()).isEqualTo(2);
        assertThat(today.cards()).extracting(TodayViews.Item::id).containsExactly("consent-ends-1", "consent-ends-2");
    }

    @Test
    void oneStaleAccountLeadsToItsPageSeveralToTheList() {
        TodayViews.Item one = TodayViews.accountsStale(List.of(new TodayViews.AccountLink(4, "Savings", OLD))).item();
        TodayViews.Item two = TodayViews.accountsStale(List.of(new TodayViews.AccountLink(4, "Savings", OLD), new TodayViews.AccountLink(5, "Loan", OLD))).item();

        assertThat(one.id()).isEqualTo("attention");
        assertThat(one.href()).isEqualTo("/accounts/4");
        assertThat(two.href()).isEqualTo("/accounts");
        assertThat(two.arg0()).isEqualTo(2);
        assertThat(two.hasAccounts()).isTrue();
        assertThat(two.fewAccounts()).isTrue();
    }

    @Test
    void aChangedSourceKeepsItsOwnIdAndTheSourcesComeInTheirOrder() {
        TodayViews.Today today = TodayViews.of(List.of(TodayViews.sourceChanged(Needs.BUSINESS_FIXED_COSTS), TodayViews.sourceChanged(Needs.AFTER_TAX),
                TodayViews.sourceChanged(Needs.PRIVATE_EXPENSES)));

        assertThat(today.cards()).extracting(TodayViews.Item::id).containsExactly("after-tax-source-changed", "private-expenses-source-changed",
                "business-fixed-costs-source-changed");
        assertThat(today.cards()).allSatisfy(item -> assertThat(item.kind()).isEqualTo(Kind.SOURCE_CHANGED));
    }

    @Test
    void everyKindKeepsItsIdAndHasWhereItLeadsAsACardAndAsALink() {
        NotificationViews.FailureView failure = new NotificationViews.FailureView("5 January 2027, 07:10", "notifications.reason.status", 500);
        List<TodayViews.Entry> all = List.of(TodayViews.consentExpired(1, "Example Bank", List.of()), TodayViews.sourceChanged(Needs.AFTER_TAX),
                TodayViews.sourceChanged(Needs.PRIVATE_EXPENSES), TodayViews.sourceChanged(Needs.BUSINESS_FIXED_COSTS),
                TodayViews.accountsStale(List.of(new TodayViews.AccountLink(4, "Savings", OLD))),
                TodayViews.afterTaxStale(new AccountViews.StaleView("stale.reason.source_old.days", 30L, null)),
                TodayViews.privateExpensesStale(new AccountViews.StaleView("stale.reason.source_old.days", 30L, null)),
                TodayViews.consentEnds(2, "Sample Savings Bank", "2027-01-05", 10), TodayViews.notificationFailed(failure), TodayViews.toCategorise(2),
                TodayViews.fixedCosts(3), TodayViews.transfers(1), TodayViews.income(1), TodayViews.splits(2));

        assertThat(all).extracting(entry -> entry.item().id()).containsExactly("consent-expired-1", "after-tax-source-changed", "private-expenses-source-changed",
                "business-fixed-costs-source-changed", "attention", "stale-after-tax", "stale-private-expenses", "consent-ends-2", "notification-channel",
                "review-inbox", "fixed-cost-flags", "transfer-proposals", "income-proposals", "split-review");
        for (TodayViews.Entry entry : all) {
            TodayViews.Item item = entry.item();
            if (TodayViews.of(List.of(entry)).causes().isEmpty()) {
                assertThat(item.linkHref()).as(item.id()).isNotBlank();
                assertThat(item.linkKey()).as(item.id()).isNotBlank();
            }
            assertThat(item.renews() ? item.renewConsent().toString() : item.href()).as(item.id()).isNotBlank();
            assertThat(item.buttonKey()).as(item.id()).isNotBlank();
        }
        assertThat(all.stream().map(TodayViews.Entry::item).filter(TodayViews.Item::hasStale)).as("the reasons a link must keep").extracting(TodayViews.Item::id)
                .containsExactly("stale-after-tax", "stale-private-expenses");
    }
}
