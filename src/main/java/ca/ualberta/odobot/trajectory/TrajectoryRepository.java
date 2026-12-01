package ca.ualberta.odobot.trajectory;

import io.vertx.core.json.JsonObject;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;

/**
 * A database of the trajectory schema ({@link TrajectorySchema}): the live store {@link TrajectoryStore} commits to, a
 * SQLite file ({@link TrajectoryDatabase}) or Postgres ({@link PostgresTrajectoryRepository}), as
 * {@code storage.backend} in main.yaml says.
 *
 * <p>Not thread safe: use one from one thread at a time. Writes are left in a transaction; the caller commits or rolls
 * back.</p>
 */
public interface TrajectoryRepository extends AutoCloseable {

    /**
     * Take the right to write, or refuse if the database allows one writer and another holds it.
     *
     * @throws IllegalStateException if another OdoBot holds the database.
     */
    void claimWriter(String writerId) throws SQLException;

    /**
     * Mark the writer alive, and commit.
     */
    void heartbeat(String writerId) throws SQLException;

    /**
     * Give up the right to write, and commit. Errors are logged, not thrown.
     */
    void releaseWriter(String writerId);

    /**
     * Insert one staged trajectory, replacing any earlier one of the same experiment and evalId. Does not commit.
     */
    void insert(StagedTrajectory staged) throws SQLException;

    void commit() throws SQLException;

    void rollback() throws SQLException;

    /**
     * @return each experiment, {@code {experiment_id, trajectories, first_collected_at}}, newest first.
     */
    List<JsonObject> experiments() throws SQLException;

    /**
     * @return the trajectories of an experiment, without their large columns.
     */
    List<JsonObject> trajectories(String experimentId) throws SQLException;

    /**
     * @return a trajectory read back as it was staged, or null if there is none of that id.
     */
    StagedTrajectory readTrajectory(String trajectoryId, String timeline) throws SQLException;

    /**
     * Write a consistent copy of the database, or of one experiment's trajectories, to a new SQLite file of the
     * trajectory schema. Commits any open transaction first.
     *
     * @param target       the file to create; it must not exist.
     * @param experimentId the experiment to copy, or null for every one.
     */
    void snapshotTo(Path target, String experimentId) throws SQLException;

    /**
     * Drop page snapshots no trajectory uses any more, then compact the database.
     *
     * @return how many page snapshots were dropped.
     */
    int vacuum() throws SQLException;

    /**
     * @return the columns a table has, in order, generated ones included.
     */
    List<String> columns(String table) throws SQLException;

    /**
     * @return where the database is: a file path, or {@code postgres://host:port/database}.
     */
    String describe();

    boolean isClosed() throws SQLException;

    @Override
    void close() throws SQLException;
}
