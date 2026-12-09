package finances.dev;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import finances.sync.FakeEnableBanking;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/**
 * The bank's own page of the demo (issue #619): where the browser goes when "Link a bank" or "Renew" is pressed, and from where it comes back to
 * the application's callback, so the whole link flow can be walked in the browser. It answers on this machine only (127.0.0.1, a port of its own),
 * loads nothing from another host (hard rule 7) and moves no money: it only chooses which fictional accounts are shared, and sends the browser back
 * with the {@code state} of the authorisation the application started and a code that {@link FakeEnableBanking} turns into the matching session.
 *
 * <p>The application follows only an {@code https} address for the bank's page, so this one is https too, with a certificate made for this run
 * (by the JDK's own {@code keytool}) that is thrown away with it: a browser warns about it once, and the warning is the only thing to click through.
 * Test scope: it is not in the jar.
 */
final class DemoBankPage implements AutoCloseable {

    private static final char[] PASSWORD = "demo-bank-page".toCharArray();

    private final FakeEnableBanking bank;
    private final HttpsServer server;
    private final Path folder;
    private final SSLContext trust;

    private DemoBankPage(FakeEnableBanking bank, HttpsServer server, Path folder, SSLContext trust) {
        this.bank = bank;
        this.server = server;
        this.folder = folder;
        this.trust = trust;
    }

    static DemoBankPage start(FakeEnableBanking bank) throws Exception {
        Path folder = Files.createTempDirectory("finances-demo-bank-page");
        try {
            Path store = folder.resolve("bank-page.p12");
            Process keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(), "-genkeypair", "-alias", "bank",
                    "-keyalg", "RSA", "-keysize", "2048", "-validity", "30", "-dname", "CN=127.0.0.1", "-ext", "san=ip:127.0.0.1", "-storetype", "PKCS12",
                    "-keystore", store.toString(), "-storepass", new String(PASSWORD), "-keypass", new String(PASSWORD))
                    .redirectErrorStream(true).start();
            String output = new String(keytool.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!keytool.waitFor(60, TimeUnit.SECONDS) || keytool.exitValue() != 0) {
                throw new IllegalStateException("The certificate of the demo's bank page could not be made: " + output);
            }
            KeyStore keys = KeyStore.getInstance("PKCS12");
            try (InputStream in = Files.newInputStream(store)) {
                keys.load(in, PASSWORD);
            }
            KeyManagerFactory keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keyManagers.init(keys, PASSWORD);
            SSLContext serving = SSLContext.getInstance("TLS");
            serving.init(keyManagers.getKeyManagers(), null, null);
            KeyStore trusted = KeyStore.getInstance(KeyStore.getDefaultType());
            trusted.load(null, null);
            trusted.setCertificateEntry("bank-page", keys.getCertificate("bank"));
            TrustManagerFactory trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trustManagers.init(trusted);
            SSLContext trust = SSLContext.getInstance("TLS");
            trust.init(null, trustManagers.getTrustManagers(), null);

            HttpsServer server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setHttpsConfigurator(new HttpsConfigurator(serving));
            DemoBankPage page = new DemoBankPage(bank, server, folder, trust);
            server.createContext("/ais/start", page::choose);
            server.createContext("/ais/approve", page::approve);
            server.createContext("/ais/deny", page::deny);
            server.start();
            return page;
        } catch (Exception e) {
            delete(folder);
            throw e;
        }
    }

    /** The address the fake bank gives as the bank's page. */
    String url() {
        return "https://127.0.0.1:" + server.getAddress().getPort() + "/ais/start";
    }

    /** A context that trusts only this page's own certificate, for a test that plays the browser. */
    SSLContext trust() {
        return trust;
    }

    // ----- the pages

    private void choose(HttpExchange exchange) throws IOException {
        String html = "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                + "<title>Example Bank (fictional)</title><style>:root{color-scheme:light dark}body{font:1rem/1.5 system-ui,sans-serif;max-width:32rem;margin:2rem auto;"
                + "padding:0 1rem}button,a.button{font:inherit;display:inline-block;box-sizing:border-box;padding:.6rem 1rem;margin:.25rem .5rem .25rem 0;min-height:2.75rem}label{display:block;padding:.6rem 0;min-height:2.75rem;box-sizing:border-box}input[type=radio]{width:1.25rem;height:1.25rem;margin-right:.5rem;vertical-align:middle}p{margin:.5rem 0}</style></head><body><main>"
                + "<h1>Example Bank</h1><p>This is a fictional bank page of the demo. Nothing here is real, and nothing leaves this machine.</p>"
                + "<p>Finances Dashboard asks to read balances and transactions. It cannot start a payment.</p>"
                + "<form method=\"get\" action=\"/ais/approve\"><fieldset><legend>Which accounts do you share?</legend>"
                + "<p><label><input type=\"radio\" name=\"profile\" value=\"personal\" checked> Personal accounts (everyday and savings)</label></p>"
                + "<p><label><input type=\"radio\" name=\"profile\" value=\"business\"> Business account</label></p></fieldset>"
                + "<p><button type=\"submit\">Approve</button> <a class=\"button\" href=\"/ais/deny\">Deny</a></p></form></main></body></html>";
        respond(exchange, 200, "text/html; charset=utf-8", html, null);
    }

    private void approve(HttpExchange exchange) throws IOException {
        String profile = parameters(exchange).getOrDefault("profile", "personal");
        String code = "business".equals(profile) ? DemoBank.CODE_BUSINESS : DemoBank.CODE_PERSONAL;
        sendBack(exchange, "code=" + URLEncoder.encode(code, StandardCharsets.UTF_8));
    }

    private void deny(HttpExchange exchange) throws IOException {
        sendBack(exchange, "error=access_denied");
    }

    /** The browser goes back to where the application said it wants to be sent, with the state of the authorisation it started last. */
    private void sendBack(HttpExchange exchange, String result) throws IOException {
        String redirect;
        String state;
        try {
            redirect = bank.lastRedirectUrl();
            state = bank.lastState();
        } catch (RuntimeException e) {
            respond(exchange, 409, "text/plain; charset=utf-8", "No authorisation was started: press Link a bank or Renew in the application first.\n", null);
            return;
        }
        String back = redirect + (redirect.contains("?") ? "&" : "?") + "state=" + URLEncoder.encode(state, StandardCharsets.UTF_8) + "&" + result;
        respond(exchange, 302, "text/plain; charset=utf-8", "Going back to the application.\n", back);
    }

    private static Map<String, String> parameters(HttpExchange exchange) {
        Map<String, String> parameters = new HashMap<>();
        String raw = exchange.getRequestURI().getRawQuery();
        if (raw != null) {
            for (String pair : raw.split("&")) {
                String[] kv = pair.split("=", 2);
                parameters.put(URLDecoder.decode(kv[0], StandardCharsets.UTF_8), kv.length > 1 ? URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "");
            }
        }
        return parameters;
    }

    private static void respond(HttpExchange exchange, int status, String type, String body, String location) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", type);
        exchange.getResponseHeaders().add("Cache-Control", "no-store");
        if (location != null) {
            exchange.getResponseHeaders().add("Location", location);
        }
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @Override
    public void close() {
        server.stop(0);
        delete(folder);
    }

    private static void delete(Path folder) {
        try (Stream<Path> paths = Files.walk(folder)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        } catch (IOException ignored) {
            // a temporary folder of this run only; the system clears it in the end
        }
    }
}
