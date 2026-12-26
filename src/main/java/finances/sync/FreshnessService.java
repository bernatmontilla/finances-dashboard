package finances.sync;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.AccountSummary;
import finances.accounts.BalanceEntry;
import finances.accounts.FixedCostBasis;
import finances.accounts.Source;
import finances.money.Freshness;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;

/**
 * Whether the figure of an account is stale and why (hard rule 9): the facts about each source gathered in one
 * place and handed to the pure rules of {@link Freshness}. It reads what the bank sync already stores (the
 * consent, the recorded runs of the account, the balance and its date) and keeps nothing of its own. Read only;
 * nothing here logs.
 *
 * <p>A bank account is judged by its sync: stale when the consent has ended, when the newest run failed, or when the
 * last successful run is older than the limit; and, when the sync is fine, when its newest balance is older than the
 * limit of its kind. A manual or CSV account is judged by the date of its newest balance against that limit.
 */
@Service
public class FreshnessService {

    /** A consent that ends within this many days is announced before it makes anything stale. */
    public static final int CONSENT_WARNING_DAYS = 14;

    private final AccountService accounts;
    private final BankStatus bank;
    private final SessionFiles sessions;
    private final PrivateExpensesService privateExpenses;
    private final Supplier<Freshness.Limits> limits;
    private final Clock clock;

    FreshnessService(AccountService accounts, BankStatus bank, SessionFiles sessions, PrivateExpensesService privateExpenses, Supplier<Freshness.Limits> limits,
            Clock clock) {
        this.accounts = accounts;
        this.bank = bank;
        this.sessions = sessions;
        this.privateExpenses = privateExpenses;
        this.limits = limits;
        this.clock = clock;
    }

    /** An authorised consent that ends soon and still feeds an account that is in use. */
    public record ExpiringConsent(Consent consent, LocalDate endsOn, long daysLeft) {
    }

    /** A consent that has ended (issue #657) and still feeds an account that is in use: its accounts are stale until it is renewed. */
    public record ExpiredConsent(Consent consent) {
    }

    /** The stale reason of every account given that is stale, by account id; a fresh account is not in the map. */
    public Map<Long, Freshness.Stale> stale(List<AccountSummary> summaries) {
        Map<Long, Freshness.Stale> stale = new HashMap<>();
        for (AccountSummary summary : summaries) {
            standing(summary.account(), summary.latest().orElse(null)).ifPresent(reason -> stale.put(summary.account().id(), reason));
        }
        return stale;
    }

    /**
     * The stale reason of every account in use and every archived one (hard rule 9): a fixed cost may be tied to an account that was archived
     * since, and its figures must still carry the stale mark. The overview's line at the top keeps counting accounts in use only.
     */
    public Map<Long, Freshness.Stale> staleOfAll() {
        Map<Long, Freshness.Stale> stale = new HashMap<>(stale(accounts.list(false)));
        stale.putAll(stale(accounts.list(true)));
        return stale;
    }

    /**
     * The stale reason of every account the budgets and the forecast rest on, by account id: {@link #staleOfAll()} and the account of the
     * private-expenses source, whose standing is the source's own (issue #117) and which {@code staleOfAll} leaves out.
     */
    public Map<Long, Freshness.Stale> staleOfBasis() {
        Map<Long, Freshness.Stale> stale = new HashMap<>(staleOfAll());
        accounts.bookkeepingAccount().ifPresent(account -> standing(account, null).ifPresent(reason -> stale.put(account.id(), reason)));
        return stale;
    }

    /** The first stale account (lowest id) of what a figure rests on, or null when none is stale or there is no basis. */
    public static Freshness.Stale firstStale(Optional<FixedCostBasis> basis, Map<Long, Freshness.Stale> stale) {
        return basis.flatMap(b -> b.accountIds().stream().sorted().map(stale::get).filter(java.util.Objects::nonNull).findFirst()).orElse(null);
    }

    /** The stale reason of one account given its newest balance (null when it has none), or empty when it is fresh. */
    public Optional<Freshness.Stale> standing(Account account, BalanceEntry latest) {
        Instant now = Instant.now(clock);
        if (account.source() == Source.BOOKKEEPING) {
            return privateExpenses.standing(); // it holds no balance: its figure is the source's own age (issue #117)
        }
        if (account.source() == Source.BANK) {
            Optional<BankAccountLink> link = bank.linkOfAccount(account.id());
            Optional<Consent> consent = link.flatMap(l -> bank.consent(l.consentId()));
            if (link.isPresent() && consent.isPresent()) {
                return bankStanding(account, link.get(), consent.get(), latest, now);
            }
        }
        if (latest == null) {
            return Optional.empty(); // "no balance yet" is said by the page; it is not a stale figure
        }
        return Freshness.byHand(latest.date(), LocalDate.now(clock), limitDays(account));
    }

    private Optional<Freshness.Stale> bankStanding(Account account, BankAccountLink link, Consent consent, BalanceEntry latest,
            Instant now) {
        boolean ended = ended(consent, now);
        Optional<SyncRunRow> lastRun = bank.lastRun(account.id());
        String failure = lastRun.isPresent() && !lastRun.get().ok()
                ? (lastRun.get().reason() == null ? "unexpected" : lastRun.get().reason())
                : null;
        // The recorded runs say when the last sync ended well; the link's own stamp is only a fallback for a database
        // that has no run for it.
        Instant lastSuccess = bank.lastSuccessfulSync(account.id()).or(() -> Optional.ofNullable(link.lastSuccessAt())).orElse(null);
        Optional<Freshness.Stale> bySync = Freshness.bank(now, lastSuccess, failure, ended, limits.get().bankSync());
        if (bySync.isPresent() || latest == null) {
            return bySync;
        }
        // A sync that went well says nothing about a balance it did not bring (the bank gave none, or never gave one for this
        // account, or the account was typed by hand before it was linked): a balance older than the limit of its kind is
        // stale all the same, so an old figure is never shown as fresh.
        return Freshness.byHand(latest.date(), LocalDate.now(clock), limitDays(account));
    }

    /** Ended, past its date, or without its session file (a restore on another machine): found without a call to the bank. */
    boolean ended(Consent consent, Instant now) {
        return consent.ended() || !consent.validUntil().isAfter(now) || !sessions.exists(consent.id());
    }

    /** How many days a balance of this kind of account counts as current (the limit of {@link Freshness#byHand}); issue #123 charts with it. */
    public int limitDays(Account account) {
        return switch (account.kind()) {
            case CURRENT -> limits.get().currentDays();
            case SAVINGS -> limits.get().savingsDays();
            case INVESTMENT -> limits.get().investmentDays();
            case DEBT -> limits.get().debtDays();
        };
    }

    /** Authorised consents that end within {@value #CONSENT_WARNING_DAYS} days and still feed an account that is not archived. */
    public List<ExpiringConsent> expiringConsents() {
        return expiringConsents(CONSENT_WARNING_DAYS);
    }

    /** The same for any number of days (the notification of issue #319 uses 7). */
    public List<ExpiringConsent> expiringConsents(int days) {
        Instant now = Instant.now(clock);
        LocalDate today = LocalDate.now(clock);
        List<ExpiringConsent> expiring = new ArrayList<>();
        for (Consent consent : bank.consents()) {
            if (ended(consent, now) || consent.validUntil().isAfter(now.plus(Duration.ofDays(days)))) {
                continue;
            }
            if (feedsAccountInUse(consent)) {
                LocalDate endsOn = consent.validUntil().atZone(clock.getZone()).toLocalDate();
                expiring.add(new ExpiringConsent(consent, endsOn, Math.max(0, ChronoUnit.DAYS.between(today, endsOn))));
            }
        }
        return expiring;
    }

    /**
     * Consents that have ended (expired, revoked, past their date, or without their session file) and still feed an account that is not
     * archived (issue #657). A renewal moves the accounts to the new consent, so a renewed consent is not listed.
     */
    public List<ExpiredConsent> expiredConsents() {
        Instant now = Instant.now(clock);
        List<ExpiredConsent> expired = new ArrayList<>();
        for (Consent consent : bank.consents()) {
            if (ended(consent, now) && feedsAccountInUse(consent)) {
                expired.add(new ExpiredConsent(consent));
            }
        }
        return expired;
    }

    private boolean feedsAccountInUse(Consent consent) {
        return bank.links(consent.id()).stream()
                .filter(BankAccountLink::linked)
                .anyMatch(link -> accounts.find(link.accountId()).map(a -> !a.archived()).orElse(false));
    }
}
