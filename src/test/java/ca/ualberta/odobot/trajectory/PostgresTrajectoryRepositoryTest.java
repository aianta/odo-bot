package ca.ualberta.odobot.trajectory;

import ca.ualberta.odobot.storage.PostgresTestDatabase;
import ca.ualberta.odobot.storage.StorageConfig;
import io.vertx.core.Future;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Runs with {@code -Dodobot.test.postgres=...}, see {@link PostgresTestDatabase}. Adds what only a shared store does:
 * several OdoBots writing at once.
 */
class PostgresTrajectoryRepositoryTest extends TrajectoryRepositoryContractTest {

    private PostgresTestDatabase database;

    @Override
    protected StorageConfig newStore(Path dataDir) throws Exception {
        assumeTrue(PostgresTestDatabase.available(), "no -D" + PostgresTestDatabase.URL_PROPERTY);
        database = new PostgresTestDatabase();
        return database.config(dataDir);
    }

    @Override
    protected void dropStore() throws Exception {
        if (database != null) {
            database.close();
        }
    }

    @Override
    protected TrajectoryRepository openForReading() throws Exception {
        return PostgresTrajectoryRepository.openReadOnly(config);
    }

    private long countInStore(String sql) throws Exception {
        try (Connection connection = config.openConnection(); Statement statement = connection.createStatement();
             var row = statement.executeQuery(sql)) {
            row.next();
            return row.getLong(1);
        }
    }

    @Test
    void twoOdoBotsWriteAtOnce() throws Exception {
        TrajectoryStore second = TrajectoryStore.of(vertx, config);
        await(second.start());
        try {
            assertTrue(second.canWrite(), "Postgres takes a second writer");
            List<Future<Void>> commits = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                TrajectoryStore writer = i % 2 == 0 ? store : second;
                commits.add(writer.commit(stage(writer, "exp-" + (i % 2), i + "|OdoBotNL|w" + i)));
            }
            await(Future.all(commits));

            assertEquals(6, countInStore("SELECT COUNT(*) FROM trajectories"));
            assertEquals(4, countInStore("SELECT COUNT(*) FROM dom_snapshots"), "both writers share the page snapshots");
            assertEquals(2, countInStore("SELECT COUNT(*) FROM dataset_meta WHERE key LIKE 'writer:%'"), "one heartbeat each");
        } finally {
            await(second.close());
        }
        assertEquals(1, countInStore("SELECT COUNT(*) FROM dataset_meta WHERE key LIKE 'writer:%'"), "a closed writer releases its heartbeat");
    }

    /**
     * Two stores on one data folder both recover what is staged; each trajectory is committed by exactly one.
     */
    @Test
    void twoStoresOnOneDataFolderCommitEachStagedTrajectoryOnce() throws Exception {
        List<Path> folders = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            folders.add(stage(store, "exp-1", i + "|OdoBotNL|s" + i));
        }
        TrajectoryStore second = TrajectoryStore.of(vertx, config);
        try {
            //start() recovers, so the second store races the first one's importStaged.
            Future<Integer> first = store.importStaged();
            await(second.start());
            int byFirst = await(first);
            int bySecond = (int) (second.status().getLong("committed") + 0);
            assertEquals(8, byFirst + bySecond, "each committed once: " + byFirst + " + " + bySecond);
            assertEquals(8, countInStore("SELECT COUNT(*) FROM trajectories"));
            for (Path folder : folders) {
                assertFalse(Files.exists(folder), folder.toString());
            }
            try (Stream<Path> left = Files.walk(dataDir.resolve("staging"))) {
                assertTrue(left.noneMatch(p -> p.getFileName().toString().startsWith(TrajectoryStore.STAGED_FILE)));
            }
        } finally {
            await(second.close());
        }
    }

    @Test
    void aStaleClaimIsTakenOver() throws Exception {
        Path folder = stage(store, "exp-1", "9|OdoBotNL|c9");
        Path claimed = folder.resolve(TrajectoryStore.STAGED_FILE + ".gone-host-1-1");
        Files.move(folder.resolve(TrajectoryStore.STAGED_FILE), claimed);

        assertEquals(1, store.status().getInteger("staged"), "a claimed trajectory is still staged");
        assertEquals(0, await(store.importStaged()), "a fresh claim is left to its writer");

        Files.setLastModifiedTime(claimed, java.nio.file.attribute.FileTime.fromMillis(
                System.currentTimeMillis() - TrajectoryStore.CLAIM_STALE_MS - 1_000));
        assertEquals(1, await(store.importStaged()), "a stale claim is taken over");
        assertEquals(1, countInStore("SELECT COUNT(*) FROM trajectories"));
        assertFalse(Files.exists(folder));
    }
}
