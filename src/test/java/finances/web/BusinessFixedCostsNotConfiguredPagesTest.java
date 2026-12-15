package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Without {@code finances.outbound.business-fixed-costs.url} nothing about the source shows and nothing fails (issue #175). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BusinessFixedCostsNotConfiguredPagesTest {

    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        Path folder = Files.createTempDirectory("finances-test-business-fixed-costs-none");
        registry.add("finances.data-dir", folder::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    @LocalServerPort
    int port;

    private HttpResponse<String> send(HttpRequest.Builder builder) throws Exception {
        return CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void theSettingsSaysNotConfiguredAndTheOtherPagesShowNothingAndTheButtonDoesNothing() throws Exception {
        String settings = send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/settings/sources"))).body();
        assertThat(settings).contains("id=\"business-fixed-costs\"").contains("No business-fixed-costs source is configured.")
                .doesNotContain("Test the source").doesNotContain("Stored fixed costs");
        assertThat(send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/fixed-costs"))).body()).doesNotContain("From the bookkeeping tool");
        assertThat(send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/"))).body()).doesNotContain("(bookkeeping tool)");

        HttpResponse<String> test = send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/settings/business-fixed-costs/test"))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString("")));
        assertThat(test.statusCode()).isEqualTo(302);
        assertThat(test.headers().firstValue("Location").orElseThrow()).endsWith("/settings/sources#business-fixed-costs");
    }
}
