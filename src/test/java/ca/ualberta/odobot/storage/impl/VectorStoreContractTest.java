package ca.ualberta.odobot.storage.impl;

import ca.ualberta.odobot.storage.PostgresTestDatabase;
import ca.ualberta.odobot.storage.StorageConfig;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Both vector stores rank stored vectors the same way. Vectors are stored through the storage hooks, so no embedding
 * call is made. The SQLite store needs the sqlite-vector extension in {@code libs/}, the Postgres one
 * {@code -Dodobot.test.postgres} (see {@link PostgresTestDatabase}).
 */
class VectorStoreContractTest {


    private AbstractVectorService store;
    private PostgresTestDatabase database;

    private static final Map<String, List<Float>> VECTORS = Map.of(
            "same", List.of(1f, 0f, 0f),
            "close", List.of(0.9f, 0.1f, 0f),
            "far", List.of(0f, 1f, 0f),
            "opposite", List.of(-1f, 0f, 0f));

    private static final List<Float> QUERY = List.of(1f, 0f, 0f);

    private static JsonObject vectorConfig(String distance) {
        return new JsonObject().put("secretKey", "unused").put("embeddingModel", "text-embedding-3-large")
                .put("syntheticTaskVectorTable", "synthetic_task_vectors").put("distance", distance)
                .put("dimensions", 3).put("type", "FLOAT32");
    }

    /**
     * The database goes in a temporary folder that is not deleted: on Windows the loaded sqlite-vector extension keeps
     * the file locked after its connection is closed, until the JVM exits.
     */
    private AbstractVectorService sqlite(String distance) throws Exception {
        assumeTrue(Files.exists(Path.of("libs/vector.dll")) || Files.exists(Path.of("libs/vector.so")), "no sqlite-vector extension in libs/");
        Path dir = Files.createTempDirectory("odobot-vector-test");
        StorageConfig config = StorageConfig.from(new JsonObject().put("backend", "sqlite")
                .put("sqlite", new JsonObject().put("odobotDb", dir.resolve("odobot.db").toString()).put("vectorExtension", "libs/vector")));
        return new SqliteVectorStore(null, vectorConfig(distance), config);
    }

    private AbstractVectorService postgres(String distance) throws Exception {
        assumeTrue(PostgresTestDatabase.available(), "no -D" + PostgresTestDatabase.URL_PROPERTY);
        database = new PostgresTestDatabase();
        return new PgVectorStore(null, vectorConfig(distance), database.config());
    }

    @AfterEach
    void close() throws Exception {
        if (store != null) {
            store.connection.close();
        }
        if (database != null) {
            database.close();
        }
    }

    private List<String> rank(AbstractVectorService store) throws Exception {
        this.store = store;
        for (Map.Entry<String, List<Float>> vector : VECTORS.entrySet()) {
            store.insert(vector.getKey(), vector.getValue());
        }
        store.prepareForQuerying();
        return store.nearest(4, QUERY).stream().map(r -> r.getString("trajectoryId")).toList();
    }

    @Test
    void sqliteRanksByCosine() throws Exception {
        assertEquals(List.of("same", "close", "far", "opposite"), rank(sqlite("COSINE")));
    }

    @Test
    void postgresRanksByCosine() throws Exception {
        assertEquals(List.of("same", "close", "far", "opposite"), rank(postgres("COSINE")));
    }

    @Test
    void sqliteRanksByL2() throws Exception {
        assertEquals(List.of("same", "close", "far", "opposite"), rank(sqlite("L2")));
    }

    @Test
    void postgresRanksByL2() throws Exception {
        assertEquals(List.of("same", "close", "far", "opposite"), rank(postgres("L2")));
    }

    @Test
    void postgresReturnsAtMostK() throws Exception {
        rank(postgres("COSINE"));
        assertEquals(2, store.nearest(2, QUERY).size());
        assertEquals(0.0, store.nearest(1, QUERY).get(0).getFloat("distance"), 1e-6);
    }

    @Test
    void postgresRefusesADistanceItCantCompute() {
        assumeTrue(PostgresTestDatabase.available(), "no -D" + PostgresTestDatabase.URL_PROPERTY);
        assertThrows(IllegalArgumentException.class, () -> new PgVectorStore(null, vectorConfig("HAMMING"), null));
    }
}
