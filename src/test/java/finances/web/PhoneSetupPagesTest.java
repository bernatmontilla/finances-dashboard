package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.sync.FakeNtfy;
import finances.testing.TemporaryDataFolder;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Setting up a phone without touching the configuration (docs/decisions/phone-setup.md), through the real application with a fake ntfy on this machine
 * as the public server. Fictional data only.
 */
@ExtendWith(TemporaryDataFolder.RemovedAfterTheContext.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class PhoneSetupPagesTest {

    private static final Path DATA = TemporaryDataFolder.create("finances-test-phone");
    private static final Path FILE = DATA.resolve("secrets").resolve("ntfy-address");
    private static final FakeNtfy NTFY = startNtfy();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    private static FakeNtfy startNtfy() {
        try {
            return new FakeNtfy();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
        registry.add("finances.outbound.ntfy.public-server", NTFY::base);
    }

    @AfterAll
    static void stop() {
        NTFY.close();
    }

    @LocalServerPort
    int port;

    @BeforeEach
    void withoutAnAddress() throws IOException {
        Files.deleteIfExists(FILE);
    }

    private HttpResponse<String> send(String path, String form, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (headers.length > 0) {
            request.headers(headers);
        }
        return CLIENT.send(form == null ? request.build() : request.header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private String page(String path) throws Exception {
        HttpResponse<String> answer = send(path, null);
        assertThat(answer.statusCode()).isEqualTo(200);
        return answer.body();
    }

    private static String location(HttpResponse<?> response) {
        assertThat(response.statusCode()).isEqualTo(302);
        return response.headers().firstValue("Location").orElseThrow().replaceFirst("^http://[^/]+", "");
    }

    private static String phone(String page) {
        int from = page.indexOf("<section id=\"phone\">");
        assertThat(from).isPositive();
        return page.substring(from, page.indexOf("</section>", from));
    }

    @Test
    void aButtonMakesALongRandomAddressAndTheTestArrivesThere() throws Exception {
        assertThat(phone(page("/settings/notifications"))).contains("Make an address for my phone").contains("a long random name on 127.0.0.1").doesNotContain("Connect a phone");

        assertThat(location(send("/settings/notifications/phone", ""))).isEqualTo("/settings/notifications?notification=address#phone");
        String shown = page("/settings/notifications?notification=address");
        Matcher name = Pattern.compile("<code class=\"phone-name\">(finances-[a-z2-9]{20})</code>").matcher(phone(shown));
        assertThat(name.find()).isTrue();
        String topic = name.group(1);
        assertThat(phone(shown)).as("opens the Android app").contains("href=\"ntfy://" + NTFY.base().substring("http://".length()) + "/" + topic + "?display=Finances+dashboard&amp;secure=false\"")
                .contains("The address is saved").as("an iPhone looks at ntfy.sh, so any other server is named").contains("use of another server").contains(">" + NTFY.base() + "</code>")
                .contains("A phone that is connected now gets nothing any more");
        assertThat(shown).satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);

        assertThat(location(send("/settings/notifications/test", ""))).isEqualTo("/settings/notifications?notification=sent#phone");
        assertThat(phone(page("/settings/notifications?notification=sent"))).as("the result is at the button, the steps stay open").contains("The test message was sent.")
                .containsPattern("<details class=\"details\" open=\"open\">\\s*<summary>Connect a phone");
        assertThat(phone(page("/settings/notifications"))).doesNotContainPattern("<details class=\"details\" open=\"open\">\\s*<summary>Connect a phone");
        assertThat(NTFY.requests("/" + topic)).hasSize(1).allSatisfy(request -> assertThat(request.header("click")).as("nobody asked for a link").isNull());

        send("/settings/notifications/phone", "");
        assertThat(phone(page("/settings/notifications"))).as("another one every time").doesNotContain(topic);
    }

    @Test
    void theAddressIsAFileOfThisUserAloneAndInNoBackupOrExport() throws Exception {
        send("/settings/notifications/phone", "");
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(FILE))).isEqualTo("rw-------");
        String topic = Files.readAllLines(FILE).getFirst().replaceFirst(".*/", "");
        for (String path : List.of("/settings/backup/download", "/settings/export")) {
            HttpResponse<byte[]> zip = CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertThat(zip.statusCode()).isEqualTo(200);
            try (var entries = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(zip.body()))) {
                for (var entry = entries.getNextEntry(); entry != null; entry = entries.getNextEntry()) {
                    assertThat(new String(entries.readAllBytes(), StandardCharsets.ISO_8859_1)).as(entry.getName()).doesNotContain(topic);
                }
            }
        }
    }

    @Test
    void aMessageLinksToTheAddressTheOwnerUsesOnlyWhenAsked() throws Exception {
        send("/settings/notifications/address", "link=on&address=" + URLEncoder.encode(NTFY.base() + "/own-topic", StandardCharsets.UTF_8),
                "Origin", "http://127.0.0.1:" + port);
        String section = phone(page("/settings/notifications"));
        assertThat(section).as("the box is as it is now").containsPattern("name=\"link\"[^>]*checked=\"checked\"");
        assertThat(section).contains("A tap on one opens this dashboard.").contains(">own-topic</code>");
        send("/settings/notifications/test", "");
        assertThat(NTFY.requests("/own-topic").getLast().header("click")).isEqualTo("http://127.0.0.1:" + port + "/settings/notifications");
    }

    @Test
    void aLinkThatCannotBeMadeIsLeftOutAndSaid() throws Exception {
        assertThat(location(send("/settings/notifications/phone", "link=on"))).as("no Origin: the address of the dashboard is not known")
                .isEqualTo("/settings/notifications?notification=address&link=none#phone");
        assertThat(Files.readAllLines(FILE)).hasSize(1);
        assertThat(phone(page("/settings/notifications?notification=address&link=none"))).contains("The address is saved").contains("The messages have no link");
    }

    /** The owner allowed amounts for the server of that moment, not for any other. */
    @Test
    void amountsAreSwitchedOffWhenMessagesMoveToAServerThatIsNotOnThePrivateNetwork() throws Exception {
        send("/settings/notifications/phone", "");
        assertThat(location(send("/settings/notifications", "include=on"))).isEqualTo("/settings/notifications?notification=saved");
        assertThat(location(send("/settings/notifications/phone", ""))).as("the same private server").isEqualTo("/settings/notifications?notification=address#phone");
        assertThat(page("/settings/notifications")).containsPattern("name=\"include\"[^>]*checked=\"checked\"");

        assertThat(location(send("/settings/notifications/address", "address=" + URLEncoder.encode("https://example.com/finances-test", StandardCharsets.UTF_8))))
                .isEqualTo("/settings/notifications?notification=address&amounts=off#phone");
        String page = page("/settings/notifications?notification=address&amounts=off");
        assertThat(phone(page)).contains("Amounts and names are switched off");
        assertThat(page).doesNotContainPattern("name=\"include\"[^>]*checked=\"checked\"");
    }

    @Test
    void aRefusedAddressKeepsTheTick() throws Exception {
        assertThat(phone(send("/settings/notifications/address", "link=on&address=nothing").body())).containsPattern("name=\"link\" aria-describedby=\"phone-link-own-hint\" checked=\"checked\"");
        assertThat(phone(send("/settings/notifications/address", "address=nothing").body())).doesNotContainPattern("phone-link-own-hint\" checked");
    }

    @Test
    void anAddressThatIsNoTopicIsRefusedNextToTheFieldAndChangesNothing() throws Exception {
        for (String typed : List.of("", "finances", "ftp://example.com/a", "https://example.com", "https://example.com/", "https://example.com/two words", "https://sam:x@example.com/a",
                "https://example.com/a?auth=b", "https://example.com/" + "a".repeat(65), "https://example.com/a\nb")) {
            HttpResponse<String> refused = send("/settings/notifications/address", "address=" + URLEncoder.encode(typed, StandardCharsets.UTF_8));
            assertThat(refused.statusCode()).as(typed).isEqualTo(400);
            assertThat(phone(refused.body())).as(typed).contains("id=\"address-error\"").contains("aria-invalid=\"true\"");
            assertThat(FILE).doesNotExist();
        }
    }

    @Test
    void removingItStopsTheMessages() throws Exception {
        send("/settings/notifications/phone", "");
        assertThat(location(send("/settings/notifications/address/remove", ""))).isEqualTo("/settings/notifications?notification=removed#phone");
        assertThat(FILE).doesNotExist();
        String page = page("/settings/notifications?notification=removed");
        assertThat(page).contains("The address is removed.").contains("Nothing is sent yet").doesNotContain("Send a test</button>");
        assertThat(location(send("/settings/notifications/test", ""))).isEqualTo("/settings/notifications");
    }
}
