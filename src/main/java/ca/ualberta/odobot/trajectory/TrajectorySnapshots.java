package ca.ualberta.odobot.trajectory;

import ca.ualberta.odobot.storage.StorageConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;

/**
 * Snapshots of the live trajectory store: consistent SQLite files of the trajectory schema, whichever backend holds
 * the store. They are what the Trajectory Debugger imports from and what analysis reads, never the live store itself.
 *
 * <p>{@link #write} opens its own read-only connection, so it works whether or not a {@link TrajectoryStore} runs in
 * this process: e.g. the Debugger without the Explorer, or {@link #main} from Gradle while OdoBot is stopped.</p>
 */
public final class TrajectorySnapshots {

    private TrajectorySnapshots() {
    }

    /**
     * Write a snapshot of the configured store.
     *
     * @param target       the SQLite file to create; it must not exist.
     * @param experimentId the experiment to copy, or null for every one.
     * @throws IllegalArgumentException if the store is a SQLite file that does not exist yet.
     */
    public static Path write(StorageConfig config, Path target, String experimentId) throws SQLException {
        if (target.getParent() != null) {
            try {
                Files.createDirectories(target.getParent());
            } catch (java.io.IOException e) {
                throw new SQLException("Could not create " + target.getParent() + ": " + e.getMessage(), e);
            }
        }
        if (config.isPostgres()) {
            try (PostgresTrajectoryRepository store = PostgresTrajectoryRepository.openReadOnly(config)) {
                store.snapshotTo(target, experimentId);
            }
            return target;
        }
        Path file = config.sqliteTrajectoriesDb();
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("OdoBot has no trajectory dataset (" + file + ").");
        }
        try (TrajectoryDatabase store = TrajectoryDatabase.openReadOnly(file)) {
            store.snapshotTo(target, experimentId);
        }
        return target;
    }

    /**
     * @return where a snapshot taken now goes: {@code <dataDir>/trajectories-snapshot-<time>.db}.
     */
    public static Path defaultTarget(StorageConfig config) {
        return config.dataDir().resolve("trajectories-snapshot-%s.db".formatted(Instant.now().toString().replace(':', '-')));
    }

    /**
     * {@code gradlew trajectorySnapshot --args="[out.db] [experimentId]"}: snapshot the store configured in
     * {@code config/main.yaml}, e.g. for analysis while OdoBot is stopped. Prints the snapshot's path.
     */
    public static void main(String[] args) throws Exception {
        StorageConfig config = StorageConfig.current();
        Path target = args.length > 0 && !args[0].isBlank() ? Path.of(args[0]) : defaultTarget(config);
        String experimentId = args.length > 1 && !args[1].isBlank() ? args[1] : null;
        write(config, target, experimentId);
        System.out.println(target.toAbsolutePath());
    }
}
