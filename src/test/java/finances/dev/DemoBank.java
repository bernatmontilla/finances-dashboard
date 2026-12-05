package finances.dev;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.sync.BankAccountLink;
import finances.sync.BankLinkService;
import finances.sync.BankStatus;
import finances.sync.FakeEnableBanking;
import finances.sync.LinkOutcome;
import finances.sync.SyncSummary;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import org.springframework.context.ApplicationContext;

/**
 * The bank of the demo (issue #187): one consent with Example Bank that ends in ten days, so the overview warns about it, the link page lists
 * the bank and the consent page shows an account that is linked, one that is offered and one that is not supported. The demo and its test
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

    /** Links the demo bank. Run it after {@link DemoData#fill}: a bank account takes no balance typed in by hand. */
    public static LinkOutcome link(ApplicationContext context, FakeEnableBanking bank) {
        Instant now = Instant.now();
        bank.sessionValidUntil(now.plus(CONSENT_ENDS_IN));
        bank.transactionsBody("{\"transactions\":[]}");
        bank.balancesBody(FakeEnableBanking.CURRENT_UID, "{\"balances\":[{\"name\":\"Booked balance\",\"balance_amount\":{\"currency\":\"EUR\","
                + "\"amount\":\"" + BALANCE + "\"},\"balance_type\":\"CLBD\",\"last_change_date_time\":\"" + now + "\",\"reference_date\":\""
                + LocalDate.now(context.getBean(Clock.class)) + "\"}]}");
        bank.authorisationUrl(AUTHORISATION_URL);
        BankLinkService links = context.getBean(BankLinkService.class);
        links.start("NL", BANK_NAME, null);
        LinkOutcome outcome = links.complete(bank.lastState(), "fictional-code", null, Map.of());
        BankAccountLink everyday = context.getBean(BankStatus.class).links(outcome.consentId()).stream()
                .filter(link -> DemoData.PRIVATE_CURRENT_IBAN.equals(link.iban())).findFirst().orElseThrow();
        Account account = context.getBean(AccountService.class).everyAccount().stream()
                .filter(a -> DemoData.PRIVATE_CURRENT_IBAN.equals(a.iban())).findFirst().orElseThrow();
        SyncSummary first = links.attach(outcome.consentId(), everyday.id(), account.id(), Map.of());
        if (first.state() != SyncSummary.State.DONE || first.failed() > 0) {
            throw new IllegalStateException("The first sync of the demo bank did not run well: " + first);
        }
        return outcome;
    }
}
