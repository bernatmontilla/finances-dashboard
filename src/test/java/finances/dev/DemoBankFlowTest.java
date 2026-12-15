package finances.dev;

import static org.assertj.core.api.Assertions.assertThat;

import finances.sync.FakeAfterTaxSource;
import finances.sync.FakeBusinessFixedCostsSource;
import finances.sync.FakeEnableBanking;
import finances.sync.FakeNtfy;
import finances.sync.FakePrivateExpensesSource;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The whole bank link flow of the demo, walked as the browser walks it (issue #619): Renew on the ended consent, the bank's page, Approve, the
 * callback, the consent page; and Deny. The bank's page is {@link DemoBankPage}, https on 127.0.0.1 with a certificate of its own, trusted here
 * and nowhere else. This class has its own application and data folder because the walk changes the consents the other demo tests read.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DemoBankFlowTest {

    private static final Path DATA = createTempDataFolder();
    private static FakeAfterTaxSource source;
    private static FakeEnableBanking bank;
    private static FakeNtfy ntfy;
    private static FakeBusinessFixedCostsSource costs;
    private static FakePrivateExpensesSource expenses;
    private static DemoBankPage bankPage;
    private static final String APP_ADDRESS = "http://127.0.0.1:8080";
    private static final HttpClient APP = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    private static HttpClient bankClient;
    private static DemoBank.Linked linked;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        Files.createDirectories(DATA.resolve("secrets"));
        Files.writeString(DATA.resolve("secrets").resolve("after-tax-token"), DemoApplication.TOKEN + "\n");
        bank = new FakeEnableBanking();
        bank.install(DATA, false);
        bankPage = DemoBankPage.start(bank);
        bankClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).sslContext(bankPage.trust()).build();
        source = new FakeAfterTaxSource();
        source.answer(FakeAfterTaxSource.valid(Instant.now()));
        ntfy = new FakeNtfy();
        costs = new FakeBusinessFixedCostsSource();
        costs.answerCosts(Instant.now(), DemoApplication.demoCosts());
        expenses = new FakePrivateExpensesSource();
        expenses.answerExpenses(Instant.now(), DemoApplication.demoExpenses());
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
        registry.add("finances.outbound.enable-banking.base-url", bank::baseUrl);
        registry.add("finances.sync.redirect-url", () -> APP_ADDRESS + "/settings/bank/callback");
        registry.add("finances.outbound.after-tax.url", source::url);
        registry.add("finances.outbound.ntfy.url", ntfy::url);
        registry.add("finances.outbound.business-fixed-costs.url", costs::url);
        registry.add("finances.outbound.private-expenses.url", expenses::url);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-demo-flow");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void cleanUp() throws IOException {
        bankPage.close();
        bank.close();
        source.close();
        ntfy.close();
        costs.close();
        expenses.close();
        // Issue #779: SQLite removes its -shm/-wal files while the folder is walked, so a file that is already gone is not an error.
        Files.walkFileTree(DATA, new java.nio.file.SimpleFileVisitor<Path>() {
            @Override
            public java.nio.file.FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes attrs) throws IOException {
                Files.deleteIfExists(file);
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult visitFileFailed(Path file, IOException exc) {
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.deleteIfExists(dir);
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
    }

    @LocalServerPort
    int port;

    @Autowired
    ApplicationContext context;

    @Autowired
    JdbcClient jdbc;

    private static boolean filled;

    private void fillOnce() {
        if (!filled) {
            DemoData.fill(context);
            linked = DemoBank.link(context, bank, bankPage.url());
            filled = true;
        }
    }

    private HttpResponse<String> app(String method, String path, String form) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (form == null) {
            request.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            request.header("Content-Type", "application/x-www-form-urlencoded").method(method, HttpRequest.BodyPublishers.ofString(form));
        }
        return APP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> bankPage(String address) throws Exception {
        return bankClient.send(HttpRequest.newBuilder(URI.create(address)).build(), HttpResponse.BodyHandlers.ofString());
    }

    /** A redirect's address as a path with its query: the application answers with an absolute address of its own, on its real port. */
    private static String pathOf(String location) {
        URI uri = URI.create(location);
        return uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
    }

    /** The callback address the bank sent the browser to, with the application's real port in it (the test application has a random one). */
    private String backToTheApplication(HttpResponse<String> approved) {
        String location = approved.headers().firstValue("Location").orElseThrow();
        assertThat(location).startsWith(APP_ADDRESS + "/settings/bank/callback?state=");
        return location.substring(APP_ADDRESS.length());
    }

    @Test
    @Order(1)
    void theBankPageIsHttpsOnThisMachineAndOffersApproveAndDenyWithoutLoadingAnythingElse() throws Exception {
        fillOnce();
        assertThat(bankPage.url()).startsWith("https://127.0.0.1:");
        HttpResponse<String> page = bankPage(bankPage.url());
        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("Example Bank").contains("Approve").contains("Deny").contains("fictional").contains("cannot start a payment")
                .doesNotContain("<script").doesNotContain("<link").doesNotContain("<img").doesNotContain("src=").doesNotContainPattern("https?://(?!127\\.0\\.0\\.1)");
    }

    @Test
    @Order(2)
    void renewingTheEndedBusinessConsentInTheBrowserGivesAValidConsentWithTheSameAccount() throws Exception {
        fillOnce();
        long ended = linked.business().consentId();
        assertThat(jdbc.sql("select status from bank_consent where id = ?").param(ended).query(String.class).single()).isEqualTo("expired");
        // 1. Renew on the consent page: the application starts an authorisation and sends the browser to the bank's page.
        HttpResponse<String> renew = app("POST", "/settings/bank/consents/" + ended + "/renew", "");
        assertThat(renew.statusCode()).as("a redirect to the bank").isIn(302, 303);
        assertThat(renew.headers().firstValue("Location")).contains(bankPage.url());
        // 2. The bank's page, 3. the owner shares the business account, 4. the browser goes back to the application's callback.
        assertThat(bankPage(bankPage.url()).statusCode()).isEqualTo(200);
        HttpResponse<String> approved = bankPage(bankPage.url().replace("/ais/start", "/ais/approve?profile=business"));
        assertThat(approved.statusCode()).isEqualTo(302);
        String callback = backToTheApplication(approved);
        assertThat(callback).contains("code=" + DemoBank.CODE_BUSINESS);
        HttpResponse<String> back = app("GET", callback, null);
        assertThat(back.statusCode()).as("a redirect to the consent page").isIn(302, 303);
        String consentPage = pathOf(back.headers().firstValue("Location").orElseThrow());
        assertThat(consentPage).matches("/settings/bank/consents/\\d+\\?reattached=1");
        // 5. The new consent page: valid, the business account linked to it, and it lasts about as long as the application asked for.
        HttpResponse<String> consent = app("GET", consentPage, null);
        assertThat(consent.statusCode()).isEqualTo(200);
        assertThat(consent.body()).contains("Business (Example Bank)").doesNotContain("Consent expired.");
        long renewed = Long.parseLong(consentPage.replaceAll("\\D+(\\d+)\\D+.*", "$1"));
        assertThat(renewed).isNotEqualTo(ended);
        assertThat(jdbc.sql("select count(*) from bank_consent where id = ?").param(ended).query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select status from bank_consent where id = ?").param(renewed).query(String.class).single()).isEqualTo("authorized");
        long days = jdbc.sql("select cast(julianday(valid_until) - julianday('now') as integer) from bank_consent where id = ?").param(renewed)
                .query(Long.class).single();
        assertThat(days).isBetween(150L, 180L);
        assertThat(jdbc.sql("select a.name from bank_account b join account a on a.id = b.account_id where b.consent_id = ?").param(renewed)
                .query(String.class).single()).isEqualTo("Business (Example Bank)");
    }

    @Test
    @Order(3)
    void denyingOnTheBankPageStoresNothingAndTheApplicationSaysItWasDenied() throws Exception {
        fillOnce();
        long consents = jdbc.sql("select count(*) from bank_consent").query(Long.class).single();
        HttpResponse<String> start = app("POST", "/settings/bank/link", "country=NL&bank=Example+Bank");
        assertThat(start.statusCode()).as("a redirect to the bank").isIn(302, 303);
        assertThat(start.headers().firstValue("Location")).contains(bankPage.url());
        HttpResponse<String> denied = bankPage(bankPage.url().replace("/ais/start", "/ais/deny"));
        assertThat(denied.statusCode()).isEqualTo(302);
        String callback = backToTheApplication(denied);
        assertThat(callback).contains("error=access_denied");
        HttpResponse<String> back = app("GET", callback, null);
        assertThat(back.statusCode()).isBetween(300, 499);
        assertThat(jdbc.sql("select count(*) from bank_consent").query(Long.class).single()).isEqualTo(consents);
    }

    @Test
    @Order(4)
    void linkingTheBankAgainAndSharingThePersonalAccountsRenewsThePersonalConsent() throws Exception {
        fillOnce();
        long before = linked.personal().consentId();
        assertThat(app("POST", "/settings/bank/link", "country=NL&bank=Example+Bank").statusCode()).isIn(302, 303);
        HttpResponse<String> approved = bankPage(bankPage.url().replace("/ais/start", "/ais/approve?profile=personal"));
        HttpResponse<String> back = app("GET", backToTheApplication(approved), null);
        assertThat(pathOf(back.headers().firstValue("Location").orElseThrow())).matches("/settings/bank/consents/\\d+\\?reattached=1");
        assertThat(jdbc.sql("select count(*) from bank_consent where id = ?").param(before).query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from bank_account where account_id is not null and uid like 'bbbbbbbb%'").query(Long.class).single())
                .isEqualTo(1L);
        // The same answers again for the bank's transactions: nothing is stored twice.
        assertThat(jdbc.sql("select count(*) from transactions where source = 'bank'").query(Long.class).single()).isEqualTo(3L);
    }
}
