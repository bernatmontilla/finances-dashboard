package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.money.Regional;
import finances.settings.RegionalService;
import finances.testing.TemporaryDataFolder;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Choosing the currency of a new installation (docs/decisions/main-currency.md) through the real application. Fictional data only. */
@ExtendWith(TemporaryDataFolder.RemovedAfterTheContext.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class CurrencyPagesTest {

    private static final Path DATA = TemporaryDataFolder.create("finances-test-currency");
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    @AfterAll
    static void backToTheDefault() {
        Regional.useCurrency(Regional.DEFAULT_CURRENCY);
    }

    @LocalServerPort
    int port;

    @Autowired
    AccountService accounts;

    @Autowired
    RegionalService regional;

    @Autowired
    RegionalText text;

    @Autowired
    JdbcClient jdbc;

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Accept", "text/html").build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    /** One story, in the order it happens: the choice goes away with the first amount. */
    @Test
    void aNewInstallationChoosesItsCurrencyOnceAndEveryAmountIsInIt() throws Exception {
        assertThat(get("/").body()).as("the first page says which it is and where to change it").contains("Every amount will be in euro.")
                .contains("href=\"/settings/appearance#currency\"");
        assertThat(get("/settings/appearance").body()).containsPattern("<option value=\"EUR\" selected=\"selected\">Euro \\(EUR\\)</option>")
                .contains("<option value=\"SEK\">Swedish Krona (SEK)</option>").doesNotContain("value=\"JPY\"");

        for (String wrong : new String[] {"currency=JPY", "currency=", ""}) {
            HttpResponse<String> refused = post("/settings/currency", wrong);
            assertThat(refused.statusCode()).as(wrong).isEqualTo(400);
            assertThat(refused.body()).contains("Choose a currency from the list.").contains("aria-invalid=\"true\"");
        }

        HttpResponse<String> saved = post("/settings/currency", "currency=USD");
        assertThat(saved.statusCode()).isIn(302, 303);
        assertThat(saved.headers().firstValue("Location").orElseThrow()).endsWith("/settings/appearance?currency=saved");
        assertThat(get("/settings/appearance?currency=saved").body()).contains("Currency saved.").contains("<option value=\"USD\" selected=\"selected\">");
        assertThat(get("/").body()).contains("Every amount will be in US Dollar (USD).");
        assertThat(get("/categories").body()).as("an amount inside a choice").contains("at least $30.00 above it").doesNotContain("€");

        assertThat(post("/accounts", "name=Everyday&scope=private&kind=current").statusCode()).isIn(302, 303);
        long account = accounts.list(false).getFirst().account().id();
        assertThat(get("/accounts/" + account + "/balances").body()).contains("Amount (USD)");
        assertThat(post("/accounts/" + account + "/balances", "amount=1234.56&date=2026-01-31").statusCode()).isIn(302, 303);
        assertThat(get("/accounts/" + account).body()).contains("$1,234.56").doesNotContain("€");

        assertThat(get("/settings/appearance").body()).contains("Every amount is in US Dollar (USD).").contains("This cannot change any more").doesNotContain("name=\"currency\"");
        HttpResponse<String> late = post("/settings/currency", "currency=EUR");
        assertThat(late.statusCode()).isEqualTo(409);
        assertThat(late.body()).contains("An amount is stored already, so the currency stayed as it was.");
        assertThat(get("/accounts/" + account).body()).contains("$1,234.56");
    }

    @Test
    void aLongAmountGetsASmallerSizeSoItFitsAPhone() {
        assertThat(java.util.stream.Stream.of("€99,999.99", "-€9,999.99", "HUF\u00A01,234.56", "HUF\u00A0123,456.78", "HUF\u00A01,234,567.89", null).map(text::fit).toList())
                .containsExactly("", "", "long", "long", "longest", "");
    }

    /** A restore and an undo swap the database: the very next page has the currency of the one that is there now. */
    @Test
    void aRestoreAndAnUndoBringTheCurrencyOfTheirDatabase() throws Exception {
        String before = Regional.currency();
        String other = "USD".equals(before) ? "SEK" : "USD";
        Path backup = Files.createTempFile("finances-test-currency", ".zip");
        try {
            assertThat(CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/settings/backup/download")).POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.ofFile(backup)).statusCode()).isEqualTo(200);
            // Another database than the backup's, as after choosing the other currency on a new one.
            jdbc.sql("delete from balance").update();
            jdbc.sql("delete from private_free_day").update();
            assertThat(regional.chooseCurrency(other)).isTrue();

            String confirm = location(upload(backup));
            assertThat(post(confirm, "confirm=RESTORE").statusCode()).isIn(302, 303);
            assertThat(Regional.currency()).as("the backup's, before any page asks").isEqualTo(before);

            assertThat(post("/settings/backup/undo", "confirm=UNDO").statusCode()).isIn(302, 303);
            assertThat(Regional.currency()).as("the one that came back").isEqualTo(other);
        } finally {
            Files.deleteIfExists(backup);
        }
    }

    private static String location(HttpResponse<?> response) {
        return URI.create(response.headers().firstValue("Location").orElseThrow()).getRawPath();
    }

    private HttpResponse<String> upload(Path file) throws Exception {
        String boundary = "----finances-test-currency";
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/settings/backup/check"))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.concat(
                        HttpRequest.BodyPublishers.ofString("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"backup.zip\"\r\nContent-Type: application/zip\r\n\r\n"),
                        HttpRequest.BodyPublishers.ofFile(file), HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n")))
                .build();
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
