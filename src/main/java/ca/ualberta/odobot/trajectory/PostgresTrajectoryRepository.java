package ca.ualberta.odobot.trajectory;

import ca.ualberta.odobot.storage.StorageConfig;
import io.vertx.core.json.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * The live trajectory store in Postgres, when {@code storage.backend} is postgres: the same schema as
 * {@code db/trajectories.db} ({@link TrajectorySchema#postgresStatements()}), shared by any number of OdoBots.
 *
 * <p>Unlike the SQLite file it takes any number of writers: each commit is its own transaction, replacing the
 * trajectory of the same experiment and evalId. Writers record heartbeats ({@code writer:<id>} in
 * {@code dataset_meta}) only so the status can show them.</p>
 *
 * <p>Snapshots are SQLite files of the trajectory schema, so whatever reads them (the Trajectory Debugger, the analysis
 * scripts) is the same for both backends.</p>
 */
public final class PostgresTrajectoryRepository extends AbstractTrajectoryRepository {

    private static final Logger log = LoggerFactory.getLogger(PostgresTrajectoryRepository.class);

    /**
     * The advisory lock the schema is created under, so OdoBots starting together don't race on the catalog.
     */
    private static final long SCHEMA_LOCK = 0x0D0B07_7A11L;

    /**
     * The tables whose integer id the database assigns.
     */
    private static final Set<String> IDENTITY_TABLES = Set.of("dom_snapshots", "timeline_entities", "agent_steps");

    private final StorageConfig config;

    /**
     * The data type of each column, by table, for binding.
     */
    private final Map<String, Map<String, String>> columnTypes = new HashMap<>();

    private PostgresTrajectoryRepository(StorageConfig config, Connection connection, boolean readOnly) {
        super(connection, readOnly);
        this.config = config;
    }

    /**
     * Open the store for writing, creating its schema if it is new.
     *
     * @throws SQLException if the database can't be reached, or holds a schema of another version.
     */
    public static PostgresTrajectoryRepository open(StorageConfig config) throws SQLException {
        Connection connection = connect(config);
        try {
            connection.setAutoCommit(false);
            PostgresTrajectoryRepository repository = new PostgresTrajectoryRepository(config, connection, false);
            repository.createSchema();
            return repository;
        } catch (SQLException | RuntimeException e) {
            connection.close();
            throw e;
        }
    }

    /**
     * Open the store to read only, e.g. to snapshot it while OdoBots write. Nothing is created.
     */
    public static PostgresTrajectoryRepository openReadOnly(StorageConfig config) throws SQLException {
        Connection connection = connect(config);
        connection.setAutoCommit(false);
        connection.setReadOnly(true);
        return new PostgresTrajectoryRepository(config, connection, true);
    }

    /**
     * {@code stringtype=unspecified} lets the server type a string parameter by its column, as SQLite's type affinity
     * does, e.g. a numeric string bound to a BIGINT column.
     */
    private static Connection connect(StorageConfig config) throws SQLException {
        Properties properties = config.connectionProperties();
        properties.setProperty("stringtype", "unspecified");
        properties.setProperty("ApplicationName", "odobot-trajectories");
        return DriverManager.getConnection(config.jdbcUrl(), properties);
    }

    @Override
    public String describe() {
        return config.describe();
    }

    // ---------------------------------------------------------------- schema

    private void createSchema() throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("SELECT pg_advisory_xact_lock(" + SCHEMA_LOCK + ")");
            for (String ddl : TrajectorySchema.postgresStatements()) {
                statement.execute(ddl);
            }
            String found = schemaVersion();
            if (found == null) {
                statement.execute("INSERT INTO dataset_meta(key, value) VALUES ('schema_version', '" + TrajectoryStore.SCHEMA_VERSION + "')");
                statement.execute("INSERT INTO dataset_meta(key, value) VALUES ('created_at', '" + Instant.now() + "') ON CONFLICT (key) DO NOTHING");
            } else if (!String.valueOf(TrajectoryStore.SCHEMA_VERSION).equals(found)) {
                connection.rollback();
                throw new SQLException("%s has trajectory schema version %s, this OdoBot writes version %d"
                        .formatted(describe(), found, TrajectoryStore.SCHEMA_VERSION));
            }
        }
        connection.commit();
    }

    private String schemaVersion() throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet version = statement.executeQuery("SELECT value FROM dataset_meta WHERE key = 'schema_version'")) {
            return version.next() ? version.getString(1) : null;
        }
    }

    private void putMeta(String key, String value) throws SQLException {
        try (PreparedStatement upsert = connection.prepareStatement(
                "INSERT INTO dataset_meta(key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value")) {
            upsert.setString(1, key);
            upsert.setString(2, value);
            upsert.executeUpdate();
        }
    }

    private Map<String, String> columnTypes(String table) throws SQLException {
        Map<String, String> types = columnTypes.get(table);
        if (types == null) {
            types = new HashMap<>();
            try (PreparedStatement info = connection.prepareStatement(
                    "SELECT column_name, data_type FROM information_schema.columns WHERE table_schema = current_schema() AND table_name = ?")) {
                info.setString(1, table);
                try (ResultSet rows = info.executeQuery()) {
                    while (rows.next()) {
                        types.put(rows.getString(1), rows.getString(2));
                    }
                }
            }
            columnTypes.put(table, types);
        }
        return types;
    }

    @Override
    public List<String> columns(String table) throws SQLException {
        List<String> columns = new ArrayList<>();
        try (PreparedStatement info = connection.prepareStatement("""
                SELECT column_name FROM information_schema.columns
                WHERE table_schema = current_schema() AND table_name = ? ORDER BY ordinal_position""")) {
            info.setString(1, table);
            try (ResultSet rows = info.executeQuery()) {
                while (rows.next()) {
                    columns.add(rows.getString(1));
                }
            }
        }
        return columns;
    }

    /**
     * Every column but identity and generated ones.
     */
    @Override
    protected List<String> readInsertColumns(String table) throws SQLException {
        List<String> columns = new ArrayList<>();
        try (PreparedStatement info = connection.prepareStatement("""
                SELECT column_name FROM information_schema.columns
                WHERE table_schema = current_schema() AND table_name = ? AND is_identity = 'NO' AND is_generated = 'NEVER'
                ORDER BY ordinal_position""")) {
            info.setString(1, table);
            try (ResultSet rows = info.executeQuery()) {
                while (rows.next()) {
                    columns.add(rows.getString(1));
                }
            }
        }
        return columns;
    }

    @Override
    protected long executeInsert(String table, String sql, Binder binder) throws SQLException {
        if (!IDENTITY_TABLES.contains(table)) {
            try (PreparedStatement insert = connection.prepareStatement(sql)) {
                binder.bind(insert);
                insert.executeUpdate();
            }
            return -1;
        }
        try (PreparedStatement insert = connection.prepareStatement(sql + " RETURNING id")) {
            binder.bind(insert);
            try (ResultSet key = insert.executeQuery()) {
                return key.next() ? key.getLong(1) : -1;
            }
        }
    }

    /**
     * Binds as SQLite would store the value in that column: anything bound to a text column is text (a number, or a
     * boolean as 1/0), the rest as {@link #bind}.
     */
    @Override
    protected void bindColumn(PreparedStatement statement, int index, String table, String column, Object value) throws SQLException {
        String type = columnTypes(table).get(column);
        if (value != null && "text".equals(type) && !(value instanceof String)) {
            statement.setString(index, value instanceof Boolean flag ? (flag ? "1" : "0") : value.toString());
            return;
        }
        bind(statement, index, value);
    }

    // ---------------------------------------------------------------- writers

    /**
     * Never refuses: Postgres takes any number of writers. Drops the heartbeats of writers gone silent.
     */
    @Override
    public void claimWriter(String writerId) throws SQLException {
        List<String> stale = new ArrayList<>();
        try (PreparedStatement select = connection.prepareStatement("SELECT key, value FROM dataset_meta WHERE key LIKE 'writer:%'");
             ResultSet rows = select.executeQuery()) {
            while (rows.next()) {
                try {
                    long at = new JsonObject(rows.getString(2)).getLong("heartbeatAt", 0L);
                    if (System.currentTimeMillis() - at >= TrajectoryStore.HEARTBEAT_STALE_MS) {
                        stale.add(rows.getString(1));
                    }
                } catch (RuntimeException e) {
                    stale.add(rows.getString(1));
                }
            }
        }
        try (PreparedStatement delete = connection.prepareStatement("DELETE FROM dataset_meta WHERE key = ?")) {
            for (String key : stale) {
                delete.setString(1, key);
                delete.executeUpdate();
            }
        }
        heartbeat(writerId);
    }

    @Override
    public void heartbeat(String writerId) throws SQLException {
        putMeta("writer:" + writerId, new JsonObject().put("id", writerId).put("heartbeatAt", System.currentTimeMillis()).encode());
        connection.commit();
    }

    @Override
    public void releaseWriter(String writerId) {
        try {
            if (connection.isClosed()) {
                return;
            }
            try (PreparedStatement delete = connection.prepareStatement("DELETE FROM dataset_meta WHERE key = ?")) {
                delete.setString(1, "writer:" + writerId);
                delete.executeUpdate();
            }
            connection.commit();
        } catch (SQLException e) {
            log.warn("Could not release the trajectory store: {}", e.getMessage());
        }
    }

    /**
     * @return when each writer last beat, by id.
     */
    public List<JsonObject> writers() throws SQLException {
        List<JsonObject> writers = new ArrayList<>();
        for (JsonObject row : query("SELECT value FROM dataset_meta WHERE key LIKE 'writer:%' ORDER BY key")) {
            writers.add(new JsonObject(row.getString("value")));
        }
        return writers;
    }

    // ---------------------------------------------------------------- maintenance

    /**
     * Copy the store into a new SQLite file, reading through its own REPEATABLE READ transaction so the copy is
     * consistent while other OdoBots commit.
     */
    @Override
    public void snapshotTo(Path target, String experimentId) throws SQLException {
        try (Connection reader = connect(config)) {
            reader.setAutoCommit(false);
            reader.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            reader.setReadOnly(true);
            try {
                TrajectoryCopier.copy(reader, target, experimentId);
            } finally {
                reader.rollback();
            }
        }
    }

    @Override
    public int vacuum() throws SQLException {
        try (Statement statement = connection.createStatement()) {
            int dropped = statement.executeUpdate("DELETE FROM dom_snapshots WHERE id NOT IN "
                    + "(SELECT dom_snapshot_id FROM timeline_entities WHERE dom_snapshot_id IS NOT NULL)");
            connection.commit();
            connection.setAutoCommit(true);
            try {
                statement.execute("VACUUM ANALYZE dom_snapshots");
                statement.execute("VACUUM ANALYZE timeline_entities");
            } finally {
                connection.setAutoCommit(false);
            }
            return dropped;
        }
    }
}
