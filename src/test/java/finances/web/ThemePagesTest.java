package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.settings.Theme;
import finances.settings.ThemeService;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The theme switch of the Settings page (issue #305) through the real application on a temporary data folder: each choice is written on the
 * html element of every page, the error page included. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ThemePagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-theme");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void removeDataFolder() throws IOException {
        try (Stream<Path> paths = Files.walk(DATA)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    ThemeService themes;

    @BeforeEach
    void startFromSystem() {
        themes.set(Theme.SYSTEM);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Accept", "text/html").build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String body, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/settings/theme"))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body));
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> save(String value) throws Exception {
        return post("theme=" + URLEncoder.encode(value, StandardCharsets.UTF_8));
    }

    private static String htmlTag(String page) {
        int start = page.indexOf("<html");
        return page.substring(start, page.indexOf('>', start) + 1);
    }

    @Test
    void aFreshInstallationFollowsTheSystemOnEveryPageAndTheSettingsPageHasThreeLabelledChoices() throws Exception {
        for (String path : new String[] {"/", "/settings/appearance", "/accounts/99999"}) {
            assertThat(htmlTag(get(path).body())).as(path).contains("data-theme=\"system\"");
        }
        assertThat(get("/").body()).contains("<meta name=\"color-scheme\" content=\"light dark\">");

        String page = get("/settings/appearance").body();
        assertThat(page).contains("<legend>Theme</legend>").contains("id=\"theme-hint\"")
                .containsPattern("(?s)<label class=\"choice-box\">\\s*<input type=\"radio\" name=\"theme\" value=\"system\" checked=\"checked\">\\s*<span>System</span>")
                .containsPattern("(?s)<input type=\"radio\" name=\"theme\" value=\"light\">\\s*<span>Light</span>")
                .containsPattern("(?s)<input type=\"radio\" name=\"theme\" value=\"dark\">\\s*<span>Dark</span>");
    }

    @Test
    void savingLightChangesEveryPageAndAskForTheLightColourScheme() throws Exception {
        HttpResponse<String> saved = save("light");

        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(saved.headers().firstValue("Location").orElseThrow()).endsWith("/settings/appearance?theme=saved");
        for (String path : new String[] {"/", "/settings/appearance", "/accounts/99999"}) {
            assertThat(htmlTag(get(path).body())).as(path).contains("data-theme=\"light\"");
        }
        assertThat(get("/").body()).contains("<meta name=\"color-scheme\" content=\"light\">");
        assertThat(get("/settings/appearance?theme=saved").body()).contains("Theme saved.").containsPattern("value=\"light\" checked=\"checked\"");
    }

    @Test
    void savingDarkChangesEveryPageAndAskForTheDarkColourScheme() throws Exception {
        assertThat(save("dark").statusCode()).isEqualTo(302);

        for (String path : new String[] {"/", "/settings/appearance", "/accounts/99999"}) {
            assertThat(htmlTag(get(path).body())).as(path).contains("data-theme=\"dark\"");
        }
        assertThat(get("/").body()).contains("<meta name=\"color-scheme\" content=\"dark\">");
        assertThat(get("/settings/appearance").body()).containsPattern("value=\"dark\" checked=\"checked\"");
    }

    @Test
    void savingSystemAgainGoesBackToFollowingTheDevice() throws Exception {
        save("dark");
        assertThat(save("system").statusCode()).isEqualTo(302);

        assertThat(htmlTag(get("/").body())).contains("data-theme=\"system\"");
        assertThat(get("/").body()).contains("<meta name=\"color-scheme\" content=\"light dark\">");
    }

    @Test
    void aMissingOrUnknownValueAnswers400StoresNothingAndShowsTheSettingsPage() throws Exception {
        save("dark");

        for (String body : new String[] {"theme=blue", "theme=", "other=1", "theme=DARK"}) {
            HttpResponse<String> refused = post(body);
            assertThat(refused.statusCode()).as(body).isEqualTo(400);
            assertThat(refused.body()).as(body).contains("Choose System, Light or Dark.");
            assertThat(themes.current()).as(body).isEqualTo(Theme.DARK);
        }
    }

    @Test
    void aPostFromAnotherOriginIsRefusedAndStoresNothing() throws Exception {
        assertThat(post("theme=dark", "Sec-Fetch-Site", "cross-site").statusCode()).isEqualTo(403);
        assertThat(post("theme=dark", "Origin", "https://evil.example.com").statusCode()).isEqualTo(403);

        assertThat(themes.current()).isEqualTo(Theme.SYSTEM);
    }

    @Test
    void theSettingsPageWorksWithoutScript() throws Exception {
        assertThat(get("/settings/appearance").body()).satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
    }
}
