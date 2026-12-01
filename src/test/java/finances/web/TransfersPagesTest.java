package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.accounts.TransferService;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Pairing by hand, the proposed transfers and the overview notice (issue #148), through the real application. Fictional data only. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TransfersPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final String ENERGY_IBAN = "NL10SHOP0000000101";

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-transfers");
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
    TransactionService transactions;

    @Autowired
    TransferService transfers;

    @Autowired
    JdbcClient jdbc;

    private long current;
    private long savings;
    private long company;

    @BeforeEach
    void empty() {
        for (String table : List.of("transfer_rejection", "transfer_choice", "transaction_split_part", "transaction_split", "transaction_category",
                "transaction_review_skip", "transaction_note")) {
            jdbc.sql("delete from " + table).update();
        }
        jdbc.sql("update transactions set transfer_with = null").update();
        jdbc.sql("delete from transactions").update();
        current = accounts.addManual("Pair Current", Scope.PRIVATE, Kind.CURRENT, "").id();
        savings = accounts.addManual("Pair Savings", Scope.PRIVATE, Kind.SAVINGS, "").id();
        company = accounts.addManual("Pair Company", Scope.BUSINESS, Kind.CURRENT, "").id();
    }

    private HttpResponse<String> post(String path, Map<String, String> form) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private void deliver(long to, long cents, String reference, LocalDate date) {
        transactions.deliver(to, Source.CSV, List.of(new DeliveredTransaction(date, null, cents, "EUR", "Sam Voorbeeld", null, "Move " + reference,
                TransactionStatus.BOOKED, reference, "raw")));
    }

    private long idOf(String reference) {
        return jdbc.sql("select id from transactions where reference = ?").param(reference).query(Long.class).single();
    }

    private static final LocalDate DAY = LocalDate.of(2026, 10, 10);

    @Test
    void theTransactionPageOffersTheCandidatesAndPairingMakesBothSidesATransferByHand() throws Exception {
        deliver(current, -10000, "P-OUT", DAY);
        deliver(savings, 10000, "P-IN", DAY.plusDays(2));
        deliver(savings, 10000, "P-FAR", DAY.plusDays(5));
        long out = idOf("P-OUT");
        long in = idOf("P-IN");

        String page = get("/transactions/" + out).body();

        assertThat(page).contains("id=\"transfer-candidates\"").contains("Pair Savings").contains("€100.00").contains("2026-10-12")
                .contains("action=\"/transactions/" + out + "/transfer/pair\"").contains("name=\"with\" value=\"" + in + "\"")
                .doesNotContain("2026-10-15");

        HttpResponse<String> paired = post("/transactions/" + out + "/transfer/pair", Map.of("with", Long.toString(in)));

        assertThat(paired.statusCode()).isEqualTo(302);
        assertThat(paired.headers().firstValue("Location").orElse("")).endsWith("/transactions/" + out + "#transfer");
        String after = get("/transactions/" + out).body();
        assertThat(after).contains("Transfer to Pair Savings").contains("by hand").contains("Let the dashboard decide").doesNotContain("transfer-candidates");
        assertThat(get("/transactions/" + in).body()).contains("Transfer from Pair Current").contains("by hand");
        assertThat(get("/transactions?account=" + current + "&category=transfers").body()).contains("Transfer to Pair Savings");
    }

    @Test
    void aPairByHandThatIsRefusedShowsWhyAndSavesNothing() throws Exception {
        deliver(current, -10000, "R-OUT", DAY);
        deliver(current, 10000, "R-SAME", DAY);
        deliver(savings, 9999, "R-OFF", DAY);
        long out = idOf("R-OUT");

        HttpResponse<String> same = post("/transactions/" + out + "/transfer/pair", Map.of("with", Long.toString(idOf("R-SAME"))));
        HttpResponse<String> off = post("/transactions/" + out + "/transfer/pair", Map.of("with", Long.toString(idOf("R-OFF"))));

        assertThat(same.statusCode()).isEqualTo(200);
        assertThat(same.body()).contains("A transfer needs two different accounts. Nothing was saved.");
        assertThat(off.body()).contains("These two are not the two sides of one move").contains("Nothing was saved.");
        assertThat(post("/transactions/" + out + "/transfer/pair", Map.of("with", "99999999")).statusCode()).isEqualTo(404);
        assertThat(post("/transactions/99999999/transfer/pair", Map.of("with", Long.toString(out))).statusCode()).isEqualTo(404);
        assertThat(jdbc.sql("select count(*) from transfer_choice").query(Integer.class).single()).isZero();
    }

    @Test
    void theOverviewNoticeAndThePageListAProposalAndPairingOrRejectingItAnswersIt() throws Exception {
        assertThat(get("/").body()).doesNotContain("id=\"transfer-proposals\"");
        assertThat(get("/transfers/proposals").body()).contains("Proposed transfers").contains("Nothing is proposed.").contains("You have not rejected any pair yet.");
        deliver(current, -10000, "Q-OUT", DAY);
        deliver(savings, 10000, "Q-IN", DAY.plusDays(1));
        deliver(company, -5000, "Q-BIZ", DAY);
        deliver(current, 5000, "Q-PRIV", DAY);
        long out = idOf("Q-OUT");
        long in = idOf("Q-IN");

        assertThat(get("/").body()).contains("id=\"transfer-proposals\"").contains("1 possible transfer to confirm").contains("href=\"/transfers/proposals\"");
        String page = get("/transfers/proposals").body();
        assertThat(page).contains("€100.00").contains("From Pair Current, 2026-10-10").contains("To Pair Savings, 2026-10-11")
                .contains("href=\"/transactions/" + out + "\"").contains("href=\"/transactions/" + in + "\"")
                .contains("action=\"/transfers/proposals/pair\"").contains("action=\"/transfers/proposals/reject\"").contains("Not a pair")
                .doesNotContain("€50.00").doesNotContain("<script");
        assertThat(get("/transactions?category=transfers").body()).contains("href=\"/transfers/proposals\"");

        HttpResponse<String> rejected = post("/transfers/proposals/reject", Map.of("out", Long.toString(out), "in", Long.toString(in)));

        assertThat(rejected.statusCode()).isEqualTo(302);
        assertThat(get("/").body()).doesNotContain("id=\"transfer-proposals\"");
        String after = get("/transfers/proposals").body();
        assertThat(after).contains("Nothing is proposed.").contains("Propose again").contains("action=\"/transfers/rejections/undo\"");
        assertThat(post("/transfers/rejections/undo", Map.of("out", Long.toString(out), "in", Long.toString(in))).statusCode()).isEqualTo(302);
        assertThat(get("/").body()).contains("1 possible transfer to confirm");

        assertThat(post("/transfers/proposals/pair", Map.of("out", Long.toString(out), "in", Long.toString(in))).statusCode()).isEqualTo(302);
        assertThat(get("/").body()).doesNotContain("id=\"transfer-proposals\"");
        assertThat(get("/transactions/" + out).body()).contains("Transfer to Pair Savings");
    }

    @Test
    void aStaleAnswerShowsTheProposalsPageWithAnErrorAndSavesNothing() throws Exception {
        deliver(current, -10000, "S-OUT", DAY);
        deliver(savings, 10000, "S-IN", DAY.plusDays(1));
        long out = idOf("S-OUT");
        long in = idOf("S-IN");
        HttpResponse<String> reversed = post("/transfers/proposals/reject", Map.of("out", Long.toString(in), "in", Long.toString(out)));

        assertThat(reversed.statusCode()).isEqualTo(200);
        assertThat(reversed.body()).contains("Nothing was saved.");
        assertThat(post("/transfers/proposals/pair", Map.of("out", Long.toString(out), "in", "99999999")).statusCode()).isEqualTo(404);
        assertThat(jdbc.sql("select count(*) from transfer_rejection").query(Integer.class).single()).isZero();
    }
}
