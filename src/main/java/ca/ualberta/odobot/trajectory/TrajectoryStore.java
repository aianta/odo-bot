package ca.ualberta.odobot.trajectory;

import ca.ualberta.odobot.storage.StorageConfig;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.WorkerExecutor;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Commits every task's trajectory to the live trajectory store, one transaction at a time: {@code db/trajectories.db}
 * or Postgres, as {@code storage.backend} in main.yaml says (see {@link TrajectoryRepository}).
 *
 * <p>A trajectory reaches the database in two moves. The task stages it, a durable copy in
 * {@code <dataDir>/staging/<experimentId>/<fileStem>/} (see {@link StagedTrajectory}), and only then lets go of its
 * timelines. The store then commits the staged copy on its single writer thread, moves its screenshots to
 * {@code <dataDir>/screenshots/<experimentId>/<fileStem>/} and deletes the staging folder. A failed commit leaves the
 * folder staged; it is retried, and committed again at the next start, so nothing staged is lost. Committing a folder
 * twice replaces the trajectory, so retries are safe.</p>
 *
 * <p>Several OdoBots can share {@code dataDir} (and, with Postgres, the store). A store claims a staged trajectory
 * before committing it, by renaming {@code trajectory.json} to {@code trajectory.json.<writer>}, so only one commits
 * each. A claim left by a writer that stopped goes stale after {@link #CLAIM_STALE_MS} and is taken over.</p>
 *
 * <p>The SQLite file sits on a bind mount from a Windows host, so it uses the rollback journal (not WAL), one
 * connection and one writer. Read it from the host through a {@link #snapshot()}, not while a run writes it.</p>
 */
public class TrajectoryStore {

    private static final Logger log = LoggerFactory.getLogger(TrajectoryStore.class);

    /**
     * The version of {@link TrajectorySchema}. A database of version 2 is migrated (version 3 adds {@code notes}), one
     * of any other version is refused, see {@link TrajectoryDatabase#open}.
     */
    public static final int SCHEMA_VERSION = 3;

    public static final String STAGED_FILE = "trajectory.json";

    /**
     * How long another writer's heartbeat stays fresh, in milliseconds.
     */
    static final long HEARTBEAT_STALE_MS = 90_000;

    static final long HEARTBEAT_PERIOD_MS = 30_000;

    /**
     * How long a claim on a staged trajectory holds, in milliseconds. A commit takes seconds; between retries the
     * trajectory is put back unclaimed.
     */
    static final long CLAIM_STALE_MS = 10 * 60_000;

    /**
     * How long to wait before each retry of a failed commit, in milliseconds.
     */
    static long[] commitRetryDelaysMs = {5_000, 30_000, 120_000};

    /**
     * Opens the live store's database.
     */
    @FunctionalInterface
    interface Opener {
        TrajectoryRepository open() throws SQLException;
    }

    private static TrajectoryStore instance;

    private final Vertx vertx;
    private final Path dbDir;
    private final String location;
    private final Opener opener;
    private final Path stagingDir;
    private final Path screenshotsDir;
    private final WorkerExecutor writer;
    private final String writerId;
    private final String claimFile;

    /**
     * Only used on the writer thread.
     */
    private TrajectoryRepository repository;

    private volatile boolean ready = false;

    /**
     * Why this store may not write, or null if it may.
     */
    private volatile String writerProblem = "starting";

    private volatile String lastError = null;
    private volatile long committed = 0;
    private volatile long heartbeatTimer = -1;

    /**
     * A store of {@code dbDir/trajectories.db}, the SQLite backend.
     */
    TrajectoryStore(Vertx vertx, Path dbDir) {
        this(vertx, dbDir, dbDir.resolve("trajectories.db").toString(), () -> TrajectoryDatabase.open(dbDir.resolve("trajectories.db")));
    }

    /**
     * @param dataDir  where staging and screenshots are.
     * @param location how the database is named in the status.
     */
    TrajectoryStore(Vertx vertx, Path dataDir, String location, Opener opener) {
        this.vertx = vertx;
        this.dbDir = dataDir;
        this.location = location;
        this.opener = opener;
        this.stagingDir = dataDir.resolve("staging");
        this.screenshotsDir = dataDir.resolve("screenshots");
        this.writer = vertx.createSharedWorkerExecutor("trajectory-writer-" + dataDir.toAbsolutePath().normalize(), 1);
        this.writerId = writerId();
        this.claimFile = STAGED_FILE + "." + safeName(writerId);
    }

    /**
     * A store of the configured backend, see {@link StorageConfig}.
     */
    static TrajectoryStore of(Vertx vertx, StorageConfig config) {
        if (config.isPostgres()) {
            return new TrajectoryStore(vertx, config.dataDir(), config.describe(), () -> PostgresTrajectoryRepository.open(config));
        }
        Path file = config.sqliteTrajectoriesDb();
        return new TrajectoryStore(vertx, config.dataDir(), file.toString(), () -> TrajectoryDatabase.open(file));
    }

    /**
     * Open the store of {@link StorageConfig#current()}: claim the database, then commit whatever an earlier run left
     * staged.
     *
     * @return completes once the store can write, or fails if another OdoBot is writing the (SQLite) database.
     */
    public static synchronized Future<TrajectoryStore> init(Vertx vertx) {
        if (instance != null) {
            return Future.succeededFuture(instance);
        }
        TrajectoryStore store = of(vertx, StorageConfig.current());
        instance = store;
        return store.start().map(v -> store);
    }

    /**
     * @return the store, or null if {@link #init} has not been called.
     */
    public static synchronized TrajectoryStore get() {
        return instance;
    }

    /**
     * Forget the store, for tests. It is closed first.
     */
    static synchronized void reset() {
        if (instance != null) {
            instance.close();
        }
        instance = null;
    }

    Future<Void> start() {
        return writer.<Void>executeBlocking(() -> {
            Files.createDirectories(stagingDir);
            Files.createDirectories(screenshotsDir);
            connect();
            claimWriter();
            return null;
        }, true).compose(v -> {
            ready = true;
            heartbeatTimer = vertx.setPeriodic(HEARTBEAT_PERIOD_MS, id -> writer.executeBlocking(() -> {
                heartbeat();
                return null;
            }, true).onFailure(err -> log.warn("Trajectory store heartbeat failed: {}", err.getMessage())));
            return recover().mapEmpty();
        }, err -> {
            writerProblem = err.getMessage();
            log.error("Trajectories can't be saved: {}", err.getMessage());
            return Future.failedFuture(err);
        });
    }

    /**
     * @return true once the store holds the database and may write it.
     */
    public boolean canWrite() {
        return ready && writerProblem == null;
    }

    /**
     * @return where a task stages its trajectory.
     */
    public Path stagingFolder(String experimentId, String fileStem) {
        return stagingDir.resolve(safeName(experimentId)).resolve(safeName(fileStem));
    }

    /**
     * @return the path, relative to {@code db/}, a staged screenshot has once committed.
     */
    public static String committedPath(String experimentId, String fileStem, String fileName) {
        return "screenshots/" + safeName(experimentId) + "/" + safeName(fileStem) + "/" + fileName;
    }

    public Path dbDir() {
        return dbDir;
    }

    /**
     * Commit a staged trajectory, retrying with backoff if it fails. A trajectory that still can't be committed stays
     * staged for the next start, or {@link #importStaged()}.
     *
     * @return completes once the trajectory is committed, or fails once the retries are used up.
     */
    public Future<Void> commit(Path stagedFolder) {
        return commit(stagedFolder, 0);
    }

    private Future<Void> commit(Path stagedFolder, int retry) {
        return writer.<Void>executeBlocking(() -> {
            commitNow(stagedFolder);
            return null;
        }, true).recover(err -> {
            lastError = "%s: %s".formatted(stagedFolder.getFileName(), err.getMessage());
            if (retry >= commitRetryDelaysMs.length) {
                log.error("Could not commit the trajectory staged in {}, it stays staged: {}", stagedFolder, err.getMessage(), err);
                return Future.failedFuture(err);
            }
            log.warn("Could not commit the trajectory staged in {}, retrying in {} ms: {}", stagedFolder,
                    commitRetryDelaysMs[retry], err.getMessage());
            Promise<Void> retried = Promise.promise();
            vertx.setTimer(Math.max(1, commitRetryDelaysMs[retry]), id -> commit(stagedFolder, retry + 1).onComplete(retried));
            return retried.future();
        });
    }

    /**
     * Commit every complete staged trajectory, e.g. those an earlier run left when it stopped.
     *
     * @return how many were committed.
     */
    public Future<Integer> importStaged() {
        return recover();
    }

    private Future<Integer> recover() {
        List<Path> staged;
        try {
            staged = stagedFolders();
        } catch (IOException e) {
            return Future.failedFuture(e);
        }
        if (!staged.isEmpty()) {
            log.info("Committing {} staged trajectories.", staged.size());
        }
        Future<Integer> chain = Future.succeededFuture(0);
        for (Path folder : staged) {
            chain = chain.compose(count -> writer.<Boolean>executeBlocking(() -> commitNow(folder), true)
                    .map(done -> done ? count + 1 : count).recover(err -> {
                lastError = "%s: %s".formatted(folder.getFileName(), err.getMessage());
                log.error("Could not commit the trajectory staged in {}, it stays staged: {}", folder, err.getMessage());
                return Future.succeededFuture(count);
            }));
        }
        return chain;
    }

    /**
     * @return the staging folders that hold a staged trajectory not yet committed, claimed or not.
     */
    List<Path> stagedFolders() throws IOException {
        if (!Files.isDirectory(stagingDir)) {
            return List.of();
        }
        try (Stream<Path> files = Files.walk(stagingDir, 3)) {
            return files.filter(path -> isStagedFile(path.getFileName().toString())).map(Path::getParent).distinct().sorted().toList();
        }
    }

    private static boolean isStagedFile(String name) {
        return name.equals(STAGED_FILE) || name.startsWith(STAGED_FILE + ".");
    }

    /**
     * @return the store's state: where the database is, whether it may write, how many trajectories are staged but not
     * committed, how many it committed since it started, and the last commit error.
     */
    public JsonObject status() {
        return status(null);
    }

    /**
     * @param experimentId if not null, also list the file stems of that experiment's trajectories that are staged but
     *                     not committed, as {@code stagedEvalIds}.
     */
    public JsonObject status(String experimentId) {
        List<Path> folders;
        try {
            folders = stagedFolders();
        } catch (IOException e) {
            folders = null;
        }
        JsonObject status = new JsonObject()
                .put("database", location)
                .put("canWrite", canWrite())
                .put("writerProblem", writerProblem)
                .put("writer", writerId)
                .put("staged", folders == null ? -1 : folders.size())
                .put("committed", committed)
                .put("lastError", lastError);
        if (experimentId != null && folders != null) {
            Path experiment = stagingDir.resolve(safeName(experimentId));
            status.put("experimentId", experimentId)
                    .put("stagedEvalIds", new JsonArray(folders.stream().filter(f -> experiment.equals(f.getParent()))
                            .map(f -> f.getFileName().toString()).toList()));
        }
        return status;
    }

    /**
     * Write a consistent copy of the whole database to {@code <dataDir>/trajectories-snapshot-<time>.db}, for reading
     * while a run writes.
     *
     * @return the snapshot's path.
     */
    public Future<String> snapshot() {
        return snapshot(null);
    }

    /**
     * Like {@link #snapshot()}, of one experiment's trajectories only.
     *
     * @param experimentId the experiment, or null for every one.
     */
    public Future<String> snapshot(String experimentId) {
        return writer.executeBlocking(() -> {
            connect();
            Path target = dbDir.resolve("trajectories-snapshot-%s.db".formatted(Instant.now().toString().replace(':', '-')));
            repository.snapshotTo(target, experimentId);
            log.info("Trajectory database snapshot{} written to {}", experimentId == null ? "" : " of " + experimentId, target);
            return target.toString();
        }, true);
    }

    /**
     * Drop page snapshots no trajectory uses any more, then compact the database. It needs about twice the database's
     * size free, and blocks commits while it runs, so run it between runs.
     */
    public Future<Void> vacuum() {
        return writer.<Void>executeBlocking(() -> {
            connect();
            int dropped = repository.vacuum();
            log.info("Trajectory database vacuumed, {} unused page snapshots dropped.", dropped);
            return null;
        }, true);
    }

    /**
     * Release the database and close its connection on the writer thread.
     *
     * @return completes once the connection is closed, so the file can be moved or deleted.
     */
    public synchronized Future<Void> close() {
        if (heartbeatTimer != -1) {
            vertx.cancelTimer(heartbeatTimer);
            heartbeatTimer = -1;
        }
        ready = false;
        return writer.<Void>executeBlocking(() -> {
            if (repository != null) {
                if (writerProblem == null) {
                    repository.releaseWriter(writerId);
                }
                repository.close();
                repository = null;
            }
            return null;
        }, true).eventually(() -> writer.close());
    }

    // ---------------------------------------------------------------- writer thread

    private void connect() throws SQLException {
        if (repository != null && !repository.isClosed()) {
            return;
        }
        repository = opener.open();
    }

    /**
     * Take the database, unless it allows one writer and another OdoBot holds it.
     */
    private void claimWriter() throws SQLException {
        repository.claimWriter(writerId);
        writerProblem = null;
    }

    private void heartbeat() throws SQLException {
        connect();
        repository.heartbeat(writerId);
    }

    /**
     * Commit one staged trajectory, replacing any earlier one of the same experiment and evalId, then move its
     * screenshots into place and delete the staging folder. Skips a trajectory another writer has claimed.
     *
     * @return true if this call committed it, false if it was already committed or another writer holds it.
     */
    boolean commitNow(Path folder) throws Exception {
        if (writerProblem != null) {
            throw new IllegalStateException("trajectories can't be saved: " + writerProblem);
        }
        Optional<Path> claim = claim(folder);
        if (claim.isEmpty()) {
            return false;
        }
        Path claimed = claim.get();
        StagedTrajectory staged;
        try {
            staged = StagedTrajectory.fromJson(new JsonObject(Files.readString(claimed, StandardCharsets.UTF_8)));
            connect();
            try {
                repository.insert(staged);
                repository.commit();
            } catch (SQLException | RuntimeException e) {
                repository.rollback();
                throw e;
            }
        } catch (Exception e) {
            unclaim(claimed);
            throw e;
        }
        moveScreenshots(folder, staged);
        Files.delete(claimed);
        deleteFolder(folder);
        committed++;
        log.info("Trajectory of {} ({}) committed.", staged.evalId(), staged.experimentId());
        return true;
    }

    /**
     * Claim the folder's staged trajectory for this writer: take it if it is unclaimed, keep it if this writer holds
     * it, take it over if another writer's claim is stale.
     *
     * @return this writer's claim file, or empty if there is nothing to commit or another writer holds it.
     */
    private Optional<Path> claim(Path folder) throws IOException {
        Path mine = folder.resolve(claimFile);
        if (Files.isRegularFile(mine)) {
            return Optional.of(mine);
        }
        if (take(folder.resolve(STAGED_FILE), mine)) {
            return Optional.of(mine);
        }
        if (!Files.isDirectory(folder)) {
            return Optional.empty();
        }
        try (Stream<Path> files = Files.list(folder)) {
            for (Path other : files.filter(f -> f.getFileName().toString().startsWith(STAGED_FILE + ".")).toList()) {
                long age = System.currentTimeMillis() - Files.getLastModifiedTime(other).toMillis();
                if (age >= CLAIM_STALE_MS && take(other, mine)) {
                    log.warn("Took over {}, claimed {} s ago by a writer that stopped.", other, age / 1000);
                    return Optional.of(mine);
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Atomically rename {@code from} to {@code to} and mark it claimed now.
     *
     * @return false if {@code from} is gone, i.e. another writer took it first.
     */
    private static boolean take(Path from, Path to) throws IOException {
        try {
            rename(from, to);
        } catch (NoSuchFileException e) {
            return false;
        }
        Files.setLastModifiedTime(to, FileTime.fromMillis(System.currentTimeMillis()));
        return true;
    }

    /**
     * Rename a file within its folder: atomically where the file system says it can, otherwise with a plain rename,
     * which within one folder is atomic on the file systems OdoBot runs on.
     */
    private static void rename(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(from, to);
        }
    }

    /**
     * Put a trajectory that could not be committed back, unclaimed, for a retry or the next start.
     */
    private void unclaim(Path claimed) {
        try {
            rename(claimed, claimed.resolveSibling(STAGED_FILE));
        } catch (IOException e) {
            log.warn("Could not put back {}; it stays claimed until the claim goes stale: {}", claimed, e.getMessage());
        }
    }

    /**
     * Move the staged screenshots to their committed folder. Files the folder holds from an earlier run of the task, and
     * that this trajectory does not have, are deleted. A move that was cut short is finished by committing again.
     */
    private void moveScreenshots(Path folder, StagedTrajectory staged) throws IOException {
        Path target = screenshotsDir.resolve(safeName(staged.experimentId())).resolve(safeName(staged.fileStem()));
        Files.createDirectories(target);
        Set<String> files = new HashSet<>(staged.files());
        try (Stream<Path> existing = Files.list(target)) {
            for (Path old : existing.toList()) {
                if (!files.contains(old.getFileName().toString())) {
                    Files.deleteIfExists(old);
                }
            }
        }
        for (String name : files) {
            Path source = folder.resolve(name);
            if (!Files.exists(source)) {
                continue; //Moved by an earlier attempt.
            }
            try {
                Files.move(source, target.resolve(name), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(source, target.resolve(name), StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private void deleteFolder(Path folder) throws IOException {
        try (Stream<Path> leftovers = Files.list(folder)) {
            for (Path leftover : leftovers.toList()) {
                Files.deleteIfExists(leftover);
            }
        }
        Files.deleteIfExists(folder);
        Path experiment = folder.getParent();
        if (experiment != null && !experiment.equals(stagingDir)) {
            try (Stream<Path> rest = Files.list(experiment)) {
                if (rest.findAny().isEmpty()) {
                    Files.deleteIfExists(experiment);
                }
            } catch (NoSuchFileException e) {
                //Another writer removed it.
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    /**
     * @return the name with every character a file name can't safely hold replaced by '-'.
     */
    public static String safeName(String name) {
        return name == null || name.isBlank() ? "unknown" : name.replaceAll("[^A-Za-z0-9._-]", "-");
    }

    private static String writerId() {
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (IOException e) {
            host = "unknown-host";
        }
        return host + "/" + ManagementFactory.getRuntimeMXBean().getPid() + "/" + Instant.now().toEpochMilli();
    }

    /**
     * For tests: the columns a table has, in order.
     */
    List<String> columns(String table) throws Exception {
        return writer.<List<String>>executeBlocking(() -> {
            connect();
            return repository.columns(table);
        }, true).toCompletionStage().toCompletableFuture().get();
    }
}
