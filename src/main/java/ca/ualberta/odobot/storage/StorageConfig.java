package ca.ualberta.odobot.storage;

import io.vertx.core.json.JsonObject;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import java.util.Properties;

/**
 * Where OdoBot keeps its relational data: the {@code storage} block of {@code config/main.yaml}.
 *
 * <pre>
 * storage:
 *   backend: sqlite            # sqlite | postgres
 *   dataDir: "db"              # staging/, screenshots/ and snapshots, on the filesystem for both backends
 *   sqlite:
 *     odobotDb: "db/odobot.db"
 *     trajectoriesDb: "db/trajectories.db"
 *     vectorExtension: "libs/vector"
 *   postgres:
 *     host: "odobot-postgres"
 *     port: 5432
 *     database: "odobot"
 *     user: "postgres"
 *     password: "odobot"       # ODOBOT_PG_PASSWORD, if set, wins (ODOBOT_PG_HOST does the same for host)
 *     maxPoolSize: 16
 * </pre>
 *
 * <p>There is no fallback between backends: with {@code postgres}, an unreachable server is a startup error.</p>
 *
 * @param backend         which database holds odobot's store, the synthetic-task vectors and the live trajectory store.
 * @param dataDir         the folder of the trajectory store's staging, screenshots and snapshots.
 * @param sqliteOdobotDb  the SQLite file of the odobot store and its vectors.
 * @param sqliteTrajectoriesDb the SQLite file of the live trajectory store.
 * @param sqliteVectorExtension the SQLite vector extension, loaded with {@code load_extension}.
 */
public record StorageConfig(
        Backend backend,
        Path dataDir,
        Path sqliteOdobotDb,
        Path sqliteTrajectoriesDb,
        String sqliteVectorExtension,
        String pgHost,
        int pgPort,
        String pgDatabase,
        String pgUser,
        String pgPassword,
        int maxPoolSize) {

    public enum Backend { SQLITE, POSTGRES }

    public static final String MAIN_CONFIG = "config/main.yaml";

    private static StorageConfig current;

    /**
     * @param storage the {@code storage} block, or null for the SQLite defaults.
     * @throws IllegalArgumentException if the backend is unknown or a postgres key is missing.
     */
    public static StorageConfig from(JsonObject storage) {
        if (storage == null) {
            storage = new JsonObject();
        }
        String name = storage.getString("backend", "sqlite").trim().toLowerCase();
        Backend backend = switch (name) {
            case "sqlite" -> Backend.SQLITE;
            case "postgres", "postgresql" -> Backend.POSTGRES;
            default -> throw new IllegalArgumentException("storage.backend must be sqlite or postgres, not '" + name + "'");
        };
        JsonObject sqlite = storage.getJsonObject("sqlite", new JsonObject());
        JsonObject pg = storage.getJsonObject("postgres", new JsonObject());

        String password = System.getenv("ODOBOT_PG_PASSWORD");
        if (password == null || password.isEmpty()) {
            password = pg.getString("password");
        }
        //main.yaml names the server as OdoBot's containers reach it; on the host it is usually localhost.
        String host = System.getenv("ODOBOT_PG_HOST");
        if (host == null || host.isEmpty()) {
            host = pg.getString("host");
        }
        if (backend == Backend.POSTGRES) {
            if (host == null || host.isBlank()) {
                throw new IllegalArgumentException("storage.backend is postgres, but storage.postgres.host is not set");
            }
            for (String key : new String[]{"database", "user"}) {
                if (pg.getString(key) == null || pg.getString(key).isBlank()) {
                    throw new IllegalArgumentException("storage.backend is postgres, but storage.postgres." + key + " is not set");
                }
            }
            if (password == null) {
                throw new IllegalArgumentException("storage.backend is postgres, but neither storage.postgres.password nor ODOBOT_PG_PASSWORD is set");
            }
        }

        return new StorageConfig(
                backend,
                Path.of(storage.getString("dataDir", "db")),
                Path.of(sqlite.getString("odobotDb", "db/odobot.db")),
                Path.of(sqlite.getString("trajectoriesDb", "db/trajectories.db")),
                sqlite.getString("vectorExtension", "libs/vector"),
                host,
                pg.getInteger("port", 5432),
                pg.getString("database"),
                pg.getString("user"),
                password,
                pg.getInteger("maxPoolSize", storage.getInteger("maxPoolSize", 16)));
    }

    /**
     * Set the process-wide configuration. {@code MainVerticle} does this from main.yaml before it deploys anything.
     */
    public static synchronized void init(StorageConfig config) {
        current = config;
    }

    /**
     * @return the process-wide configuration, read from {@code config/main.yaml} if {@link #init} was never called
     * (standalone entry points), or the SQLite defaults if that file has no {@code storage} block.
     */
    public static synchronized StorageConfig current() {
        if (current == null) {
            current = load(Path.of(MAIN_CONFIG));
        }
        return current;
    }

    /**
     * Read the {@code storage} block of a main.yaml.
     */
    @SuppressWarnings("unchecked")
    public static StorageConfig load(Path mainYaml) {
        if (!Files.isRegularFile(mainYaml)) {
            return from(null);
        }
        try (Reader reader = Files.newBufferedReader(mainYaml, StandardCharsets.UTF_8)) {
            Object root = new Yaml().load(reader);
            if (root instanceof Map<?, ?> map && map.get("storage") instanceof Map<?, ?> storage) {
                return from(new JsonObject((Map<String, Object>) storage));
            }
            return from(null);
        } catch (IOException e) {
            throw new IllegalStateException("Could not read " + mainYaml + ": " + e.getMessage(), e);
        }
    }

    public boolean isPostgres() {
        return backend == Backend.POSTGRES;
    }

    /**
     * @return the JDBC url of the odobot store: the SQLite file, or the Postgres database.
     */
    public String jdbcUrl() {
        return isPostgres()
                ? "jdbc:postgresql://%s:%d/%s".formatted(pgHost, pgPort, pgDatabase)
                : "jdbc:sqlite:" + sqliteOdobotDb;
    }

    /**
     * @return how the store is named in logs and status: a file path, or {@code postgres://host:port/database}.
     */
    public String describe() {
        return isPostgres() ? "postgres://%s:%d/%s".formatted(pgHost, pgPort, pgDatabase) : sqliteOdobotDb.toString();
    }

    /**
     * @return the user and password to connect with: empty for SQLite.
     */
    public Properties connectionProperties() {
        Properties properties = new Properties();
        if (isPostgres()) {
            properties.setProperty("user", pgUser);
            properties.setProperty("password", pgPassword);
        }
        return properties;
    }

    /**
     * @return the {@code JDBCPool} configuration of the odobot store.
     */
    public JsonObject jdbcPoolConfig() {
        JsonObject config = new JsonObject().put("url", jdbcUrl()).put("max_pool_size", maxPoolSize);
        if (isPostgres()) {
            config.put("user", pgUser).put("password", pgPassword);
        }
        return config;
    }

    /**
     * Open a blocking connection to the odobot store, for code that can't use {@link StorageService}, e.g. a Neo4j
     * traversal. The caller closes it.
     */
    public Connection openConnection() throws SQLException {
        return DriverManager.getConnection(jdbcUrl(), connectionProperties());
    }

    /**
     * Without the password: this ends up in logs.
     */
    @Override
    public String toString() {
        return isPostgres()
                ? "StorageConfig[postgres %s as %s, pool %d, dataDir %s]".formatted(describe(), pgUser, maxPoolSize, dataDir)
                : "StorageConfig[sqlite %s, trajectories %s, dataDir %s]".formatted(sqliteOdobotDb, sqliteTrajectoriesDb, dataDir);
    }

    /**
     * @return a copy of this configuration pointing at another Postgres database, e.g. a test database.
     */
    public StorageConfig withPgDatabase(String database) {
        return new StorageConfig(backend, dataDir, sqliteOdobotDb, sqliteTrajectoriesDb, sqliteVectorExtension,
                pgHost, pgPort, database, pgUser, pgPassword, maxPoolSize);
    }
}
