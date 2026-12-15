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
import finances.accounts.FixedCost;
import finances.accounts.FixedCostCatchUp;
import finances.accounts.FixedCostProposalService;
import finances.accounts.FixedCostService;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.categories.CategoryService;
import finances.money.Money;
import finances.money.Rhythm;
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
import java.time.LocalDate;
import java.time.YearMonth;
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
 * The fixed costs of the database that a restore or an undo brings back are matched to their payments right away (issue #274), through
 * the real application on a temporary data folder. The rows are written straight to the database, so nothing has matched them before
 * the backup is made. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class FixedCostsAfterRestorePagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final String ENERGY_IBAN = "NL10SHOP0000000101";

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-fixed-costs-restore");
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
    CategoryService categories;

    @Autowired
    FixedCostProposalService proposals;

    @Autowired
    JdbcClient jdbc;

    @MockitoSpyBean
    FixedCostService fixedCosts;

    private Account current;
    private LocalDate lastMonth15;
    private LocalDate monthBefore15;

    /** The thread that looks at the data once at start-up must be done before a test sets its rows up. */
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
        reset(fixedCosts);
        jdbc.sql("delete from income_proposal_charge").update();
        jdbc.sql("delete from income_proposal").update();
        jdbc.sql("delete from income_rejection").update();
        jdbc.sql("delete from income_choice").update();
        jdbc.sql("delete from fixed_cost_proposal_charge").update();
        jdbc.sql("delete from fixed_cost_proposal").update();
        jdbc.sql("delete from fixed_cost_rejection").update();
        jdbc.sql("delete from fixed_cost").update();
        jdbc.sql("delete from transaction_category").update();
        jdbc.sql("delete from transaction_no_category").update();
        jdbc.sql("delete from transactions").update();
        jdbc.sql("delete from category_rule").update();
        jdbc.sql("delete from account").update();
        current = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001");
        YearMonth thisMonth = YearMonth.from(accounts.today());
        lastMonth15 = thisMonth.minusMonths(1).atDay(15);
        monthBefore15 = thisMonth.minusMonths(2).atDay(15);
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

    /** A running monthly fixed cost of 100.00 to Example Energy, first due on the 15th of the month before last. */
    private FixedCost energy() {
        return fixedCosts.create("Example Energy", Scope.PRIVATE, Money.parse("100.00"), Rhythm.MONTHLY, monthBefore15, "Example Energy",
                ENERGY_IBAN, null);
    }

    /** A booked payment written straight to the database, so that no matching has looked at it. */
    private long pay(LocalDate day, String reference, long cents, String name, String iban) {
        return jdbc.sql("insert into transactions (account_id, booking_date, amount_cents, counterparty_name, counterparty_iban, description, status, "
                        + "source, fingerprint, occurrence, reference, raw, first_seen_at, last_seen_at) values (?, ?, ?, ?, ?, 'Fictional payment', "
                        + "'booked', 'csv', ?, 1, ?, 'raw line', '2026-06-16T10:00:00Z', '2026-06-16T10:00:00Z') returning id")
                .params(current.id(), day.toString(), cents, name, iban, "f" + reference, reference).query(Long.class).single();
    }

    private long payEnergy(LocalDate day, String reference) {
        return pay(day, reference, -10000, "Example Energy", ENERGY_IBAN);
    }

    private int links() {
        return jdbc.sql("select count(*) from fixed_cost_match").query(Integer.class).single();
    }

    private boolean linked(long fixedCostId, long transactionId) {
        return jdbc.sql("select count(*) from fixed_cost_match where fixed_cost_id = ? and transaction_id = ?").params(fixedCostId, transactionId)
                .query(Integer.class).single() == 1;
    }

    private int proposalCount() {
        return jdbc.sql("select count(*) from fixed_cost_proposal").query(Integer.class).single();
    }

    @Test
    void aRestoreAndAnUndoMatchThePaymentsOfTheDatabaseThatComesBackBeforeTheRedirect() throws Exception {
        FixedCost cost = energy();
        long paid = payEnergy(lastMonth15, "P1");
        assertThat(links()).isZero();
        Path backup = download("unmatched.zip");
        String confirmPath = upload(backup);
        // What the owner has now, which an undo brings back: another payment that nothing has matched.
        long later = payEnergy(monthBefore15, "P2");
        assertThat(links()).isZero();

        HttpResponse<String> restored = post(confirmPath, Map.of("confirm", "RESTORE"));

        assertThat(restored.statusCode()).isEqualTo(302);
        assertThat(location(restored)).endsWith("/settings/backup?done=restored");
        assertThat(links()).isEqualTo(1);
        assertThat(linked(cost.id(), paid)).isTrue();
        assertThat(fixedCosts.matchPayments()).as("reading the same data twice stores nothing").isZero();

        HttpResponse<String> undone = post("/settings/backup/undo", Map.of("confirm", "UNDO"));

        assertThat(undone.statusCode()).isEqualTo(302);
        assertThat(location(undone)).endsWith("/settings/backup?done=undone");
        assertThat(linked(cost.id(), later)).as("the database from before the restore is matched too").isTrue();
        assertThat(linked(cost.id(), paid)).isTrue();
    }

    @Test
    void anUntickedMonthAndASkippedMonthGetNoLinkAfterARestore() throws Exception {
        FixedCost unticked = energy();
        FixedCost skipped = fixedCosts.create("Example Telecom", Scope.PRIVATE, Money.parse("100.00"), Rhythm.MONTHLY, monthBefore15,
                "Example Telecom", "NL80SHOP0000000102", null);
        payEnergy(lastMonth15, "U1");
        pay(lastMonth15, "U2", -10000, "Example Telecom", "NL80SHOP0000000102");
        String month = YearMonth.from(lastMonth15).toString();
        jdbc.sql("insert into fixed_cost_unpaid (fixed_cost_id, month, unticked_at) values (?, ?, '2026-06-16T10:00:00Z')")
                .params(unticked.id(), month).update();
        jdbc.sql("insert into fixed_cost_skipped (fixed_cost_id, month, skipped_at) values (?, ?, '2026-06-16T10:00:00Z')")
                .params(skipped.id(), month).update();
        String confirmPath = upload(download("owner.zip"));

        HttpResponse<String> restored = post(confirmPath, Map.of("confirm", "RESTORE"));

        assertThat(restored.statusCode()).isEqualTo(302);
        assertThat(jdbc.sql("select count(*) from fixed_cost_match where fixed_cost_id = ? and month = ?").params(unticked.id(), month)
                .query(Integer.class).single()).as("the owner unticked it").isZero();
        assertThat(jdbc.sql("select count(*) from fixed_cost_match where fixed_cost_id = ? and month = ?").params(skipped.id(), month)
                .query(Integer.class).single()).as("the owner skipped it").isZero();
    }

    @Test
    void anExistingLinkIsLeftAsItWasAfterARestore() throws Exception {
        FixedCost cost = energy();
        long paid = payEnergy(lastMonth15, "E1");
        String month = YearMonth.from(lastMonth15).toString();
        jdbc.sql("insert into fixed_cost_match (fixed_cost_id, month, transaction_id, matched_at) values (?, ?, ?, '2026-01-02T03:04:05Z')")
                .params(cost.id(), month, paid).update();
        String confirmPath = upload(download("linked.zip"));

        assertThat(post(confirmPath, Map.of("confirm", "RESTORE")).statusCode()).isEqualTo(302);

        assertThat(jdbc.sql("select transaction_id from fixed_cost_match where fixed_cost_id = ? and month = ?").params(cost.id(), month)
                .query(Long.class).single()).isEqualTo(paid);
        assertThat(jdbc.sql("select matched_at from fixed_cost_match where fixed_cost_id = ? and month = ?").params(cost.id(), month)
                .query(String.class).single()).isEqualTo("2026-01-02T03:04:05Z");
        assertThat(fixedCosts.matchPayments()).isZero();
    }

    @Test
    void aRestoreProposesWhatTheRestoredDataRepeatsButNotWhatTheOwnerRejected() throws Exception {
        // Charged on today's day of the month (28 at most), so the newest charge is one month old on any day this runs: a run whose next
        // charge is more than MATCH_DAYS late is no longer proposed, and a fixed day 5 made this test fail from the 13th of every month.
        YearMonth thisMonth = YearMonth.from(accounts.today());
        int day = Math.min(accounts.today().getDayOfMonth(), 28);
        for (int back = 1; back <= 6; back++) {
            pay(thisMonth.minusMonths(back).atDay(day), "T" + back, -2000, "Example Telecom", "NL80SHOP0000000102");
            pay(thisMonth.minusMonths(back).atDay(day), "G" + back, -3000, "Example Gym", "NL53SHOP0000000103");
        }
        jdbc.sql("insert into fixed_cost_rejection (scope, counterparty_iban, name_key, name, amount_cents, rejected_at) "
                + "values ('private', 'NL53SHOP0000000103', 'example gym', 'Example Gym', 3000, '2026-06-16T10:00:00Z')").update();
        assertThat(proposalCount()).isZero();
        String confirmPath = upload(download("proposals.zip"));

        HttpResponse<String> restored = post(confirmPath, Map.of("confirm", "RESTORE"));

        assertThat(restored.statusCode()).isEqualTo(302);
        assertThat(jdbc.sql("select name from fixed_cost_proposal").query(String.class).list()).containsExactly("Example Telecom");
        java.util.List<Long> ids = jdbc.sql("select id from fixed_cost_proposal order by id").query(Long.class).list();
        proposals.detect();
        assertThat(jdbc.sql("select id from fixed_cost_proposal order by id").query(Long.class).list()).as("detecting again keeps the same proposals").isEqualTo(ids);
    }

    @Test
    void aRestoreProposesTheIncomeSourcesTheRestoredDataRepeats() throws Exception {
        YearMonth thisMonth = YearMonth.from(accounts.today());
        for (int back = 1; back <= 4; back++) {
            pay(thisMonth.minusMonths(back).atDay(3), "C" + back, 150000, "Example Client BV", "NL10SHOP0000000101");
        }
        assertThat(jdbc.sql("select count(*) from income_proposal").query(Integer.class).single()).isZero();
        String confirmPath = upload(download("income.zip"));

        HttpResponse<String> restored = post(confirmPath, Map.of("confirm", "RESTORE"));

        assertThat(restored.statusCode()).isEqualTo(302);
        assertThat(jdbc.sql("select name from income_proposal").query(String.class).list()).containsExactly("Example Client BV");
    }

    @Test
    void aRefusedRestoreAndAnUndoWithTheWrongWordAddNoLink() throws Exception {
        energy();
        payEnergy(lastMonth15, "W1");
        String confirmPath = upload(download("refused.zip"));

        assertThat(post(confirmPath, Map.of("confirm", "yes")).statusCode()).isEqualTo(400);
        assertThat(post("/settings/backup/undo", Map.of("confirm", "restore")).statusCode()).isEqualTo(400);

        assertThat(links()).isZero();
    }

    @Test
    void aFailingMatchNeverFailsARestoreAndTheCategorisationOfIssue145StillHappens() throws Exception {
        energy();
        payEnergy(lastMonth15, "F1");
        long groceries = categories.categories().stream().filter(c -> c.name().equals("Groceries")).findFirst().orElseThrow().id();
        categories.addRule(new CategoryService.RuleInput("corner grocery", null, null, null, null, null, groceries));
        long shop = pay(lastMonth15, "F2", -1234, "Corner Grocery", null);
        String confirmPath = upload(download("fail.zip"));
        Logger logger = (Logger) LoggerFactory.getLogger(FixedCostCatchUp.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            doThrow(new IllegalStateException("NL51XMPL0000000001 12.34 Example Energy")).when(fixedCosts).matchPayments();

            HttpResponse<String> restored = post(confirmPath, Map.of("confirm", "RESTORE"));

            assertThat(restored.statusCode()).isEqualTo(302);
            assertThat(location(restored)).endsWith("/settings/backup?done=restored");
            assertThat(links()).isZero();
            assertThat(jdbc.sql("select c.name from transactions t join category c on c.id = t.rule_category_id where t.id = ?").param(shop)
                    .query(String.class).optional()).contains("Groceries");
            assertThat(appender.list).extracting(ILoggingEvent::getFormattedMessage).containsExactly("Matching fixed costs failed: IllegalStateException");
            assertThat(appender.list.get(0).getLevel()).isEqualTo(Level.WARN);
        } finally {
            logger.detachAppender(appender);
            reset(fixedCosts);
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
