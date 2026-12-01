package ca.ualberta.odobot.storage.impl;

import ca.ualberta.odobot.storage.StorageConfig;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * The synthetic-task vectors in the SQLite odobot store, searched with the sqlite-vector extension
 * ({@code storage.sqlite.vectorExtension}), see https://github.com/sqliteai/sqlite-vector.
 */
public class SqliteVectorStore extends AbstractVectorService {

    private static final Logger log = LoggerFactory.getLogger(SqliteVectorStore.class);

    public SqliteVectorStore(Vertx vertx, JsonObject config, StorageConfig storage) {
        super(vertx, config, storage);
    }

    @Override
    protected Connection openConnection() throws SQLException {
        Properties props = new Properties();
        props.setProperty("enable_load_extension", "true");

        log.info("Establishing connection to SQLite database at {}...", storage.sqliteOdobotDb());
        Connection connection = DriverManager.getConnection("jdbc:sqlite:" + storage.sqliteOdobotDb(), props);

        log.info("Loading SQLite vector extension from {}...", storage.sqliteVectorExtension());
        try (Statement statement = connection.createStatement()) {
            statement.execute("SELECT load_extension('%s')".formatted(storage.sqliteVectorExtension()));
        }
        return connection;
    }

    @Override
    protected void createTable() throws SQLException {
        try (Statement stmt = connection.createStatement()) {
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS %s (
                        trajectory_id TEXT PRIMARY KEY,
                        embedding BLOB
                    );
                    """.formatted(table()));
        }
    }

    /**
     * Initialize, quantize, and load the quantized vectors into memory.
     */
    @Override
    protected void prepareForQuerying() throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.executeQuery("SELECT vector_init('%s', 'embedding', 'type=%s,dimension=%s,distance=%s')".formatted(
                    table(),
                    config.getString("type"),
                    config.getInteger("dimensions").toString(),
                    config.getString("distance")
            ));
            statement.executeQuery("SELECT vector_quantize('%s', 'embedding')".formatted(table()));
            statement.executeQuery("SELECT vector_quantize_preload('%s', 'embedding')".formatted(table()));
        }
    }

    @Override
    protected void insert(String trajectoryId, List<Float> embedding) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO %s (trajectory_id, embedding) VALUES (?, vector_as_f32(?));".formatted(table()))) {
            ps.setString(1, trajectoryId);
            ps.setString(2, vectorText(embedding));
            ps.execute();
        }
    }

    @Override
    protected List<JsonObject> nearest(int k, List<Float> query) throws SQLException {
        String sql = """
                    SELECT e.trajectory_id, v.distance FROM %s AS e
                    JOIN vector_quantize_scan('%s','embedding', vector_as_f32(?), ?) AS v
                    ON e.rowid = v.rowid;
                    """.formatted(table(), table());
        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, vectorText(query));
            stmt.setInt(2, k);
            List<JsonObject> results = new ArrayList<>();
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    results.add(new JsonObject()
                            .put("trajectoryId", rs.getString("trajectory_id"))
                            .put("distance", rs.getFloat("distance")));
                }
            }
            return results;
        }
    }
}
