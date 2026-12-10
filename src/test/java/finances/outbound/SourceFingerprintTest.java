package finances.outbound;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** One rule of "which source an address is" for every source (issue #626): the same address is the same source whichever client reads it. */
class SourceFingerprintTest {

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

    @Test
    void theAfterTaxAndTheBusinessFixedCostsClientGiveTheSameFingerprintForTheSameAddress() {
        String url = "https://books.example.com/export";

        String afterTax = new AfterTaxClient(new AfterTaxToken(data), url, Duration.ofSeconds(1)).sourceFingerprint().orElseThrow();
        String business = new BusinessFixedCostsClient(new BusinessFixedCostsToken(data), url, Duration.ofSeconds(1)).sourceFingerprint().orElseThrow();

        assertThat(business).isEqualTo(afterTax).isEqualTo(SourceFingerprint.of(URI.create(url)).orElseThrow()).matches("[0-9a-f]{64}");
    }

    @Test
    void schemeAndHostCaseAndThePortDoNotChangeItButTheSchemeHostAndPathDo() {
        String base = SourceFingerprint.of(URI.create("https://books.example.com/costs")).orElseThrow();

        assertThat(SourceFingerprint.of(URI.create("HTTPS://Books.Example.com:8443/costs")).orElseThrow()).isEqualTo(base);
        assertThat(SourceFingerprint.of(URI.create("http://books.example.com/costs")).orElseThrow()).isNotEqualTo(base);
        assertThat(SourceFingerprint.of(URI.create("https://other.example.com/costs")).orElseThrow()).isNotEqualTo(base);
        assertThat(SourceFingerprint.of(URI.create("https://books.example.com/costs/")).orElseThrow()).isNotEqualTo(base);
        assertThat(SourceFingerprint.of(URI.create("https://books.example.com")).orElseThrow())
                .isEqualTo(SourceFingerprint.of(URI.create("https://books.example.com/")).orElseThrow());
    }

    @Test
    void noAddressHasNoFingerprint() {
        assertThat(SourceFingerprint.of(null)).isEmpty();
        assertThat(new BusinessFixedCostsClient(new BusinessFixedCostsToken(data), "", Duration.ofSeconds(1)).sourceFingerprint()).isEmpty();
    }
}
