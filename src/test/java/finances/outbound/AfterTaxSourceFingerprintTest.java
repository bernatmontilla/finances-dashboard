package finances.outbound;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Which source an address is (issue #45): scheme, host and path only; the port, user info and query are not part of it. Fictional hosts. */
class AfterTaxSourceFingerprintTest {

    @TempDir
    Path folder;

    private finances.data.DataFolder data;

    @BeforeEach
    void open() {
        data = finances.data.DataFolder.open(folder.toString());
    }

    @AfterEach
    void close() {
        data.close();
    }

    private String of(String url) {
        return new AfterTaxClient(new AfterTaxToken(data), url, Duration.ofSeconds(1)).sourceFingerprint().orElse(null);
    }

    @Test
    void theHostIsCaseInsensitiveAndThePortIsNotPartOfIt() {
        String base = of("https://books.example.com/after-tax");

        assertThat(of("https://Books.Example.com/after-tax")).isEqualTo(base);
        assertThat(of("https://books.example.com:8443/after-tax")).isEqualTo(base);
    }

    @Test
    void aDifferentSchemeHostOrPathIsAnotherSourceAndATrailingSlashIsAnotherPath() {
        String base = of("https://books.example.com/after-tax");

        assertThat(of("http://books.example.com/after-tax")).isNotEqualTo(base);
        assertThat(of("https://other.example.com/after-tax")).isNotEqualTo(base);
        assertThat(of("https://books.example.com/after-tax/")).isNotEqualTo(base);
        assertThat(of("https://books.example.com/After-Tax")).as("the path is used exactly").isNotEqualTo(base);
    }

    @Test
    void anEmptyPathIsTheRootPath() {
        assertThat(of("https://books.example.com")).isEqualTo(of("https://books.example.com/"));
    }

    @Test
    void itIsLowerCaseHexOfSha256AndNotTheAddress() {
        String fingerprint = of("https://books.example.com/after-tax");

        assertThat(fingerprint).matches("[0-9a-f]{64}").doesNotContain("example");
    }

    @Test
    void withNoSourceConfiguredThereIsNone() {
        assertThat(of("")).isNull();
        assertThat(of("  ")).isNull();
    }
}
