package ca.ualberta.odobot.storage.impl;

import ca.ualberta.odobot.storage.StorageConfig;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * The synthetic-task vectors in the Postgres odobot store, searched with pgvector.
 *
 * <p>The search is an exact scan, with no index: pgvector can't index a {@code vector} of more than 2,000 dimensions
 * (the embeddings have 3,072), and there is one row per synthetic task.</p>
 *
 * <p>{@code distance} picks the operator: COSINE {@code <=>}, L2 {@code <->}, SQUARED_L2 (L2 squared), L1
 * {@code <+>}, DOT {@code <#>} (pgvector's negative inner product, so nearer is still smaller). HAMMING needs bit
 * vectors and is refused. {@code type} FLOAT32 stores {@code vector}, FLOAT16 {@code halfvec}.</p>
 */
public class PgVectorStore extends AbstractVectorService {

    public PgVectorStore(Vertx vertx, JsonObject config, StorageConfig storage) {
        super(vertx, checked(config), storage);
    }

    /**
     * Refuse a configuration pgvector can't serve before anything connects.
     */
    private static JsonObject checked(JsonObject config) {
        distanceExpression(config, "x");
        columnType(config);
        return config;
    }

    @Override
    protected Connection openConnection() throws SQLException {
        Connection connection = storage.openConnection();
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE EXTENSION IF NOT EXISTS vector");
        }
        return connection;
    }

    @Override
    protected void createTable() throws SQLException {
        try (Statement stmt = connection.createStatement()) {
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS %s (
                        trajectory_id TEXT PRIMARY KEY,
                        embedding %s NOT NULL
                    )
                    """.formatted(table(), columnType(config)));
        }
    }

    /**
     * Nothing to prepare for an exact scan.
     */
    @Override
    protected void prepareForQuerying() {
    }

    @Override
    protected void insert(String trajectoryId, List<Float> embedding) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO %s (trajectory_id, embedding) VALUES (?, CAST(? AS %s))".formatted(table(), vectorType(config)))) {
            ps.setString(1, trajectoryId);
            ps.setString(2, vectorText(embedding));
            ps.execute();
        }
    }

    @Override
    protected List<JsonObject> nearest(int k, List<Float> query) throws SQLException {
        String sql = "SELECT trajectory_id, %s AS distance FROM %s ORDER BY distance LIMIT ?".formatted(
                distanceExpression(config, "CAST(? AS %s)".formatted(vectorType(config))), table());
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

    /**
     * @return the SQL distance between the embedding column and the query expression.
     */
    static String distanceExpression(JsonObject config, String query) {
        String distance = config.getString("distance", "COSINE").toUpperCase();
        return switch (distance) {
            case "COSINE" -> "(embedding <=> %s)".formatted(query);
            case "L2" -> "(embedding <-> %s)".formatted(query);
            case "SQUARED_L2" -> "power(embedding <-> %s, 2)".formatted(query);
            case "L1" -> "(embedding <+> %s)".formatted(query);
            case "DOT" -> "(embedding <#> %s)".formatted(query);
            default -> throw new IllegalArgumentException("vectorConfig.distance " + distance
                    + " is not supported with the postgres backend: use COSINE, L2, SQUARED_L2, L1 or DOT");
        };
    }

    private static String vectorType(JsonObject config) {
        String type = config.getString("type", "FLOAT32").toUpperCase();
        return switch (type) {
            case "FLOAT32" -> "vector";
            case "FLOAT16" -> "halfvec";
            default -> throw new IllegalArgumentException("vectorConfig.type " + type
                    + " is not supported with the postgres backend: use FLOAT32 or FLOAT16");
        };
    }

    private static String columnType(JsonObject config) {
        return "%s(%d)".formatted(vectorType(config), config.getInteger("dimensions"));
    }
}
