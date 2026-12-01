package ca.ualberta.odobot.storage.impl;

import ca.ualberta.odobot.storage.StorageConfig;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.sqlclient.SqlConnection;

import java.sql.SQLException;

/**
 * The odobot store in a Postgres database, {@code storage.postgres} in main.yaml. Any number of OdoBots can share it.
 */
public class PostgresStorageService extends AbstractJdbcStorageService {

    /**
     * The advisory lock the schema is created under, so services starting together don't race on the catalog.
     */
    static final long SCHEMA_LOCK = 0x0D0B07_5701L;

    private static final String UNIQUE_VIOLATION = "23505";
    private static final String SERIALIZATION_FAILURE = "40001";
    private static final String DEADLOCK_DETECTED = "40P01";

    public PostgresStorageService(Vertx vertx, StorageConfig config) {
        super(vertx, config);
    }

    /**
     * Same columns as SQLite's: the prefix is everything before the last '/', the dynamic tag the last step up to its
     * first '['. An xpath without '/' has an empty prefix and is its own last step, as in SQLite.
     */
    @Override
    protected String commonSubstructuresDdl() {
        return """
                CREATE TABLE IF NOT EXISTS common_substructures(
                    clustering_id text,
                    snapshot_id text,
                    cluster_id text,
                    node_id text,
                    robust_xpath text,
                    html text,
                    original_xpath text,
                    dxpath_dynamic_tag text GENERATED ALWAYS AS (
                        CASE WHEN strpos(original_xpath, '/') = 0
                             THEN substring(original_xpath from '^([^\\[]*)')
                             ELSE substring(original_xpath from '/([^/\\[]*)[^/]*$')
                        END
                    ) STORED,
                    dxpath_prefix text GENERATED ALWAYS AS (
                        CASE WHEN strpos(original_xpath, '/') = 0
                             THEN ''
                             ELSE regexp_replace(original_xpath, '/[^/]*$', '')
                        END
                    ) STORED,
                    primary key(clustering_id, snapshot_id, node_id)
                )
                """;
    }

    @Override
    protected String upsertDataEntrySql() {
        return """
                INSERT INTO data_entries(xpath, input_element, html_context, entered_data, radio_group) VALUES (?,?,?,?,?)
                ON CONFLICT(xpath) DO UPDATE SET entered_data = (data_entries.entered_data::jsonb || to_jsonb(CAST(? AS text)))::text
                WHERE strpos(data_entries.entered_data, CAST(? AS text)) = 0;
                """;
    }

    /**
     * A primary key is a unique constraint too, so this is true for both.
     */
    @Override
    protected boolean isUniqueViolation(Throwable err) {
        return UNIQUE_VIOLATION.equals(sqlState(err));
    }

    /**
     * Postgres names a primary key {@code <table>_pkey}.
     */
    @Override
    protected boolean isPrimaryKeyViolation(Throwable err) {
        return isUniqueViolation(err) && SqliteStorageService.messageContains(err, "_pkey");
    }

    @Override
    protected boolean isBusy(Throwable err) {
        String state = sqlState(err);
        return SERIALIZATION_FAILURE.equals(state) || DEADLOCK_DETECTED.equals(state);
    }

    @Override
    protected Future<Void> lockSchema(SqlConnection connection) {
        return connection.query("SELECT 1 AS locked FROM (SELECT pg_advisory_xact_lock(" + SCHEMA_LOCK + ")) AS l").execute().mapEmpty();
    }

    /**
     * @return the SQLState of the first {@link SQLException} in the error's causes, or null.
     */
    static String sqlState(Throwable err) {
        for (Throwable t = err; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return null;
    }
}
