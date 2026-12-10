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
 * A fake business-fixed-costs source on this machine (issue #175): serves what a test tells it to, valid, invalid, slow or failing, and
 * records what it was asked. Shaped as {@code docs/contracts/business-fixed-costs-source.md} says. Fictional amounts only.
 */
public final class FakeBusinessFixedCostsSource implements AutoCloseable {

    public static final String PATH = "/business-fixed-costs.json";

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
    private volatile String body = valid(Instant.parse("2026-11-26T06:00:00Z"));
    private volatile String location;
    private volatile int padBytes;
    private final java.util.Set<String> aliases = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public FakeBusinessFixedCostsSource() throws IOException {
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        this.server.setExecutor(Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "fake-business-fixed-costs");
            thread.setDaemon(true);
            return thread;
        }));
        this.server.createContext("/", this::handle);
        this.server.start();
    }

    /** One fixed cost of the contract's example shape, with an unknown extra field (it must be ignored). */
    public static String cost(String id, String name, long amountCents, String rhythm, String nextDue, String counterparty) {
        return """
                {"id": "%s", "name": "%s", "amount_cents": %d, "rhythm": "%s", "next_due": "%s", "counterparty": "%s", "something_new": true}"""
                .formatted(id, name, amountCents, rhythm, nextDue, counterparty);
    }

    /** One fixed cost without a counterparty. */
    public static String cost(String id, String name, long amountCents, String rhythm, String nextDue) {
        return """
                {"id": "%s", "name": "%s", "amount_cents": %d, "rhythm": "%s", "next_due": "%s"}""".formatted(id, name, amountCents, rhythm, nextDue);
    }

    /** A valid answer as of the given moment with the given fixed costs (each from {@link #cost}). */
    public static String valid(Instant asOf, String... costs) {
        return """
                {"contract_version": 1, "as_of": "%s", "currency": "EUR", "fixed_costs": [%s]}
                """.formatted(asOf, String.join(",", costs));
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + PATH;
    }

    /** Another path this server answers on, like {@link #PATH}, and its address: a source whose address changed to another path (issue #626). */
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

    /** Answers every request with a valid answer as of the moment, listing these fixed costs. */
    public void answerCosts(Instant asOf, String... costs) {
        answer(200, valid(asOf, costs));
    }

    public void answer(int status, String json) {
        this.mode = Mode.ANSWER;
        this.status = status;
        this.body = json;
        this.location = null;
        this.padBytes = 0;
    }

    /** A valid 200 answer of exactly this many bytes, padded with white space after the body. */
    public void answerOfSize(int bytes) {
        String valid = valid(Instant.parse("2026-11-26T06:00:00Z"));
        answer(200, valid);
        this.padBytes = bytes - valid.getBytes(StandardCharsets.UTF_8).length;
    }

    /** A 200 answer one byte larger than the limit (256 KiB). */
    public void answerTooLarge() {
        answerOfSize(256 * 1024 + 1);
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
        String text = body;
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
