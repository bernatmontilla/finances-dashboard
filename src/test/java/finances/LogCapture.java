package finances;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;

/**
 * Captures what the code under test logs, for the tests that check that no amount, IBAN or name reaches the
 * log (hard rule 11). The root logger is set to DEBUG while it is open, so the captured {@link #list} keeps an
 * event only when it was logged
 * <ul>
 * <li>on the thread that opened the capture, from any logger, but a library logger (anything outside
 * {@code finances.*}) only at INFO and above, or</li>
 * <li>by the application's own loggers, {@code finances} and {@code finances.*}, on any thread (request, fetch
 * and sync threads), at every level.</li>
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
    private final Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    private final Level levelBefore = root.getLevel();
    private boolean closed;

    private LogCapture() {
        setName("LogCapture");
    }

    /** Starts capturing on the current thread; close it to restore the root logger. */
    public static LogCapture open() {
        LogCapture capture = new LogCapture();
        capture.start();
        capture.root.addAppender(capture);
        capture.root.setLevel(Level.DEBUG);
        return capture;
    }

    /** Called on the logging thread itself, so the thread can be compared by identity. */
    @Override
    protected void append(ILoggingEvent event) {
        if (isApplicationLogger(event.getLoggerName())
                || (Thread.currentThread() == owner && event.getLevel().isGreaterOrEqual(Level.INFO))) {
            super.append(event);
        }
    }

    static boolean isApplicationLogger(String name) {
        return name != null && (name.equals("finances") || name.startsWith("finances."));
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
