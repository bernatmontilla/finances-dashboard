package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.sync.FakeNtfy;
import finances.sync.NotificationKind;
import finances.sync.NotificationMessage;
import finances.sync.NotificationService;
import finances.testing.StaleSign;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Map;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The Notifications section of the settings page (issue #318), through the real application on a temporary data folder and a fake ntfy on this
 * machine: every state of the section, the test button, the switch, a kind that is refused, and that neither the address nor the token reaches the
 * page. The steps build on each other, so they run in order. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class NotificationSettingsPagesTest {

    private static final String TOKEN = "fictional-token-0123456789";
    private static final Path DATA = createTempDataFolder();
    private static final FakeNtfy NTFY = startNtfy();
    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
        registry.add("finances.outbound.ntfy.url", NTFY::url);
        registry.add("finances.outbound.ntfy.click-base-url", () -> NTFY.base() + "/");
        registry.add("finances.sync.enabled", () -> "false");
    }

    private static Path createTempDataFolder() {
        try {
            Path folder = Files.createTempDirectory("finances-test-notifications");
            Files.createDirectories(folder.resolve("secrets"));
            Files.writeString(folder.resolve("secrets").resolve("ntfy-token"), TOKEN + "\n");
            return folder;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static FakeNtfy startNtfy() {
        try {
            return new FakeNtfy();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void cleanUp() throws IOException {
        NTFY.close();
        try (Stream<Path> paths = Files.walk(DATA)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    NotificationService notifications;

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(uri(path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String form) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String location(HttpResponse<?> response) {
        URI target = URI.create(response.headers().firstValue("Location").orElseThrow());
        return target.getRawPath() + (target.getRawQuery() == null ? "" : "?" + target.getRawQuery());
    }

    /** The Notifications section of a settings page. */
    private static String section(String page) {
        int from = page.indexOf("<section id=\"notifications\">");
        assertThat(from).as("the section is on the page").isPositive();
        return page.substring(from, page.indexOf("</section>", from));
    }

    private String pressTest() throws Exception {
        HttpResponse<String> response = post("/settings/notifications/test", "");
        assertThat(response.statusCode()).isEqualTo(302);
        return get(location(response)).body();
    }

    private static void assertNoSecretsIn(String page) {
        assertThat(page).doesNotContain(TOKEN).doesNotContain(NTFY.url()).doesNotContain(FakeNtfy.PATH).doesNotContain("127.0.0.1");
    }

    @Test
    @Order(1)
    void beforeAnythingIsSentTheSectionSaysSoAndOffersTheTestAndTheSwitch() throws Exception {
        String page = get("/settings/notifications").body();
        String section = section(page);

        assertThat(page).contains("<h1>Notifications</h1>");
        assertThat(section).contains("A notification channel is configured (plain http).")
                .contains("A token file is in the data folder.").contains("Nothing sent yet.").contains("No message has been sent yet.")
                .contains("Send a test").contains("Include amounts and names").contains("sent as you typed them").contains("Save notification settings")
                .doesNotContain(StaleSign.SIGN).doesNotContain("Last try failed").doesNotContain("not on your private network")
                .contains("Kinds of message").contains("A bank consent ends soon").contains("A source failed two days in a row");
        assertThat(section).as("the switch is off by default").doesNotContainPattern("<input[^>]*name=\"include\"[^>]*checked");
        assertThat(section).as("a kind is on until the owner switches it off").containsPattern("<input[^>]*value=\"consent_ending\"[^>]*checked");
        assertNoSecretsIn(page);
        assertThat(page).satisfies(PageAssertions.ONLY_THE_APP_SCRIPT);
        assertThat(NTFY.requests()).as("a page never sends anything").isEmpty();
    }

    @Test
    @Order(2)
    void theTestButtonSendsOneMessageAndThePageShowsItWasSentAndWhen() throws Exception {
        HttpResponse<String> response = post("/settings/notifications/test", "");
        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(location(response)).isEqualTo("/settings/notifications?notification=sent");
        String page = get(location(response)).body();
        String section = section(page);

        assertThat(NTFY.requests()).hasSize(1);
        FakeNtfy.Request request = NTFY.requests().getFirst();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.header("Priority")).isEqualTo("3");
        assertThat(request.header("Authorization")).isEqualTo("Bearer " + TOKEN);
        assertThat(request.header("Click")).isEqualTo(NTFY.base() + "/settings/notifications");
        assertThat(request.body()).isEqualTo("Notifications reach this device.");
        assertThat(section).contains("The test message was sent.").contains("Last message sent").contains("class=\"age muted")
                .contains("Test").doesNotContain("Nothing sent yet.").doesNotContain("No message has been sent yet.").doesNotContain(StaleSign.SIGN);
        assertThat(section).as("the list shows the kind and the time, not the message").doesNotContain("Notifications reach this device.")
                .doesNotContain("Test from the finances dashboard");
        assertNoSecretsIn(page);
        assertThat(jdbc.sql("select count(*) from notification_sent where kind = 'test'").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    @Order(3)
    void aFailingChannelIsShownAsStaleWithItsReasonAndKeepsTheLastGoodMessage() throws Exception {
        NTFY.answer(500);

        String page = pressTest();
        String section = section(page);

        assertThat(section).contains("The test message could not be sent.").contains("Last try failed: the server refused the message")
                .contains("(status 500)").contains(StaleSign.SIGN).contains("the last message could not be sent: the server refused the message")
                .contains("Last message sent");
        assertThat(jdbc.sql("select count(*) from notification_sent").query(Long.class).single()).as("a failed send stores no sent event").isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from notification_attempts where outcome = 'failed' and status = 500").query(Long.class).single()).isEqualTo(1);
        assertNoSecretsIn(page);

        NTFY.answer(200);
        assertThat(section(pressTest())).doesNotContain(StaleSign.SIGN).doesNotContain("Last try failed");
        assertThat(jdbc.sql("select count(*) from notification_sent").query(Long.class).single()).isEqualTo(2);
    }

    @Test
    @Order(4)
    void theSwitchIsSavedAndShownCheckedAndAPrivateHostGivesNoWarning() throws Exception {
        HttpResponse<String> response = post("/settings/notifications", "include=yes");
        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(location(response)).isEqualTo("/settings/notifications?notification=saved");
        String section = section(get(location(response)).body());

        assertThat(section).contains("Notification settings saved.").contains("checked").doesNotContain("not on your private network");
        assertThat(jdbc.sql("select include_amounts_and_names from notification_settings").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select changed_at from notification_settings").query(String.class).single()).isNotNull();
    }

    @Test
    @Order(5)
    void aKindThatIsUnknownOrCannotBeSwitchedAnswers400AndStoresNothing() throws Exception {
        String changedAt = jdbc.sql("select changed_at from notification_settings").query(String.class).single();
        long switches = jdbc.sql("select count(*) from notification_switches").query(Long.class).single();

        for (String form : new String[] {"kind=nonsense", "kind=test", "include=yes&kind=not_a_kind", "kind=%3Cb%3E"}) {
            HttpResponse<String> response = post("/settings/notifications", form);

            assertThat(response.statusCode()).as(form).isEqualTo(400);
            assertThat(response.body()).as(form).contains("That kind of message cannot be switched.");
        }
        post("/settings/notifications", "kind=nonsense");

        assertThat(jdbc.sql("select count(*) from notification_switches").query(Long.class).single()).isEqualTo(switches);
        assertThat(jdbc.sql("select include_amounts_and_names from notification_settings").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select changed_at from notification_settings").query(String.class).single()).isEqualTo(changedAt);
    }

    @Test
    @Order(6)
    void savingWithoutTheBoxTurnsTheSwitchOff() throws Exception {
        // every kind shown and unticked: they are off, so "checked" below can only come from the include box (#436: a save no longer turns off kinds it did not show)
        assertThat(post("/settings/notifications", "shown=consent_ending&shown=source_failed&shown=budget_near&shown=budget_passed&shown=free_to_spend_low&shown=business_available_low&shown=forecast_low&shown=fixed_cost_price_changed&shown=fixed_cost_missing&shown=goal_under_water&shown=goal_past_date&shown=weekly_digest&shown=spending_high&shown=fixed_cost_found&shown=weekly_spending&shown=backup_failed")
                .statusCode()).isEqualTo(302);
        assertThat(post("/settings/notifications", "").statusCode()).isEqualTo(302);

        assertThat(jdbc.sql("select include_amounts_and_names from notification_settings").query(Integer.class).single()).isZero();
        assertThat(section(get("/settings/notifications").body())).doesNotContain("checked");
    }

    @Test
    @Order(7)
    void theExportHasThe52EntriesWithTheTwoNotificationFilesAfterThe33TheAdvanceFilesAfterThemAndTheOwnIbansAndNoCategoryMarksBeforeTheLastSix() throws Exception {
        HttpResponse<byte[]> response = CLIENT.send(HttpRequest.newBuilder(uri("/settings/export")).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        List<String> names = new ArrayList<>();
        String settings = null;
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(response.body()))) {
            for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                names.add(entry.getName());
                if (entry.getName().equals("notification_settings.csv")) {
                    settings = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
        }

        assertThat(names).hasSize(52);
        assertThat(names.subList(33, 35)).containsExactly("notification_settings.csv", "notification_switches.csv");
        assertThat(names.subList(35, 37)).containsExactly("advances.csv", "advance_settlements.csv");
        assertThat(names.get(37)).isEqualTo("fixed_cost_proposal_exclusions.csv");
        assertThat(names.subList(41, 52)).containsExactly("split_no_category_parts.csv", "debt_fixed_costs.csv", "own_ibans.csv", "no_category_marks.csv", "income_pauses.csv",
                "income_proposals.csv", "income_proposal_charges.csv", "income_rejections.csv", "business_fixed_costs.csv", "investment_flow_rejections.csv", "automation_settings.csv");
        assertThat(settings).contains("include_amounts_and_names,changed_at,free_to_spend_below_cents,digest_day,digest_time")
                .contains(",business_available_below_cents,forecast_warn_below_cents").containsPattern("no,[^,\\r\\n]*,0,7,19:00,0,\r\n");
    }

    @Test
    @Order(8)
    void theThresholdIsShownSavedInCentsAndAnEmptyFieldIsZero() throws Exception {
        assertThat(section(get("/settings/notifications").body())).contains("name=\"freeToSpendBelow\"").contains("value=\"0.00\"")
                .contains("Warn when Private free to spend is below (in euro)").contains("0 means only below zero");

        HttpResponse<String> saved = post("/settings/notifications", "freeToSpendBelow=25.00");
        assertThat(saved.statusCode()).isEqualTo(302);
        assertThat(jdbc.sql("select free_to_spend_below_cents from notification_settings").query(Long.class).single()).isEqualTo(2500L);
        assertThat(section(get("/settings/notifications").body())).contains("value=\"25.00\"");

        assertThat(post("/settings/notifications", "freeToSpendBelow=").statusCode()).isEqualTo(302);
        assertThat(jdbc.sql("select free_to_spend_below_cents from notification_settings").query(Long.class).single()).isZero();
        post("/settings/notifications", "freeToSpendBelow=12,50");
        assertThat(jdbc.sql("select free_to_spend_below_cents from notification_settings").query(Long.class).single()).isEqualTo(1250L);
        post("/settings/notifications", "include=yes");
        assertThat(jdbc.sql("select free_to_spend_below_cents from notification_settings").query(Long.class).single())
                .as("a form without the field keeps the stored threshold").isEqualTo(1250L);
        post("/settings/notifications", "freeToSpendBelow=0");
    }

    @Test
    @Order(9)
    void aThresholdThatIsNegativeNotANumberOrAboveOneMillionEuroAnswers400AndChangesNothing() throws Exception {
        post("/settings/notifications", "include=yes&freeToSpendBelow=25.00&shown=budget_passed&kind=budget_passed");
        String changedAt = jdbc.sql("select changed_at from notification_settings").query(String.class).single();
        long switches = jdbc.sql("select count(*) from notification_switches").query(Long.class).single();

        for (String bad : new String[] {"-1", "abc", "1000000.01", "1e3", "%3Cb%3E"}) {
            HttpResponse<String> response = post("/settings/notifications", "freeToSpendBelow=" + bad + "&shown=consent_ending&kind=consent_ending");

            assertThat(response.statusCode()).as(bad).isEqualTo(400);
            assertThat(section(response.body())).as(bad).contains("The threshold must be an amount in euro from 0 to 1,000,000.00.")
                    .contains("aria-invalid=\"true\"").contains("autofocus").contains("<details class=\"details\" open=\"open\">");
        }

        assertThat(jdbc.sql("select free_to_spend_below_cents from notification_settings").query(Long.class).single()).isEqualTo(2500L);
        assertThat(jdbc.sql("select include_amounts_and_names from notification_settings").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select changed_at from notification_settings").query(String.class).single()).isEqualTo(changedAt);
        assertThat(jdbc.sql("select count(*) from notification_switches").query(Long.class).single()).isEqualTo(switches);
        assertThat(post("/settings/notifications", "freeToSpendBelow=1000000.00").statusCode()).as("the limit itself is allowed").isEqualTo(302);
        assertThat(jdbc.sql("select free_to_spend_below_cents from notification_settings").query(Long.class).single()).isEqualTo(100_000_000L);
        post("/settings/notifications", "freeToSpendBelow=0");
    }

    @Test
    @Order(8)
    void theBusinessThresholdIsShownSavedInCentsKeptByAFormWithoutItAndRefusedWhenNotAnAmount() throws Exception {
        assertThat(section(get("/settings/notifications").body())).contains("name=\"businessAvailableBelow\"").contains("Warn when Business available is below (in euro)");

        assertThat(post("/settings/notifications", "freeToSpendBelow=10.00&businessAvailableBelow=75.50").statusCode()).isEqualTo(302);
        assertThat(jdbc.sql("select business_available_below_cents, free_to_spend_below_cents from notification_settings").query((rs, i) -> rs.getLong(1) + "/" + rs.getLong(2))
                .single()).isEqualTo("7550/1000");
        assertThat(section(get("/settings/notifications").body())).contains("value=\"75.50\"");
        post("/settings/notifications", "freeToSpendBelow=11.00");
        assertThat(jdbc.sql("select business_available_below_cents from notification_settings").query(Long.class).single()).as("a form without the field keeps it").isEqualTo(7550L);
        assertThat(post("/settings/notifications", "businessAvailableBelow=").statusCode()).isEqualTo(302);
        assertThat(jdbc.sql("select business_available_below_cents from notification_settings").query(Long.class).single()).isZero();
        post("/settings/notifications", "businessAvailableBelow=40.00");

        for (String bad : new String[] {"-1", "abc", "1000000.01"}) {
            HttpResponse<String> response = post("/settings/notifications", "freeToSpendBelow=5.00&businessAvailableBelow=" + bad);

            assertThat(response.statusCode()).as(bad).isEqualTo(400);
            assertThat(section(response.body())).as(bad).contains("The threshold must be an amount in euro from 0 to 1,000,000.00.").contains("aria-invalid=\"true\"")
                    .contains("business-available-below-error");
        }
        assertThat(jdbc.sql("select business_available_below_cents, free_to_spend_below_cents from notification_settings").query((rs, i) -> rs.getLong(1) + "/" + rs.getLong(2))
                .single()).as("nothing was stored, not even the other threshold").isEqualTo("4000/1100");
        post("/settings/notifications", "freeToSpendBelow=0&businessAvailableBelow=0");
    }

    private Boolean stored(String kind) {
        return jdbc.sql("select enabled from notification_switches where kind = :kind").param("kind", kind).query(Integer.class).optional()
                .map(v -> v == 1).orElse(null);
    }

    @Test
    @Order(8)
    void aSaveChangesOnlyTheSwitchesTheFormShowed() throws Exception {
        for (boolean sourceFailedOn : new boolean[] {true, false}) {
            assertThat(post("/settings/notifications", "shown=consent_ending&shown=source_failed" + (sourceFailedOn ? "&kind=source_failed" : "")).statusCode())
                    .isEqualTo(302);
            assertThat(post("/settings/notifications", "shown=consent_ending").statusCode()).isEqualTo(302);

            assertThat(stored("consent_ending")).as("shown and not ticked").isFalse();
            assertThat(stored("source_failed")).as("not shown, so kept").isEqualTo(sourceFailedOn);
        }
    }

    @Test
    @Order(9)
    void aTickedAndShownKindIsOnAndAnUntickedOneIsOff() throws Exception {
        assertThat(post("/settings/notifications", "shown=consent_ending&shown=source_failed&kind=source_failed").statusCode()).isEqualTo(302);

        assertThat(stored("consent_ending")).isFalse();
        assertThat(stored("source_failed")).isTrue();
    }

    @Test
    @Order(10)
    void aPostWithNoShownAndNoKindChangesNoSwitchAndSavesTheIncludeSwitchAsPosted() throws Exception {
        assertThat(post("/settings/notifications", "shown=consent_ending&shown=source_failed&kind=source_failed").statusCode()).isEqualTo(302);

        assertThat(post("/settings/notifications", "include=yes").statusCode()).isEqualTo(302);

        assertThat(stored("consent_ending")).isFalse();
        assertThat(stored("source_failed")).isTrue();
        assertThat(jdbc.sql("select include_amounts_and_names from notification_settings").query(Integer.class).single()).isEqualTo(1);
        assertThat(post("/settings/notifications", "").statusCode()).isEqualTo(302);
        assertThat(jdbc.sql("select include_amounts_and_names from notification_settings").query(Integer.class).single()).isZero();
        assertThat(stored("source_failed")).isTrue();
    }

    @Test
    @Order(11)
    void aTickedKindThatWasNotShownOrAnUnknownShownCodeAnswers400AndStoresNothing() throws Exception {
        long switches = jdbc.sql("select count(*) from notification_switches").query(Long.class).single();
        String changedAt = jdbc.sql("select changed_at from notification_settings").query(String.class).single();

        for (String form : new String[] {"kind=source_failed", "shown=consent_ending&kind=source_failed", "shown=nonsense", "shown=test",
                "include=yes&shown=consent_ending&shown=not_a_kind"}) {
            HttpResponse<String> response = post("/settings/notifications", form);

            assertThat(response.statusCode()).as(form).isEqualTo(400);
            assertThat(response.body()).as(form).contains("That kind of message cannot be switched.");
        }

        assertThat(jdbc.sql("select count(*) from notification_switches").query(Long.class).single()).isEqualTo(switches);
        assertThat(stored("source_failed")).isTrue();
        assertThat(jdbc.sql("select changed_at from notification_settings").query(String.class).single()).isEqualTo(changedAt);
    }

    @Test
    @Order(12)
    void theSettingsPageHasOneHiddenShownInputPerSwitchRow() throws Exception {
        String section = section(get("/settings/notifications").body());

        assertThat(section).containsPattern("<input[^>]*type=\"hidden\"[^>]*name=\"shown\"[^>]*value=\"consent_ending\"")
                .containsPattern("<input[^>]*type=\"hidden\"[^>]*name=\"shown\"[^>]*value=\"source_failed\"");
        assertThat(section.split("name=\"shown\"", -1).length - 1).isEqualTo(section.split("name=\"kind\"", -1).length - 1);
    }

    @Test
    @Order(13)
    void aMessageRefusedForLookingLikeAnIbanIsShownAsAFailedTryWithItsReasonAndSentNothing() throws Exception {
        long requests = NTFY.requests().size();
        long sent = jdbc.sql("select count(*) from notification_sent").query(Long.class).single();
        NotificationMessage held = new NotificationMessage(NotificationKind.SOURCE_FAILED, "Source NL51XMPL0000000001", "Text", 3, "/settings/notifications");

        assertThat(notifications.send(NotificationKind.SOURCE_FAILED, "source:iban-guard", held)).isEqualTo(NotificationService.Outcome.FAILED);

        String page = get("/settings/notifications").body();
        assertThat(section(page)).contains("Last try failed: the message looked like it held an IBAN, so it was not sent").contains(StaleSign.SIGN);
        assertThat(page).doesNotContain("NL51XMPL0000000001");
        assertThat(NTFY.requests()).hasSize((int) requests);
        assertThat(jdbc.sql("select count(*) from notification_sent").query(Long.class).single()).isEqualTo(sent);
    }

    private Map<String, Object> digestRow() {
        return jdbc.sql("select digest_day, digest_time, include_amounts_and_names, free_to_spend_below_cents from notification_settings where id = 1")
                .query().singleRow();
    }

    /** The weekly digest (issue #322): the form shows Sunday 19:00 and saving stores the day and time with the rest. */
    @Test
    @Order(14)
    void theFormShowsTheDigestDayAndTimeAndSavingStoresThem() throws Exception {
        String section = section(get("/settings/notifications").body());
        assertThat(section).contains("Weekly messages: day").contains("Weekly messages: time").contains("The weekly to-do digest")
                .containsPattern("<option[^>]*value=\"7\"[^>]*selected").contains("Wednesday").containsPattern("<input[^>]*name=\"digestTime\"[^>]*type=\"time\"")
                .contains("value=\"19:00\"");

        assertThat(post("/settings/notifications", "digestDay=3&digestTime=08%3A00").statusCode()).isEqualTo(302);

        assertThat(digestRow()).containsEntry("digest_day", 3).containsEntry("digest_time", "08:00");
        String saved = section(get("/settings/notifications").body());
        assertThat(saved).containsPattern("<option[^>]*value=\"3\"[^>]*selected").contains("value=\"08:00\"");
    }

    @Test
    @Order(15)
    void aDigestDayOrTimeThatIsNotValidAnswers400AndStoresNothing() throws Exception {
        post("/settings/notifications", "include=yes&freeToSpendBelow=25.00&digestDay=3&digestTime=08%3A00&shown=budget_passed&kind=budget_passed");
        Map<String, Object> before = digestRow();
        String changedAt = jdbc.sql("select changed_at from notification_settings").query(String.class).single();
        long switches = jdbc.sql("select count(*) from notification_switches").query(Long.class).single();

        for (String bad : new String[] {"digestDay=8", "digestDay=x", "digestDay=0", "digestDay=", "digestTime=25%3A00", "digestTime=", "digestTime=7pm",
                "digestTime=19%3A60"}) {
            HttpResponse<String> response = post("/settings/notifications", "freeToSpendBelow=1.00&shown=consent_ending&kind=consent_ending&" + bad);

            assertThat(response.statusCode()).as(bad).isEqualTo(400);
            assertThat(section(response.body())).as(bad).contains(bad.startsWith("digestDay") ? "Choose a day of the week." : "Enter a time of day like 19:00.")
                    .contains("aria-invalid=\"true\"");
        }

        assertThat(digestRow()).isEqualTo(before);
        assertThat(jdbc.sql("select changed_at from notification_settings").query(String.class).single()).isEqualTo(changedAt);
        assertThat(jdbc.sql("select count(*) from notification_switches").query(Long.class).single()).isEqualTo(switches);
    }

    @Test
    @Order(16)
    void aPostWithoutTheDigestFieldsKeepsTheStoredDayAndTime() throws Exception {
        post("/settings/notifications", "digestDay=2&digestTime=09%3A30");

        assertThat(post("/settings/notifications", "include=yes&shown=consent_ending&kind=consent_ending").statusCode()).isEqualTo(302);

        assertThat(digestRow()).containsEntry("digest_day", 2).containsEntry("digest_time", "09:30");
        post("/settings/notifications", "digestDay=7&digestTime=19%3A00");
    }
}
