package finances.dev;

import static org.assertj.core.api.Assertions.assertThat;

import finances.testing.TemporaryDataFolder;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The parts page of the new look is served at {@code /demo/parts} once the demo's switch is on (issue #722). The route was missing in the demo once because
 * the page test only renders the template, so this one asks over HTTP. Fictional data only.
 */
@ExtendWith(TemporaryDataFolder.RemovedAfterTheContext.class)
@DirtiesContext
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "finances.demo.parts=true")
class DemoPartsRouteTest {

    private static final Path DATA = TemporaryDataFolder.create("finances-test-parts-route");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    @Value("${local.server.port}")
    int port;

    @Test
    void thePartsPageAnswersWithEveryPart() throws Exception {
        HttpResponse<String> response = HttpClient.newHttpClient()
                .send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/demo/parts")).build(), HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("The parts of the new look").contains("class=\"headline-block\"").contains("class=\"decision-card\"");
    }
}
