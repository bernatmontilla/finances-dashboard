package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.accounts.TransactionStatus;
import finances.money.Money;
import finances.sync.FakeAfterTaxSource;
import finances.testing.StaleSign;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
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

/**
 * The business runway on the runway page (issue #292) through the real application, a temporary data folder and a fake after-tax source:
 * Business available divided by the average monthly payment from the business to the owner. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BusinessRunwayPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final FakeAfterTaxSource SOURCE = startSource();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    private static final String BUSINESS_IBAN = "NL94XMPL0000000003";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.outbound.after-tax.url", SOURCE::url);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-business-runway");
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
    static void cleanUp() throws IOException {
        SOURCE.close();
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
    JdbcClient jdbc;

    @Autowired
    Clock clock;

    private long everyday;
    private int references;

    @BeforeEach
    void emptyDatabase() {
        for (String table : new String[] {"after_tax_reserved", "after_tax_value", "after_tax_fetch", "sync_run", "bank_account", "bank_consent",
                "reservation", "transaction_split_part", "transaction_split", "transaction_category", "transactions", "balance", "own_iban", "account"}) {
            jdbc.sql("delete from " + table).update();
        }
        SOURCE.answer(FakeAfterTaxSource.valid(Instant.now(clock).minusSeconds(600)));
        everyday = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "NL51XMPL0000000001").id();
        accounts.addBalance(everyday, Money.eur(100_000), LocalDate.now(clock));
        accounts.addManual("Company current", Scope.BUSINESS, Kind.CURRENT, BUSINESS_IBAN);
    }

    private String get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString()).body();
    }

    private void fetchAfterTax() throws Exception {
        HttpResponse<String> test = CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/settings/after-tax/test"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(test.statusCode()).isEqualTo(302);
    }

    /** One row on the 15th of each of the twelve full months before this one. */
    private void everyMonth(long cents, String counterparty, String iban) {
        YearMonth now = YearMonth.from(LocalDate.now(clock));
        List<DeliveredTransaction> batch = new ArrayList<>();
        for (int back = 1; back <= 12; back++) {
            String reference = "r" + (++references);
            batch.add(new DeliveredTransaction(now.minusMonths(back).atDay(15), null, cents, "EUR", counterparty, iban, "Fictional payment",
                    TransactionStatus.BOOKED, reference, "raw " + reference));
        }
        transactions.deliver(everyday, Source.CSV, batch);
    }

    private static String businessCard(String page) {
        int start = page.indexOf("id=\"runway-business\"");
        assertThat(start).as("the business runway card").isPositive();
        return page.substring(start, page.indexOf("</section>", start));
    }

    @Test
    void businessAvailableDividedByTheAveragePaymentFromTheBusinessIsTheBusinessRunway() throws Exception {
        fetchAfterTax();
        everyMonth(100_000, "Company current", BUSINESS_IBAN);
        everyMonth(50_000, "Example Client BV", "NL10SHOP0000000101"); // not from an own business account: not counted
        everyMonth(-30_000, "Example Landlord", BUSINESS_IBAN); // an outgoing row is not a payment from the business

        String card = businessCard(get("/runway"));

        assertThat(card).contains("12.3 months").contains("Business available: €12,345.00.")
                .contains("Average monthly payment from the business to you: €1,000.00, over 12 months.").contains("Business available:")
                .doesNotContain(StaleSign.SIGN);
    }

    @Test
    void theBusinessRunwayIsMarkedStaleWhenBusinessAvailableIsStaleAndShowsItsAge() throws Exception {
        fetchAfterTax();
        everyMonth(100_000, "Company current", BUSINESS_IBAN);
        SOURCE.answer(500, "");
        fetchAfterTax();

        String card = businessCard(get("/runway"));

        assertThat(card).contains("12.3 months").contains(StaleSign.SIGN).contains("After-tax available")
                .contains("the source could not be used: the source answered with a status other than 200").contains("class=\"age muted\"");
    }

    @Test
    void withoutAPaymentFromTheBusinessThereIsNoFigureAndNotInfinity() throws Exception {
        fetchAfterTax();
        everyMonth(50_000, "Example Client BV", "NL10SHOP0000000101");

        String card = businessCard(get("/runway"));

        assertThat(card).contains("no payment from the business to you in these months").doesNotContain("months</strong>");
    }

    @Test
    void withoutAnAfterTaxValueThereIsNoFigureAndTheReasonIsSaid() throws Exception {
        everyMonth(100_000, "Company current", BUSINESS_IBAN);

        String card = businessCard(get("/runway"));

        assertThat(card).contains("Business available is not known yet").doesNotContain("months</strong>");
    }

    @Test
    void thePrivateRunwayAndTheBusinessRunwayAreSeparateFigures() throws Exception {
        fetchAfterTax();
        everyMonth(100_000, "Company current", BUSINESS_IBAN);
        long saving = accounts.addManual("Rainy day", Scope.PRIVATE, Kind.SAVINGS, "NL24XMPL0000000002").id();
        accounts.addBalance(saving, Money.eur(1_000_000), LocalDate.now(clock));

        String page = get("/runway");

        assertThat(page).contains("id=\"runway-savings\"").contains("id=\"runway-business\"");
        assertThat(page.indexOf("id=\"runway-savings\"")).isLessThan(page.indexOf("id=\"runway-business\""));
        assertThat(page).contains("Business runway is Business available divided by the average monthly payment");
    }
}
