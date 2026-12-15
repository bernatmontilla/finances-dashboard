package finances.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.categories.CategoryService;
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
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * The transactions of the database that a restore or an undo brings back are categorised right away (issue #145), through the real
 * application on a temporary data folder. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CategoriseAfterRestorePagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-categorise-restore");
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
    AccountService accounts;

    @Autowired
    JdbcClient jdbc;

    @MockitoSpyBean
    CategoryService categories;

    /** The thread that looks at the data once at start-up must be done before a test sets its rows up. */
    private static void awaitTheStartUpPass() throws InterruptedException {
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if ("categorise-transactions".equals(thread.getName())) {
                thread.join(30_000);
                assertThat(thread.isAlive()).as("the start-up pass has finished").isFalse();
            }
        }
    }

    private long groceries;
    private Account current;

    @BeforeEach
    void emptyTheData() throws InterruptedException {
        awaitTheStartUpPass();
        reset(categories);
        jdbc.sql("delete from transaction_category").update();
        jdbc.sql("delete from transaction_no_category").update();
        jdbc.sql("delete from transactions").update();
        jdbc.sql("delete from category_rule").update();
        jdbc.sql("delete from account").update();
        current = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        groceries = categories.categories().stream().filter(c -> c.name().equals("Groceries")).findFirst().orElseThrow().id();
        categories.addRule(new CategoryService.RuleInput("corner grocery", null, null, null, null, null, groceries));
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private HttpResponse<String> post(String path, Map<String, String> form) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        return CLIENT.send(HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String location(HttpResponse<?> response) {
        URI target = URI.create(response.headers().firstValue("Location").orElseThrow());
        return target.getRawPath() + (target.getRawQuery() == null ? "" : "?" + target.getRawQuery());
    }

    /** A row from Corner Grocery that the rules have not looked at; {@code cleanVersion} null means no clean fields either. */
    private long shop(String reference, Integer cleanVersion) {
        return jdbc.sql("insert into transactions (account_id, booking_date, amount_cents, counterparty_name, description, status, source, fingerprint, "
                        + "occurrence, reference, raw, first_seen_at, last_seen_at, clean_version) values (?, '2026-06-10', -1234, 'Corner Grocery', 'Weekly shop', "
                        + "'booked', 'csv', ?, 1, ?, 'raw line', '2026-06-16T10:00:00Z', '2026-06-16T10:00:00Z', ?) returning id")
                .params(current.id(), "f" + reference, reference, cleanVersion).query(Long.class).single();
    }

    private String ruleCategory(long id) {
        return jdbc.sql("select c.name from transactions t join category c on c.id = t.rule_category_id where t.id = ?")
                .param(id).query(String.class).optional().orElse("-");
    }

    private boolean checked(long id) {
        return jdbc.sql("select rules_checked from transactions where id = ?").param(id).query(Integer.class).single() == 1;
    }

    private String cleanCounterparty(long id) {
        return jdbc.sql("select clean_counterparty from transactions where id = ?").param(id).query(String.class).optional().orElse("-");
    }

    @Test
    void aRestoreAndAnUndoCategoriseTheRowsOfTheDatabaseThatComesBackBeforeTheRedirect() throws Exception {
        long withoutCleanFields = shop("R1", null);
        long withCleanFields = shop("R2", 1);
        Path backup = download("unchecked.zip");
        String confirmPath = upload(backup);
        // What the owner has now, which an undo brings back: another unchecked row.
        long later = shop("R3", null);
        assertThat(checked(later)).isFalse();

        HttpResponse<String> restored = post(confirmPath, Map.of("confirm", "RESTORE"));

        assertThat(restored.statusCode()).isEqualTo(302);
        assertThat(location(restored)).endsWith("/settings/backup?done=restored");
        assertThat(checked(withoutCleanFields)).isTrue();
        assertThat(ruleCategory(withoutCleanFields)).isEqualTo("Groceries");
        assertThat(cleanCounterparty(withoutCleanFields)).as("the clean fields were derived first").isNotEqualTo("-");
        assertThat(ruleCategory(withCleanFields)).isEqualTo("Groceries");
        assertThat(categories.categoriseNew()).as("reading the same data twice writes nothing").isZero();

        HttpResponse<String> undone = post("/settings/backup/undo", Map.of("confirm", "UNDO"));

        assertThat(undone.statusCode()).isEqualTo(302);
        assertThat(location(undone)).endsWith("/settings/backup?done=undone");
        assertThat(ruleCategory(later)).as("the database from before the restore is categorised too").isEqualTo("Groceries");
        assertThat(checked(later)).isTrue();
    }

    @Test
    void aHandChoiceANoCategoryMarkAndAStoredRuleResultSurviveARestore() throws Exception {
        long byHand = shop("H1", 1);
        long none = shop("H2", 1);
        long stored = shop("H3", 1);
        Long eatingOut = categories.categories().stream().filter(c -> c.name().equals("Eating out")).map(c -> c.id()).findFirst().orElseThrow();
        categories.setHand(byHand, eatingOut);
        categories.setNone(none);
        // The rules looked at this row once and gave nothing: it stays so although a rule matches it now.
        jdbc.sql("update transactions set rules_checked = 1 where id = ?").param(stored).update();
        Path backup = download("hand.zip");
        String confirmPath = upload(backup);

        assertThat(post(confirmPath, Map.of("confirm", "RESTORE")).statusCode()).isEqualTo(302);

        assertThat(categories.assignment(byHand).categoryName()).isEqualTo("Eating out");
        assertThat(categories.assignment(none).has()).isFalse();
        assertThat(ruleCategory(stored)).isEqualTo("-");
        assertThat(checked(stored)).isTrue();
    }

    @Test
    void aRefusedRestoreAndAnUndoWithTheWrongWordLookAtNoRow() throws Exception {
        long row = shop("W1", null);
        Path backup = download("refused.zip");
        String confirmPath = upload(backup);

        assertThat(post(confirmPath, Map.of("confirm", "yes")).statusCode()).isEqualTo(400);
        assertThat(post("/settings/backup/undo", Map.of("confirm", "restore")).statusCode()).isEqualTo(400);

        assertThat(checked(row)).isFalse();
        assertThat(cleanCounterparty(row)).isEqualTo("-");
    }

    @Test
    void aFailingCategorisationNeverFailsARestoreAndLogsOnlyTheExceptionClass() throws Exception {
        long row = shop("F1", 1);
        Path backup = download("fail.zip");
        String confirmPath = upload(backup);
        Logger logger = (Logger) LoggerFactory.getLogger(CategoryService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            doThrow(new IllegalStateException("NL51XMPL0000000001 12.34 Corner Grocery")).when(categories).categoriseNew();

            HttpResponse<String> restored = post(confirmPath, Map.of("confirm", "RESTORE"));

            assertThat(restored.statusCode()).isEqualTo(302);
            assertThat(location(restored)).endsWith("/settings/backup?done=restored");
            assertThat(checked(row)).isFalse();
            assertThat(appender.list).extracting(ILoggingEvent::getFormattedMessage).containsExactly("Categorising transactions failed: IllegalStateException");
            assertThat(appender.list.get(0).getLevel()).isEqualTo(Level.WARN);
        } finally {
            logger.detachAppender(appender);
            reset(categories);
        }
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
}
