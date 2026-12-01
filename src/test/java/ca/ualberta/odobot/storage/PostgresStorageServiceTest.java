package ca.ualberta.odobot.storage;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Runs with {@code -Dodobot.test.postgres=...}, see {@link PostgresTestDatabase}.
 */
class PostgresStorageServiceTest extends StorageServiceContractTest {

    private PostgresTestDatabase database;

    @Override
    protected StorageConfig newStore() throws Exception {
        assumeTrue(PostgresTestDatabase.available(), "no -D" + PostgresTestDatabase.URL_PROPERTY);
        database = new PostgresTestDatabase();
        return database.config();
    }

    @Override
    protected void dropStore() throws Exception {
        if (database != null) {
            database.close();
        }
    }
}
