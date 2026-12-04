package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.CleaningService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The mark of a completed counterparty name (issue #202) through the real application on a temporary data folder. Fictional data only. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class NameCompletedPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-name-completed");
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
    CleaningService cleaning;

    @Autowired
    JdbcClient jdbc;

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static DeliveredTransaction booked(String iban, long cents, String counterparty, String description, String reference) {
        return new DeliveredTransaction(LocalDate.of(2026, 10, 10), null, cents, "EUR", counterparty, iban, description, TransactionStatus.BOOKED,
                reference, "raw");
    }

    private long idOf(long account, String reference) {
        return jdbc.sql("select id from transactions where account_id = ? and reference = ?").params(account, reference).query(Long.class).single();
    }

    @Test
    void aCompletedCounterpartyNameIsMarkedInTheListAndExplainedOnThePageAndAPlainNameIsNot() throws Exception {
        long id = accounts.addManual("Completed Name Account", Scope.PRIVATE, Kind.CURRENT, "").id();
        transactions.deliver(id, Source.CSV, List.of(
                booked("NL80XMPL0000000555", -100, "Pangolin Kiosk Amste", "Pangolin cut off", "NC1"),
                booked("NL80XMPL0000000555", -200, "Pangolin Kiosk Amsterdam", "Pangolin whole", "NC2"),
                booked("NL80XMPL0000000555", -300, null, "Pangolin missing", "NC3"),
                booked("NL80XMPL0000000556", -400, "Pangolin Other Shop", "Pangolin plain", "NC4")));
        cleaning.rederive();

        String list = get("/transactions?q=pangolin").body();
        assertThat(list.split("name completed", -1).length - 1).as("the cut-off one and the missing one, not the whole and the plain ones")
                .isEqualTo(2);
        String cut = get("/transactions/" + idOf(id, "NC1")).body();
        assertThat(cut).contains("<h1>Pangolin Kiosk Amsterdam</h1>").contains("The name was completed from other transactions of the same IBAN.")
                .contains("Pangolin Kiosk Amste");
        assertThat(get("/transactions/" + idOf(id, "NC3")).body()).contains("<h1>Pangolin Kiosk Amsterdam</h1>")
                .contains("The name was completed from other transactions of the same IBAN.");
        assertThat(get("/transactions/" + idOf(id, "NC2")).body()).doesNotContain("The name was completed");
        assertThat(get("/transactions/" + idOf(id, "NC4")).body()).doesNotContain("The name was completed");
    }
}
