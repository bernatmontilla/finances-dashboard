package finances;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class LogCaptureTest {

    private static final org.slf4j.Logger LIBRARY = LoggerFactory.getLogger("org.springframework.jdbc.core.JdbcTemplate");
    private static final org.slf4j.Logger APPLICATION = LoggerFactory.getLogger("finances.example");
    private static final Logger ROOT = (Logger) LoggerFactory.getLogger("ROOT");

    /** Built in two parts so that this file does not contain it itself. */
    private static final String NEEDLE = "ROOT_" + "LOGGER_NAME";

    private static void onAnotherThread(Runnable run) throws InterruptedException {
        Thread thread = new Thread(run, "other-test-thread");
        thread.start();
        thread.join();
    }

    private static List<String> messages(LogCapture log) {
        return log.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    void aLibraryLineFromAnotherThreadIsNotCaptured() throws InterruptedException {
        LogCapture log = LogCapture.open();
        try (log) {
            onAnotherThread(() -> LIBRARY.debug("Executing SQL update with 777"));
        }
        assertThat(messages(log)).isEmpty();
    }

    @Test
    void anApplicationLineFromAnotherThreadIsCaptured() throws InterruptedException {
        LogCapture log = LogCapture.open();
        try (log) {
            onAnotherThread(() -> APPLICATION.debug("from a request thread"));
        }
        assertThat(messages(log)).containsExactly("from a request thread");
    }

    @Test
    void aDebugLineOfALibraryOnTheOwnThreadIsNotCaptured() {
        LogCapture log = LogCapture.open();
        try (log) {
            LIBRARY.debug("Executing prepared SQL statement 987");
        }
        assertThat(messages(log)).isEmpty();
    }

    @Test
    void anInfoLineOfALibraryOnTheOwnThreadIsCaptured() {
        LogCapture log = LogCapture.open();
        try (log) {
            LIBRARY.info("rolled back");
            LIBRARY.warn("warned");
        }
        assertThat(messages(log)).containsExactly("rolled back", "warned");
    }

    @Test
    void aDebugLineOfTheApplicationOnTheOwnThreadIsCaptured() {
        LogCapture log = LogCapture.open();
        try (log) {
            APPLICATION.debug("own debug line");
        }
        assertThat(messages(log)).containsExactly("own debug line");
    }

    private static void onThreadNamed(String name, Runnable run) throws InterruptedException {
        Thread thread = new Thread(run, name);
        thread.start();
        thread.join();
    }

    @Test
    void aLibraryLineOfARequestThreadOfTheTestsOwnServerIsCapturedAtInfoAndAbove() throws InterruptedException {
        LogCapture log = LogCapture.open("http-nio-127.0.0.1-auto-7-exec-");
        try (log) {
            onThreadNamed("http-nio-127.0.0.1-auto-7-exec-3", () -> {
                LIBRARY.warn("Resolved [a mismatch]");
                LIBRARY.debug("Rendering view 987");
            });
        }
        assertThat(messages(log)).containsExactly("Resolved [a mismatch]");
    }

    @Test
    void aLibraryLineOfARequestThreadOfAnotherServerIsNotCaptured() throws InterruptedException {
        LogCapture log = LogCapture.open("http-nio-127.0.0.1-auto-7-exec-");
        try (log) {
            onThreadNamed("http-nio-127.0.0.1-auto-70-exec-1", () -> LIBRARY.warn("of another context"));
            onThreadNamed("http-nio-127.0.0.1-auto-8-exec-1", () -> LIBRARY.warn("of another context too"));
            onThreadNamed("other-test-thread", () -> LIBRARY.warn("of a test thread"));
        }
        assertThat(messages(log)).isEmpty();
    }

    @Test
    void withoutAServerNoRequestThreadMatches() throws InterruptedException {
        LogCapture log = LogCapture.open((String) null);
        try (log) {
            onThreadNamed("http-nio-127.0.0.1-auto-7-exec-3", () -> LIBRARY.warn("no server given"));
        }
        assertThat(messages(log)).isEmpty();
        assertThat(LogCapture.requestThreadPrefix(new org.springframework.context.support.GenericApplicationContext())).isNull();
    }

    @Test
    void theRequestThreadPrefixIsThePoolsThreadNameWithoutItsNumber() {
        assertThat(LogCapture.requestThreadPrefix("http-nio-127.0.0.1-auto-1-exec-12")).isEqualTo("http-nio-127.0.0.1-auto-1-exec-");
        assertThat(LogCapture.requestThreadPrefix("http-nio-auto-3-exec-")).isEqualTo("http-nio-auto-3-exec-");
    }

    @Test
    void aLoggerThatOnlyStartsWithTheApplicationNameIsNotTheApplication() {
        assertThat(LogCapture.isApplicationLogger("finances")).isTrue();
        assertThat(LogCapture.isApplicationLogger("finances.sync.BankSyncService")).isTrue();
        assertThat(LogCapture.isApplicationLogger("financesx.Other")).isFalse();
        assertThat(LogCapture.isApplicationLogger("org.finances.Other")).isFalse();
        assertThat(LogCapture.isApplicationLogger(null)).isFalse();
    }

    @Test
    void nothingBeforeOpeningOrAfterClosingIsCaptured() {
        LIBRARY.info("before");
        LogCapture log = LogCapture.open();
        try (log) {
            LIBRARY.info("during");
        }
        LIBRARY.info("after");
        APPLICATION.debug("after too");
        assertThat(messages(log)).containsExactly("during");
    }

    @Test
    void closingPutsTheRootLevelBackAndDetachesTheAppender() {
        Level before = ROOT.getLevel();
        ROOT.setLevel(Level.WARN);
        try {
            LogCapture log = LogCapture.open();
            assertThat(ROOT.getLevel()).isEqualTo(Level.DEBUG);
            assertThat(ROOT.isAttached(log)).isTrue();
            log.close();
            assertThat(ROOT.getLevel()).isEqualTo(Level.WARN);
            assertThat(ROOT.isAttached(log)).isFalse();
            log.close();
            assertThat(ROOT.getLevel()).as("a second close changes nothing").isEqualTo(Level.WARN);
        } finally {
            ROOT.setLevel(before);
        }
    }

    @Test
    void closingAlsoRestoresWhenTheBodyThrows() {
        Level before = ROOT.getLevel();
        ROOT.setLevel(Level.INFO);
        try {
            LogCapture log = LogCapture.open();
            assertThatThrownBy(() -> {
                try (log) {
                    throw new IllegalStateException("boom");
                }
            }).isInstanceOf(IllegalStateException.class);
            assertThat(ROOT.getLevel()).isEqualTo(Level.INFO);
            assertThat(ROOT.isAttached(log)).isFalse();
        } finally {
            ROOT.setLevel(before);
        }
    }

    /** Guard: a test that attaches its own appender to the root logger sees every thread's log again. */
    @Test
    void noTestOtherThanLogCaptureUsesTheRootLogger() throws IOException {
        Path tests = Path.of("src/test/java");
        List<String> offenders;
        try (Stream<Path> files = Files.walk(tests)) {
            offenders = files.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.getFileName().toString().equals("LogCapture.java"))
                    .filter(p -> read(p).contains(NEEDLE))
                    .map(p -> p.toString().replace('\\', '/'))
                    .sorted().toList();
        }
        assertThat(offenders).as("use finances.LogCapture instead of the root logger of every thread").isEmpty();
    }

    private static String read(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
