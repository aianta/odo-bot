package ca.ualberta.odobot.trajectory;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What every trajectory database does the same way over JDBC: inserting a staged trajectory and reading trajectories
 * back. {@link TrajectoryDatabase} (SQLite) and {@link PostgresTrajectoryRepository} supply the schema, how a row's id
 * comes back, and the writer rules.
 */
public abstract class AbstractTrajectoryRepository implements TrajectoryRepository {

    private static final Logger log = LoggerFactory.getLogger(AbstractTrajectoryRepository.class);

    protected final Connection connection;
    protected final boolean readOnly;

    /**
     * The columns rows are inserted with, by table, see {@link #insertColumns}.
     */
    private final Map<String, List<String>> insertColumns = new HashMap<>();

    protected AbstractTrajectoryRepository(Connection connection, boolean readOnly) {
        this.connection = connection;
        this.readOnly = readOnly;
    }

    /**
     * @return the columns rows of the table are inserted with: every column but its generated ones and its integer
     * row id, which the database assigns.
     */
    protected abstract List<String> readInsertColumns(String table) throws SQLException;

    /**
     * Run an INSERT of one row of the table, already bound.
     *
     * @return the new row's integer id, or -1 if the table has none.
     */
    protected abstract long executeInsert(String table, String sql, Binder binder) throws SQLException;

    /**
     * Bind one parameter of a row being inserted into a column of the table.
     */
    protected void bindColumn(PreparedStatement statement, int index, String table, String column, Object value) throws SQLException {
        bind(statement, index, value);
    }

    /**
     * Binds the parameters of a prepared statement.
     */
    @FunctionalInterface
    protected interface Binder {
        void bind(PreparedStatement statement) throws SQLException;
    }

    public Connection connection() {
        return connection;
    }

    @Override
    public boolean isClosed() throws SQLException {
        return connection.isClosed();
    }

    @Override
    public void commit() throws SQLException {
        connection.commit();
    }

    @Override
    public void rollback() throws SQLException {
        connection.rollback();
    }

    @Override
    public void close() throws SQLException {
        connection.close();
    }

    private List<String> insertColumns(String table) throws SQLException {
        List<String> columns = insertColumns.get(table);
        if (columns == null) {
            columns = readInsertColumns(table);
            insertColumns.put(table, columns);
        }
        return columns;
    }

    // ---------------------------------------------------------------- writing

    @Override
    public void insert(StagedTrajectory staged) throws SQLException {
        if (readOnly) {
            throw new IllegalStateException(describe() + " is open read-only");
        }
        JsonObject t = staged.trajectory();
        try (PreparedStatement delete = connection.prepareStatement("DELETE FROM trajectories WHERE experiment_id = ? AND eval_id = ?")) {
            delete.setString(1, staged.experimentId());
            delete.setString(2, staged.evalId());
            delete.executeUpdate();
        }

        insertRow("trajectories", t);

        Map<String, Long> domIds = new HashMap<>();
        try (PreparedStatement insertDom = connection.prepareStatement(
                "INSERT INTO dom_snapshots(sha256, html, bytes) VALUES (?, ?, ?) ON CONFLICT (sha256) DO NOTHING");
             PreparedStatement selectDom = connection.prepareStatement("SELECT id FROM dom_snapshots WHERE sha256 = ?")) {
            for (Map.Entry<String, Object> dom : staged.doms()) {
                String html = (String) dom.getValue();
                insertDom.setString(1, dom.getKey());
                insertDom.setString(2, html);
                insertDom.setLong(3, html.getBytes(StandardCharsets.UTF_8).length);
                insertDom.executeUpdate();
                selectDom.setString(1, dom.getKey());
                try (ResultSet row = selectDom.executeQuery()) {
                    row.next();
                    domIds.put(dom.getKey(), row.getLong(1));
                }
            }
        }

        Map<String, Long> entityIds = new HashMap<>();
        for (Object o : staged.entities()) {
            JsonObject entity = ((JsonObject) o).copy();
            entity.put("trajectory_id", t.getString("id"));
            String sha = entity.getString("dom_sha256");
            entity.put("dom_snapshot_id", sha == null ? null : domIds.get(sha));
            entityIds.put(entity.getString("timeline") + ":" + entity.getInteger("position"),
                    insertRow("timeline_entities", entity));
        }

        Map<Integer, Long> stepIds = new HashMap<>();
        for (Object o : staged.steps()) {
            JsonObject step = ((JsonObject) o).copy();
            step.put("trajectory_id", t.getString("id"));
            step.put("input_observation", entityIds.get(step.getString("input_observation_key")));
            step.put("result_observation", entityIds.get(step.getString("result_observation_key")));
            stepIds.put(step.getInteger("step_number"), insertRow("agent_steps", step));
        }

        for (Object o : staged.links()) {
            JsonObject link = ((JsonObject) o).copy();
            Long stepId = stepIds.get(link.getInteger("step_number"));
            Long entityId = entityIds.get(link.getString("entity_key"));
            if (stepId == null || entityId == null) {
                log.warn("Dropping a link to step {} or entity {} that the trajectory of {} lacks.",
                        link.getInteger("step_number"), link.getString("entity_key"), staged.evalId());
                continue;
            }
            link.put("step_id", stepId).put("entity_id", entityId);
            insertRow("step_entity_links", link);
        }
    }

    /**
     * Insert a row from a JSON object. JSON objects and arrays are stored as JSON text.
     *
     * @return the new row's id, or -1 if the table has no integer id.
     */
    private long insertRow(String table, JsonObject row) throws SQLException {
        List<String> columns = insertColumns(table);
        String sql = "INSERT INTO %s(%s) VALUES (%s)".formatted(table, String.join(", ", columns),
                String.join(", ", columns.stream().map(c -> "?").toList()));
        return executeInsert(table, sql, statement -> {
            for (int i = 0; i < columns.size(); i++) {
                bindColumn(statement, i + 1, table, columns.get(i), row.getValue(columns.get(i)));
            }
        });
    }

    /**
     * Bind a value as SQLite stores it: JSON as text, booleans as 0/1, integers as longs.
     */
    protected static void bind(PreparedStatement statement, int index, Object value) throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.NULL);
        } else if (value instanceof JsonObject || value instanceof JsonArray) {
            statement.setString(index, value.toString());
        } else if (value instanceof Boolean flag) {
            statement.setInt(index, flag ? 1 : 0);
        } else if (value instanceof Integer || value instanceof Long) {
            statement.setLong(index, ((Number) value).longValue());
        } else if (value instanceof Number number) {
            statement.setDouble(index, number.doubleValue());
        } else {
            statement.setString(index, value.toString());
        }
    }

    // ---------------------------------------------------------------- reading

    @Override
    public List<JsonObject> experiments() throws SQLException {
        return query("""
                SELECT experiment_id, COUNT(*) AS trajectories, MIN(collected_at) AS first_collected_at
                FROM trajectories GROUP BY experiment_id ORDER BY first_collected_at DESC""");
    }

    @Override
    public List<JsonObject> trajectories(String experimentId) throws SQLException {
        return query("""
                SELECT t.id, t.eval_id, t.experiment_id, t.webarena_task_id, t.task_description, t.execution_mode, t.agent,
                       t.model, t.eval_result, t.score, t.end_reason, t.collected_at,
                       (SELECT COUNT(*) FROM timeline_entities e WHERE e.trajectory_id = t.id AND e.timeline = 'charted') AS charted_entities
                FROM trajectories t WHERE t.experiment_id = ? ORDER BY t.webarena_task_id, t.eval_id""", experimentId);
    }

    /**
     * Read a trajectory back as it was staged: its {@code trajectories} row, the rows of one of its timelines with
     * {@code dom_sha256} in place of {@code dom_snapshot_id}, and those rows' page snapshots. Database ids
     * ({@code id}, {@code trajectory_id}, {@code dom_snapshot_id}) and generated columns are left out of the entity
     * rows; JSON columns are kept as the text they were stored as.
     *
     * @param timeline {@code charted} or {@code uncharted}.
     * @return the trajectory, or null if the database has no trajectory of that id.
     */
    @Override
    public StagedTrajectory readTrajectory(String trajectoryId, String timeline) throws SQLException {
        List<JsonObject> rows = query("SELECT * FROM trajectories WHERE id = ?", trajectoryId);
        if (rows.isEmpty()) {
            return null;
        }
        JsonObject trajectory = rows.get(0);
        trajectory.remove("success"); //Generated.

        JsonArray entities = new JsonArray();
        JsonObject doms = new JsonObject();
        for (JsonObject entity : query("""
                SELECT e.*, d.sha256 AS dom_sha256, d.html AS dom_html FROM timeline_entities e
                LEFT JOIN dom_snapshots d ON d.id = e.dom_snapshot_id
                WHERE e.trajectory_id = ? AND e.timeline = ? ORDER BY e.position""", trajectoryId, timeline)) {
            entity.remove("id");
            entity.remove("trajectory_id");
            entity.remove("dom_snapshot_id");
            Object html = entity.remove("dom_html");
            if (entity.getString("dom_sha256") != null && html != null) {
                doms.put(entity.getString("dom_sha256"), html);
            }
            entities.add(entity);
        }

        List<String> files = new ArrayList<>();
        for (Object o : entities) {
            JsonObject entity = (JsonObject) o;
            for (String column : List.of("screenshot_path", "crop_path")) {
                String path = entity.getString(column);
                if (path != null) {
                    files.add(path);
                }
            }
        }
        String evalId = trajectory.getString("eval_id");
        return new StagedTrajectory(trajectory.getString("experiment_id"), evalId, TrajectoryWriter.fileStem(evalId),
                trajectory, entities, doms, new JsonArray(), new JsonArray(), files);
    }

    protected List<JsonObject> query(String sql, Object... parameters) throws SQLException {
        List<JsonObject> rows = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                bind(statement, i + 1, parameters[i]);
            }
            try (ResultSet result = statement.executeQuery()) {
                ResultSetMetaData meta = result.getMetaData();
                while (result.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int c = 1; c <= meta.getColumnCount(); c++) {
                        Object value = result.getObject(c);
                        if (value instanceof byte[] bytes) {
                            value = new String(bytes, StandardCharsets.UTF_8);
                        }
                        row.put(meta.getColumnLabel(c), value);
                    }
                    rows.add(new JsonObject(row));
                }
            }
        }
        return rows;
    }
}
