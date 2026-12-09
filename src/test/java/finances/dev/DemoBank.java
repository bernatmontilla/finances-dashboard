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
    /** A closed local port, for a test that has no bank page: pressing "Link a bank" or "Renew" reaches nothing, example.com included (hard rule 7). */
    static final String AUTHORISATION_URL = "https://127.0.0.1:9/ais/start";

    private DemoBank() {
    }

    /** The code the bank's page sends the browser back with for the personal and for the business accounts: the fake tells the two sessions apart by it. */
    static final String CODE_PERSONAL = "fictional-code";
    static final String CODE_BUSINESS = "fictional-code-business";
    /** The balance of the business account in the fake's answer: the figure the demo already shows. */
    static final String BUSINESS_BALANCE = "12345.67";

    /**
     * What the bank reports for the everyday account (issue #618), as the bank's own JSON: dates counted back from the clock, only names and IBANs of the
     * demo set, an entry reference each (so reading the same answer twice stores nothing twice), and a pending item. Three items, none in a budgeted
     * category except as a refund (which only lowers what a budget counts), and none that a fixed cost or a reservation would claim:
     * a refund of 12.50 by Corner Grocery, a gym day pass of 7.50 still pending, and 50.00 moved to the owner's own savings account (a transfer the
     * dashboard recognises by the IBAN, with no partner row: the savings account is not synced).
     */
    static String transactionsBody(LocalDate today) {
        return "{\"transactions\":[" + String.join(",",
                item("DEMO-B-1", "BOOK", "CRDT", "12.50", "debtor", "Corner Grocery", null, "booking_date", today.minusDays(1), "Refund, returned items"),
                item("DEMO-B-2", "PDNG", "DBIT", "7.50", "creditor", "Example Gym", DemoData.GYM_IBAN, "transaction_date", today, "Gym day pass"),
                item("DEMO-B-3", "BOOK", "DBIT", "50.00", "creditor", DemoData.OWNER, DemoData.PRIVATE_SAVINGS_IBAN, "booking_date", today.minusDays(3),
                        "Extra saving")) + "]}";
    }

    private static String item(String reference, String status, String direction, String amount, String party, String name, String iban, String dateField,
            LocalDate date, String description) {
        String own = "\"debtor_account\":{\"iban\":\"" + DemoData.PRIVATE_CURRENT_IBAN + "\"}";
        String other = iban == null ? "" : "\"" + party + "_account\":{\"iban\":\"" + iban + "\"},";
        if (party.equals("debtor")) {
            // Money coming in: the other party is the debtor and the owner's account is the creditor account.
            own = "\"creditor_account\":{\"iban\":\"" + DemoData.PRIVATE_CURRENT_IBAN + "\"}";
        }
        return "{\"entry_reference\":\"" + reference + "\",\"transaction_amount\":{\"currency\":\"EUR\",\"amount\":\"" + amount + "\"},\""
                + party + "\":{\"name\":\"" + name + "\"}," + other + own + ",\"credit_debit_indicator\":\"" + direction + "\",\"status\":\"" + status
                + "\",\"" + dateField + "\":\"" + date + "\",\"remittance_information\":[\"" + description + "\"]}";
    }

    /** The two consents of the demo: the one that is still valid, and the one that has ended. */
    public record Linked(LinkOutcome personal, LinkOutcome business) {
    }

    /**
     * What the fake bank answers, for every way the demo reaches it, in the setup and later in the browser (issues #617 to #619): the two sessions
     * and their renewals (told apart by the code the bank's page sends the browser back with), the balances of every account uid, the transactions
     * of the everyday account, the address of the bank's page, and a consent that lasts as long as the application asked for.
     */
    static void prepare(ApplicationContext context, FakeEnableBanking bank, String authorisationUrl) {
        Instant now = Instant.now();
        LocalDate today = LocalDate.now(context.getBean(Clock.class));
        bank.sessionFor(CODE_PERSONAL, "session-authorized", "session-renewed");
        bank.sessionFor(CODE_BUSINESS, "session-business", "session-business-renewed");
        bank.transactionsBody(transactionsBody(today));
        for (String uid : new String[] {FakeEnableBanking.CURRENT_UID, FakeEnableBanking.RENEWED_CURRENT_UID}) {
            bank.balancesBody(uid, balances(BALANCE, now, today));
        }
        for (String uid : new String[] {FakeEnableBanking.BUSINESS_UID, FakeEnableBanking.RENEWED_BUSINESS_UID}) {
            bank.balancesBody(uid, balances(BUSINESS_BALANCE, now, today));
        }
        bank.authorisationUrl(authorisationUrl);
        bank.followRequestedValidity(true);
    }

    private static String balances(String amount, Instant now, LocalDate today) {
        return "{\"balances\":[{\"name\":\"Booked balance\",\"balance_amount\":{\"currency\":\"EUR\",\"amount\":\"" + amount
                + "\"},\"balance_type\":\"CLBD\",\"last_change_date_time\":\"" + now + "\",\"reference_date\":\"" + today + "\"}]}";
    }

    /** Links the demo bank; the bank's page is a closed local port, so a click on it reaches nothing. */
    public static Linked link(ApplicationContext context, FakeEnableBanking bank) {
        return link(context, bank, AUTHORISATION_URL);
    }

    /**
     * Links the demo bank. Run it after {@link DemoData#fill}: a bank account takes no balance typed in by hand. {@code authorisationUrl} is the
     * bank's page that "Link a bank" and "Renew" send the browser to: {@link DemoBankPage#url()}, or an address that reaches nothing.
     */
    public static Linked link(ApplicationContext context, FakeEnableBanking bank, String authorisationUrl) {
        prepare(context, bank, authorisationUrl);
        // The personal consent of the setup ends in ten days; a consent made later, in the browser, lasts as long as the application asked for.
        bank.sessionValidUntil(Instant.now().plus(CONSENT_ENDS_IN));
        BankLinkService links = context.getBean(BankLinkService.class);
        LinkOutcome personal = linkAndSync(context, bank, links, CODE_PERSONAL, DemoData.PRIVATE_CURRENT_IBAN);
        LinkOutcome business = linkAndSync(context, bank, links, CODE_BUSINESS, DemoData.BUSINESS_CURRENT_IBAN);
        // Issue #617: the second consent has ended: the bank says its session has expired, and the next sync marks it. The account keeps its history
        // and shows "consent expired"; the consent page offers Renew.
        bank.sessionStatus(FakeEnableBanking.BUSINESS_SESSION_ID, "EXPIRED");
        context.getBean(BankSyncService.class).syncAll(SyncTrigger.USER, Map.of());
        bank.sessionValidUntil(null);
        return new Linked(personal, business);
    }

    /** One consent: starts the authorisation, comes back with this code, and attaches the account of this IBAN, which syncs once at once. */
    private static LinkOutcome linkAndSync(ApplicationContext context, FakeEnableBanking bank, BankLinkService links, String code, String iban) {
        links.start("NL", BANK_NAME, null);
        LinkOutcome outcome = links.complete(bank.lastState(), code, null, Map.of());
        BankAccountLink link = context.getBean(BankStatus.class).links(outcome.consentId()).stream()
                .filter(l -> iban.equals(l.iban())).findFirst().orElseThrow();
        Account account = context.getBean(AccountService.class).everyAccount().stream().filter(a -> iban.equals(a.iban())).findFirst().orElseThrow();
        SyncSummary first = links.attach(outcome.consentId(), link.id(), account.id(), Map.of());
        if (first.state() != SyncSummary.State.DONE || first.failed() > 0) {
            throw new IllegalStateException("The first sync of the demo bank did not run well: " + first);
        }
        return outcome;
    }
}
