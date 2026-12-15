package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.sync.FakeAfterTaxSource;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The after-tax values that a restore or an undo brings back without a source stamp (a backup from before issue #45) are stamped with the configured
 * source right away, so they are not set apart. Through the real application on a temporary data folder. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AfterTaxAfterRestorePagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final FakeAfterTaxSource SOURCE = startSource();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.outbound.after-tax.url", SOURCE::url);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-aftertax-restore");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static FakeAfterTaxSource startSource() {
        try {
            return new FakeAfterTaxSource();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void removeDataFolder() throws IOException {
        SOURCE.close();
        try (Stream<Path> paths = Files.walk(DATA)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private HttpResponse<String> post(String path, String confirm) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("confirm=" + URLEncoder.encode(confirm, StandardCharsets.UTF_8))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String location(HttpResponse<?> response) {
        URI target = URI.create(response.headers().firstValue("Location").orElseThrow());
        return target.getRawPath() + (target.getRawQuery() == null ? "" : "?" + target.getRawQuery());
    }

    private Path download(String name) throws Exception {
        Path file = DATA.resolveSibling(DATA.getFileName() + "-" + name);
        Files.deleteIfExists(file);
        HttpResponse<Path> response = CLIENT.send(
                HttpRequest.newBuilder(uri("/settings/backup/download")).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofFile(file));
        assertThat(response.statusCode()).isEqualTo(200);
        return file;
    }

    private String upload(Path file) throws Exception {
        String boundary = "----finances" + HexFormat.of().formatHex(new SecureRandom().generateSeed(8));
        String head = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + file.getFileName()
                + "\"\r\nContent-Type: application/zip\r\n\r\n";
        String tail = "\r\n--" + boundary + "--\r\n";
        HttpRequest request = HttpRequest.newBuilder(uri("/settings/backup/check"))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.concat(HttpRequest.BodyPublishers.ofString(head), HttpRequest.BodyPublishers.ofFile(file),
                        HttpRequest.BodyPublishers.ofString(tail)))
                .build();
        HttpResponse<String> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(302);
        return location(response);
    }

    private void unstamped(String asOf, long cents) {
        jdbc.sql("insert into after_tax_value (received_at, as_of, available_cents, mismatch, source_fingerprint) values (?, ?, ?, 0, null)")
                .params(asOf, asOf, cents).update();
    }

    private long unstampedCount() {
        return jdbc.sql("select count(*) from after_tax_value where source_fingerprint is null").query(Long.class).single();
    }

    @Test
    void aRestoreAndAnUndoStampTheValuesThatComeBackWithoutAStampAndSetNothingApart() throws Exception {
        jdbc.sql("delete from after_tax_reserved").update();
        jdbc.sql("delete from after_tax_value").update();
        unstamped("2026-01-02T12:00:00Z", 100_000);
        Path backup = download("unstamped.zip");
        String confirmPath = upload(backup);
        // What the owner has now, which an undo brings back: another value that nothing has stamped.
        unstamped("2026-01-03T12:00:00Z", 110_000);
        assertThat(unstampedCount()).isEqualTo(2);

        HttpResponse<String> restored = post(confirmPath, "RESTORE");

        assertThat(restored.statusCode()).isEqualTo(302);
        assertThat(location(restored)).endsWith("/settings/backup?done=restored");
        assertThat(jdbc.sql("select count(*) from after_tax_value").query(Long.class).single()).isEqualTo(1);
        assertThat(unstampedCount()).as("the restored value is stamped with the configured source").isZero();
        assertThat(CLIENT.send(HttpRequest.newBuilder(uri("/settings/sources")).build(), HttpResponse.BodyHandlers.ofString()).body()).doesNotContain("are set apart");

        HttpResponse<String> undone = post("/settings/backup/undo", "UNDO");

        assertThat(undone.statusCode()).isEqualTo(302);
        assertThat(location(undone)).endsWith("/settings/backup?done=undone");
        assertThat(jdbc.sql("select count(*) from after_tax_value").query(Long.class).single()).isEqualTo(2);
        assertThat(unstampedCount()).as("the value of the database that comes back is stamped too").isZero();
        assertThat(CLIENT.send(HttpRequest.newBuilder(uri("/settings/sources")).build(), HttpResponse.BodyHandlers.ofString()).body()).doesNotContain("are set apart");
    }
}
