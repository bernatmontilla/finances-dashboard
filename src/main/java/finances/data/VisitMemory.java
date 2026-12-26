package finances.data;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Remembers what was read from the database while one page is made, so a question that several parts of the page ask is answered once
 * ({@code docs/decisions/visit-memory.md}). It is no cache: it begins empty with every visit and is gone when the page is there, so a sync, a
 * restore or what the owner entered shows on the next page as before.
 *
 * <p>Only on for a visit that reads ({@code VisitMemoryFilter}), and only for the thread that makes the page: a background job, a form that is
 * sent and a test that calls a service itself read everything anew. The first statement on that thread that is not a plain read switches it
 * off for the rest of the visit, whatever code runs it: the data source reports every statement ({@code GatedDataSource}). What another thread
 * writes meanwhile (a sync) may be missing from the page, as it could be before, and is on the next one.
 */
public final class VisitMemory {

    /** Any word that can write inside a statement that begins with "with"; one too many only means reading again. */
    private static final Pattern WRITES = Pattern.compile("\\b(insert|update|delete|replace)\\b", Pattern.CASE_INSENSITIVE);

    private static final ThreadLocal<Map<List<Object>, Object>> ANSWERS = new ThreadLocal<>();

    private VisitMemory() {
    }

    /**
     * The answer to a question: read now, or remembered from earlier in the same visit.
     *
     * @param read     reads it from the database only; what it gives must not be changed by anyone, so hand a copy to a caller who may
     * @param question who asks (the service itself), what, and <em>every</em> value the answer depends on, each with an {@code equals} of its own
     */
    @SuppressWarnings("unchecked")
    public static <T> T once(Supplier<T> read, Object... question) {
        Map<List<Object>, Object> answers = ANSWERS.get();
        if (answers == null) {
            return read.get();
        }
        List<Object> key = Arrays.asList(question);
        Object known = answers.get(key);
        if (known != null) {
            return (T) known;
        }
        T answer = read.get();
        // Not when something was written meanwhile: then the memory is off, and "answers" belongs to nobody.
        if (answer != null && ANSWERS.get() == answers) {
            answers.put(key, answer);
        }
        return answer;
    }

    /** A visit begins on this thread; {@link #end} must follow, whatever happens. */
    public static void begin() {
        ANSWERS.set(new HashMap<>());
    }

    /** Whether an answer is remembered now, for a reader that would otherwise not hold everything it reads. */
    public static boolean isOn() {
        return ANSWERS.get() != null;
    }

    public static void end() {
        ANSWERS.remove();
    }

    /** A statement is about to run on this thread; {@code sql} is null when it is not known. Anything but a read ends the memory of this visit. */
    public static void statement(String sql) {
        if (ANSWERS.get() != null && !reads(sql)) {
            ANSWERS.remove();
        }
    }

    private static boolean reads(String sql) {
        if (sql == null) {
            return false;
        }
        String text = sql.stripLeading();
        return text.regionMatches(true, 0, "select", 0, 6) || text.regionMatches(true, 0, "with", 0, 4) && !WRITES.matcher(text).find();
    }
}
