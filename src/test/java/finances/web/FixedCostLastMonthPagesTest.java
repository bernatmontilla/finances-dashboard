package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.FixedCostService;
import finances.accounts.Scope;
import finances.money.Money;
import finances.money.Rhythm;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * A charge of the last day of a month, looked at on the 2nd of the next one (code review of 23 December 2026): listed next to this month's, with
 * buttons of its own that say which month they are about. The day is fixed, because it can only be seen in the first week of a month. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class FixedCostLastMonthPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @TestConfiguration
    static class SecondOfAugust {
        @Bean
        @Primary
        Clock secondOfAugust() {
            ZoneId zone = ZoneId.systemDefault();
            return Clock.fixed(LocalDate.parse("2026-08-02").atTime(12, 0).atZone(zone).toInstant(), zone);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-last-month");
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
    JdbcClient jdbc;

    @Autowired
    FixedCostService fixedCosts;

    private long rent;

    @BeforeEach
    void oneRentDueOnTheLastDay() {
        for (String table : new String[] {"fixed_cost_paid", "fixed_cost_skipped", "fixed_cost"}) {
            jdbc.sql("delete from " + table).update();
        }
        rent = fixedCosts.create("Rent", Scope.PRIVATE, Money.parse("1000.00"), Rhythm.MONTHLY, LocalDate.parse("2026-07-31"), "Example Landlord",
                "NL80SHOP0000000102", null).id();
    }

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String form) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void theListHasBothChargesUnderAnIdOfTheirOwn() throws Exception {
        assertThat(get("/fixed-costs").body()).containsOnlyOnce("id=\"fixed-cost-" + rent + "\"").containsOnlyOnce("id=\"fixed-cost-" + rent + "-2026-07\"")
                .contains("€2,000.00");
    }

    @Test
    void markingLastMonthsChargeAsPaidLeavesThisMonthsToCome() throws Exception {
        assertThat(get("/fixed-costs/" + rent).body()).contains("id=\"last-month\"").contains("July, still to come").contains("expected 31 July 2026")
                .contains("Mark July as paid").contains("Skip July");

        assertThat(post("/fixed-costs/" + rent + "/mark-paid", "month=2026-07&from=page").statusCode()).isEqualTo(302);

        assertThat(get("/fixed-costs/" + rent).body()).doesNotContain("id=\"last-month\"");
        assertThat(fixedCosts.summary(Scope.PRIVATE).stillToCome()).singleElement()
                .satisfies(m -> assertThat(m.expected()).contains(LocalDate.parse("2026-08-31")));
    }

    @Test
    void lastMonthsChargeCanBeSkippedAndNoOtherMonthCan() throws Exception {
        assertThat(post("/fixed-costs/" + rent + "/mark-paid", "month=2026-06&from=page").statusCode()).isEqualTo(400);
        assertThat(post("/fixed-costs/" + rent + "/skip", "month=2026-07&from=page").statusCode()).isEqualTo(302);

        assertThat(fixedCosts.summary(Scope.PRIVATE).stillToCome()).singleElement()
                .satisfies(m -> assertThat(m.expected()).contains(LocalDate.parse("2026-08-31")));
    }
}
