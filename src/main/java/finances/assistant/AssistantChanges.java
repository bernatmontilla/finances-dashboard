package finances.assistant;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What the assistant changed, newest first, with what is needed to put it back: the table {@code assistant_change}, written only here. */
@Component
public class AssistantChanges {

    /** One change: {@code detail} is what was set and what was there before; {@code undoneAt} is null while it stands. */
    public record Change(long id, Instant at, String tool, JsonNode detail, Instant undoneAt) {

        public boolean undone() {
            return undoneAt != null;
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SELECT = "select id, changed_at, tool, detail, undone_at from assistant_change";

    private final JdbcClient jdbc;
    private final Clock clock;

    public AssistantChanges(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    long note(String tool, Map<String, Object> detail) {
        return jdbc.sql("insert into assistant_change (changed_at, tool, detail) values (?, ?, ?) returning id")
                .params(Instant.now(clock).toString(), tool, JSON.writeValueAsString(detail)).query(Long.class).single();
    }

    void undone(long id) {
        jdbc.sql("update assistant_change set undone_at = ? where id = ? and undone_at is null").params(Instant.now(clock).toString(), id).update();
    }

    Optional<Change> find(long id) {
        return jdbc.sql(SELECT + " where id = ?").param(id).query(AssistantChanges::change).optional();
    }

    public List<Change> newest(int limit) {
        return jdbc.sql(SELECT + " order by id desc limit ?").param(limit).query(AssistantChanges::change).list();
    }

    private static Change change(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        String undone = rs.getString("undone_at");
        return new Change(rs.getLong("id"), Instant.parse(rs.getString("changed_at")), rs.getString("tool"), JSON.readTree(rs.getString("detail")),
                undone == null ? null : Instant.parse(undone));
    }
}
