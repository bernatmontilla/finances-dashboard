package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.testing.TemporaryDataFolder;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Automatic backups on the settings page and on Today, through the real application (docs/decisions/automatic-backups.md). Fictional data only. */
@ExtendWith(TemporaryDataFolder.RemovedAfterTheContext.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class AutomaticBackupPagesTest {

    private static final Path DATA = TemporaryDataFolder.create("finances-test-automatic-backup");
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    @TempDir
    Path disk;

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void asInstalled() {
        jdbc.sql("update automation_settings set backup_every = 'week', backup_keep = 4, backup_folder = null").update();
        jdbc.sql("update automatic_backup_state set since = strftime('%Y-%m-%dT%H:%M:%SZ', 'now'), last_ok_at = null, failing_since = null, failed_at = null, failed_reason = null").update();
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

    private static String section(String page) {
        int from = page.indexOf("<section id=\"automatic-backup\">");
        assertThat(from).isPositive();
        return page.substring(from, page.indexOf("</section>", from));
    }

    private static String plan(String every, int keep, Path folder) {
        return "every=" + every + "&keep=" + keep + "&folder=" + (folder == null ? "" : URLEncoder.encode(folder.toString(), StandardCharsets.UTF_8));
    }

    @Test
    void itIsOnFromTheStartAndSaysThatTheSameDiskIsNotSafe() throws Exception {
        assertThat(section(get("/settings/backup"))).contains("makes a copy of your data every week and keeps the newest 4.").contains("The first copy is made after the next daily update.")
                .contains("on the same disk as your data").contains("value=\"week\" checked=\"checked\"").doesNotContain("open=\"open\"");
        assertThat(get("/")).doesNotContain("id=\"automatic-backup\"");
    }

    @Test
    void theOwnerMakesACopyNowAndRestoresFromTheList() throws Exception {
        assertThat(post("/settings/backup/automatic", plan("day", 1, disk))).isEqualTo("/settings/backup?done=plan");
        assertThat(section(get("/settings/backup?done=plan"))).contains("every day and keeps the newest one.").contains("value=\"" + disk + "\"");
        assertThat(post("/settings/backup/automatic/now", "")).isEqualTo("/settings/backup?done=copy");
        String page = get("/settings/backup?done=copy");
        assertThat(page).contains("A copy was made.");
        assertThat(section(page)).contains("Last copy: ").contains("1 copy to go back to").doesNotContain("The first copy is made");

        Matcher name = Pattern.compile("name=\"name\" value=\"(finances-automatic-backup-[0-9-]+\\.zip)\"").matcher(page);
        assertThat(name.find()).isTrue();
        assertThat(disk.resolve(name.group(1))).isRegularFile();
        String confirm = post("/settings/backup/automatic/check", "name=" + name.group(1));
        assertThat(confirm).startsWith("/settings/backup/restore/");
        assertThat(get(confirm)).as("nothing happens before the word is typed").contains("RESTORE");
        post(confirm + "/cancel", "");
        HttpResponse<String> gone = send("/settings/backup/automatic/check", "name=..%2Ffinances.db");
        assertThat(gone.statusCode()).isEqualTo(400);
        assertThat(gone.body()).contains("This copy is no longer there. Choose another one.").as("not to the field of an upload").doesNotContain("href=\"#file\"");
        Files.writeString(disk.resolve(name.group(1)), "damaged");
        assertThat(send("/settings/backup/automatic/check", "name=" + name.group(1)).body()).contains("This copy is damaged. Choose another one.");
    }

    @Test
    void aFolderThatIsNotThereIsRefusedWithWhatWasTypedAndStoresNothing() throws Exception {
        HttpResponse<String> refused = send("/settings/backup/automatic", plan("day", 7, disk.resolve("gone")));
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(section(refused.body())).contains("The folder is not there.").contains("id=\"folder-error\"").contains("value=\"" + disk.resolve("gone") + "\"")
                .contains("value=\"7\"").contains("value=\"day\" checked=\"checked\"").contains("open=\"open\"");
        assertThat(section(send("/settings/backup/automatic", plan("day", 0, null)).body())).contains("id=\"keep-error\"");
        assertThat(section(send("/settings/backup/automatic", plan("hour", 3, null)).body())).contains("id=\"every-error\"");
        assertThat(jdbc.sql("select backup_every || backup_keep from automation_settings").query(String.class).single()).isEqualTo("week4");
    }

    @Test
    void aCopyThatFailedIsSaidOnThePageAndOnTodayUntilOneIsMade() throws Exception {
        Path folder = Files.createDirectory(disk.resolve("copies"));
        post("/settings/backup/automatic", plan("day", 4, folder));
        assertThat(section(get("/settings/backup"))).as("made at once, to show that the folder works").contains("1 copy to go back to");
        Path away = disk.resolve("unplugged");
        Files.move(folder, away);
        assertThat(post("/settings/backup/automatic/now", "")).isEqualTo("/settings/backup?failed=copy");
        String page = get("/settings/backup?failed=copy");
        assertThat(page).contains("The copy could not be made. The reason is below, under Automatic backups.");
        assertThat(section(page)).contains("could not be made.").contains("Is its disk connected?").contains("Last copy: ");
        assertThat(get("/")).contains("id=\"automatic-backup\"").contains("The last automatic backup failed. Your newest copy is from ").contains("href=\"/settings/backup\"");

        Files.move(away, folder);
        post("/settings/backup/automatic/now", "");
        assertThat(get("/")).doesNotContain("id=\"automatic-backup\"");
    }
}
