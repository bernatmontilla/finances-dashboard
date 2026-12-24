package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Starts the real application on a temporary data folder and asks it for its pages. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApplicationTest {

    private static final Path DATA = createTempDataFolder();

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-data");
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

    @Value("${server.address}")
    String address;

    private HttpResponse<String> get(String path) throws Exception {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void overviewShowsNameVersionAndNoAccountsYet() throws Exception {
        HttpResponse<String> response = get("/");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("<h1>Today</h1>").contains("No accounts yet");
        // The version is the released one (#4), so only its shape is fixed here.
        assertThat(response.body()).containsPattern("Version \\d+\\.\\d+\\.\\d+");
        assertThat(response.body()).contains("name=\"viewport\"");
    }

    @Test
    void stylesheetIsServedByTheApplicationAndSupportsDarkMode() throws Exception {
        HttpResponse<String> response = get("/app.css");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("prefers-color-scheme: dark");
    }

    /** The address of a page's stylesheet and script changes with their content, so the browser keeps them without asking. */
    @Test
    void theStylesheetAndTheScriptAreKeptByTheBrowserUntilTheyChange() throws Exception {
        String page = get("/").body();
        for (String file : new String[] {"/app.css", "/app.js"}) {
            Matcher address = Pattern.compile("\"(" + Pattern.quote(file) + "\\?v=[0-9a-f]{16})\"").matcher(page);
            assertThat(address.find()).as(file + " on the page with its mark").isTrue();
            HttpResponse<String> marked = get(address.group(1));
            assertThat(marked.statusCode()).isEqualTo(200);
            assertThat(marked.headers().allValues("Cache-Control")).containsExactly("max-age=31536000, immutable");
            assertThat(get(file).headers().allValues("Cache-Control")).containsExactly("no-cache");
            assertThat(get(file + "?v=an-older-one").headers().allValues("Cache-Control")).containsExactly("no-cache");
        }
    }

    @Test
    void pagesAndFilesAreSentCompressedToABrowserThatAsksForIt() throws Exception {
        for (String path : new String[] {"/", "/app.css", "/app.js"}) {
            HttpResponse<byte[]> response = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Accept-Encoding", "gzip").build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertThat(response.headers().firstValue("Content-Encoding")).as(path).hasValue("gzip");
            assertThat(new GZIPInputStream(new ByteArrayInputStream(response.body())).readAllBytes().length).isGreaterThan(response.body().length * 2);
        }
    }

    @Test
    void healthAnswers200WithTheVersionWhenTheDatabaseIsReachable() throws Exception {
        HttpResponse<String> response = get("/health");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"status\":\"ok\"").containsPattern("\"version\":\"\\d+\\.\\d+\\.\\d+");
    }

    @Test
    void theDatabaseIsCreatedInTheDataFolderByTheFirstMigration() {
        assertThat(DATA.resolve("finances.db")).exists();
    }

    @Test
    void bindsToLoopbackOnly() {
        assertThat(address).isEqualTo("127.0.0.1");
    }
}
