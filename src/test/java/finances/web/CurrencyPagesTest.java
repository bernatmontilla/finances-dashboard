package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.money.Regional;
import finances.testing.TemporaryDataFolder;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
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
}
