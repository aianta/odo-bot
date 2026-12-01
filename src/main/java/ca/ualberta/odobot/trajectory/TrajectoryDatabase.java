package ca.ualberta.odobot.trajectory;

import io.vertx.core.json.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.sqlite.SQLiteConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * One connection to a SQLite file of the trajectory schema: the live store's {@code db/trajectories.db} when
 * {@code storage.backend} is sqlite, and every snapshot, Trajectory Debugger export and import whatever the backend.
 * Its schema, and inserting and reading trajectories, so every file of this schema is written by the same code.
 *
 * <p>Allows one writer at a time: {@link #claimWriter} refuses while another OdoBot's heartbeat is fresh.</p>
 *
 * <p>Not thread safe: use one from one thread at a time. A writable database is left in a transaction; the caller
 * commits or rolls back.</p>
 */
public final class TrajectoryDatabase extends AbstractTrajectoryRepository {

    private static final Logger log = LoggerFactory.getLogger(TrajectoryDatabase.class);

    private final Path file;

    private TrajectoryDatabase(Path file, boolean readOnly, Connection connection) {
        super(connection, readOnly);
        this.file = file;
    }

    /**
     * Open the database for writing, creating its schema if it is new and migrating it if it is of an older version.
     *
     * @throws SQLException if it is of a version this OdoBot can't migrate.
     */
    public static TrajectoryDatabase open(Path file) throws SQLException {
        Connection connection = DriverManager.getConnection("jdbc:sqlite:" + file);
        try {
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA journal_mode = DELETE");
                statement.execute("PRAGMA foreign_keys = ON");
                statement.execute("PRAGMA busy_timeout = 30000");
                statement.execute("PRAGMA synchronous = FULL");
            }
            connection.setAutoCommit(false);
            TrajectoryDatabase database = new TrajectoryDatabase(file, false, connection);
            database.createSchema();
            return database;
        } catch (SQLException | RuntimeException e) {
            connection.close();
            throw e;
        }
    }

    /**
     * Open the database read-only, of any schema version, without creating or migrating anything.
     */
    public static TrajectoryDatabase openReadOnly(Path file) throws SQLException {
        SQLiteConfig config = new SQLiteConfig();
        config.setReadOnly(true);
        config.setBusyTimeout(30000);
        Connection connection = DriverManager.getConnection("jdbc:sqlite:" + file, config.toProperties());
        return new TrajectoryDatabase(file, true, connection);
    }

    public Path file() {
        return file;
    }

    @Override
    public String describe() {
        return file.toString();
    }

    // ---------------------------------------------------------------- schema

    private void createSchema() throws SQLException {
        try (Statement statement = connection.createStatement()) {
            for (String ddl : TrajectorySchema.STATEMENTS) {
                statement.execute(ddl);
            }
            String found = schemaVersion();
            if (found == null) {
                statement.execute("INSERT INTO dataset_meta(key, value) VALUES ('schema_version', '" + TrajectoryStore.SCHEMA_VERSION + "')");
                statement.execute("INSERT INTO dataset_meta(key, value) VALUES ('created_at', '" + Instant.now() + "') ON CONFLICT (key) DO NOTHING");
            } else if (found.equals("2") && TrajectoryStore.SCHEMA_VERSION == 3) {
                migrateFrom2();
            } else if (!String.valueOf(TrajectoryStore.SCHEMA_VERSION).equals(found)) {
                connection.rollback();
                throw new SQLException("%s has schema version %s, this OdoBot writes version %d: migrate it or move it aside"
                        .formatted(file, found, TrajectoryStore.SCHEMA_VERSION));
            }
        }
        connection.commit();
    }

    /**
     * Version 3 adds {@code notes} to {@code trajectories} and {@code timeline_entities}, for the Trajectory Debugger.
     * Rows already there keep NULL. Runs in the schema's transaction.
     */
    private void migrateFrom2() throws SQLException {
        try (Statement statement = connection.createStatement()) {
            for (String table : List.of("trajectories", "timeline_entities")) {
                if (!tableColumns(table).contains("notes")) {
                    statement.execute("ALTER TABLE " + table + " ADD COLUMN notes TEXT");
                }
            }
            statement.execute("UPDATE dataset_meta SET value = '3' WHERE key = 'schema_version'");
        }
        log.info("Migrated {} from schema version 2 to 3.", file);
    }

    /**
     * @return the database's schema version, or null if it has none (a new database).
     */
    public String schemaVersion() throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet version = statement.executeQuery("SELECT value FROM dataset_meta WHERE key = 'schema_version'")) {
            return version.next() ? version.getString(1) : null;
        }
    }

    /**
     * Set a {@code dataset_meta} entry.
     */
    public void putMeta(String key, String value) throws SQLException {
        try (PreparedStatement upsert = connection.prepareStatement(
                "INSERT INTO dataset_meta(key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value")) {
            upsert.setString(1, key);
            upsert.setString(2, value);
            upsert.executeUpdate();
        }
    }

    private List<String> tableColumns(String table) throws SQLException {
        List<String> columns = new ArrayList<>();
        try (Statement statement = connection.createStatement();
             ResultSet info = statement.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (info.next()) {
                columns.add(info.getString("name"));
            }
        }
        return columns;
    }

    @Override
    public List<String> columns(String table) throws SQLException {
        List<String> columns = new ArrayList<>();
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("PRAGMA table_xinfo(" + table + ")")) {
            while (rows.next()) {
                columns.add(rows.getString("name"));
            }
        }
        return columns;
    }

    /**
     * All but the table's INTEGER PRIMARY KEY, which is the rowid. Generated columns are not listed by table_info.
     */
    @Override
    protected List<String> readInsertColumns(String table) throws SQLException {
        List<String> columns = new ArrayList<>();
        List<String> key = new ArrayList<>();
        String rowid = null;
        try (Statement statement = connection.createStatement();
             ResultSet info = statement.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (info.next()) {
                columns.add(info.getString("name"));
                if (info.getInt("pk") > 0) {
                    key.add(info.getString("name"));
                    if ("INTEGER".equalsIgnoreCase(info.getString("type"))) {
                        rowid = info.getString("name");
                    }
                }
            }
        }
        //Only a primary key of one INTEGER column is the rowid.
        if (key.size() == 1 && key.get(0).equals(rowid)) {
            columns.remove(rowid);
        }
        return columns;
    }

    /**
     * @return the new row's rowid.
     */
    @Override
    protected long executeInsert(String table, String sql, Binder binder) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(sql)) {
            binder.bind(insert);
            insert.executeUpdate();
        }
        //The driver does not implement getGeneratedKeys; a connection is only used from one thread.
        try (Statement statement = connection.createStatement(); ResultSet key = statement.executeQuery("SELECT last_insert_rowid()")) {
            return key.next() ? key.getLong(1) : -1;
        }
    }

    // ---------------------------------------------------------------- the one writer

    /**
     * Take the database unless another OdoBot holds it: one whose heartbeat is fresh and that runs elsewhere. An earlier
     * run in the same container is gone, since a container runs one OdoBot.
     */
    @Override
    public void claimWriter(String writerId) throws SQLException {
        JsonObject current = null;
        try (PreparedStatement select = connection.prepareStatement("SELECT value FROM dataset_meta WHERE key = 'writer'");
             ResultSet row = select.executeQuery()) {
            if (row.next()) {
                current = new JsonObject(row.getString(1));
            }
        }
        if (current != null) {
            boolean fresh = System.currentTimeMillis() - current.getLong("heartbeatAt", 0L) < TrajectoryStore.HEARTBEAT_STALE_MS;
            boolean elsewhere = !hostOf(writerId).equals(hostOf(current.getString("id", "")));
            if (fresh && elsewhere) {
                throw new IllegalStateException("another OdoBot (%s) is writing %s, its heartbeat is %d s old".formatted(
                        current.getString("id"), file, (System.currentTimeMillis() - current.getLong("heartbeatAt")) / 1000));
            }
        }
        heartbeat(writerId);
    }

    @Override
    public void heartbeat(String writerId) throws SQLException {
        putMeta("writer", new JsonObject().put("id", writerId).put("heartbeatAt", System.currentTimeMillis()).encode());
        connection.commit();
    }

    @Override
    public void releaseWriter(String writerId) {
        try {
            if (connection.isClosed()) {
                return;
            }
            try (PreparedStatement delete = connection.prepareStatement("DELETE FROM dataset_meta WHERE key = 'writer' AND value LIKE ?")) {
                delete.setString(1, "%\"" + writerId.replace("%", "") + "\"%");
                delete.executeUpdate();
            }
            connection.commit();
        } catch (SQLException e) {
            log.warn("Could not release the trajectory database: {}", e.getMessage());
        }
    }

    static String hostOf(String id) {
        int slash = id.indexOf('/');
        return slash == -1 ? id : id.substring(0, slash);
    }

    // ---------------------------------------------------------------- maintenance

    /**
     * The whole file with {@code VACUUM INTO}; one experiment by copying its rows.
     */
    @Override
    public void snapshotTo(Path target, String experimentId) throws SQLException {
        if (Files.exists(target)) {
            throw new SQLException(target + " already exists");
        }
        if (experimentId != null) {
            if (!readOnly) {
                connection.commit();
            }
            TrajectoryCopier.copy(connection, target, experimentId);
            return;
        }
        if (readOnly) {
            //VACUUM INTO through a read-only connection fails on generated columns; the backup API copies the pages.
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("backup to \"" + target.toAbsolutePath().toString().replace('\\', '/') + "\"");
            }
        } else {
            //VACUUM can't run inside a transaction.
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(true);
            try (Statement statement = connection.createStatement()) {
                statement.execute("VACUUM INTO '" + target.toString().replace("'", "''") + "'");
            } finally {
                connection.setAutoCommit(autoCommit);
            }
        }
        //A snapshot is nobody's to write: drop the writer heartbeat it copied.
        try (Connection copy = DriverManager.getConnection("jdbc:sqlite:" + target); Statement statement = copy.createStatement()) {
            statement.executeUpdate("DELETE FROM dataset_meta WHERE key = 'writer' OR key LIKE 'writer:%'");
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
                statement.execute("VACUUM");
            } finally {
                connection.setAutoCommit(false);
            }
            return dropped;
        }
    }
}
