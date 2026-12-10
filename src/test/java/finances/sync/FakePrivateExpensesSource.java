package finances.sync;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

/**
 * A fake private-expenses source on this machine (issue #117): serves what a test tells it to, valid, invalid, slow or failing, and
 * records what it was asked. Shaped as {@code docs/contracts/private-expenses-source.md} says. Fictional amounts only.
 */
public final class FakePrivateExpensesSource implements AutoCloseable {

    public static final String PATH = "/private-expenses.json";

    /** What a request looked like. */
    public record Request(String method, String path, String query, Map<String, String> headers, String body) {
        public String header(String name) {
            return headers.get(name.toLowerCase(Locale.ROOT));
        }
    }

    private enum Mode {
        ANSWER, HANG, TRICKLE
    }

    private final HttpServer server;
    private final List<Request> requests = Collections.synchronizedList(new ArrayList<>());
    private final CountDownLatch released = new CountDownLatch(1);
    private volatile Mode mode = Mode.ANSWER;
    private volatile int status = 200;
    private volatile String body = validWithoutFrom(Instant.parse("2026-11-26T06:00:00Z"));
    private volatile String location;
    private volatile java.util.function.Function<String, String> dynamic;
    private volatile int padBytes;
    private final java.util.Set<String> aliases = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public FakePrivateExpensesSource() throws IOException {
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        this.server.setExecutor(Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "fake-private-expenses");
            thread.setDaemon(true);
            return thread;
        }));
        this.server.createContext("/", this::handle);
        this.server.start();
    }

    /** One expense of the contract's example shape, with an unknown extra field (it must be ignored). */
    public static String expense(String id, String bookingDate, long amountCents, String counterparty, String description) {
        return """
                {"id": "%s", "booking_date": "%s", "amount_cents": %d, "counterparty": "%s", "description": "%s", "category_hint": "hint-%s",
                 "something_new": true}""".formatted(id, bookingDate, amountCents, counterparty, description, id);
    }

    /** One expense that also names who was paid (or, for a refund, who paid back) by IBAN, as the contract's optional {@code counterparty_iban}. */
    public static String expense(String id, String bookingDate, long amountCents, String counterparty, String counterpartyIban, String description) {
        return """
                {"id": "%s", "booking_date": "%s", "amount_cents": %d, "counterparty": "%s", "counterparty_iban": "%s", "description": "%s"}"""
                .formatted(id, bookingDate, amountCents, counterparty, counterpartyIban, description);
    }

    /** A valid answer as of the given moment, echoing {@code from}, with the given expenses (each from {@link #expense}). */
    public static String valid(Instant asOf, String from, String... expenses) {
        return """
                {"contract_version": 1, "as_of": "%s", "currency": "EUR", "from": "%s", "expenses": [%s]}
                """.formatted(asOf, from, String.join(",", expenses));
    }

    /** A valid answer as of the given moment that leaves out {@code from} (a static file does), with the given expenses. */
    public static String validWithoutFrom(Instant asOf, String... expenses) {
        return """
                {"contract_version": 1, "as_of": "%s", "currency": "EUR", "expenses": [%s]}
                """.formatted(asOf, String.join(",", expenses));
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + PATH;
    }

    /** Another path this server answers on, like {@link #PATH}, and its address: a source whose address changed to another path (issue #681). */
    public String alias(String path) {
        aliases.add(path);
        return url(path);
    }

    /** The address of a path of this server (a redirect target, for instance). */
    public String url(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    public void answer(String json) {
        answer(200, json);
    }

    /** Answers every request with a valid answer as of the moment that echoes the {@code from} it was asked for, listing these expenses. */
    public void answerExpenses(Instant asOf, String... expenses) {
        answer(200, "");
        this.dynamic = from -> valid(asOf, from, expenses);
    }

    public void answer(int status, String json) {
        this.dynamic = null;
        this.mode = Mode.ANSWER;
        this.status = status;
        this.body = json;
        this.location = null;
        this.padBytes = 0;
    }

    /** A 200 answer made larger than the limit (8 MiB) by padding after a valid body. */
    public void answerTooLarge() {
        answer(200, validWithoutFrom(Instant.parse("2026-11-26T06:00:00Z")));
        this.padBytes = 8 * 1024 * 1024 + 1024;
    }

    public void redirectTo(String target) {
        answer(302, "");
        this.location = target;
    }

    /** Never answers (until the test ends). */
    public void hang() {
        this.mode = Mode.HANG;
    }

    /** Sends the headers at once and then the body one byte at a time, slowly. */
    public void trickle() {
        this.mode = Mode.TRICKLE;
    }

    public List<Request> requests() {
        synchronized (requests) {
            return List.copyOf(requests);
        }
    }

    public List<Request> requests(String path) {
        return requests().stream().filter(request -> request.path().equals(path)).toList();
    }

    private void handle(HttpExchange exchange) throws IOException {
        Map<String, String> headers = new HashMap<>();
        exchange.getRequestHeaders().forEach((name, values) -> headers.put(name.toLowerCase(Locale.ROOT), String.join(",", values)));
        String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI().getPath(), exchange.getRequestURI().getRawQuery(),
                headers, requestBody));
        try (exchange) {
            if (!PATH.equals(exchange.getRequestURI().getPath()) && !aliases.contains(exchange.getRequestURI().getPath())) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            switch (mode) {
                case HANG -> {
                    try {
                        released.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                case TRICKLE -> trickle(exchange);
                case ANSWER -> answer(exchange);
            }
        } catch (IOException e) {
            // the client gave up (a timeout): nothing to do
        }
    }

    private void answer(HttpExchange exchange) throws IOException {
        java.util.function.Function<String, String> make = dynamic;
        String text = make == null ? body : make.apply(fromOf(exchange.getRequestURI().getRawQuery()));
        byte[] bytes = (text + " ".repeat(padBytes)).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        if (location != null) {
            exchange.getResponseHeaders().set("Location", location);
        }
        if (status == 302 || bytes.length == 0) {
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String fromOf(String query) {
        if (query != null) {
            for (String part : query.split("&")) {
                if (part.startsWith("from=")) {
                    return part.substring("from=".length());
                }
            }
        }
        return "";
    }

    private void trickle(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, 0);
        OutputStream out = exchange.getResponseBody();
        out.write('{');
        out.flush();
        for (int i = 0; i < 600 && released.getCount() > 0; i++) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            out.write(' ');
            out.flush();
        }
    }

    @Override
    public void close() {
        released.countDown();
        server.stop(0);
    }
}
