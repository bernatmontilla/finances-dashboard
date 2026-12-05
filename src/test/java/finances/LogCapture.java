package finances;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.apache.catalina.connector.Connector;
import org.apache.coyote.AbstractProtocol;
import org.apache.tomcat.util.threads.ThreadPoolExecutor;
import org.slf4j.LoggerFactory;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.WebServer;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ApplicationContext;

/**
 * Captures what the code under test logs, for the tests that check that no amount, IBAN or name reaches the
 * log (hard rule 11). The root logger is set to DEBUG while it is open, so the captured {@link #list} keeps an
 * event only when it was logged
 * <ul>
 * <li>on the thread that opened the capture, from any logger, but a library logger (anything outside
 * {@code finances.*}) only at INFO and above, or</li>
 * <li>by the application's own loggers, {@code finances} and {@code finances.*}, on any thread (request, fetch
 * and sync threads), at every level, or</li>
 * <li>when opened with {@link #open(ApplicationContext)}: from a library logger at INFO and above on a request
 * thread of that test's own web server (Tomcat's {@code http-nio-auto-N-exec-M} threads), so the log lines of
 * Spring MVC and Tomcat that a page request writes are checked too (#326). The request threads of another
 * context in the same JVM are not.</li>
 * </ul>
 * Library DEBUG and TRACE lines are left out: Spring Boot logs at INFO in production, so they never exist there,
 * and they carry random hashes and temp-folder digits that a short forbidden token matches by chance (#449).
 * Everything else is not the code's own log: the same JVM also runs threads left over from earlier test classes
 * (cached Spring contexts, fake servers) that log at DEBUG while a test runs. A test never attaches its own
 * appender to the root logger ({@code LogCaptureTest} guards that).
 *
 * <pre>{@code
 * LogCapture log = LogCapture.open();
 * try (log) {
 *     // run the code
 * }
 * assertThat(log.list)...
 * }</pre>
 */
public final class LogCapture extends ListAppender<ILoggingEvent> implements AutoCloseable {

    private final Thread owner = Thread.currentThread();
    /** The start of the names of the request threads of the test's own web server, or null when there is none. */
    private final String requestThreadPrefix;
    private final Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    private final Level levelBefore = root.getLevel();
    private boolean closed;

    private LogCapture(String requestThreadPrefix) {
        setName("LogCapture");
        this.requestThreadPrefix = requestThreadPrefix;
    }

    /** Starts capturing on the current thread; close it to restore the root logger. */
    public static LogCapture open() {
        return open((String) null);
    }

    /**
     * Like {@link #open()}, and also keeps library lines (INFO and above) of the request threads of this context's own web
     * server. A context without a Tomcat web server behaves like {@link #open()}.
     */
    public static LogCapture open(ApplicationContext context) {
        return open(requestThreadPrefix(context));
    }

    /** As {@link #open(ApplicationContext)}, with the thread-name prefix given (see {@link #requestThreadPrefix}). */
    static LogCapture open(String requestThreadPrefix) {
        LogCapture capture = new LogCapture(requestThreadPrefix);
        capture.start();
        capture.root.addAppender(capture);
        capture.root.setLevel(Level.DEBUG);
        return capture;
    }

    /** Called on the logging thread itself, so the thread can be compared by identity. */
    @Override
    protected void append(ILoggingEvent event) {
        if (isApplicationLogger(event.getLoggerName())
                || (event.getLevel().isGreaterOrEqual(Level.INFO)
                        && (Thread.currentThread() == owner || isRequestThread(event.getThreadName())))) {
            super.append(event);
        }
    }

    private boolean isRequestThread(String threadName) {
        return requestThreadPrefix != null && threadName != null && threadName.startsWith(requestThreadPrefix);
    }

    /**
     * The start of the names of the request threads of the context's own Tomcat, for example {@code http-nio-127.0.0.1-auto-3-exec-}.
     * Tomcat numbers the connectors of a JVM, so every cached context has its own. The prefix is read from the pool's thread factory
     * (one thread is made and never started), not rebuilt from the connector's name, which Tomcat spells in another way once the port
     * is bound. Null when the context has no Tomcat web server, so a thread of another context never matches.
     */
    static String requestThreadPrefix(ApplicationContext context) {
        if (context instanceof WebServerApplicationContext web
                && web.getWebServer() instanceof TomcatWebServer tomcat) {
            Connector connector = tomcat.getTomcat().getConnector();
            if (connector.getProtocolHandler() instanceof AbstractProtocol<?> protocol
                    && protocol.getExecutor() instanceof ThreadPoolExecutor pool) {
                return requestThreadPrefix(pool.getThreadFactory().newThread(() -> { }).getName());
            }
        }
        return null;
    }

    static boolean isApplicationLogger(String name) {
        return name != null && (name.equals("finances") || name.startsWith("finances."));
    }

    /** A thread name of the pool without its number: {@code http-nio-auto-1-exec-3} becomes {@code http-nio-auto-1-exec-}. */
    static String requestThreadPrefix(String threadName) {
        return threadName.replaceFirst("\\d+$", "");
    }

    /** Detaches the appender and puts the root logger's level back. Safe to call twice. */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        root.detachAppender(this);
        root.setLevel(levelBefore);
        stop();
    }
}
