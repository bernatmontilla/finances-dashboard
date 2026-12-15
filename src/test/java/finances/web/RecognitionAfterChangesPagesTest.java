package finances.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.TransferService;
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
 * Transfers are recognised right after an account is added or edited and after a restore or an undo (issue #150), through the real
 * application on a temporary data folder. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RecognitionAfterChangesPagesTest {

    private static final String P = "NL51XMPL0000000001";
    private static final String S = "NL24XMPL0000000002";
    private static final String SHOP = "NL10SHOP0000000101";

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-recognise");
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
    TransferService transfers;

    @MockitoSpyBean
    CategoryService categories;

    /** The thread that looks at the data once at start-up (it recognises transfers too) must be done before a test sets its rows up. */
    private static void awaitTheStartUpPass() throws InterruptedException {
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if ("categorise-transactions".equals(thread.getName())) {
                thread.join(30_000);
                assertThat(thread.isAlive()).as("the start-up pass has finished").isFalse();
            }
        }
    }

    @BeforeEach
    void emptyTheData() throws InterruptedException {
        awaitTheStartUpPass();
        reset(transfers);
        reset(categories);
        jdbc.sql("delete from transfer_choice").update();
        jdbc.sql("delete from transfer_rejection").update();
        jdbc.sql("delete from transactions").update();
        jdbc.sql("delete from category_rule").update();
        jdbc.sql("delete from account").update();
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

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(uri(path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String location(HttpResponse<?> response) {
        URI target = URI.create(response.headers().firstValue("Location").orElseThrow());
        return target.getRawPath() + (target.getRawQuery() == null ? "" : "?" + target.getRawQuery());
    }

    private long tx(long account, String day, long cents, String iban) {
        return jdbc.sql("insert into transactions (account_id, booking_date, amount_cents, counterparty_iban, status, source, fingerprint, occurrence, "
                        + "raw, first_seen_at, last_seen_at) values (?, ?, ?, ?, 'booked', 'csv', ?, 1, 'raw line', '2026-06-16T10:00:00Z', '2026-06-16T10:00:00Z') returning id")
                .params(account, day, cents, iban, "f" + System.nanoTime() + cents).query(Long.class).single();
    }

    private boolean isTransfer(long id) {
        return jdbc.sql("select is_transfer from transactions where id = ?").param(id).query(Integer.class).single() == 1;
    }

    private Long pairOf(long id) {
        return jdbc.sql("select transfer_with from transactions where id = ?").param(id).query((rs, n) -> rs.getObject(1) == null ? null : rs.getLong(1)).single();
    }

    // ----- an account is added or edited

    @Test
    void editingTheIbanOfTheSavingsAccountPairsTheTwoRowsWithoutASync() throws Exception {
        Account current = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, P);
        Account savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, "");
        long out = tx(current.id(), "2026-06-10", -10000, S);
        long in = tx(savings.id(), "2026-06-10", 10000, P);
        assertThat(isTransfer(out)).isFalse();

        HttpResponse<String> response = post("/accounts/" + savings.id(), Map.of("name", "Savings", "scope", "private", "kind", "savings", "iban", S));

        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(isTransfer(out)).isTrue();
        assertThat(isTransfer(in)).isTrue();
        assertThat(pairOf(out) != null || pairOf(in) != null).isTrue();
    }

    @Test
    void addingTheSavingsAccountMakesTheRowOnTheCurrentAccountAOneSidedTransferAtOnce() throws Exception {
        Account current = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, P);
        long out = tx(current.id(), "2026-06-10", -10000, S);
        assertThat(isTransfer(out)).isFalse();

        HttpResponse<String> response = post("/accounts", Map.of("name", "Savings", "scope", "private", "kind", "savings", "iban", S));

        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(isTransfer(out)).isTrue();
    }

    @Test
    void aScopeChangeAndRemovingTheIbanAreRecognisedAtOnce() throws Exception {
        Account current = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, P);
        Account other = accounts.addManual("Company", Scope.BUSINESS, Kind.CURRENT, S);
        long in = tx(current.id(), "2026-06-10", 10000, S);
        accounts.update(other.id(), "Company", Scope.BUSINESS, Kind.CURRENT, S);
        transfers.recognise();
        assertThat(isTransfer(in)).as("business to private is income, never a transfer").isFalse();

        post("/accounts/" + other.id(), Map.of("name", "Company", "scope", "private", "kind", "current", "iban", S));
        assertThat(isTransfer(in)).as("now both are private").isTrue();

        post("/accounts/" + other.id(), Map.of("name", "Company", "scope", "private", "kind", "current", "iban", ""));
        assertThat(isTransfer(in)).as("without the IBAN it is income again").isFalse();
    }

    @Test
    void aRowMarkedNotATransferByHandStaysSoWhenAnAccountChanges() throws Exception {
        Account current = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, P);
        long out = tx(current.id(), "2026-06-10", -10000, S);
        transfers.markNotTransfer(out);

        post("/accounts", Map.of("name", "Savings", "scope", "private", "kind", "savings", "iban", S));

        assertThat(isTransfer(out)).isFalse();
    }

    @Test
    void aRefusedAccountFormDoesNotRecognise() throws Exception {
        Account current = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, P);
        long out = tx(current.id(), "2026-06-10", -10000, S);
        reset(transfers);

        HttpResponse<String> duplicate = post("/accounts", Map.of("name", "Again", "scope", "private", "kind", "savings", "iban", P));
        HttpResponse<String> invalid = post("/accounts/" + current.id(), Map.of("name", "Everyday", "scope", "private", "kind", "current", "iban", "not an iban"));

        assertThat(duplicate.statusCode()).isEqualTo(400);
        assertThat(invalid.statusCode()).isEqualTo(400);
        verify(transfers, never()).recognise();
        assertThat(isTransfer(out)).isFalse();
    }

    @Test
    void aFailingRecognitionNeverUndoesTheAccountAndLogsOnlyTheExceptionClass() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(TransferService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            doThrow(new IllegalStateException("NL24XMPL0000000002 100.00")).when(transfers).recognise();

            HttpResponse<String> response = post("/accounts", Map.of("name", "Savings", "scope", "private", "kind", "savings", "iban", S));

            assertThat(response.statusCode()).isEqualTo(302);
            assertThat(location(response)).matches("/accounts/\\d+");
            assertThat(accounts.list(false)).extracting(a -> a.account().name()).contains("Savings");
            assertThat(appender.list).hasSize(1);
            ILoggingEvent event = appender.list.get(0);
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage()).isEqualTo("Recognising transfers failed: IllegalStateException");
        } finally {
            logger.detachAppender(appender);
            reset(transfers);
        }
    }

    // ----- a restore and an undo

    @Test
    void aRestoreAndAnUndoRecogniseTheTransfersOfTheDatabaseThatComesBack() throws Exception {
        Account current = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, P);
        Account savings = accounts.addManual("Savings", Scope.PRIVATE, Kind.SAVINGS, S);
        long out = tx(current.id(), "2026-06-10", -10000, S);
        long in = tx(savings.id(), "2026-06-10", 10000, P);
        // A database as an older version left it: the rows pair by the rules but were never marked.
        jdbc.sql("update transactions set is_transfer = 0, transfer_with = null").update();
        Path backup = download("old.zip");
        assertThat(isTransfer(out)).isFalse();

        String confirmPath = upload(backup);
        reset(transfers);
        HttpResponse<String> notConfirmed = post(confirmPath, Map.of("confirm", "yes"));
        assertThat(notConfirmed.statusCode()).isEqualTo(400);
        assertThat(post("/settings/backup/undo", Map.of("confirm", "restore")).statusCode()).isEqualTo(400);
        verify(transfers, never()).recognise();

        HttpResponse<String> restored = post(confirmPath, Map.of("confirm", "RESTORE"));
        assertThat(restored.statusCode()).isEqualTo(302);
        assertThat(location(restored)).endsWith("/settings/backup?done=restored");
        assertThat(isTransfer(out)).as("recognised right after the restore").isTrue();
        assertThat(isTransfer(in)).isTrue();

        // The database from before the restore comes back unmarked, and is recognised too.
        HttpResponse<String> undone = post("/settings/backup/undo", Map.of("confirm", "UNDO"));
        assertThat(undone.statusCode()).isEqualTo(302);
        assertThat(location(undone)).endsWith("/settings/backup?done=undone");
        assertThat(isTransfer(out)).as("recognised right after the undo").isTrue();
        assertThat(isTransfer(in)).isTrue();
    }

    @Test
    void aFailingRecognitionDoesNotFailARestore() throws Exception {
        accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, P);
        Path backup = download("fail.zip");
        String confirmPath = upload(backup);
        Logger logger = (Logger) LoggerFactory.getLogger(TransferService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            doThrow(new IllegalStateException("NL51XMPL0000000001 12.34")).when(transfers).recognise();

            HttpResponse<String> restored = post(confirmPath, Map.of("confirm", "RESTORE"));
            assertThat(restored.statusCode()).isEqualTo(302);
            assertThat(location(restored)).endsWith("/settings/backup?done=restored");
            HttpResponse<String> undone = post("/settings/backup/undo", Map.of("confirm", "UNDO"));
            assertThat(undone.statusCode()).isEqualTo(302);
            assertThat(location(undone)).endsWith("/settings/backup?done=undone");

            assertThat(appender.list).extracting(ILoggingEvent::getFormattedMessage)
                    .containsExactly("Recognising transfers failed: IllegalStateException", "Recognising transfers failed: IllegalStateException");
        } finally {
            logger.detachAppender(appender);
            reset(transfers);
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

    // ----- the category rules read the account's scope (issue #269)

    private long businessCostsId() {
        return categories.categories().stream().filter(c -> c.name().equals("Business costs")).findFirst().orElseThrow().id();
    }

    /** A row the rules can read: clean fields derived, shown counterparty "Corner Grocery". */
    private long ruleTx(long account) {
        long id = tx(account, "2026-06-10", -1234, SHOP);
        jdbc.sql("update transactions set counterparty_name = 'Corner Grocery', clean_counterparty = 'Corner Grocery', clean_version = 1 where id = ?")
                .param(id).update();
        return id;
    }

    private String ruleColumns(long id) {
        return jdbc.sql("select rules_checked || '|' || coalesce(rule_category_id, '-') from transactions where id = ?").param(id).query(String.class).single();
    }

    @Test
    void aScopeChangeGivesTheRowsTheRuleCategoriesOfTheNewScopeAtOnce() throws Exception {
        Account current = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, P);
        long id = ruleTx(current.id());
        categories.addRule(new CategoryService.RuleInput("corner grocery", null, null, null, null, null, businessCostsId()));
        categories.categoriseNew();
        assertThat(ruleColumns(id)).isEqualTo("1|-");

        HttpResponse<String> response = post("/accounts/" + current.id(), Map.of("name", "Everyday", "scope", "business", "kind", "current", "iban", P));

        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(ruleColumns(id)).isEqualTo("1|" + businessCostsId());
    }

    @Test
    void aRefusedAccountFormCategorisesNothing() throws Exception {
        Account current = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, P);
        ruleTx(current.id());
        reset(categories);

        HttpResponse<String> invalid = post("/accounts/" + current.id(), Map.of("name", "Everyday", "scope", "business", "kind", "current", "iban", "not an iban"));

        assertThat(invalid.statusCode()).isEqualTo(400);
        verify(categories, never()).categoriseNew();
        assertThat(accounts.get(current.id()).scope()).isEqualTo(Scope.PRIVATE);
    }

    @Test
    void aFailingCategorisationNeverUndoesTheAccountEditAndLogsOnlyTheExceptionClass() throws Exception {
        Account current = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, P);
        Logger logger = (Logger) LoggerFactory.getLogger(CategoryService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            doThrow(new IllegalStateException("NL24XMPL0000000002 100.00")).when(categories).categoriseNew();

            HttpResponse<String> response = post("/accounts/" + current.id(), Map.of("name", "Everyday", "scope", "business", "kind", "current", "iban", P));

            assertThat(response.statusCode()).isEqualTo(302);
            assertThat(accounts.get(current.id()).scope()).isEqualTo(Scope.BUSINESS);
            assertThat(appender.list).hasSize(1);
            assertThat(appender.list.get(0).getLevel()).isEqualTo(Level.WARN);
            assertThat(appender.list.get(0).getFormattedMessage()).isEqualTo("Categorising transactions failed: IllegalStateException");
        } finally {
            logger.detachAppender(appender);
            reset(categories);
        }
    }
}
