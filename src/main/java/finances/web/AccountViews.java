package finances.web;

import finances.accounts.Account;
import finances.accounts.AccountSummary;
import finances.accounts.AsOfBasis;
import finances.accounts.BalanceEntry;
import finances.accounts.BankBalanceInfo;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.money.Freshness;
import finances.outbound.BankApiException;
import finances.sync.AfterTaxReason;
import finances.sync.PrivateExpensesReason;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * What a page shows of accounts: texts are message keys (the templates hold none) and amounts are
 * formatted by {@code Money}. Every balance carries its date and its age (hard rule 9).
 */
final class AccountViews {

    /**
     * The short codes a failed bank run can carry: what {@code BankSyncService} stores (each {@link BankApiException.Reason}
     * lower-cased, a consent that ended written as {@code consent_expired}, or {@code store_failed}) and {@code unexpected}.
     * Only a code on this list becomes a message key.
     */
    static final Set<String> BANK_REASON_CODES = Stream.concat(
            Arrays.stream(BankApiException.Reason.class.getEnumConstants())
                    .map(reason -> reason == BankApiException.Reason.CONSENT_ENDED ? "consent_expired" : reason.name().toLowerCase(Locale.ROOT)),
            Stream.of("store_failed", "unexpected")).collect(java.util.stream.Collectors.toUnmodifiableSet());

    /** The codes of a failed fetch of the after-tax source ({@link AfterTaxReason}) and {@code unexpected}. */
    static final Set<String> SOURCE_REASON_CODES = Stream.concat(Arrays.stream(AfterTaxReason.values()).map(AfterTaxReason::code),
            Stream.of("unexpected")).collect(java.util.stream.Collectors.toUnmodifiableSet());

    private AccountViews() {
    }

    /**
     * A balance as shown. {@code debt}: shown as owed, never as money that is available. {@code ageKey} is the age in
     * words and {@code ageArg} its argument: the number of days, or the time of day for "today 07:10".
     */
    record BalanceView(String amount, String date, String ageKey, long ageDays, String noteKey, String noteArg, Object ageArg) {

        BalanceView(String amount, String date, String ageKey, long ageDays, String noteKey, String noteArg) {
            this(amount, date, ageKey, ageDays, noteKey, noteArg, ageDays);
        }

        /** The age as the badge shows it ("today", "3 d", "2 w"); the long phrase stays in the part that opens. */
        public ShortAge shortAge() {
            return ShortAge.of(ageDays);
        }

        public boolean hasNote() {
            return noteKey != null;
        }

        /** The note that says where the age comes from (the bank gave none): it belongs with the age, not beside the amount. */
        public boolean hasAgeNote() {
            return "bank.balance.note.fetched".equals(noteKey);
        }

        /** The note that qualifies the amount itself (not the booked balance): always visible next to it. */
        public boolean hasTypeNote() {
            return noteKey != null && !hasAgeNote();
        }
    }

    /**
     * Why a figure is stale, as message keys. {@code key} takes {@code arg} (a number); a failed sync names its own
     * reason through {@code detailKey}, which is then the argument of {@code key}.
     */
    record StaleView(String key, Long arg, String detailKey) {
        public boolean hasDetail() {
            return detailKey != null;
        }
    }

    /**
     * When an account's transactions were last delivered, as a day and its age (hard rule 9). {@code time} is the time of day of the delivery
     * ("07:10") for today and yesterday, which then say "today 07:10" (issue #160); null for an older one and where the time is not known.
     */
    record DeliveryView(String date, String ageKey, long ageDays, String time) {

        DeliveryView(String date, String ageKey, long ageDays) {
            this(date, ageKey, ageDays, null);
        }

        public ShortAge shortAge() {
            return ShortAge.of(ageDays);
        }

        /** The argument of the long age phrase: the time of day when it names one, else the number of days. */
        public Object ageArg() {
            return time != null ? time : ageDays;
        }

        /** A delivery has no note about where its age comes from. */
        public boolean hasAgeNote() {
            return false;
        }
    }

    record AccountRow(long id, String name, String scopeKey, String kindKey, String iban, boolean debt,
            BalanceView balance, DeliveryView delivery, StaleView stale, String updateHref, String updateKey) {

        boolean hasBalance() {
            return balance != null;
        }

        /** An out-of-date balance of an active account leads to where it is brought up to date (issue #726). */
        public boolean hasUpdate() {
            return updateHref != null;
        }
    }

    /**
     * Where the owner brings an out-of-date balance up to date (issue #726): a manual account has its balance form, a CSV account its import, a bank
     * account the bank card of its page (which holds the renewal), the private-expenses account its source in Settings. {@code null} for a fresh
     * balance and for an archived account, which is not updated.
     */
    static String[] updateLink(Account account, StaleView stale) {
        if (stale == null || account.archived()) {
            return null;
        }
        return switch (account.source()) {
            case MANUAL -> new String[] {"/accounts/" + account.id() + "#balance-new", "accounts.update.manual"};
            case CSV -> new String[] {"/accounts/" + account.id() + "/import", "accounts.update.csv"};
            case BANK -> new String[] {"/accounts/" + account.id() + "#account-bank", "accounts.update.bank"};
            case BOOKKEEPING -> new String[] {"/settings/sources#private-expenses", "accounts.update.bookkeeping"};
        };
    }

    record Group(String labelKey, List<AccountRow> rows) {
    }

    /** One scope of the accounts list: its accounts grouped by kind, a kind without an account left out. */
    record ScopeGroup(String labelKey, List<Group> kinds) {
    }

    record EntryRow(long id, BalanceView balance) {
    }

    /** How many of the newest balances the account page lists at once; the rest are one tap away in a fold (issue #267). */
    static final int RECENT_BALANCES = 30;

    /** The newest balances, at most {@link #RECENT_BALANCES}; {@code entries} is newest first. */
    static List<EntryRow> recentBalances(List<EntryRow> entries) {
        return entries.subList(0, Math.min(RECENT_BALANCES, entries.size()));
    }

    /** The balances after the newest {@link #RECENT_BALANCES}: together with the recent ones, every balance exactly once. */
    static List<EntryRow> olderBalances(List<EntryRow> entries) {
        return entries.subList(Math.min(RECENT_BALANCES, entries.size()), entries.size());
    }

    static String scopeKey(Scope scope) {
        return "scope." + scope.code();
    }

    static String kindKey(Kind kind) {
        return "kind." + kind.code();
    }

    static BalanceView balance(BalanceEntry entry, LocalDate today) {
        long days = Math.max(0, ChronoUnit.DAYS.between(entry.date(), today));
        String ageKey = days == 0 ? "age.today" : days == 1 ? "age.yesterday" : "age.days";
        return new BalanceView(entry.amount().format(), DateText.longDate(entry.date()), ageKey, days, null, null);
    }

    static DeliveryView delivery(Instant deliveredAt, ZoneId zone, LocalDate today) {
        LocalDate day = LocalDate.ofInstant(deliveredAt, zone);
        long days = Math.max(0, ChronoUnit.DAYS.between(day, today));
        // Today and yesterday carry the time of day (issue #160), as a balance with a bank timestamp does ("today 07:10").
        String ageKey = days == 0 ? "age.todayAt" : days == 1 ? "age.yesterdayAt" : "age.days";
        return new DeliveryView(DateText.longDate(day), ageKey, days, days <= 1 ? BankViews.time(deliveredAt, zone) : null);
    }

    /**
     * A bank balance is never shown as more than it is (hard rule 9): a type other than the booked ones says which
     * type it is, and one the bank gave no age for says that it was fetched, not that it is correct as of a day.
     */
    static BalanceView balance(BalanceEntry entry, LocalDate today, BankBalanceInfo bank, ZoneId zone) {
        BalanceView plain = balance(entry, today);
        if (bank == null || !bank.amount().equals(entry.amount()) || !bank.date().equals(entry.date())) {
            return plain;
        }
        if (bank.basis() == AsOfBasis.BANK_TIME && bank.asOf() != null) {
            plain = withTime(plain, bank.asOf(), today, zone);
        }
        if (!bank.booked()) {
            return new BalanceView(plain.amount(), plain.date(), plain.ageKey(), plain.ageDays(), "bank.balance.note.other", bank.type(), plain.ageArg());
        }
        if (bank.basis() == AsOfBasis.FETCHED) {
            return new BalanceView(plain.amount(), plain.date(), plain.ageKey(), plain.ageDays(), "bank.balance.note.fetched",
                    BankViews.moment(bank.asOf(), zone), plain.ageArg());
        }
        return plain;
    }

    /** The bank's own timestamp shows as "today 07:10": the age in words carries the time of day. */
    private static BalanceView withTime(BalanceView plain, Instant asOf, LocalDate today, ZoneId zone) {
        java.time.LocalDateTime moment = java.time.LocalDateTime.ofInstant(asOf, zone);
        long days = Math.max(0, ChronoUnit.DAYS.between(moment.toLocalDate(), today));
        if (days > 1) {
            return new BalanceView(plain.amount(), DateText.longDate(moment.toLocalDate()), "age.days", days, null, null, days);
        }
        String time = BankViews.time(asOf, zone);
        return new BalanceView(plain.amount(), DateText.longDate(moment.toLocalDate()), days == 0 ? "age.todayAt" : "age.yesterdayAt", days,
                null, null, time);
    }

    /** The reason as message keys and a number; the templates hold no text. */
    static StaleView stale(Freshness.Stale stale) {
        if (stale == null) {
            return null;
        }
        return switch (stale.reason()) {
            case CONSENT_EXPIRED -> new StaleView("stale.reason.consent_expired", null, null);
            case SYNC_FAILED -> failed("stale.reason.sync_failed", "bank.reason.", BANK_REASON_CODES, stale.detail());
            case SYNC_OLD -> stale.age().toHours() >= 48
                    ? new StaleView("stale.reason.sync_old.days", stale.age().toDays(), null)
                    : new StaleView("stale.reason.sync_old.hours", stale.age().toHours(), null);
            case NOT_UPDATED -> new StaleView("stale.reason.not_updated", stale.age().toDays(), null);
            case SOURCE_FAILED -> stale.detail() != null && PrivateExpensesReason.OWN_CODES.contains(stale.detail())
                    ? failed("stale.reason.source_failed", "privateexpenses.reason.", PrivateExpensesReason.OWN_CODES, stale.detail())
                    : failed("stale.reason.source_failed", "aftertax.reason.", SOURCE_REASON_CODES, stale.detail());
            case SOURCE_OLD -> stale.age().toHours() >= 48
                    ? new StaleView("stale.reason.source_old.days", stale.age().toDays(), null)
                    : new StaleView("stale.reason.source_old.hours", stale.age().toHours(), null);
        };
    }

    /** A failed run or fetch names its reason only when the code is one this application knows; any other text is never a key. */
    private static StaleView failed(String key, String prefix, Set<String> known, String detail) {
        if (detail == null) {
            return new StaleView(key, null, prefix + "unexpected");
        }
        return known.contains(detail) ? new StaleView(key, null, prefix + detail) : new StaleView("stale.reason.unknown", null, null);
    }

    static AccountRow row(AccountSummary summary, LocalDate today, Map<Long, Instant> delivered, ZoneId zone,
            Map<Long, BankBalanceInfo> banks) {
        return row(summary, today, delivered, zone, banks, Map.of());
    }

    static AccountRow row(AccountSummary summary, LocalDate today, Map<Long, Instant> delivered, ZoneId zone,
            Map<Long, BankBalanceInfo> banks, Map<Long, Freshness.Stale> stale) {
        Account account = summary.account();
        Instant at = delivered.get(account.id());
        BankBalanceInfo bank = banks.get(account.id());
        StaleView staleView = stale(stale.get(account.id()));
        String[] update = updateLink(account, staleView);
        return new AccountRow(account.id(), account.name(), scopeKey(account.scope()), kindKey(account.kind()),
                account.iban(), account.kind() == Kind.DEBT, summary.latest().map(e -> balance(e, today, bank, zone)).orElse(null),
                at == null ? null : delivery(at, zone, today), staleView, update == null ? null : update[0], update == null ? null : update[1]);
    }

    /** One group per scope that has accounts, in the order of the list given (already sorted). */
    static List<Group> groups(List<AccountSummary> summaries, LocalDate today) {
        return groups(summaries, today, Map.of(), ZoneId.systemDefault());
    }

    static List<Group> groups(List<AccountSummary> summaries, LocalDate today, Map<Long, Instant> delivered, ZoneId zone) {
        return groups(summaries, today, delivered, zone, Map.of());
    }

    static List<Group> groups(List<AccountSummary> summaries, LocalDate today, Map<Long, Instant> delivered, ZoneId zone,
            Map<Long, BankBalanceInfo> banks) {
        return groups(summaries, today, delivered, zone, banks, Map.of());
    }

    static List<Group> groups(List<AccountSummary> summaries, LocalDate today, Map<Long, Instant> delivered, ZoneId zone,
            Map<Long, BankBalanceInfo> banks, Map<Long, Freshness.Stale> stale) {
        List<Group> groups = new ArrayList<>();
        for (Scope scope : Scope.values()) {
            List<AccountRow> rows = summaries.stream()
                    .filter(s -> s.account().scope() == scope)
                    .map(s -> row(s, today, delivered, zone, banks, stale))
                    .toList();
            if (!rows.isEmpty()) {
                groups.add(new Group(scopeKey(scope), rows));
            }
        }
        return groups;
    }

    /**
     * The accounts list (issue #315): one group per scope that has accounts, in {@link Scope} order, and inside it one group
     * per kind that has accounts, in {@link Kind} order. The label of a kind group is its {@code kind.*} key.
     */
    static List<ScopeGroup> kindGroups(List<AccountSummary> summaries, LocalDate today, Map<Long, Instant> delivered, ZoneId zone,
            Map<Long, BankBalanceInfo> banks, Map<Long, Freshness.Stale> stale) {
        List<ScopeGroup> scopes = new ArrayList<>();
        for (Scope scope : Scope.values()) {
            List<Group> kinds = new ArrayList<>();
            for (Kind kind : Kind.values()) {
                List<AccountRow> rows = summaries.stream()
                        .filter(s -> s.account().scope() == scope && s.account().kind() == kind)
                        .map(s -> row(s, today, delivered, zone, banks, stale))
                        .toList();
                if (!rows.isEmpty()) {
                    kinds.add(new Group(kindKey(kind), rows));
                }
            }
            if (!kinds.isEmpty()) {
                scopes.add(new ScopeGroup(scopeKey(scope), kinds));
            }
        }
        return scopes;
    }
}
