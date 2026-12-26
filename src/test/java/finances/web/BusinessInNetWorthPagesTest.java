package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.money.Money;
import finances.settings.BusinessInNetWorth;
import finances.sync.AfterTaxService;
import finances.sync.FakeAfterTaxSource;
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
import java.util.Comparator;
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

/** How the business counts in net worth: the choice in Settings and what the wealth page and Today show for it. Fictional data only. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BusinessInNetWorthPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final FakeAfterTaxSource SOURCE = startSource();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
        registry.add("finances.outbound.after-tax.url", SOURCE::url);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-business-net-worth");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static FakeAfterTaxSource startSource() {
        try {
            return new FakeAfterTaxSource();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void removeDataFolder() throws Exception {
        SOURCE.close();
        try (Stream<Path> paths = Files.walk(DATA)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    AccountService accounts;

    @Autowired
    AfterTaxService afterTax;

    @Autowired
    BusinessInNetWorth choice;

    @Autowired
    Clock clock;

    @BeforeEach
    void aPrivateAndABusinessAccount() {
        for (String table : new String[] {"business_available_day", "after_tax_reserved", "after_tax_value", "after_tax_fetch", "balance", "account"}) {
            jdbc.sql("delete from " + table).update();
        }
        choice.choose(BusinessInNetWorth.Choice.AVAILABLE);
        account("Everyday", Scope.PRIVATE, 100_000);
        account("Company current", Scope.BUSINESS, 50_000);
    }

    private void account(String name, Scope scope, long cents) {
        accounts.addBalance(accounts.addManual(name, scope, Kind.CURRENT, null).id(), Money.eur(cents), LocalDate.now(clock));
    }

    private void available(long cents) {
        SOURCE.answer(FakeAfterTaxSource.available(Instant.now(clock), cents));
        assertThat(afterTax.test()).isEqualTo(AfterTaxService.TestResult.OK);
    }

    private String get(String path) throws Exception {
        HttpResponse<String> page = CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(page.statusCode()).isEqualTo(200);
        return page.body();
    }

    private HttpResponse<String> save(String body) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/settings/net-worth"))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String section(String page, String id) {
        int start = page.indexOf("id=\"" + id + "\"");
        assertThat(start).as(id).isPositive();
        return page.substring(start, page.indexOf("</section>", start));
    }

    @Test
    void businessAvailableIsInTheFigureWithItsOwnLineAndTheAccountItReplacesSaysSo() throws Exception {
        available(23_456);

        String page = get("/wealth");

        assertThat(section(page, "wealth-total")).contains("\u20ac1,234.56").contains("The business counts with Business available")
                .contains("href=\"/settings/sources#net-worth\"");
        assertThat(section(page, "wealth-kinds")).contains("Business available").contains("\u20ac234.56").contains("\u20ac1,000.00").doesNotContain("1,500.00");
        assertThat(section(page, "wealth-accounts")).contains("id=\"wealth-available\"").contains("Not counted: Business available is counted instead.")
                .doesNotContain("The part of this account that can be spent");
        String today = get("/");
        assertThat(today.substring(today.indexOf("id=\"headline-wealth\""))).contains("\u20ac1,234.56");
    }

    @Test
    void theChoiceIsSavedInSettingsAndChangesTheFigure() throws Exception {
        available(23_456);
        assertThat(section(get("/settings/sources"), "net-worth")).contains("value=\"available\" checked=\"checked\"").doesNotContain("id=\"net-worth-no-source\"");

        HttpResponse<String> saved = save("business=none");
        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(saved.headers().firstValue("Location").orElseThrow()).endsWith("/settings/sources?netWorth=saved#net-worth");
        assertThat(section(get("/settings/sources?netWorth=saved"), "net-worth")).contains("value=\"none\" checked=\"checked\"").contains("Saved.");
        String without = get("/wealth");
        assertThat(section(without, "wealth-total")).contains("\u20ac1,000.00").contains("The business is not counted.");
        assertThat(section(without, "wealth-accounts")).contains("Not counted: the business is left out.").doesNotContain("id=\"wealth-available\"");

        save("business=accounts");
        String gross = get("/wealth");
        assertThat(section(gross, "wealth-total")).contains("\u20ac1,500.00").contains("the full balances of its accounts");
        assertThat(section(gross, "wealth-accounts")).contains("The part of this account that can be spent").doesNotContain("Not counted");
    }

    @Test
    void aMissingOrUnknownChoiceAnswers400AndStoresNothing() throws Exception {
        choice.choose(BusinessInNetWorth.Choice.NONE);
        for (String body : new String[] {"", "business=", "business=some"}) {
            HttpResponse<String> refused = save(body);
            assertThat(refused.statusCode()).as(body).isEqualTo(400);
            assertThat(refused.body()).contains("Choose how the business counts.");
        }
        assertThat(choice.choice()).isEqualTo(BusinessInNetWorth.Choice.NONE);
    }

    @Test
    void whileBusinessAvailableIsNotKnownThereIsNoFigureAndBothPagesSayWhatIsMissing() throws Exception {
        String page = get("/wealth");
        assertThat(section(page, "wealth-total")).contains("because Business available is not known").contains("href=\"/build-up/business\"").doesNotContain("class=\"amount");
        assertThat(section(page, "wealth-history")).contains("no day has a current value of it");
        assertThat(get("/")).contains("because Business available is not known");

        accounts.addManual("New savings", Scope.PRIVATE, Kind.SAVINGS, null);
        assertThat(section(get("/wealth"), "wealth-total")).contains("no balance is known for:").contains("New savings").contains("Business available is not known either.");
    }

    @Test
    void theChartSaysFromWhichDayItCountsBusinessAvailableWhenItIsOlderThanThat() throws Exception {
        available(23_456);
        assertThat(section(get("/wealth"), "wealth-history")).as("one day only: no chart").doesNotContain("wealth-history-business");
        for (long id : jdbc.sql("select id from account").query(Long.class).list()) {
            accounts.addBalance(id, Money.eur(10_000), LocalDate.now(clock).minusDays(3));
        }

        assertThat(section(get("/wealth"), "wealth-history")).contains("id=\"wealth-history-business\"").contains("From " + DateText.longDate(LocalDate.now(clock)));

        choice.choose(BusinessInNetWorth.Choice.ACCOUNTS);
        assertThat(section(get("/wealth"), "wealth-history")).doesNotContain("wealth-history-business");
    }

    @Test
    void aStaleValueIsNamedUnderTheStaleMarkOfNetWorth() throws Exception {
        SOURCE.answer(FakeAfterTaxSource.available(Instant.now(clock).minus(java.time.Duration.ofDays(5)), 23_456));
        afterTax.test();

        String total = section(get("/wealth"), "wealth-total");

        assertThat(total).contains("\u20ac1,234.56").contains("wealth-stale").contains("<strong>Business available</strong>").contains("5 days ago");
    }
}
