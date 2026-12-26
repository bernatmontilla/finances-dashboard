package finances.web;

import finances.sync.Needs;
import finances.sync.Needs.Kind;
import finances.sync.Needs.Need;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * What <i>Today</i> shows of what needs the owner (issue #724). The order is {@link Needs}' (a domain rule); this class only maps the ordered needs
 * to the causes of figures that are out of date (issue #846), at most {@value #CARDS} cards and one line of links, and picks message keys and where
 * each leads. It adds and compares no amounts, it holds no text a user reads (the templates take every text from {@code messages.properties}) and nothing here logs.
 */
final class TodayViews {

    /** How many needs are shown as a card; the rest is one line of links. */
    static final int CARDS = 3;

    /** Up to so many accounts of a cause are shown unfolded. */
    static final int FEW_ACCOUNTS = 3;

    /** The kinds that make figures out of date: the banner says each one once, with its fix; they are no card and no link. */
    private static final Set<Kind> CAUSES = EnumSet.of(Kind.CONSENT_EXPIRED, Kind.ACCOUNTS_STALE, Kind.AFTER_TAX_STALE, Kind.PRIVATE_EXPENSES_STALE,
            Kind.BUSINESS_FIXED_COSTS_STALE);

    private TodayViews() {
    }

    /** An account whose figure may be out of date, linked to its page, with its own reason; null when the cause it is listed under is the reason. */
    record AccountLink(long id, String name, AccountViews.StaleView stale) {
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

        /** Whether the sentence says the large text already: a count, or the days a consent still has. A phone shows such a card without it. */
        public boolean countSaid() {
            return !warning;
        }

        public boolean hasBigText() {
            return bigText != null;
        }

        public boolean hasAccounts() {
            return accounts != null && !accounts.isEmpty();
        }

        public boolean fewAccounts() {
            return accounts.size() <= FEW_ACCOUNTS;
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

    /** Today: why figures are out of date, how many other things need the owner, the first few of those as cards and the rest as links. */
    record Today(List<Item> causes, int total, List<Item> cards, List<Item> also) {

        public boolean hasCauses() {
            return !causes.isEmpty();
        }

        public boolean isEmpty() {
            return total == 0;
        }

        public boolean hasAlso() {
            return !also.isEmpty();
        }
    }

    /** The entries in the order of {@link Needs#orderedBy}: the causes apart, then the first {@value #CARDS} as cards and the rest as links. */
    static Today of(List<Entry> entries) {
        List<Item> all = Needs.orderedBy(entries, Entry::need).stream().map(Entry::item).toList();
        List<Item> causes = all.stream().filter(item -> CAUSES.contains(item.kind())).toList();
        List<Item> ordered = all.stream().filter(item -> !CAUSES.contains(item.kind())).toList();
        int cards = Math.min(CARDS, ordered.size());
        return new Today(causes, ordered.size(), List.copyOf(ordered.subList(0, cards)), List.copyOf(ordered.subList(cards, ordered.size())));
    }

    // ----- the kinds, in the order of Needs.Kind

    /** A consent that has ended (issue #657), with the accounts it leaves out of date: Renew is a form. */
    static Entry consentExpired(long consentId, String bankName, List<AccountLink> accounts) {
        return new Entry(new Need(Kind.CONSENT_EXPIRED, 0, consentId), new Item("consent-expired-" + consentId, Kind.CONSENT_EXPIRED, true,
                "overview.consentExpired", bankName, null, null, null, null, null, null, 0, null, "bank.renew", consentId, null, accounts, null, null));
    }

    /** A source that changed its address and set the older values apart; {@code ref} is one of the {@code Needs} constants. */
    static Entry sourceChanged(long ref) {
        String key;
        String id;
        String href;
        if (ref == Needs.AFTER_TAX) {
            key = "overview.sourceChanged.afterTax";
            id = "after-tax-source-changed";
            href = "/settings/sources#after-tax";
        } else if (ref == Needs.PRIVATE_EXPENSES) {
            key = "overview.sourceChanged.privateExpenses";
            id = "private-expenses-source-changed";
            href = "/settings/sources#private-expenses";
        } else {
            key = "overview.sourceChanged.businessFixedCosts";
            id = "business-fixed-costs-source-changed";
            href = "/settings/sources#business-fixed-costs";
        }
        return new Entry(new Need(Kind.SOURCE_CHANGED, 0, ref), new Item(id, Kind.SOURCE_CHANGED, true, key, null, null, null, null, key, null,
                "today.word.changed", 0, href, "overview.staleSource.link", null, href, null, null, null));
    }

    /** The accounts in use whose figure may be out of date for another reason than an ended consent: one leads to its page, several to the list. */
    static Entry accountsStale(List<AccountLink> accounts) {
        String href = accounts.size() == 1 ? "/accounts/" + accounts.getFirst().id() : "/accounts";
        String button = accounts.size() == 1 ? "today.button.updateBalance" : "today.button.checkAccounts";
        return new Entry(new Need(Kind.ACCOUNTS_STALE, accounts.size(), null), new Item("attention", Kind.ACCOUNTS_STALE, true, "overview.stale",
                accounts.size(), null, null, null, null, null, null, accounts.size(), href, button, null, null, accounts, null, null));
    }

    /** The after-tax value is out of date; {@code stale} is the reason the headline's mark gives. */
    static Entry afterTaxStale(AccountViews.StaleView stale) {
        return new Entry(new Need(Kind.AFTER_TAX_STALE, 0, null), new Item("stale-after-tax", Kind.AFTER_TAX_STALE, true,
                "overview.staleSource.afterTax", null, null, null, null, null, null, null, 0, "/settings/sources#after-tax",
                "overview.staleSource.link", null, null, null, stale, null));
    }

    static Entry privateExpensesStale(AccountViews.StaleView stale) {
        return new Entry(new Need(Kind.PRIVATE_EXPENSES_STALE, 0, null), new Item("stale-private-expenses", Kind.PRIVATE_EXPENSES_STALE, true,
                "overview.staleSource.privateExpenses", null, null, null, null, null, null, null, 0, "/settings/sources#private-expenses",
                "overview.staleSource.link", null, null, null, stale, null));
    }

    static Entry businessFixedCostsStale(AccountViews.StaleView stale) {
        return new Entry(new Need(Kind.BUSINESS_FIXED_COSTS_STALE, 0, null), new Item("stale-business-fixed-costs", Kind.BUSINESS_FIXED_COSTS_STALE, true,
                "overview.staleSource.businessFixedCosts", null, null, null, null, null, null, null, 0, "/settings/sources#business-fixed-costs",
                "overview.staleSource.link", null, null, null, stale, null));
    }

    /**
     * The lowest expected balance is below zero or below the threshold (issue #122): the amount and its age on the card. As a link in the also-list it
     * carries no amount, because that line has no place for the age (hard rule 9).
     */
    static Entry forecast(ForecastViews.Page page) {
        Kind kind = page.lowest().negative() ? Kind.FORECAST_BELOW_ZERO : Kind.FORECAST_BELOW_THRESHOLD;
        return new Entry(new Need(kind, 0, null), new Item("forecast-warning", kind, true, "overview.forecast", page.lowest().amountInText(),
                page.lowest().date(), null, null, "today.also.forecast", page.lowest().amountInText(), null, 0, "/forecast", "today.button.forecast", null,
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
                "today.word.failed", 0, "/settings/notifications", "overview.notificationChannel.link", null, "/settings/notifications", null, null,
                null));
    }

    /** No automatic backup could be made, or none was for long; {@code last} is when the newest copy was made, or null (docs/decisions/automatic-backups.md). */
    static Entry backupFailed(boolean failed, String last) {
        return new Entry(new Need(Kind.BACKUP_FAILED, 0, null), new Item("automatic-backup", Kind.BACKUP_FAILED, true,
                (failed ? "overview.backupFailed" : "overview.backupLate") + (last == null ? ".none" : ""), last, null, null, null, "today.also.backupFailed", null,
                "today.word.failed", 0, "/settings/backup", "today.button.backup", null, "/settings/backup", null, null,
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
        return queue(Kind.TRANSFERS, "transfer-proposals", "overview.transferProposals", count, "/review/transfers", "today.button.transfers");
    }

    static Entry income(long count) {
        return queue(Kind.INCOME, "income-proposals", "overview.incomeProposals", count, "/review/income", "today.button.income");
    }

    static Entry splits(long count) {
        return queue(Kind.SPLITS, "split-review", "overview.splitReview", count, "/splits/review", "today.button.splits");
    }

    private static Entry queue(Kind kind, String id, String textKey, long count, String href, String buttonKey) {
        return new Entry(new Need(kind, count, null), new Item(id, kind, false, textKey, count, null, null, null, textKey, String.valueOf(count), null,
                count, href, buttonKey, null, href, null, null, null));
    }
}
