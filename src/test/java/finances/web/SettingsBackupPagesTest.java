package finances.web;

import static org.assertj.core.api.Assertions.assertThat;

import finances.accounts.AccountService;
import finances.accounts.DeliveredTransaction;
import finances.accounts.Source;
import finances.accounts.TransactionService;
import finances.data.NewestMigration;
import finances.accounts.TransactionStatus;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The Backup section of the settings page through the real application on a temporary data
 * folder: download, add something, upload, confirm, undo. Fictional data only.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SettingsBackupPagesTest {

    private static final Path DATA = createTempDataFolder();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void dataFolder(DynamicPropertyRegistry registry) {
        registry.add("finances.data-dir", DATA::toString);
    }

    private static Path createTempDataFolder() {
        try {
            return Files.createTempDirectory("finances-test-backup");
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

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(uri(path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, Map<String, String> form, String... headers) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> upload(Path file) throws Exception {
        String boundary = "----finances" + HexFormat.of().formatHex(new SecureRandom().generateSeed(8));
        String head = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + file.getFileName()
                + "\"\r\nContent-Type: application/zip\r\n\r\n";
        String tail = "\r\n--" + boundary + "--\r\n";
        HttpRequest request = HttpRequest.newBuilder(uri("/settings/backup/check"))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.concat(HttpRequest.BodyPublishers.ofString(head), HttpRequest.BodyPublishers.ofFile(file),
                        HttpRequest.BodyPublishers.ofString(tail)))
                .build();
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private Path download(String name) throws Exception {
        Path file = DATA.resolveSibling(DATA.getFileName() + "-" + name);
        HttpResponse<Path> response = CLIENT.send(
                HttpRequest.newBuilder(uri("/settings/backup/download")).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofFile(file));
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).hasValue("application/zip");
        assertThat(response.headers().firstValue("Content-Disposition").orElseThrow()).startsWith("attachment; filename=\"finances-backup-").endsWith(".zip\"");
        assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
        return file;
    }

    private static String location(HttpResponse<?> response) {
        URI target = URI.create(response.headers().firstValue("Location").orElseThrow());
        return target.getRawPath() + (target.getRawQuery() == null ? "" : "?" + target.getRawQuery());
    }

    @Test
    void theOwnerDownloadsABackupRestoresItAfterAChangeAndUndoesTheRestore() throws Exception {
        accounts.addManual("Everyday", finances.accounts.Scope.PRIVATE, finances.accounts.Kind.CURRENT, "NL51XMPL0000000001");
        String page = get("/settings/backup").body();
        assertThat(page).contains("Backup").contains("Secrets are not in the backup").contains("bank links must be renewed").contains("Download backup");
        assertThat(page).doesNotContain("Undo the last restore");

        // A bigger database than the 1 MB default of a multipart upload: real files grow with the data.
        SecureRandom random = new SecureRandom();
        List<DeliveredTransaction> batch = new ArrayList<>();
        for (int i = 0; i < 3000; i++) {
            byte[] noise = new byte[400];
            random.nextBytes(noise);
            batch.add(new DeliveredTransaction(LocalDate.of(2026, 6, 1), null, -100 - i, "EUR", "Corner Grocery", "NL10SHOP0000000101",
                    "Groceries " + i, TransactionStatus.BOOKED, "REF-" + i, HexFormat.of().formatHex(noise)));
        }
        long everyday = accounts.list(false).get(0).account().id();
        transactions.deliver(everyday, Source.CSV, batch);

        Path backup = download("first.zip");
        assertThat(Files.size(backup)).as("larger than the old upload limit").isGreaterThan(1024 * 1024);

        accounts.addManual("Added after the backup", finances.accounts.Scope.PRIVATE, finances.accounts.Kind.SAVINGS, "");
        assertThat(get("/accounts").body()).contains("Added after the backup");

        // Upload: the file is checked first and nothing changes until the word is typed.
        HttpResponse<String> uploaded = upload(backup);
        assertThat(uploaded.statusCode()).isEqualTo(302);
        String confirmPath = location(uploaded);
        assertThat(confirmPath).contains("/settings/backup/restore/");
        assertThat(get("/accounts").body()).contains("Added after the backup");

        String confirm = get(confirmPath).body();
        assertThat(confirm).contains("Restore from a backup").contains("Backup format 1, database version " + NewestMigration.version())
                .contains("The backup holds: accounts 1, balances 0, transactions 3,000")
                .contains("The application now holds: accounts 2, balances 0, transactions 3,000").contains("Type RESTORE to confirm");
        assertThat(confirm).doesNotContain("Corner Grocery").doesNotContain("NL51XMPL");

        HttpResponse<String> wrong = post(confirmPath, Map.of("confirm", "yes please"));
        assertThat(wrong.statusCode()).isEqualTo(400);
        assertThat(wrong.body()).contains("The word was not typed correctly").contains("href=\"#confirm\"").contains("id=\"confirm-error\"");
        assertThat(get("/accounts").body()).contains("Added after the backup");

        HttpResponse<String> restored = post(confirmPath, Map.of("confirm", "restore"));
        assertThat(restored.statusCode()).isEqualTo(302);
        assertThat(location(restored)).endsWith("/settings/backup?done=restored");
        assertThat(get("/accounts").body()).contains("Everyday").doesNotContain("Added after the backup");
        assertThat(get("/transactions").statusCode()).isEqualTo(200);
        String after = get("/settings/backup?done=restored").body();
        assertThat(after).contains("The backup was restored").contains("Undo the last restore");
        assertThat(get(confirmPath).statusCode()).as("the upload is used up").isEqualTo(400);

        HttpResponse<String> notUndone = post("/settings/backup/undo", Map.of("confirm", "restore"));
        assertThat(notUndone.statusCode()).isEqualTo(400);
        assertThat(notUndone.body()).contains("href=\"#undo-confirm\"").contains("id=\"undo-confirm-error\"");
        assertThat(get("/accounts").body()).doesNotContain("Added after the backup");
        assertThat(post("/settings/backup/undo", Map.of("confirm", "UNDO")).statusCode()).isEqualTo(302);
        assertThat(get("/accounts").body()).contains("Added after the backup");

        try (Stream<Path> scratch = Files.list(DATA.resolve("tmp"))) {
            assertThat(scratch.toList()).as("nothing is left in the scratch folder").isEmpty();
        }
    }

    @Test
    void aFileThatIsNotABackupIsRefusedOnThePageAndChangesNothing() throws Exception {
        Path text = Files.writeString(DATA.resolveSibling(DATA.getFileName() + "-notes.txt"), "not a backup");
        HttpResponse<String> response = upload(text);
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("not a backup made by this application").contains("Nothing was changed").contains("href=\"#file\"")
                .contains("id=\"file-error\"");
        assertThat(get("/settings/backup").statusCode()).isEqualTo(200);
    }

    @Test
    void aBackupIsOnlyMadeOnARequestFromThePageItself() throws Exception {
        HttpResponse<String> crossSite = post("/settings/backup/download", Map.of(), "Sec-Fetch-Site", "cross-site");
        assertThat(crossSite.statusCode()).isEqualTo(403);
        assertThat(get("/settings/backup/download").statusCode()).as("a download is a POST, never a link").isEqualTo(405);
    }

    @Test
    void theSettingsPageOffersTheCsvExportAsAPostInTheBackupSection() throws Exception {
        String page = get("/settings/backup").body();

        assertThat(page).contains("Export to CSV").contains("Download the CSV files").contains("action=\"/settings/export\"")
                .contains("cannot be restored");
        assertThat(page.indexOf("Export to CSV")).isGreaterThan(page.indexOf("Download a backup")).isLessThan(page.indexOf("Restore from a backup"));
    }

    @Test
    void theCsvExportIsAZipWithTheNineFilesAndLeavesNothingInTheScratchFolder() throws Exception {
        // No data is added here: the tests of this class share one data folder and the restore test counts its accounts.
        Path file = DATA.resolveSibling(DATA.getFileName() + "-export.zip");
        Path scratch = DATA.resolve("tmp");
        List<String> before = Files.exists(scratch) ? listNames(scratch) : List.of();

        HttpResponse<Path> response = CLIENT.send(
                HttpRequest.newBuilder(uri("/settings/export")).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofFile(file));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).hasValue("application/zip");
        assertThat(response.headers().firstValue("Content-Disposition").orElseThrow()).startsWith("attachment; filename=\"finances-export-")
                .endsWith(".zip\"");
        assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
        List<String> names = new ArrayList<>();
        try (java.util.zip.ZipInputStream in = new java.util.zip.ZipInputStream(Files.newInputStream(file))) {
            for (java.util.zip.ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                names.add(entry.getName());
                if (entry.getName().equals("accounts.csv")) {
                    assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).startsWith("\uFEFFid,name,scope,kind,source,iban,currency,archived,archived_on\r\n");
                }
            }
        }
        assertThat(names).containsExactly("transactions.csv", "accounts.csv", "balances.csv", "categories.csv", "rules.csv",
                "reservations.csv", "fixed_costs.csv", "after_tax_values.csv", "after_tax_reserved.csv", "fixed_cost_paid.csv",
                "fixed_cost_unpaid.csv", "fixed_cost_skipped.csv", "fixed_cost_matches.csv", "fixed_cost_prices_kept.csv",
                "fixed_cost_proposals.csv", "fixed_cost_proposal_charges.csv", "fixed_cost_rejections.csv", "income_sources.csv",
                "income_expected.csv", "income_choices.csv", "budgets.csv", "transfer_choices.csv", "transfer_rejections.csv", "splits.csv",
                "split_parts.csv", "category_choices.csv", "review_skips.csv", "investment_flows.csv", "savings_goals.csv", "debts.csv", "debt_terms.csv", "appearance.csv", "inbox_start.csv",
                "notification_settings.csv", "notification_switches.csv", "advances.csv", "advance_settlements.csv",
                "fixed_cost_proposal_exclusions.csv", "debt_lenders.csv", "debt_links.csv", "debt_link_rejections.csv", "split_no_category_parts.csv", "debt_fixed_costs.csv", "own_ibans.csv", "no_category_marks.csv", "income_pauses.csv",
                "income_proposals.csv", "income_proposal_charges.csv", "income_rejections.csv", "business_fixed_costs.csv", "investment_flow_rejections.csv", "automation_settings.csv");
        assertThat(Files.exists(scratch) ? listNames(scratch) : List.<String>of()).as("no new file in the scratch folder").isEqualTo(before);
    }

    private static List<String> listNames(Path folder) throws IOException {
        try (Stream<Path> paths = Files.list(folder)) {
            return paths.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void theCsvExportIsOnlyMadeOnARequestFromThePageItself() throws Exception {
        HttpResponse<String> crossSite = post("/settings/export", Map.of(), "Sec-Fetch-Site", "cross-site");

        assertThat(crossSite.statusCode()).isEqualTo(403);
        assertThat(get("/settings/export").statusCode()).as("an export is a POST, never a link").isEqualTo(405);
    }
}
