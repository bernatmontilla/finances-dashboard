package finances.dev;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import finances.testing.StaleSign;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The fixed scenarios and the kept folder of the demo (issue #189). The scenarios run the starting program in a process of its own, as
 * {@code demo.sh} does, and read the overview; the script itself runs against a stand-in for {@code ./mvnw}, so no build is started.
 */
class DemoScenarioTest {

    private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    private static final Path SCRIPT = Path.of("scripts", "dev", "demo.sh").toAbsolutePath();

    @Test
    void aScenarioIsOneOfFourNamesAndAnotherNameIsRefused() {
        assertThat(DemoScenario.values()).extracting(DemoScenario::label).containsExactly("full", "empty", "negative", "stale");
        assertThat(DemoScenario.parse("stale")).isEqualTo(DemoScenario.STALE);
        assertThatThrownBy(() -> DemoScenario.parse("bankrupt")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("full, empty, negative or stale");
    }

    @Test
    void anUnknownScenarioIsRefusedBeforeAnythingIsStartedOrWritten() throws Exception {
        Path folder = Files.createTempDirectory("finances-test-scenario-refused");
        try {
            Process process = start(folder, "bankrupt");
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(process.waitFor()).isEqualTo(DemoApplication.REFUSED);
            assertThat(output).contains("Unknown scenario");
            try (Stream<Path> entries = Files.list(folder)) {
                assertThat(entries.toList()).isEmpty();
            }
        } finally {
            delete(folder);
        }
    }

    @Test
    void anEmptyInstallationHasNoAccountsAndNoData() throws Exception {
        String overview = overviewOf("empty");
        assertThat(overview).doesNotContain("Everyday (Example Bank)").doesNotContain("Corner Grocery");
        assertThat(PageStructure.problems("/ of the empty scenario", overview)).isEmpty();
    }

    /** Issue #619: even on a fresh installation "Link a bank" leads to the bank's page on this machine, never to another host. */
    @Test
    void aFreshInstallationCanStartTheLinkFlowAndTheBankPageIsOnThisMachine() throws Exception {
        String location = inDemo("empty", address -> {
            HttpResponse<String> start = CLIENT.send(HttpRequest.newBuilder(URI.create(address + "/settings/bank/link"))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString("country=NL&bank=Example+Bank")).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(start.statusCode()).isIn(302, 303);
            return start.headers().firstValue("Location").orElseThrow();
        });
        assertThat(location).startsWith("https://127.0.0.1:").endsWith("/ais/start").doesNotContain("example.com");
    }

    @Test
    void theNegativeScenarioShowsPrivateFreeToSpendBelowZero() throws Exception {
        String overview = overviewOf("negative");
        assertThat(overview).contains("Below zero");
        assertThat(PageStructure.problems("/ of the negative scenario", overview)).isEmpty();
    }

    @Test
    void theStaleScenarioMarksEverySourceAsOutOfDate() throws Exception {
        String overview = overviewOf("stale");
        // Issue #846: a stale figure on Today carries the sign only; each cause is said once, in the banner under the number.
        assertThat(overview).contains("may be out of date").contains(StaleSign.SIGN).containsOnlyOnce("id=\"attention\"").containsOnlyOnce("has expired.");
        assertThat(overview.substring(0, overview.indexOf("id=\"out-of-date\""))).contains(StaleSign.SIGN).doesNotContain("headline-stale").doesNotContain("expired");
        assertThat(PageStructure.problems("/ of the stale scenario", overview)).isEmpty();
        String business = overviewOf("stale", "/?scope=business");
        assertThat(business).contains(StaleSign.SIGN).containsOnlyOnce("id=\"stale-after-tax\"");
        assertThat(business.substring(0, business.indexOf("id=\"out-of-date\""))).doesNotContain("headline-stale");
        assertThat(overviewOf("full")).doesNotContain("headline-stale").doesNotContain("Below zero");
    }

    // ----- demo.sh against a stand-in for ./mvnw

    @Test
    void keepLeavesTheNewFolderAndPrintsItsPathAndTheScenarioReachesTheProgram() throws Exception {
        Script run = runScript("--keep", "negative", "8099");
        try {
            assertThat(run.exit()).isZero();
            assertThat(run.folder()).exists().isDirectory();
            assertThat(run.folder().getFileName().toString()).startsWith("finances-demo.");
            assertThat(run.output()).contains("kept on exit").contains("ARGS:").contains(run.folder() + " 8099 negative");
            assertThat(run.folder().getParent()).isEqualTo(run.tmp());
        } finally {
            delete(run.root());
        }
    }

    @Test
    void withoutKeepTheFolderIsDeletedOnExitAndTheScenarioDefaultsToFull() throws Exception {
        Script run = runScript("8098");
        try {
            assertThat(run.exit()).isZero();
            assertThat(run.folder()).doesNotExist();
            assertThat(run.output()).contains("deleted on exit").contains(run.folder() + " 8098 full");
        } finally {
            delete(run.root());
        }
    }

    @Test
    void theArgumentsMayComeInAnyOrderAndAnythingElseIsRefusedBeforeAFolderIsMade() throws Exception {
        Script order = runScript("stale", "--keep");
        try {
            assertThat(order.exit()).isZero();
            assertThat(order.output()).contains(order.folder() + " 8090 stale");
        } finally {
            delete(order.root());
        }
        for (List<String> bad : List.of(List.of("full", "empty"), List.of("--keep", "--keep"), List.of("8090", "8091"), List.of("bankrupt"),
                List.of("--folder=/tmp/x"), List.of("0"), List.of("70000"), List.of(""))) {
            Script run = runScript(bad.toArray(String[]::new));
            try {
                assertThat(run.exit()).as(bad.toString()).isEqualTo(2);
                assertThat(run.output()).as(bad.toString()).contains("Usage:").doesNotContain("ARGS:");
                try (Stream<Path> entries = Files.list(run.tmp())) {
                    assertThat(entries.toList()).as(bad.toString()).isEmpty();
                }
            } finally {
                delete(run.root());
            }
        }
    }

    // ----- helpers

    private record Script(Path root, Path tmp, int exit, String output, Path folder) {
    }

    /** Copies demo.sh next to a stand-in {@code mvnw} that only prints what it was given, and runs it with a temporary folder of its own. */
    private static Script runScript(String... args) throws Exception {
        Path root = Files.createTempDirectory("finances-test-demo-script");
        Path scripts = Files.createDirectories(root.resolve("scripts").resolve("dev"));
        Files.copy(SCRIPT, scripts.resolve("demo.sh"));
        Path mvnw = root.resolve("mvnw");
        Files.writeString(mvnw, "#!/usr/bin/env bash\necho \"ARGS: $*\"\n");
        Files.setPosixFilePermissions(mvnw, PosixFilePermissions.fromString("rwxr-xr-x"));
        Path tmp = Files.createDirectories(root.resolve("tmp")).toRealPath();
        List<String> command = new java.util.ArrayList<>(List.of("bash", scripts.resolve("demo.sh").toString()));
        command.addAll(List.of(args));
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        builder.environment().put("TMPDIR", tmp.toString());
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = process.waitFor();
        Matcher folder = Pattern.compile("folder \\([^)]*\\): (\\S+)").matcher(output);
        return new Script(root, tmp, exit, output, folder.find() ? Path.of(folder.group(1)) : null);
    }

    private static Process start(Path folder, String scenario) throws IOException {
        int freePort;
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
            freePort = socket.getLocalPort();
        }
        ProcessBuilder builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                System.getProperty("java.class.path"), DemoApplication.class.getName(), folder.toString(), String.valueOf(freePort), scenario);
        builder.redirectErrorStream(true);
        return builder.start();
    }

    /** Starts the demo in this scenario, waits until it says it is ready, and returns the overview page. */
    private static String overviewOf(String scenario) throws Exception {
        return overviewOf(scenario, "/");
    }

    private static String overviewOf(String scenario, String path) throws Exception {
        return inDemo(scenario, address -> {
            HttpResponse<String> response = CLIENT.send(HttpRequest.newBuilder(URI.create(address + path)).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).doesNotContain("Something went wrong");
            return response.body();
        });
    }

    private interface Visit<T> {
        T at(String address) throws Exception;
    }

    private static <T> T inDemo(String scenario, Visit<T> visit) throws Exception {
        Path folder = Files.createTempDirectory("finances-test-scenario-" + scenario);
        try {
            Process process = start(folder, scenario);
            try {
                BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
                // The reading goes on after the ready line (the application keeps logging, and a full pipe would block it), on a thread that
                // ends with the process; the wait for the ready line is bounded.
                java.util.concurrent.CompletableFuture<Matcher> readyLine = new java.util.concurrent.CompletableFuture<>();
                StringBuffer seen = new StringBuffer();
                Thread drain = new Thread(() -> {
                    try {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            seen.append(line).append('\n');
                            Matcher found = Pattern.compile("Demo ready: (http://127\\.0\\.0\\.1:\\d+) .*scenario " + scenario + "\\)").matcher(line);
                            if (found.find()) {
                                readyLine.complete(found);
                            }
                        }
                    } catch (IOException ignored) {
                        // the process was stopped
                    }
                    readyLine.completeExceptionally(new IllegalStateException("The demo ended before it was ready:\n" + seen));
                });
                drain.setDaemon(true);
                drain.start();
                Matcher ready = readyLine.get(180, java.util.concurrent.TimeUnit.SECONDS);
                return visit.at(ready.group(1));
            } finally {
                process.destroy();
                process.waitFor();
            }
        } finally {
            delete(folder);
        }
    }

    private static void delete(Path folder) throws IOException {
        if (folder == null || !Files.exists(folder)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(folder)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }
}
