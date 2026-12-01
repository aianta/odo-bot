package ca.ualberta.odobot.trajectory;

import ca.ualberta.odobot.debugger.TimelineImporter;
import ca.ualberta.odobot.guidance.OnlineEventProcessor;
import ca.ualberta.odobot.guidance.StepLedger;
import ca.ualberta.odobot.semanticflow.model.Observation;
import ca.ualberta.odobot.semanticflow.model.Screenshot;
import ca.ualberta.odobot.semanticflow.model.TimelineEntity;
import ca.ualberta.odobot.storage.StorageConfig;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static ca.ualberta.odobot.trajectory.TrajectoryFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * What the live trajectory store must do the same on every backend: commit, replace, read back, and snapshot to a
 * SQLite file the Trajectory Debugger can import. {@link SqliteTrajectoryRepositoryTest} and
 * {@link PostgresTrajectoryRepositoryTest} run it.
 */
abstract class TrajectoryRepositoryContractTest {

    @TempDir
    Path dataDir;

    protected Vertx vertx;
    protected TrajectoryStore store;
    private long[] retryDelays;

    /**
     * @return the configuration of a new, empty store whose staging and screenshots are in {@code dataDir}.
     */
    protected abstract StorageConfig newStore(Path dataDir) throws Exception;

    protected void dropStore() throws Exception {
    }

    protected StorageConfig config;

    @BeforeEach
    void start() throws Exception {
        vertx = Vertx.vertx();
        retryDelays = TrajectoryStore.commitRetryDelaysMs;
        TrajectoryStore.commitRetryDelaysMs = new long[]{1, 1};
        config = newStore(dataDir);
        store = TrajectoryStore.of(vertx, config);
        await(store.start());
    }

    @AfterEach
    void stop() throws Exception {
        TrajectoryStore.commitRetryDelaysMs = retryDelays;
        if (store != null) {
            await(store.close());
        }
        vertx.close().toCompletionStage().toCompletableFuture().get(30, TimeUnit.SECONDS);
        dropStore();
    }

    static <T> T await(Future<T> future) throws Exception {
        return future.toCompletionStage().toCompletableFuture().get(60, TimeUnit.SECONDS);
    }

    /**
     * Stage a one-step task that clicks Save, as {@link TrajectoryStoreTest} does.
     */
    static Path stage(TrajectoryStore store, String experimentId, String evalId) throws Exception {
        OnlineEventProcessor processor = new OnlineEventProcessor();
        processor.setUnchartedTimelineEnabled(true);
        processor.setTrajectoryCapture(true);
        StepLedger ledger = new StepLedger();
        processor.process(startObservation(png(400, 300, Color.WHITE), snapshot("start")));
        TimelineEntity start = processor.unchartedTimeline().get(0);
        ledger.emitted(1, "uncharted_step", TrajectoryWriterTest.trace(1, start, new JsonObject().put("action", "left_click")
                .put("x", 140).put("y", 65)), null);
        ledger.sent(1, "exec-1", 2_000, processor.lastEventIndex());
        processor.process(click(2_010, "clicked", png(400, 300, Color.BLUE)));
        processor.process(domEffect(2_020, "add", "/html/body/div[2]", "Saved", "saved"));
        ledger.done(1, 2_050, "ok", null, null);
        Observation after = new Observation(Observation.Trigger.UNCHARTED_ACTION, null, BASE_URI,
                Screenshot.fromBase64(png(400, 300, Color.GRAY)), 3_000, 1, "exec-1", snapshot("after"));
        processor.addUnchartedObservation(after);
        ledger.observed(1, after, 3_000, processor.lastEventIndex());
        ledger.assessChartedCoverage(1, processor);

        Path folder = store.stagingFolder(experimentId, TrajectoryWriter.fileStem(evalId));
        TrajectoryWriter.stage(TrajectoryWriterTest.run(experimentId, evalId), processor, ledger, folder);
        return folder;
    }

    /**
     * @return a snapshot of the store, read with JDBC.
     */
    private Connection openSnapshot(String experimentId) throws Exception {
        Path file = Path.of(await(store.snapshot(experimentId)));
        return DriverManager.getConnection("jdbc:sqlite:" + file + "?open_mode=1");
    }

    static long count(Connection connection, String sql) throws Exception {
        try (Statement statement = connection.createStatement(); ResultSet row = statement.executeQuery(sql)) {
            row.next();
            return row.getLong(1);
        }
    }

    static List<String> column(Connection connection, String sql) throws Exception {
        List<String> values = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            while (rows.next()) {
                values.add(rows.getString(1));
            }
        }
        return values;
    }

    @Test
    void aCommittedTrajectoryReachesTheSnapshotWhole() throws Exception {
        Path folder = stage(store, "exp-1", "7|OdoBotNL|0b1c");
        await(store.commit(folder));
        assertFalse(Files.exists(folder), "staging is deleted once committed");

        try (Connection snapshot = openSnapshot(null)) {
            assertEquals(1, count(snapshot, "SELECT COUNT(*) FROM trajectories"));
            assertEquals(1, count(snapshot, "SELECT success FROM trajectories"), "PASS, generated again in the snapshot");
            assertEquals(5, count(snapshot, "SELECT COUNT(*) FROM timeline_entities"));
            assertEquals(4, count(snapshot, "SELECT COUNT(*) FROM dom_snapshots"));
            assertEquals(1, count(snapshot, "SELECT COUNT(*) FROM agent_steps WHERE reasoning <> '' AND input_observation IS NOT NULL AND result_observation IS NOT NULL"));
            assertEquals(count(snapshot, "SELECT COUNT(*) FROM step_entity_links"),
                    count(snapshot, "SELECT COUNT(*) FROM step_entity_links l JOIN agent_steps s ON s.id = l.step_id JOIN timeline_entities e ON e.id = l.entity_id"),
                    "every link resolves to its step and entity");
            assertTrue(count(snapshot, "SELECT COUNT(*) FROM step_entity_links") > 0);
            assertEquals(0, column(snapshot, "PRAGMA foreign_key_check").size());
            assertEquals(List.of("spatial"), column(snapshot, "SELECT method FROM interaction_thoughts WHERE kind = 'ClickEvent'"));
            assertEquals(List.of("charted"), column(snapshot, "SELECT json_extract(charted_coverage, '$.verdict') FROM agent_steps"));
            assertEquals(List.of("3"), column(snapshot, "SELECT value FROM dataset_meta WHERE key = 'schema_version'"));
            assertEquals(List.of(), column(snapshot, "SELECT key FROM dataset_meta WHERE key LIKE 'writer%'"), "no heartbeats");
            for (String path : column(snapshot, "SELECT screenshot_path FROM timeline_entities WHERE screenshot_path IS NOT NULL")) {
                assertTrue(Files.isRegularFile(dataDir.resolve(path)), path);
            }
        }
    }

    @Test
    void aRerunReplacesTheEarlierTrajectory() throws Exception {
        await(store.commit(stage(store, "exp-1", "7|OdoBotNL|0b1c")));
        await(store.commit(stage(store, "exp-1", "7|OdoBotNL|0b1c")));
        try (Connection snapshot = openSnapshot(null)) {
            assertEquals(1, count(snapshot, "SELECT COUNT(*) FROM trajectories"));
            assertEquals(5, count(snapshot, "SELECT COUNT(*) FROM timeline_entities"), "the earlier rows cascade away");
            assertEquals(4, count(snapshot, "SELECT COUNT(*) FROM dom_snapshots"), "page snapshots are shared, not duplicated");
        }
    }

    @Test
    void anExperimentSnapshotHoldsOnlyThatExperiment() throws Exception {
        await(store.commit(stage(store, "exp-1", "7|OdoBotNL|0b1c")));
        await(store.commit(stage(store, "exp-2", "8|OdoBotNL|0b1d")));
        try (Connection snapshot = openSnapshot("exp-2")) {
            assertEquals(List.of("exp-2"), column(snapshot, "SELECT experiment_id FROM trajectories"));
            assertEquals(5, count(snapshot, "SELECT COUNT(*) FROM timeline_entities"));
            assertEquals(0, column(snapshot, "PRAGMA foreign_key_check").size());
            assertEquals(List.of("exp-2"), column(snapshot, "SELECT value FROM dataset_meta WHERE key = 'snapshot_of_experiment'"));
        }
    }

    @Test
    void theTrajectoryDebuggerCanImportASnapshot() throws Exception {
        await(store.commit(stage(store, "exp-1", "7|OdoBotNL|0b1c")));
        Path snapshot = Path.of(await(store.snapshot()));
        JsonObject listing = TimelineImporter.list(snapshot);
        assertEquals("exp-1", listing.getJsonArray("experiments").getJsonObject(0).getString("experiment_id"), listing.encode());
    }

    @Test
    void snapshotsWorkWithoutAStore() throws Exception {
        await(store.commit(stage(store, "exp-1", "7|OdoBotNL|0b1c")));
        Path target = dataDir.resolve("standalone").resolve("trajectories.db");
        TrajectorySnapshots.write(config, target, null);
        try (Connection snapshot = DriverManager.getConnection("jdbc:sqlite:" + target + "?open_mode=1")) {
            assertEquals(1, count(snapshot, "SELECT COUNT(*) FROM trajectories"));
        }
    }

    @Test
    void theStoreReadsBackWhatItCommitted() throws Exception {
        await(store.commit(stage(store, "exp-1", "7|OdoBotNL|0b1c")));
        TrajectoryRepository repository = openForReading();
        try {
            assertEquals(1, repository.experiments().size());
            List<JsonObject> trajectories = repository.trajectories("exp-1");
            assertEquals(1, trajectories.size());
            assertEquals(3, trajectories.get(0).getLong("charted_entities"));
            StagedTrajectory read = repository.readTrajectory(trajectories.get(0).getString("id"), "charted");
            assertEquals(3, read.entities().size());
            assertTrue(repository.columns("trajectories").contains("notes"));
        } finally {
            repository.close();
        }
    }

    protected abstract TrajectoryRepository openForReading() throws Exception;
}
