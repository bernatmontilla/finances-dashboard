package finances.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.data.DataFolder;
import finances.outbound.NtfyAddress;
import finances.outbound.NtfyClient;
import finances.outbound.NtfyException;
import finances.outbound.NtfyToken;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The one request to the notification channel (issue #318) against a fake ntfy on this machine. Fictional data only. */
class NtfyClientTest {

    private static final String TOKEN = "fictional-token-0123456789";

    @TempDir
    Path folder;

    DataFolder dataFolder;
    FakeNtfy ntfy;

    @BeforeEach
    void open() throws IOException {
        dataFolder = DataFolder.open(folder.toString());
        ntfy = new FakeNtfy();
    }

    @AfterEach
    void close() throws Exception {
        ntfy.close();
        dataFolder.close();
    }

    private NtfyClient client(String url, String clickBase, Duration timeout) {
        return new NtfyClient(new NtfyToken(dataFolder), url, clickBase, timeout);
    }

    private NtfyClient client() {
        return client(ntfy.url(), "", Duration.ofSeconds(5));
    }

    private void writeToken(String content) throws IOException {
        Path secrets = folder.resolve("secrets");
        Files.createDirectories(secrets);
        Files.writeString(secrets.resolve("ntfy-token"), content);
    }

    /** The text of an RFC 2047 encoded word {@code =?UTF-8?B?...?=}. */
    private static String decoded(String header) {
        assertThat(header).startsWith("=?UTF-8?B?").endsWith("?=");
        String base64 = header.substring("=?UTF-8?B?".length(), header.length() - 2);
        return new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
    }

    private NtfyException failure(NtfyClient client) {
        try {
            client.send("Title", "Text", 3, "/settings/notifications");
        } catch (NtfyException e) {
            return e;
        }
        throw new AssertionError("the send should have failed");
    }

    // ----- the request

    @Test
    void theRequestIsOnePostWithAnEncodedTitleThePriorityAndTheUtf8TextAsTheBody() {
        client().send("Budget Été passed", "Café text €", 4, "/settings/notifications");

        assertThat(ntfy.requests()).hasSize(1);
        FakeNtfy.Request request = ntfy.requests().getFirst();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo(FakeNtfy.PATH);
        assertThat(request.header("Content-Type")).isEqualTo("text/plain; charset=utf-8");
        assertThat(decoded(request.header("Title"))).isEqualTo("Budget Été passed");
        assertThat(request.header("Priority")).isEqualTo("4");
        assertThat(request.body()).isEqualTo("Café text €");
    }

    @Test
    void withoutAClickBaseThereIsNoClickHeader() {
        client().send("Title", "Text", 3, "/settings/notifications");

        assertThat(ntfy.requests().getFirst().header("Click")).isNull();
    }

    @Test
    void aClickBaseGivesTheLinkToThePageAndItsTrailingSlashIsStripped() {
        client(ntfy.url(), ntfy.base() + "/", Duration.ofSeconds(5)).send("Title", "Text", 3, "/settings/notifications");
        client(ntfy.url(), "  " + ntfy.base() + "/dashboard//  ", Duration.ofSeconds(5)).send("Title", "Text", 3, "/budgets");

        assertThat(ntfy.requests().get(0).header("Click")).isEqualTo(ntfy.base() + "/settings/notifications");
        assertThat(ntfy.requests().get(1).header("Click")).isEqualTo(ntfy.base() + "/dashboard/budgets");
    }

    @Test
    void aTokenFileIsSentAsABearerTokenStrippedAndNoFileSendsNoAuthorization() throws Exception {
        client().send("Title", "Text", 3, "/x");
        writeToken("  " + TOKEN + "\n");
        client().send("Title", "Text", 3, "/x");
        writeToken("\n");
        client().send("Title", "Text", 3, "/x");

        assertThat(ntfy.requests().get(0).header("Authorization")).isNull();
        assertThat(ntfy.requests().get(1).header("Authorization")).isEqualTo("Bearer " + TOKEN);
        assertThat(ntfy.requests().get(2).header("Authorization")).as("an empty file is no token").isNull();
    }

    @Test
    void anyTwoXxAnswerIsSuccess() {
        ntfy.answer(204);

        client().send("Title", "Text", 3, "/x");

        assertThat(ntfy.requests()).hasSize(1);
    }

    @Test
    void aPriorityOutsideOneToFiveIsRefusedBeforeAnythingIsSent() {
        assertThatThrownBy(() -> client().send("Title", "Text", 6, "/x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client().send("Title", "Text", 0, "/x")).isInstanceOf(IllegalArgumentException.class);

        assertThat(ntfy.requests()).isEmpty();
    }

    // ----- what fails

    @Test
    void withoutAnAddressNothingIsSentAndTheReasonIsNotConfigured() {
        NtfyClient none = client("", "", Duration.ofSeconds(5));

        assertThat(none.configured()).isFalse();
        assertThat(failure(none).reason()).isEqualTo(NtfyException.Reason.NOT_CONFIGURED);
        assertThat(ntfy.requests()).isEmpty();
    }

    @Test
    void aStatusThatIsNotTwoXxIsAFailureWithItsCode() {
        ntfy.answer(500);

        NtfyException e = failure(client());

        assertThat(e.reason()).isEqualTo(NtfyException.Reason.STATUS);
        assertThat(e.status()).isEqualTo(500);
    }

    @Test
    void aRedirectIsNotFollowed() {
        ntfy.redirectTo(ntfy.url("/elsewhere"));

        NtfyException e = failure(client());

        assertThat(e.reason()).isEqualTo(NtfyException.Reason.STATUS);
        assertThat(e.status()).isEqualTo(302);
        assertThat(ntfy.requests("/elsewhere")).isEmpty();
        assertThat(ntfy.requests()).hasSize(1);
    }

    @Test
    void aServerThatNeverAnswersTimesOutWithinTheShortTimeout() {
        ntfy.hang();
        long started = System.nanoTime();

        NtfyException e = failure(client(ntfy.url(), "", Duration.ofMillis(600)));

        assertThat(e.reason()).isEqualTo(NtfyException.Reason.TIMEOUT);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(4));
    }

    @Test
    void aHostThatCannotBeReachedIsUnreachable() {
        String gone = ntfy.url();
        ntfy.close();

        assertThat(failure(client(gone, "", Duration.ofSeconds(5))).reason()).isEqualTo(NtfyException.Reason.UNREACHABLE);
    }

    @Test
    void aTokenWithAControlCharacterIsUnreadableAndNothingIsSent() throws Exception {
        writeToken("fictional\u0007token");

        assertThat(failure(client()).reason()).isEqualTo(NtfyException.Reason.TOKEN_UNREADABLE);
        writeToken("two words");
        assertThat(failure(client()).reason()).isEqualTo(NtfyException.Reason.TOKEN_UNREADABLE);
        assertThat(ntfy.requests()).isEmpty();
    }

    @Test
    void noExceptionHoldsTheAddressTheTokenTheTitleOrTheText() throws Exception {
        writeToken(TOKEN);
        ntfy.answer(500);
        NtfyClient client = client();
        NtfyException refused;
        try {
            client.send("leaky-title", "leaky-text", 3, "/x");
            throw new AssertionError("the send should have failed");
        } catch (NtfyException e) {
            refused = e;
        }

        assertThat(refused.getMessage()).isEqualTo("status");
        assertThat(refused.getCause()).isNull();
        assertThat(refused.getMessage() + refused).doesNotContain(TOKEN).doesNotContain("leaky").doesNotContain("127.0.0.1").doesNotContain(FakeNtfy.PATH);
    }

    // ----- the configuration

    @Test
    void aBadAddressStopsTheApplicationAtStartWithoutQuotingIt() {
        for (String bad : new String[] {"ftp://example.com/topic", "https://user:secret@example.com/topic", "https://example.com/topic?auth=secret",
                "https://example.com/topic#secret", "/just/a/path", "https:///no-host", "not an address"}) {
            assertThatThrownBy(() -> client(bad, "", Duration.ofSeconds(5)))
                    .as(bad).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("finances.outbound.ntfy.url").hasMessageNotContaining("secret").hasMessageNotContaining(bad);
        }
    }

    @Test
    void aBadClickBaseStopsTheApplicationAtStartWithoutQuotingIt() {
        for (String bad : new String[] {"ftp://example.com", "https://user:secret@example.com", "https://example.com?auth=secret",
                "https://example.com#secret", "/just/a/path", "https:///no-host"}) {
            assertThatThrownBy(() -> client(ntfy.url(), bad, Duration.ofSeconds(5)))
                    .as(bad).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("finances.outbound.ntfy.click-base-url").hasMessageNotContaining("secret").hasMessageNotContaining(bad);
        }
    }

    @Test
    void anEmptyAddressAndAnEmptyClickBaseAreNoChannelAndNoLink() {
        assertThat(client("", "", Duration.ofSeconds(5)).configured()).isFalse();
        assertThat(client("   ", "   ", Duration.ofSeconds(5)).configured()).isFalse();
        assertThat(client(ntfy.url(), "", Duration.ofSeconds(5)).configured()).isTrue();
        assertThat(client(ntfy.url(), "", Duration.ofSeconds(5)).https()).isFalse();
        assertThat(client("https://example.com/topic", "", Duration.ofSeconds(5)).https()).isTrue();
    }

    @Test
    void theAddressTheOwnerSetWinsAndTheTokenOfTheInstallerStaysWithTheServerOfTheInstaller() throws Exception {
        writeToken("fictional-token");
        NtfyAddress address = new NtfyAddress(dataFolder, ntfy.base());
        try (FakeNtfy other = new FakeNtfy()) {
            NtfyClient client = new NtfyClient(new NtfyToken(dataFolder), address, other.url(), other.base(), Duration.ofSeconds(5));
            client.send("Title", "Text", 3, "/budgets");
            assertThat(other.requests().getLast().header("authorization")).isEqualTo("Bearer fictional-token");
            assertThat(other.requests().getLast().header("click")).isEqualTo(other.base() + "/budgets");

            assertThat(address.set(ntfy.base() + "/own", null)).isTrue();
            assertThat(client.tokenPresent()).isFalse();
            client.send("Title", "Text", 3, "/budgets");
            assertThat(ntfy.requests("/own")).hasSize(1);
            assertThat(ntfy.requests("/own").getFirst().header("authorization")).as("another server never sees the token").isNull();
            assertThat(ntfy.requests("/own").getFirst().header("click")).as("nor the address of the dashboard, unless asked").isNull();

            assertThat(address.set(other.base() + "/another-topic", null)).isTrue();
            client.send("Title", "Text", 3, "/budgets");
            assertThat(other.requests("/another-topic").getFirst().header("authorization")).as("the same server, another topic").isEqualTo("Bearer fictional-token");

            address.remove();
            client.send("Title", "Text", 3, "/budgets");
            assertThat(other.requests()).hasSize(3);
        }
        NtfyClient button = new NtfyClient(new NtfyToken(dataFolder), address, "", "", Duration.ofSeconds(5));
        assertThat(address.makeRandom(null)).isTrue();
        String made = address.channel().orElseThrow().topic();
        button.send("Title", "Text", 3, "/budgets");
        assertThat(ntfy.requests("/" + made).getLast().header("authorization")).as("a token left behind never goes to the public server").isNull();
        address.remove();

        address = new NtfyAddress(dataFolder, "https://example.com");
        NtfyClient alone = new NtfyClient(new NtfyToken(dataFolder), address, "", "", Duration.ofSeconds(5));
        assertThat(alone.configured()).isFalse();
        address.set(ntfy.base() + "/own", null);
        alone.send("Title", "Text", 3, "/budgets");
        assertThat(ntfy.requests("/own").getLast().header("authorization")).as("with no other server the token is for this one").isEqualTo("Bearer fictional-token");
        assertThat(address.channel().orElseThrow().toString()).as("a log line shows no address").doesNotContain("own");

        Files.writeString(folder.resolve("secrets").resolve("ntfy-address"), "no address\n");
        assertThat(alone.configured()).as("a file that holds no address counts as none").isFalse();
    }
}
