package finances.dev;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.sync.BankAccountLink;
import finances.sync.BankLinkService;
import finances.sync.BankStatus;
import finances.sync.BankSyncService;
import finances.sync.FakeEnableBanking;
import finances.sync.LinkOutcome;
import finances.sync.SyncSummary;
import finances.sync.SyncTrigger;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import org.springframework.context.ApplicationContext;

/**
 * The bank of the demo (issue #187): one consent with Example Bank that ends in ten days, so the overview warns about it, the link page lists
 * the bank and the consent page shows an account that is linked, one that is offered and one that is not supported. A second consent with the same
 * bank, for the business account, has ended (issue #617), so the demo shows an expired consent with Renew. The demo and its test
 * do it the same way, through the services, against {@link FakeEnableBanking}: no SQL, no web layer, nothing beyond this machine.
 */
public final class DemoBank {

    /** Inside the 14 days of the overview's warning and outside the 7 days of the notification, which the demo does not run. */
    static final Duration CONSENT_ENDS_IN = Duration.ofDays(10);
    /** The newest balance of the demo's Everyday account, in the fake's answer: the figure the demo already shows, now dated today. */
    static final String BALANCE = "2450.67";
    static final String BANK_NAME = "Example Bank";
    /** A closed local port: pressing "Link a bank" or "Renew" in the demo reaches nothing, example.com included (hard rule 7). */
    static final String AUTHORISATION_URL = "https://127.0.0.1:9/ais/start";

    private DemoBank() {
    }

    /** The code the bank's page sends the browser back with for the personal and for the business accounts: the fake tells the two sessions apart by it. */
    static final String CODE_PERSONAL = "fictional-code";
    static final String CODE_BUSINESS = "fictional-code-business";
    /** The balance of the business account in the fake's answer: the figure the demo already shows. */
    static final String BUSINESS_BALANCE = "12345.67";

    /** The two consents of the demo: the one that is still valid, and the one that has ended. */
    public record Linked(LinkOutcome personal, LinkOutcome business) {
    }

    /** Links the demo bank. Run it after {@link DemoData#fill}: a bank account takes no balance typed in by hand. */
    public static Linked link(ApplicationContext context, FakeEnableBanking bank) {
        Instant now = Instant.now();
        bank.sessionValidUntil(now.plus(CONSENT_ENDS_IN));
        bank.transactionsBody("{\"transactions\":[]}");
        bank.balancesBody(FakeEnableBanking.CURRENT_UID, "{\"balances\":[{\"name\":\"Booked balance\",\"balance_amount\":{\"currency\":\"EUR\","
                + "\"amount\":\"" + BALANCE + "\"},\"balance_type\":\"CLBD\",\"last_change_date_time\":\"" + now + "\",\"reference_date\":\""
                + LocalDate.now(context.getBean(Clock.class)) + "\"}]}");
        bank.authorisationUrl(AUTHORISATION_URL);
        BankLinkService links = context.getBean(BankLinkService.class);
        links.start("NL", BANK_NAME, null);
        LinkOutcome outcome = links.complete(bank.lastState(), CODE_PERSONAL, null, Map.of());
        BankAccountLink everyday = context.getBean(BankStatus.class).links(outcome.consentId()).stream()
                .filter(link -> DemoData.PRIVATE_CURRENT_IBAN.equals(link.iban())).findFirst().orElseThrow();
        Account account = context.getBean(AccountService.class).everyAccount().stream()
                .filter(a -> DemoData.PRIVATE_CURRENT_IBAN.equals(a.iban())).findFirst().orElseThrow();
        SyncSummary first = links.attach(outcome.consentId(), everyday.id(), account.id(), Map.of());
        if (first.state() != SyncSummary.State.DONE || first.failed() > 0) {
            throw new IllegalStateException("The first sync of the demo bank did not run well: " + first);
        }
        return new Linked(outcome, linkEndedBusinessConsent(context, bank, links));
    }

    /**
     * Issue #617: a second consent with the same bank, for the business account, with a session of its own (other hashes and uids), linked and
     * synced once, and then ended: the bank says the session has expired, and the next sync marks it. The account keeps its history and shows
     * "consent expired"; the consent page offers Renew.
     */
    private static LinkOutcome linkEndedBusinessConsent(ApplicationContext context, FakeEnableBanking bank, BankLinkService links) {
        Instant now = Instant.now();
        bank.sessionFor(CODE_BUSINESS, "session-business");
        bank.balancesBody(FakeEnableBanking.BUSINESS_UID, "{\"balances\":[{\"name\":\"Booked balance\",\"balance_amount\":{\"currency\":\"EUR\","
                + "\"amount\":\"" + BUSINESS_BALANCE + "\"},\"balance_type\":\"CLBD\",\"last_change_date_time\":\"" + now + "\",\"reference_date\":\""
                + LocalDate.now(context.getBean(Clock.class)) + "\"}]}");
        links.start("NL", BANK_NAME, null);
        LinkOutcome outcome = links.complete(bank.lastState(), CODE_BUSINESS, null, Map.of());
        BankAccountLink business = context.getBean(BankStatus.class).links(outcome.consentId()).stream()
                .filter(link -> DemoData.BUSINESS_CURRENT_IBAN.equals(link.iban())).findFirst().orElseThrow();
        Account account = context.getBean(AccountService.class).everyAccount().stream()
                .filter(a -> DemoData.BUSINESS_CURRENT_IBAN.equals(a.iban())).findFirst().orElseThrow();
        SyncSummary first = links.attach(outcome.consentId(), business.id(), account.id(), Map.of());
        if (first.state() != SyncSummary.State.DONE || first.failed() > 0) {
            throw new IllegalStateException("The first sync of the demo's business consent did not run well: " + first);
        }
        bank.sessionStatus(FakeEnableBanking.BUSINESS_SESSION_ID, "EXPIRED");
        context.getBean(BankSyncService.class).syncAll(SyncTrigger.USER, Map.of());
        return outcome;
    }
}
