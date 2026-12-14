package finances.web;

import finances.sync.Needs;
import finances.sync.Needs.Kind;
import finances.sync.Needs.Need;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What <i>Today</i> shows of what needs the owner (issue #724). The order is {@link Needs}' (a domain rule); this class only maps the ordered needs
 * to at most {@value #CARDS} cards and one line of links, picks message keys and where each leads. It adds and compares no amounts, it holds no
 * text a user reads (the templates take every text from {@code messages.properties}) and nothing here logs.
 */
final class TodayViews {

    /** How many needs are shown as a card; the rest is one line of links. */
    static final int CARDS = 3;

    private TodayViews() {
    }

    /** An account whose figure may be out of date, linked to its page. */
    record AccountLink(long id, String name) {
    }

    /**
     * One thing that needs the owner, as a card or as a link. {@code id} is the id the old Needs you card gave it. {@code textKey} is the sentence of
     * the card with {@code arg0} to {@code arg2} (a message ignores the arguments it does not use); {@code nestedKey} is a message key that is the
     * first argument of a sentence (the reason of a failed notification). {@code linkKey} is the words of the link in the line of links. The large text
     * of a card is {@code bigText} (a count or an amount) or {@code bigKey} (a short word, or the days left) with {@code count}. {@code href} is where
     * the button leads; a {@code renewConsent} card has the Renew form instead of a link.
     */
    record Item(String id, Kind kind, boolean warning, String textKey, Object arg0, Object arg1, Object arg2, String nestedKey, String linkKey,
            String bigText, String bigKey, long count, String href, String buttonKey, Long renewConsent, String linkHref,
            List<AccountLink> accounts, AccountViews.StaleView stale, ForecastViews.Page forecast) {

        /** The code of the kind, as a class name in the page: {@code consent-expired}. */
        public String code() {
            return kind.name().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
        }

        public boolean renews() {
            return renewConsent != null;
        }

        public boolean hasNested() {
            return nestedKey != null;
        }

        public boolean hasBigText() {
            return bigText != null;
        }

        public boolean hasAccounts() {
            return accounts != null && !accounts.isEmpty();
        }

        public boolean hasStale() {
            return stale != null;
        }

        public boolean hasForecast() {
            return forecast != null;
        }

        public boolean forecastNegative() {
            return forecast != null && forecast.lowest().negative();
        }
    }

    /** A need with the item that shows it. */
    record Entry(Need need, Item item) {
    }

    /** The needs of Today: how many there are, the first few as cards and the rest as links. */
    record Today(int total, List<Item> cards, List<Item> also) {

        public boolean isEmpty() {
            return total == 0;
        }

        public boolean hasAlso() {
            return !also.isEmpty();
        }
    }

    /** The entries in the order of {@link Needs#ordered}, the first {@value #CARDS} as cards and the rest as links. */
    static Today of(List<Entry> entries) {
        Map<Need, Item> byNeed = new HashMap<>();
        for (Entry entry : entries) {
            byNeed.put(entry.need(), entry.item());
        }
        List<Item> ordered = new ArrayList<>();
        for (Need need : Needs.ordered(byNeed.keySet())) {
            ordered.add(byNeed.get(need));
        }
        int cards = Math.min(CARDS, ordered.size());
        return new Today(ordered.size(), List.copyOf(ordered.subList(0, cards)), List.copyOf(ordered.subList(cards, ordered.size())));
    }

    // ----- the kinds, in the order of Needs.Kind

    /** A consent that has ended (issue #657): Renew is a form on the card; the line of links leads to the page that has it. */
    static Entry consentExpired(long consentId, String bankName) {
        return new Entry(new Need(Kind.CONSENT_EXPIRED, 0, consentId), new Item("consent-expired-" + consentId, Kind.CONSENT_EXPIRED, true,
                "overview.consentExpired", bankName, null, null, null, "today.also.consentExpired", null, "today.word.ended", 0, null, "bank.renew",
                consentId, "/settings/bank/consents/" + consentId, null, null, null));
    }

    /** A source that changed its address and set the older values apart; {@code ref} is one of the {@code Needs} constants. */
    static Entry sourceChanged(long ref) {
        String key;
        String id;
        String href;
        if (ref == Needs.AFTER_TAX) {
            key = "overview.sourceChanged.afterTax";
            id = "after-tax-source-changed";
            href = "/settings#after-tax";
        } else if (ref == Needs.PRIVATE_EXPENSES) {
            key = "overview.sourceChanged.privateExpenses";
            id = "private-expenses-source-changed";
            href = "/settings#private-expenses";
        } else {
            key = "overview.sourceChanged.businessFixedCosts";
            id = "business-fixed-costs-source-changed";
            href = "/settings#business-fixed-costs";
        }
        return new Entry(new Need(Kind.SOURCE_CHANGED, 0, ref), new Item(id, Kind.SOURCE_CHANGED, true, key, null, null, null, null, key, null,
                "today.word.changed", 0, href, "overview.staleSource.link", null, href, null, null, null));
    }

    /** The accounts in use whose figure may be out of date: one account leads to its page, several to the list. */
    static Entry accountsStale(List<AccountLink> accounts) {
        String href = accounts.size() == 1 ? "/accounts/" + accounts.getFirst().id() : "/accounts";
        String button = accounts.size() == 1 ? "today.button.updateBalance" : "today.button.checkAccounts";
        return new Entry(new Need(Kind.ACCOUNTS_STALE, accounts.size(), null), new Item("attention", Kind.ACCOUNTS_STALE, true, "overview.stale",
                accounts.size(), null, null, null, "today.also.accountsStale", String.valueOf(accounts.size()), null, accounts.size(), href, button,
                null, href, accounts, null, null));
    }

    /** The after-tax value is out of date; {@code stale} is the reason the headline's mark gives. */
    static Entry afterTaxStale(AccountViews.StaleView stale) {
        return new Entry(new Need(Kind.AFTER_TAX_STALE, 0, null), new Item("stale-after-tax", Kind.AFTER_TAX_STALE, true,
                "overview.staleSource.afterTax", null, null, null, null, "overview.staleSource.afterTax", null, "today.word.outOfDate", 0,
                "/settings#after-tax", "overview.staleSource.link", null, "/settings#after-tax", null, stale, null));
    }

    static Entry privateExpensesStale(AccountViews.StaleView stale) {
        return new Entry(new Need(Kind.PRIVATE_EXPENSES_STALE, 0, null), new Item("stale-private-expenses", Kind.PRIVATE_EXPENSES_STALE, true,
                "overview.staleSource.privateExpenses", null, null, null, null, "overview.staleSource.privateExpenses", null, "today.word.outOfDate",
                0, "/settings#private-expenses", "overview.staleSource.link", null, "/settings#private-expenses", null, stale, null));
    }

    /** The lowest expected balance is below zero or below the threshold (issue #122): the amount and its age. */
    static Entry forecast(ForecastViews.Page page) {
        Kind kind = page.lowest().negative() ? Kind.FORECAST_BELOW_ZERO : Kind.FORECAST_BELOW_THRESHOLD;
        return new Entry(new Need(kind, 0, null), new Item("forecast-warning", kind, true, "overview.forecast", page.lowest().amount(),
                page.lowest().date(), null, null, "overview.forecast", page.lowest().amount(), null, 0, "/forecast", "today.button.forecast", null,
                "/forecast", null, null, page));
    }

    /** A consent that ends soon (issue #657): the days left, and Renew as a form on the card. */
    static Entry consentEnds(long consentId, String bankName, String endsOn, long daysLeft) {
        return new Entry(new Need(Kind.CONSENT_ENDS, daysLeft, consentId), new Item("consent-ends-" + consentId, Kind.CONSENT_ENDS, false,
                "overview.consentEnds", bankName, endsOn, daysLeft, null, "today.also.consentEnds", null, "today.big.days", daysLeft, null,
                "bank.renew", consentId, "/settings/bank/consents/" + consentId, null, null, null));
    }

    /** The notification channel itself failed (issue #414). */
    static Entry notificationFailed(NotificationViews.FailureView failure) {
        return new Entry(new Need(Kind.NOTIFICATION_FAILED, 0, null), new Item("notification-channel", Kind.NOTIFICATION_FAILED, true,
                "overview.notificationChannel", null, failure.when(), null, failure.reasonKey(), "today.also.notificationFailed", null,
                "today.word.failed", 0, "/settings#notifications", "overview.notificationChannel.link", null, "/settings#notifications", null, null,
                null));
    }

    static Entry toCategorise(long count) {
        return queue(Kind.TO_CATEGORISE, "review-inbox", "overview.reviewInbox", count, "/review", "today.button.categorise");
    }

    /** The flags and the open proposals of the fixed costs. */
    static Entry fixedCosts(long count) {
        return queue(Kind.FIXED_COSTS, "fixed-cost-flags", "overview.fixedCostsFlags", count, "/fixed-costs", "today.button.fixedCosts");
    }

    static Entry transfers(long count) {
        return queue(Kind.TRANSFERS, "transfer-proposals", "overview.transferProposals", count, "/transfers/proposals", "today.button.transfers");
    }

    static Entry income(long count) {
        return queue(Kind.INCOME, "income-proposals", "overview.incomeProposals", count, "/income#proposals", "today.button.income");
    }

    static Entry splits(long count) {
        return queue(Kind.SPLITS, "split-review", "overview.splitReview", count, "/splits/review", "today.button.splits");
    }

    private static Entry queue(Kind kind, String id, String textKey, long count, String href, String buttonKey) {
        return new Entry(new Need(kind, count, null), new Item(id, kind, false, textKey, count, null, null, null, textKey, String.valueOf(count), null,
                count, href, buttonKey, null, href, null, null, null));
    }
}
