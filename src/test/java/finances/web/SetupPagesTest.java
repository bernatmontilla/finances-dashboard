package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.testing.TemporaryDataFolder;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The first setup list on Today and on its own page, through the real application. Fictional data only. */
@ExtendWith(TemporaryDataFolder.RemovedAfterTheContext.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class SetupPagesTest {

    private static final Path DATA = TemporaryDataFolder.create("finances-test-setup");
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    @LocalServerPort
    int port;

    @Autowired
    AccountService accounts;

    @Autowired
    TransactionService transactions;

    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void empty() {
        for (String table : List.of("bank_account", "bank_consent", "transactions", "balance", "account")) {
            jdbc.sql("delete from " + table).update();
        }
        jdbc.sql("update appearance set setup_hidden_at = null").update();
    }

    private String get(String path) throws Exception {
        HttpResponse<String> response = CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(path).isEqualTo(200);
        return response.body();
    }

    private String post(String path) throws Exception {
        HttpResponse<String> response = CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString("")).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(path).isEqualTo(302);
        return response.headers().firstValue("Location").orElse("");
    }

    private static String step(String page, String code) {
        int from = page.indexOf("id=\"setup-" + code + "\"");
        assertThat(from).as("step " + code).isPositive();
        return page.substring(from, page.indexOf("</li>", from));
    }

    @Test
    void anEmptyInstallationSaysToLinkTheBanksFirstAndShowsWhatComesLater() throws Exception {
        String page = get("/");

        assertThat(step(page, "banks")).contains("To do").contains("so no spending is missed").contains("class=\"button filled\" href=\"/settings/sources#bank\"")
                .contains("See how to link a bank");
        assertThat(step(page, "categories")).contains("Later").doesNotContain("href=");
        assertThat(page).doesNotContain("Nothing needs you").doesNotContain("id=\"setup-business-card\"").contains("Do these once");
        assertThat(page).satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
    }

    @Test
    void withAnAccountTodayShowsOnlyWhatIsLeftAndThePageShowsEveryStep() throws Exception {
        long id = accounts.addManual("Example Bank current", Scope.PRIVATE, Kind.CURRENT, "").id();
        assertThat(get("/")).as("nothing is left to do").doesNotContain("id=\"setup\"").contains("Nothing needs you");

        transactions.deliver(id, Source.CSV, List.of(new DeliveredTransaction(LocalDate.of(2001, 1, 2), null, -1_234, "EUR", "Corner Grocery", null, "Groceries",
                TransactionStatus.BOOKED, "SETUP-1", "raw")));

        String today = get("/");
        assertThat(step(today, "categories")).contains("1 older payment has no category").contains("href=\"/history-cleanup?sort=amount\"");
        assertThat(today).doesNotContain("id=\"setup-banks\"").contains("1 of 4 done").contains("href=\"/setup\"");
        assertThat(today.indexOf("id=\"needs-you\"")).as("what needs the owner comes first").isPositive().isLessThan(today.indexOf("id=\"setup\""));
        assertThat(today).as("one line that opens").containsPattern("<details class=\"details\">\\s*<summary><h2 id=\"setup-title\"");
        String all = get("/setup");
        assertThat(step(all, "banks")).contains("1 account is in use").contains(">Done<");
        assertThat(step(all, "own-ibans")).contains("If you have any").contains("href=\"/transfers/own-ibans\"");
        assertThat(all).satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
    }

    @Test
    void aBusinessAccountAddsTheBusinessCardUntilTheBookkeepingToolAnswers() throws Exception {
        accounts.addManual("Example Bank business", Scope.BUSINESS, Kind.CURRENT, "");

        assertThat(step(get("/"), "business-card")).contains("not connected yet").contains("href=\"/settings/sources#private-expenses\"");
    }

    @Test
    void anAccountOfALinkedBankThatWasNotAddedIsLedToItsPage() throws Exception {
        jdbc.sql("insert into bank_consent (id, bank_name, bank_country, psu_type, created_at, valid_until, status, status_changed_at) "
                + "values (5, 'Example Bank', 'NL', 'personal', '2026-01-01T00:00:00Z', '2099-01-01T00:00:00Z', 'authorized', '2026-01-01T00:00:00Z')").update();
        jdbc.sql("insert into bank_account (consent_id, uid, iban, currency) values (5, 'uid-1', 'NL51XMPL0000000001', 'EUR')").update();

        assertThat(get("/")).as("no account is in use yet, so the list still takes the place of Needs you").doesNotContain("Nothing needs you").contains("id=\"setup-categories\"");
        assertThat(step(get("/"), "banks")).contains("1 account of a linked bank is not added yet").contains("href=\"/settings/bank/consents/5\"").contains(">Add it<");
    }

    @Test
    void theListIsHiddenOnTodayOnlyAndCanBeShownAgain() throws Exception {
        String back = post("/setup/hide");
        assertThat(back).endsWith("/?setupList=hidden");
        assertThat(get("/?setupList=hidden")).contains("The setup list is hidden here.").contains("href=\"/setup\"").doesNotContain("id=\"setup\"");
        assertThat(get("/")).doesNotContain("id=\"setup\"").doesNotContain("The setup list is hidden").as("no account, so this would be no answer").doesNotContain("Nothing needs you");
        assertThat(get("/setup")).contains("Link your banks").contains("Show this list on Today again").doesNotContain("action=\"/setup/hide\"");

        assertThat(post("/setup/show")).endsWith("/setup");
        assertThat(get("/")).contains("id=\"setup\"");
    }

    @Test
    void addingAnAccountByHandPointsToLinkingABank() throws Exception {
        assertThat(get("/accounts/new")).contains("Does your bank have a link?").contains("href=\"/settings/sources#bank\"");
        assertThat(get("/settings/sources")).contains("href=\"/setup\"");
    }
}
