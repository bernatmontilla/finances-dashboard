package finances.backup;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * The application's data source: every connection it hands out holds the {@link DatabaseGate} until it is closed.
 *
 * <p>A closed connection is kept open for the next caller, a few at most: a page reads the database hundreds of times, and opening the file
 * anew for each read (SQLite then reads the whole schema again) was most of the time a page took. A kept connection holds no permit; a
 * restore closes them all once it has the gate to itself, so none ever points at the file that was replaced
 * ({@code docs/decisions/reuse-database-connections.md}).
 */
public final class GatedDataSource extends DelegatingDataSource implements AutoCloseable {

    /** How many connections stay open while nobody uses them: one owner, so a page and a background job or two. Each may cache about 2 MB. */
    static final int KEPT_OPEN = 4;

    private final DatabaseGate gate;
    /** The connections nobody uses, the one used last first (its cache is the warmest). Guarded by itself, as is {@link #closed}. */
    private final Deque<Connection> idle = new ArrayDeque<>();
    private boolean closed;

    public GatedDataSource(DataSource target, DatabaseGate gate) {
        super(target);
        this.gate = gate;
        gate.beforeExclusive(this::closeIdle);
    }

    public DatabaseGate gate() {
        return gate;
    }

    @Override
    public Connection getConnection() throws SQLException {
        gate.enter();
        try {
            Connection kept;
            synchronized (idle) {
                kept = idle.pollFirst();
            }
            return guarded(kept != null ? kept : super.getConnection(), true);
        } catch (SQLException | RuntimeException e) {
            gate.leave();
            throw e;
        }
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        gate.enter();
        try {
            return guarded(super.getConnection(username, password), false);
        } catch (SQLException | RuntimeException e) {
            gate.leave();
            throw e;
        }
    }

    /** Closes the connections nobody uses; one that is in use is closed when its holder is done, and none is kept from now on. */
    @Override
    public void close() throws SQLException {
        synchronized (idle) {
            closed = true;
        }
        closeIdle();
    }

    private void closeIdle() throws SQLException {
        List<Connection> unused;
        synchronized (idle) {
            unused = new ArrayList<>(idle);
            idle.clear();
        }
        SQLException failure = null;
        for (Connection connection : unused) {
            try {
                connection.close();
            } catch (SQLException e) {
                failure = e;
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    /** Takes a connection back: as good as new and kept, or closed. */
    private void release(Connection connection, List<Statement> statements, boolean keep) throws SQLException {
        boolean kept = false;
        try {
            if (keep) {
                for (Statement statement : statements) {
                    statement.close(); // one left open would go on reading, and hold the write-ahead log back
                }
                if (!connection.getAutoCommit()) {
                    connection.rollback(); // what the holder did not commit is not committed for them
                    connection.setAutoCommit(true);
                }
                synchronized (idle) {
                    if (!closed && idle.size() < KEPT_OPEN && !connection.isClosed()) {
                        idle.addFirst(connection);
                        kept = true;
                    }
                }
            }
        } finally {
            if (!kept) {
                connection.close();
            }
        }
    }

    private Connection guarded(Connection connection, boolean keep) {
        AtomicBoolean open = new AtomicBoolean(true);
        List<Statement> statements = new ArrayList<>(1);
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getName().equals("close") && method.getParameterCount() == 0) {
                if (open.getAndSet(false)) {
                    try {
                        release(connection, statements, keep);
                    } finally {
                        gate.leave(); // last: a restore that has the gate finds every connection kept or closed
                    }
                }
                return null;
            }
            if (!open.get()) {
                // The connection may be someone else's by now.
                if (method.getName().equals("isClosed")) {
                    return true;
                }
                if (method.getDeclaringClass() != Object.class) {
                    throw new SQLException("The connection is closed.");
                }
            }
            try {
                Object result = method.invoke(connection, args);
                if (result instanceof Statement statement) {
                    statements.removeIf(GatedDataSource::isClosed);
                    statements.add(statement);
                }
                return result;
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        };
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, handler);
    }

    private static boolean isClosed(Statement statement) {
        try {
            return statement.isClosed();
        } catch (SQLException e) {
            return false;
        }
    }
}
