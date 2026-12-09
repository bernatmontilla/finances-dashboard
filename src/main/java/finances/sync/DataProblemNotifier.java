package finances.sync;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Tells the owner about a data problem that would otherwise go unnoticed (issue #319, covers #43), after the daily sync run and after *Sync now* (issue #413, never at start-up): a bank consent
 * that ends within {@value #CONSENT_DAYS} days, and a source (the bank sync of an account, the after-tax source, the private-expenses source, the business-fixed-costs source, issue #491)
 * that failed two days in a row. Every message goes through {@link NotificationService#send}, which never throws, checks the owner's switch
 * and sends an event once; the subject of an event is ids and moments only, so a name never reaches a table. This class decides nothing about
 * the channel and stores nothing of its own.
 *
 * <p>The streak rule is {@link #streakStart}, pure. Each step is tried on its own, so one that fails never stops the others, and a failure logs
 * only the class of the exception (hard rule 11).
 */
@Component
public class DataProblemNotifier {

    private static final Logger LOG = LoggerFactory.getLogger(DataProblemNotifier.class);

    /** A consent that ends within this many days is announced. */
    public static final int CONSENT_DAYS = 7;

    /** One try of a source: when it started and whether it went well. */
    public record Attempt(Instant startedAt, boolean ok) {
    }

    /** A consent that ends soon, with the names of the accounts it feeds (sent only when the owner allows names). */
    public record ConsentFact(long consentId, LocalDate endsOn, long daysLeft, List<String> accountNames) {
    }

    /** A bank account that is in use, with its runs after the newest successful one, newest first. */
    public record BankFact(long accountId, String accountName, List<Attempt> attempts) {
    }

    /** Where the facts come from: the real one reads the stores, a test hands in fixed ones. */
    interface Facts {

        List<ConsentFact> expiringConsents(int days);

        /** Linked, not archived accounts whose consent has not ended. */
        List<BankFact> bankAccounts();

        /** The fetches of the after-tax source, newest first (empty without a source). */
        List<Attempt> afterTax();

        /** The fetches of the private-expenses source, newest first; a guarded fetch counts as a failure. */
        List<Attempt> privateExpenses();

        /** The fetches of the business-fixed-costs source, newest first (empty without a source). */
        List<Attempt> businessFixedCosts();
    }

    private final NotificationService notifications;
    private final Facts facts;
    private final Clock clock;

    @Autowired
    DataProblemNotifier(NotificationService notifications, Facts facts, Clock clock) {
        this.notifications = notifications;
        this.facts = facts;
        this.clock = clock;
    }

    /** Looks at everything and sends what is due. Never throws. Does nothing without a channel. */
    public void check() {
        try {
            if (!notifications.configured()) {
                return;
            }
        } catch (RuntimeException e) {
            LOG.warn("The data-problem check could not start ({}).", e.getClass().getSimpleName());
            return;
        }
        step("consents", this::consents);
        step("bank", this::bank);
        step("after-tax", () -> source(NotificationMessages.Source.AFTER_TAX, "after_tax", facts.afterTax()));
        step("private-expenses", () -> source(NotificationMessages.Source.PRIVATE_EXPENSES, "private_expenses", facts.privateExpenses()));
        step("business-fixed-costs", () -> source(NotificationMessages.Source.BUSINESS_FIXED_COSTS, "business_fixed_costs", facts.businessFixedCosts()));
    }

    private void step(String name, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException e) {
            LOG.warn("The data-problem check of {} failed ({}).", name, e.getClass().getSimpleName());
        }
    }

    private void consents() {
        for (ConsentFact consent : facts.expiringConsents(CONSENT_DAYS)) {
            boolean include = notifications.includeAmountsAndNames();
            notifications.send(NotificationKind.CONSENT_ENDING, "consent:" + consent.consentId() + ":" + consent.endsOn(),
                    NotificationMessages.consentEnding(consent.daysLeft(), consent.accountNames(), include));
        }
    }

    private void bank() {
        for (BankFact account : facts.bankAccounts()) {
            streakStart(account.attempts(), clock.getZone()).ifPresent(first -> notifications.send(NotificationKind.SOURCE_FAILED,
                    "bank:" + account.accountId() + ":" + first,
                    NotificationMessages.sourceFailed(NotificationMessages.Source.BANK, account.accountName(), notifications.includeAmountsAndNames())));
        }
    }

    private void source(NotificationMessages.Source source, String subjectPrefix, List<Attempt> attempts) {
        streakStart(attempts, clock.getZone()).ifPresent(first -> notifications.send(NotificationKind.SOURCE_FAILED, subjectPrefix + ":" + first,
                NotificationMessages.sourceFailed(source, null, notifications.includeAmountsAndNames())));
    }

    /**
     * When the current failure streak of a source started, if it counts as "two days in a row", else empty. {@code attempts} is newest first.
     * The streak is the failed attempts newer than the newest successful one (a success of any trigger ends it); it counts when the newest
     * attempt failed and the local date of its first failure is at least a day before the local date of the newest failure, so a day on which
     * nothing was tried in between does not break it.
     */
    static Optional<Instant> streakStart(List<Attempt> attempts, ZoneId zone) {
        if (attempts.isEmpty() || attempts.getFirst().ok()) {
            return Optional.empty();
        }
        Instant first = attempts.getFirst().startedAt();
        for (Attempt attempt : attempts) {
            if (attempt.ok()) {
                break;
            }
            first = attempt.startedAt();
        }
        LocalDate newest = attempts.getFirst().startedAt().atZone(zone).toLocalDate();
        LocalDate oldest = first.atZone(zone).toLocalDate();
        return ChronoUnit.DAYS.between(oldest, newest) >= 1 ? Optional.of(first) : Optional.empty();
    }
}
