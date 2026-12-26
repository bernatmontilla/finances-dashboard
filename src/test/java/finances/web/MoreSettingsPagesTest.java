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
import finances.settings.FreshnessLimits;
import finances.sync.SyncScheduler;
import finances.testing.TemporaryDataFolder;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The time of the daily update, the limits for out-of-date figures and what Today shows, through the real application (docs/decisions/more-settings.md).
 * Fictional data only.
 */
@ExtendWith(TemporaryDataFolder.RemovedAfterTheContext.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class MoreSettingsPagesTest {

    private static final Path DATA = TemporaryDataFolder.create("finances-test-more-settings");
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.sync.time", () -> "05:15");
        registry.add("finances.freshness.current-days", () -> "10");
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    AccountService accounts;

    @Autowired
    TransactionService transactions;

    @Autowired
    SyncScheduler scheduler;

    @Autowired
    FreshnessLimits limits;

    @BeforeEach
    void asInstalled() {
        jdbc.sql("update automation_settings set sync_time = null, current_days = null, savings_days = null, investment_days = null, debt_days = null, bank_sync_hours = null").update();
        jdbc.sql("update appearance set today_blocks = null").update();
        for (String table : new String[] {"transactions", "balance", "account"}) {
            jdbc.sql("delete from " + table).update();
        }
    }

    private String get(String path) throws Exception {
        HttpResponse<String> answer = CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(answer.statusCode()).as(path).isEqualTo(200);
        return answer.body();
    }

    private HttpResponse<String> send(String path, String form) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private String post(String path, String form) throws Exception {
        HttpResponse<String> answer = send(path, form);
        assertThat(answer.statusCode()).as(form).isEqualTo(302);
        return answer.headers().firstValue("Location").orElseThrow().replaceFirst("^http://[^/]+", "");
    }

    private static String section(String page, String id) {
        int from = page.indexOf("<section id=\"" + id + "\">");
        assertThat(from).as(id).isPositive();
        return page.substring(from, page.indexOf("</section>", from));
    }

    @Test
    void theDailyUpdateRunsAtTheTimeOfTheOwnerAndAnEmptyFieldGoesBackToTheInstallation() throws Exception {
        assertThat(section(get("/settings/sources"), "daily-update")).contains("Every day at 05:15.").contains("value=\"\"").doesNotContain("open=\"open\"");

        assertThat(post("/settings/daily-update", "time=06%3A40")).isEqualTo("/settings/sources?dailyUpdate=saved#daily-update");
        assertThat(scheduler.time()).isEqualTo(LocalTime.of(6, 40));
        assertThat(scheduler.untilQueued()).as("the run that waits has the new time").isCloseTo(until(LocalTime.of(6, 40)), Duration.ofMinutes(1));
        assertThat(section(get("/settings/sources?dailyUpdate=saved"), "daily-update")).contains("Every day at 06:40.").contains("Leave it empty for 05:15")
                .contains("Time of the daily update saved.").contains("value=\"06:40\"");

        post("/settings/daily-update", "time=");
        assertThat(scheduler.time()).isEqualTo(LocalTime.of(5, 15));
        assertThat(scheduler.untilQueued()).isCloseTo(until(LocalTime.of(5, 15)), Duration.ofMinutes(1));
    }

    private static Duration until(LocalTime time) {
        ZonedDateTime now = ZonedDateTime.now();
        ZonedDateTime next = now.with(time);
        return Duration.between(now, next.isAfter(now) ? next : next.plusDays(1));
    }

    @Test
    void aTimeThatIsNoneIsRefusedAndStoresNothing() throws Exception {
        for (String typed : new String[] {"25%3A00", "6%3A40", "soon"}) {
            HttpResponse<String> refused = send("/settings/daily-update", "time=" + typed);
            assertThat(refused.statusCode()).as(typed).isEqualTo(400);
            assertThat(section(refused.body(), "daily-update")).as(typed).contains("Enter a time, for example 04:30").contains("aria-invalid=\"true\"").contains("open=\"open\"");
        }
        assertThat(scheduler.time()).isEqualTo(LocalTime.of(5, 15));
    }

    @Test
    void aBalanceIsOutOfDateAfterTheDaysTheOwnerChose() throws Exception {
        long id = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "").id();
        accounts.addBalance(id, Money.eur(100_00), LocalDate.now().minusDays(8));
        assertThat(section(get("/settings/sources"), "ages")).contains("Leave it empty for 10 days.").contains("Leave it empty for 36 hours.")
                .contains("Now: a linked bank account after 36 hours, a current account after 10 days, savings after 45,").doesNotContain("open=\"open\"");
        assertThat(get("/")).as("ten days is the setting of the installation").doesNotContain("id=\"out-of-date\"");

        assertThat(post("/settings/ages", "current=5&savings=&bank=48")).isEqualTo("/settings/sources?ages=saved#ages");
        assertThat(get("/")).contains("id=\"out-of-date\"");
        assertThat(limits.get().bankSyncHours()).isEqualTo(48);
        assertThat(limits.get().savingsDays()).as("not set").isEqualTo(45);
        assertThat(section(get("/settings/sources?ages=saved"), "ages")).contains("Limits saved.").contains("after 48 hours, a current account after 5 days").contains("value=\"5\"").contains("value=\"48\"");

        post("/settings/ages", "");
        assertThat(get("/")).doesNotContain("id=\"out-of-date\"");
    }

    @Test
    void aLimitOutsideItsBoundsIsRefusedByNameAndNothingOfTheFormIsStored() throws Exception {
        HttpResponse<String> refused = send("/settings/ages", "current=5&savings=0&debt=1.5&bank=25&investment=401");
        assertThat(refused.statusCode()).isEqualTo(400);
        String form = section(refused.body(), "ages");
        assertThat(form).contains("id=\"age-savings-error\"").contains("id=\"age-debt-error\"").contains("id=\"age-bank-error\"").contains("id=\"age-investment-error\"")
                .doesNotContain("id=\"age-current-error\"").contains("Enter a whole number from 26 to 336").contains("value=\"1.5\"").contains("value=\"5\"").contains("open=\"open\"")
                .as("the first refused field has the focus").containsOnlyOnce("autofocus=").containsPattern("id=\"age-bank\"[^>]*autofocus");
        assertThat(limits.get()).isEqualTo(limits.configured());
    }

    @Test
    void theOwnerHidesAndMovesTheBlocksOfToday() throws Exception {
        long id = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "").id();
        accounts.addBalance(id, Money.eur(100_00), LocalDate.now());
        transactions.deliver(id, Source.CSV, List.of(new DeliveredTransaction(LocalDate.now(), null, -1234, "EUR", "Corner Grocery", null, "Card R1", TransactionStatus.BOOKED, "R1", "raw")));
        assertThat(get("/")).contains("id=\"spent-card\"").contains("id=\"headlines\"").contains("id=\"still-to-come\"").contains("id=\"accounts-card\"");
        String order = "order=spent&order=number&order=needs&order=coming&order=budgets&order=reserved&order=goals&order=accounts";

        assertThat(post("/settings/today", order + "&show=spent&show=coming&show=accounts")).isEqualTo("/settings/appearance?today=saved#today");
        String today = get("/");
        assertThat(today).contains("id=\"spent-card\"").doesNotContain("id=\"headlines\"").contains("id=\"still-to-come\"").contains("id=\"accounts-card\"");
        String form = section(get("/settings/appearance?today=saved"), "today");
        assertThat(form).contains("Saved. Today shows this now.").contains("value=\"spent\" checked=\"checked\"").contains("name=\"show\" value=\"number\">")
                .as("what needs the owner cannot be hidden").doesNotContain("name=\"show\" value=\"needs\"");

        assertThat(post("/settings/today", order + "&show=spent&show=coming&show=accounts&up=accounts"))
                .isEqualTo("/settings/appearance?today=saved&up=accounts");
        form = section(get("/settings/appearance?today=saved&up=accounts"), "today");
        assertThat(form).as("the button that was pressed has the focus").containsOnlyOnce("autofocus=").contains("name=\"up\" value=\"accounts\" autofocus=\"autofocus\"")
                .contains("Moved and saved").doesNotContain("Today shows this now");
        assertThat(section(get("/settings/appearance?today=saved&down=goals"), "today")).as("the last block has no button to go down").contains("name=\"up\" value=\"goals\" autofocus=\"autofocus\"");
        assertThat(form.replaceAll("\\s+", " ")).as("Enter in the form saves and moves nothing").containsPattern("<form method=\"post\" action=\"/settings/today\">[^<]*(<!--.*?-->)?[^<]*<button type=\"submit\" class=\"outlined visually-hidden\"");
        assertThat(jdbc.sql("select today_blocks from appearance").query(String.class).single()).isEqualTo("spent -number needs coming -budgets -reserved accounts -goals");
        post("/settings/today", "order=accounts&order=coming&order=spent&show=spent&show=coming&show=accounts");
        today = get("/");
        assertThat(today.indexOf("id=\"accounts-card\"")).isPositive().isLessThan(today.indexOf("id=\"still-to-come\""));
        assertThat(today.indexOf("id=\"still-to-come\"")).isLessThan(today.indexOf("id=\"spent-card\""));

        post("/settings/today", order + "&reset=1");
        assertThat(jdbc.sql("select count(*) from appearance where today_blocks is null").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void whatIsOutOfDateIsSaidOnTodayWhateverIsHidden() throws Exception {
        long id = accounts.addManual("Everyday", Scope.PRIVATE, Kind.CURRENT, "").id();
        accounts.addBalance(id, Money.eur(100_00), LocalDate.now().minusDays(50));
        post("/settings/today", "order=needs");
        assertThat(get("/")).contains("id=\"out-of-date\"").doesNotContain("id=\"headlines\"").doesNotContain("id=\"spent-card\"").doesNotContain("id=\"accounts-card\"");
    }

    @Test
    void withoutAnAccountTheCardToAddOneIsThereAlthoughItWasHidden() throws Exception {
        post("/settings/today", "order=needs");
        assertThat(get("/")).contains("id=\"accounts-card\"").contains("href=\"/accounts/new\"");
    }
}
