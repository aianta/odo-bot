package ca.ualberta.odobot.storage;

import io.vertx.core.json.JsonObject;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A throwaway Postgres database for one test, on the server named by {@code -Dodobot.test.postgres} (a JDBC url, e.g.
 * {@code jdbc:postgresql://localhost:5432/postgres}), with {@code -Dodobot.test.postgres.user} (default postgres) and
 * {@code -Dodobot.test.postgres.password}. It is created with pgvector and dropped by {@link #close()}.
 */
public final class PostgresTestDatabase implements AutoCloseable {

    public static final String URL_PROPERTY = "odobot.test.postgres";

    private static final Pattern URL = Pattern.compile("jdbc:postgresql://([^:/]+)(?::(\\d+))?/([^?]*).*");

    private final String adminUrl;
    private final Properties credentials;
    private final String name;
    private final StorageConfig config;

    /**
     * @return true if a server is configured, for {@code assumeTrue}.
     */
    public static boolean available() {
        String url = System.getProperty(URL_PROPERTY);
        return url != null && !url.isBlank();
    }

    public PostgresTestDatabase() throws SQLException {
        adminUrl = System.getProperty(URL_PROPERTY);
        Matcher url = URL.matcher(adminUrl);
        if (!url.matches()) {
            throw new IllegalArgumentException(URL_PROPERTY + " must be like jdbc:postgresql://host:port/database, not " + adminUrl);
        }
        String user = System.getProperty(URL_PROPERTY + ".user", "postgres");
        String password = System.getProperty(URL_PROPERTY + ".password", "");
        credentials = new Properties();
        credentials.setProperty("user", user);
        credentials.setProperty("password", password);
        name = "odobot_test_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

        try (Connection admin = DriverManager.getConnection(adminUrl, credentials); Statement statement = admin.createStatement()) {
            statement.execute("CREATE DATABASE " + name);
        }
        config = StorageConfig.from(new JsonObject()
                .put("backend", "postgres")
                .put("postgres", new JsonObject()
                        .put("host", url.group(1))
                        .put("port", url.group(2) == null ? 5432 : Integer.parseInt(url.group(2)))
                        .put("database", name)
                        .put("user", user)
                        .put("password", password)
                        .put("maxPoolSize", 4)));
        try (Connection connection = config.openConnection(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE EXTENSION IF NOT EXISTS vector");
        }
    }

    /**
     * @return the storage configuration of this database.
     */
    public StorageConfig config() {
        return config;
    }

    /**
     * @return the same configuration with another data folder, for staging and screenshots.
     */
    public StorageConfig config(java.nio.file.Path dataDir) {
        return new StorageConfig(config.backend(), dataDir, config.sqliteOdobotDb(), config.sqliteTrajectoriesDb(),
                config.sqliteVectorExtension(), config.pgHost(), config.pgPort(), config.pgDatabase(), config.pgUser(),
                config.pgPassword(), config.maxPoolSize());
    }

    public String name() {
        return name;
    }

    @Override
    public void close() throws SQLException {
        try (Connection admin = DriverManager.getConnection(adminUrl, credentials); Statement statement = admin.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
        }
    }
}
