package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.Account;
import finances.accounts.AccountService;
import finances.accounts.Kind;
import finances.accounts.Scope;
import finances.money.Money;
import finances.testing.StaleSign;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.LinkedHashMap;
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

/**
 * The savings goals pages through the real application on a temporary data folder (issue #126): the owner's journey from "no goals" to
 * goals that are under water and back, the refusals with their messages, and that a goal never changes a headline number. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GoalsPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-goals");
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
    AccountService accounts;

    @Autowired
    Clock clock;

    private Account savings;

    @BeforeEach
    void emptyDatabase() {
        for (String table : new String[] {"savings_goal", "reservation", "after_tax_reserved", "after_tax_value", "after_tax_fetch", "sync_run",
                "bank_account", "bank_consent", "transactions", "balance", "account"}) {
            jdbc.sql("delete from " + table).update();
        }
        savings = accounts.addManual("Sample Savings Bank savings", Scope.PRIVATE, Kind.SAVINGS, null);
        accounts.addBalance(savings.id(), Money.parse("1234.56"), today());
    }

    // ----- helpers

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, Map<String, String> form) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    private Map<String, String> goal(Account account, String name, String target, String date, String share) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("account", Long.toString(account.id()));
        form.put("name", name);
        form.put("target", target);
        form.put("date", date);
        form.put("share", share);
        return form;
    }

    private long idOf(String name) {
        return jdbc.sql("select id from savings_goal where name = ?").param(name).query(Long.class).single();
    }

    // ----- the journey

    @Test
    void theOwnerAddsGoalsSeesTheirProgressGoesUnderWaterAndBackThroughThePages() throws Exception {
        assertThat(get("/goals").body()).contains("No savings goals yet");

        String seven = today().plusMonths(7).toString();
        assertThat(post("/goals", goal(savings, "New bike", "1000.00", seven, "500.00")).statusCode()).isEqualTo(302);
        assertThat(post("/goals", goal(savings, "Holiday", "1.200,00", "", "600,00")).statusCode()).isEqualTo(302);

        String page = get("/goals").body();
        assertThat(page).contains("New bike").contains("Holiday").contains("Progress: €500.00 of €1,000.00").contains("Progress: €600.00 of €1,200.00")
                .contains("Put aside €71.43 a month to reach it by " + DateText.longDate(today().plusMonths(7))).contains("Not assigned to any goal: €134.56").contains("No target date")
                .contains("Progress is as of " + DateText.longDate(today()));
        assertThat(page).doesNotContain("Under water");

        String account = get("/accounts/" + savings.id()).body();
        assertThat(account).contains("Savings goals").contains("New bike").contains("Not assigned to any goal: €134.56");

        // A withdrawal: the shares stay, the goals are under water by 100.00.
        accounts.addBalance(savings.id(), Money.parse("1000.00"), today());
        page = get("/goals").body();
        assertThat(page).contains("Under water by €100.00").contains("Progress: €500.00 of €1,000.00").contains("Progress: €600.00 of €1,200.00");
        assertThat(page).doesNotContain("Not assigned to any goal");

        // A deposit: the flag is gone.
        accounts.addBalance(savings.id(), Money.parse("1234.56"), today());
        assertThat(get("/goals").body()).doesNotContain("Under water");
    }

    @Test
    void theUnderWaterMarkAndThePastDateMarkHaveTheirOwnClasses() throws Exception {
        post("/goals", goal(savings, "New bike", "1000.00", today().plusMonths(7).toString(), "500.00"));
        post("/goals", goal(savings, "Late", "100.00", today().plusDays(30).toString(), "10.00"));
        assertThat(get("/goals").body()).doesNotContain("goal-mark");

        jdbc.sql("update savings_goal set target_date = ? where id = ?").params(today().minusDays(20).toString(), idOf("Late")).update();
        String page = get("/goals").body();
        assertThat(page).contains("class=\"goal-mark past-date\"").contains("Past its target date (" + DateText.longDate(today().minusDays(20)) + ")")
                .doesNotContain("goal-mark under-water");

        accounts.addBalance(savings.id(), Money.parse("100.00"), today());
        page = get("/goals").body();
        // Issue #729: the account's notice says it once above the rows (a warning, the component draws the sign, #851); the row mark is only on the edit page.
        assertThat(page).contains("Under water by").doesNotContain("⚠ Under water by").contains("class=\"notice warning goal-shortfall\"").doesNotContain("goal-mark under-water").contains("class=\"goal-mark past-date\"");
        assertThat(page.split("Under water", -1)).as("said once").hasSize(2);
        assertThat(get("/goals/" + idOf("New bike") + "/edit").body()).contains("class=\"goal-mark under-water\"");
    }

    @Test
    void aGoalOnAnInvestmentAccountCanBeAdded() throws Exception {
        Account fund = accounts.addManual("Example fund", Scope.PRIVATE, Kind.INVESTMENT, null);
        accounts.addBalance(fund.id(), Money.parse("2000.00"), today());

        assertThat(post("/goals", goal(fund, "Pension top-up", "5000.00", "", "")).statusCode()).isEqualTo(302);

        assertThat(get("/goals").body()).contains("Pension top-up").contains("Share: the whole balance").contains("Progress: €2,000.00 of €5,000.00");
        assertThat(get("/accounts/" + fund.id()).body()).contains("Pension top-up");
    }

    @Test
    void refusalsShowTheirOwnMessageWithStatus400AndTheFormFilledIn() throws Exception {
        Account current = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null);
        accounts.addBalance(current.id(), Money.parse("10.00"), today());
        String past = today().minusDays(1).toString();
        String far = today().plusYears(51).toString();

        assertRefused(goal(current, "Goal", "10.00", "", ""), "A goal can only be put on a savings or an investment account.");
        assertRefused(goal(savings, "  ", "10.00", "", ""), "Enter a name.");
        assertRefused(goal(savings, "x".repeat(101), "10.00", "", ""), "The name is too long");
        assertRefused(goal(savings, "Goal", "0.00", "", ""), "The target must be more than zero.");
        assertRefused(goal(savings, "Goal", "-5.00", "", ""), "Enter the target without a sign.");
        assertRefused(goal(savings, "Goal", "+5.00", "", ""), "Enter the target without a sign.");
        assertRefused(goal(savings, "Goal", "100000000.01", "", ""), "The target is too large");
        assertRefused(goal(savings, "Goal", "abc", "", ""), "This is not an amount.");
        assertRefused(goal(savings, "Goal", "10.00", past, ""), "The target date cannot be before today.");
        assertRefused(goal(savings, "Goal", "10.00", far, ""), "The target date is too far ahead");
        assertRefused(goal(savings, "Goal", "10.00", "tomorrow", ""), "This is not a date.");
        assertRefused(goal(savings, "Goal", "10.00", "", "-1.00"), "Enter the share without a sign.");
        assertRefused(goal(savings, "Goal", "10.00", "", "1234.57"), "would add up to more than its balance");
        assertThat(jdbc.sql("select count(*) from savings_goal").query(Integer.class).single()).isZero();

        // The refused form is shown again, filled in.
        HttpResponse<String> refused = post("/goals", goal(savings, "Goal one", "0.00", "", "5.00"));
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("value=\"Goal one\"").contains("value=\"0.00\"").contains("value=\"5.00\"");

        // Exactly the balance is accepted; the second goal then has no room.
        assertThat(post("/goals", goal(savings, "All of it", "5000.00", "", "1234.56")).statusCode()).isEqualTo(302);
        assertRefused(goal(savings, "No room", "10.00", "", "0.01"), "would add up to more than its balance");
        // A goal without a share always fits: it is filled from what the shares leave.
        assertThat(post("/goals", goal(savings, "In turn", "10.00", "", "")).statusCode()).isEqualTo(302);
    }

    private void assertRefused(Map<String, String> form, String message) throws Exception {
        HttpResponse<String> response = post("/goals", form);
        assertThat(response.statusCode()).as(message).isEqualTo(400);
        assertThat(response.body()).contains(message);
    }

    @Test
    void aGoalIsEditedPausedReachedReopenedAndRemovedAndOnlyThatGoalGoes() throws Exception {
        post("/goals", goal(savings, "New bike", "1000.00", today().plusMonths(7).toString(), "500.00"));
        post("/goals", goal(savings, "Holiday", "1200.00", "", "600.00"));
        long bike = idOf("New bike");

        assertThat(get("/goals/" + bike + "/edit").body()).contains("value=\"New bike\"").contains("value=\"1000.00\"").contains("value=\"500.00\"");
        assertThat(post("/goals/" + bike, Map.of("name", "New e-bike", "target", "1500.00", "date", "", "share", "500.00")).statusCode()).isEqualTo(302);
        assertThat(get("/goals").body()).contains("New e-bike").contains("Still needed: €1,000.00");

        assertThat(post("/goals/" + bike + "/pause", Map.of()).statusCode()).isEqualTo(302);
        String paused = get("/goals").body();
        assertThat(paused).contains("Paused");
        assertThat(get("/goals/" + bike + "/edit").body()).contains("Resume");
        assertThat(post("/goals/" + bike + "/resume", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/goals").body()).doesNotContain("Paused");

        assertThat(post("/goals/" + bike + "/reached", Map.of()).statusCode()).isEqualTo(302);
        String page = get("/goals").body();
        assertThat(page).contains("Reached goals").contains("Reached on " + DateText.longDate(today())).contains("Not assigned to any goal: €634.56");
        assertThat(get("/goals/" + bike + "/edit").body()).contains("Reopen").contains("kept as history");
        assertThat(post("/goals/" + bike, Map.of("name", "x", "target", "1.00", "date", "", "share", "")).statusCode()).isEqualTo(400);
        assertThat(post("/goals/" + bike + "/reopen", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/goals").body()).doesNotContain("Reached goals");

        assertThat(post("/goals/" + bike + "/remove", Map.of()).statusCode()).isEqualTo(302);
        assertThat(get("/goals").body()).doesNotContain("New e-bike").contains("Holiday");
        assertThat(jdbc.sql("select count(*) from savings_goal").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void anUnknownGoalIsNotFoundOnEditAndOnEveryPost() throws Exception {
        assertThat(get("/goals/9999/edit").statusCode()).isEqualTo(404);
        for (String action : new String[] {"", "/pause", "/resume", "/reached", "/reopen", "/remove"}) {
            assertThat(post("/goals/9999" + action, Map.of("name", "x", "target", "1.00")).statusCode()).as(action).isEqualTo(404);
        }
    }

    @Test
    void aStaleBalanceMarksTheProgressAndNoBalanceShowsNoProgress() throws Exception {
        Account old = accounts.addManual("Old savings", Scope.PRIVATE, Kind.SAVINGS, null);
        accounts.addBalance(old.id(), Money.parse("800.00"), today().minusDays(200));
        Account fresh = accounts.addManual("Fresh savings", Scope.PRIVATE, Kind.SAVINGS, null);
        post("/goals", goal(old, "Old goal", "1000.00", "", ""));
        post("/goals", goal(fresh, "Fresh goal", "1000.00", "", "0.00"));

        String page = get("/goals").body();
        assertThat(page).contains("Progress is as of " + DateText.longDate(today().minusDays(200))).contains(StaleSign.SIGN).contains("No balance entered yet");
        assertThat(page).doesNotContain("Progress: €0.00");
    }

    @Test
    void aNegativeBalanceWithNoGoalsShowsNoShortfall() throws Exception {
        accounts.addBalance(savings.id(), Money.parse("-10.00"), today());

        String page = get("/accounts/" + savings.id()).body();

        assertThat(page).contains("No goals on this account yet.").doesNotContain("Under water");
    }

    @Test
    void anAccountWithAnOpenGoalCannotBecomeACurrentAccount() throws Exception {
        post("/goals", goal(savings, "New bike", "1000.00", "", "500.00"));

        HttpResponse<String> refused = post("/accounts/" + savings.id(), Map.of("name", "Sample Savings Bank savings", "scope", "private", "kind", "current", "iban", ""));
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("has a goal that is not reached");
        assertThat(post("/accounts/" + savings.id(), Map.of("name", "Sample Savings Bank savings", "scope", "private", "kind", "investment", "iban", "")).statusCode())
                .isEqualTo(302);
    }

    @Test
    void goalsNeverChangeTheOverview() throws Exception {
        accounts.addBalance(accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, null).id(), Money.parse("2450.67"), today());
        post("/goals", goal(savings, "New bike", "1000.00", today().plusMonths(7).toString(), "500.00"));
        post("/goals", goal(savings, "Holiday", "1200.00", "", "600.00"));
        accounts.addBalance(savings.id(), Money.parse("100.00"), today()); // the goals are under water as well
        // The menu does change with the first goal (issue #846); with every page in it, what is left to compare is the figures.
        jdbc.sql("update appearance set menu_pages = 'all'").update();
        String withGoals = get("/").body();
        String forecastWithGoals = get("/forecast").body();
        assertThat(get("/goals").body()).contains("Under water");

        jdbc.sql("delete from savings_goal").update();

        // Today has a card for the goals since they are easy to keep up; nothing else on it may differ.
        int card = withGoals.indexOf("<section class=\"card\" id=\"goals-card\"");
        int end = withGoals.indexOf("</section>", card) + "</section>".length();
        assertThat(card).isPositive();
        assertThat(get("/").body().replaceAll("\\s+", " ")).isEqualTo((withGoals.substring(0, card) + withGoals.substring(end)).replaceAll("\\s+", " "));
        assertThat(get("/forecast").body()).isEqualTo(forecastWithGoals);
        jdbc.sql("update appearance set menu_pages = 'used'").update();
    }

    @Test
    void theAddFormIsFoldedAndOpensOnAnError() throws Exception {
        String folded = get("/goals").body();
        assertThat(folded).contains("<details id=\"goal-add\" class=\"details\">").contains("action=\"/goals\"");

        HttpResponse<String> refused = post("/goals", goal(savings, "Goal one", "0.00", "", "5.00"));
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("<details id=\"goal-add\" class=\"details\" open=\"open\">").contains("The target must be more than zero.");
    }

    @Test
    void goalsWithoutAShareFillInTurnAndSayWhenTheyAreReached() throws Exception {
        accounts.addBalance(savings.id(), Money.parse("34.56"), today().minusDays(180));
        post("/goals", goal(savings, "Holiday", "1000.00", "", ""));
        assertThat(get("/goals").body()).contains("Share: the whole balance").contains("Target met");
        post("/goals", goal(savings, "New bike", "800.00", today().plusMonths(3).toString(), ""));

        String page = get("/goals").body();
        assertThat(page).contains("Fills from the balance, in turn").doesNotContain("Share: the whole balance").contains("Progress: €800.00 of €800.00")
                .contains("Progress: €434.56 of €1,000.00").contains("if the balance keeps growing by €202.91 a month, as it has since " + DateText.longDate(today().minusDays(180)));
        assertThat(page.indexOf("New bike")).as("the one with a date is filled first").isLessThan(page.indexOf("Holiday"));

        String today = get("/").body();
        assertThat(today).contains("id=\"goals-card\"").contains("€434.56 of €1,000.00").contains("At this pace: " + DateText.monthAndYear(java.time.YearMonth.from(today().plusMonths(3))))
                .contains("Balance of " + DateText.longDate(today())).doesNotContain("€800.00 of €800.00").contains("1 more goal");
    }

    @Test
    void todayHasNoGoalsCardWithoutAnOpenGoal() throws Exception {
        assertThat(get("/").body()).doesNotContain("goals-card");
        post("/goals", goal(savings, "New bike", "1000.00", "", ""));
        assertThat(get("/").body()).contains("goals-card");
        post("/goals/" + idOf("New bike") + "/reached", Map.of());
        assertThat(get("/").body()).doesNotContain("goals-card");
    }
}
