package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.money.Money;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The Forecast warning section of the settings page (issue #210) through the real application on a temporary data folder: the threshold the owner
 * sets, what the page says applies, a value that is refused, and going back to the setting of the installation. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ForecastWarningSettingsPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
        registry.add("finances.forecast.warn-below-euros", () -> "100");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-forecast-settings");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void cleanUp() throws IOException {
        try (Stream<Path> paths = Files.walk(DATA)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    AccountService accounts;

    @BeforeEach
    void notSet() {
        jdbc.sql("update notification_settings set forecast_warn_below_cents = null where id = 1").update();
    }

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String form) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/settings/forecast"))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(form)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String section(String page) {
        int from = page.indexOf("<section id=\"forecast\">");
        assertThat(from).as("the section is on the page").isPositive();
        return page.substring(from, page.indexOf("</section>", from));
    }

    @Test
    void untilTheOwnerSetsOneThePageShowsTheSettingOfTheInstallation() throws Exception {
        String section = section(get("/settings/sources").body());

        assertThat(section).contains("Warn when the lowest expected balance is below").contains("Now warning below €100.00, the setting of the installation.")
                .contains("name=\"warnBelow\"").contains("value=\"\"");
        assertThat(get("/settings/sources").body()).contains("id=\"forecast\"");
        assertThat(section).as("the field is behind the Change fold, closed unless refused").contains("<summary>Change</summary>").doesNotContain("open=\"open\"");
    }

    @Test
    void aSavedThresholdIsShownAppliesToTheForecastPageAndAnEmptyFieldGoesBack() throws Exception {
        // Issue #658: the sentence about the threshold is part of what the estimate assumed, which is shown only when there is an estimate.
        long everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001").id();
        accounts.addBalance(everyday, Money.eur(100_000), java.time.LocalDate.now());
        HttpResponse<String> saved = post("warnBelow=250.00");

        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(saved.headers().firstValue("Location").orElseThrow()).endsWith("/settings/sources?forecast=saved#forecast");
        assertThat(jdbc.sql("select forecast_warn_below_cents from notification_settings where id = 1").query(Long.class).single()).isEqualTo(25_000L);
        String section = section(get("/settings/sources?forecast=saved").body());
        assertThat(section).contains("Forecast warning saved.").contains("Now warning below €250.00, as you set it.").contains("value=\"250.00\"");
        assertThat(get("/forecast").body()).as("the forecast page names the threshold that applies").contains("below zero or below €250.00")
                .doesNotContain("below €100.00");

        assertThat(post("warnBelow=").statusCode()).isEqualTo(302);
        assertThat(jdbc.sql("select forecast_warn_below_cents from notification_settings where id = 1").query(Long.class).optional()).isEmpty();
        assertThat(section(get("/settings/sources").body())).contains("Now warning below €100.00, the setting of the installation.");
    }

    @Test
    void zeroIsAValueOfItsOwn() throws Exception {
        assertThat(post("warnBelow=0").statusCode()).isEqualTo(302);

        assertThat(section(get("/settings/sources").body())).contains("Now warning below €0.00, as you set it.");
    }

    @Test
    void aValueThatIsNotAnAmountFromZeroToOneMillionIsRefusedKeepsWhatWasTypedAndStoresNothing() throws Exception {
        for (String typed : new String[] {"abc", "-5", "1000000.01", "1,5,5"}) {
            HttpResponse<String> refused = post("warnBelow=" + typed);

            assertThat(refused.statusCode()).as(typed).isEqualTo(400);
            assertThat(section(refused.body())).as(typed).contains("The threshold must be an amount in euro from 0 to 1,000,000.00, or empty.")
                    .contains("aria-invalid=\"true\"").contains("value=\"" + typed + "\"");
            assertThat(section(refused.body())).as(typed + ": the Change fold is open, so the error is not hidden").contains("<details class=\"details\" open=\"open\">");
            assertThat(jdbc.sql("select forecast_warn_below_cents from notification_settings where id = 1").query(Long.class).optional()).as(typed)
                    .isEmpty();
        }
        assertThat(post("warnBelow=1000000.00").statusCode()).as("the largest value").isEqualTo(302);
    }
}
