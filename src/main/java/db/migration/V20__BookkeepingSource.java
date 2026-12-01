package db.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * Lets {@code account.source} and {@code transactions.source} hold {@code 'bookkeeping'} (issue #117, the private-expenses source).
 *
 * <p>SQLite cannot alter a CHECK constraint, and rebuilding {@code account} and {@code transactions} would copy every row of the owner's
 * data across more than ten tables that refer to them. So this uses SQLite's documented procedure for such a change that needs no copy
 * (the "other schema changes" part of the ALTER TABLE documentation): it replaces the text of the two CHECK constraints in the stored
 * schema, inside Flyway's transaction, and raises the schema version so every connection reads the schema again. No row is read,
 * written or moved. It refuses to go on (and the transaction is rolled back) unless exactly the two tables changed and the database is
 * still sound afterwards. A Java migration because SQL cannot read the schema version and write it back plus one.
 */
public class V20__BookkeepingSource extends BaseJavaMigration {

    private static final String OLD_CHECK = "check (source in ('manual', 'csv', 'bank'))";
    private static final String NEW_CHECK = "check (source in ('manual', 'csv', 'bank', 'bookkeeping'))";

    @Override
    public void migrate(Context context) throws Exception {
        Connection connection = context.getConnection();
        try (Statement statement = connection.createStatement()) {
            long version = number(statement, "pragma schema_version");
            statement.execute("pragma writable_schema = on");
            int changed;
            try (PreparedStatement update = connection.prepareStatement(
                    "update sqlite_schema set sql = replace(sql, ?, ?) where type = 'table' and name in ('account', 'transactions')")) {
                update.setString(1, OLD_CHECK);
                update.setString(2, NEW_CHECK);
                changed = update.executeUpdate();
            }
            long carrying = 0;
            try (PreparedStatement check = connection.prepareStatement(
                    "select count(*) from sqlite_schema where type = 'table' and name in ('account', 'transactions') "
                            + "and instr(sql, ?) > 0 and instr(sql, ?) = 0")) {
                check.setString(1, NEW_CHECK);
                check.setString(2, OLD_CHECK);
                try (ResultSet rs = check.executeQuery()) {
                    carrying = rs.next() ? rs.getLong(1) : 0;
                }
            }
            if (changed != 2 || carrying != 2) {
                throw new SQLException("The source check of the account and transactions tables was not in the expected form.");
            }
            statement.execute("pragma schema_version = " + (version + 1));
            statement.execute("pragma writable_schema = off");
            try (ResultSet rs = statement.executeQuery("pragma integrity_check")) {
                boolean sound = rs.next() && "ok".equals(rs.getString(1)) && !rs.next();
                if (!sound) {
                    throw new SQLException("The database failed its integrity check after the migration.");
                }
            }
        }
    }

    private static long number(Statement statement, String sql) throws SQLException {
        try (ResultSet rs = statement.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : 0;
        }
    }
}
