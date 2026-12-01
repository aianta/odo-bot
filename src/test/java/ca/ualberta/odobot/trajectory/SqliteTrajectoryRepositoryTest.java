package ca.ualberta.odobot.trajectory;

import ca.ualberta.odobot.storage.StorageConfig;
import io.vertx.core.json.JsonObject;

import java.nio.file.Path;

class SqliteTrajectoryRepositoryTest extends TrajectoryRepositoryContractTest {

    @Override
    protected StorageConfig newStore(Path dataDir) {
        return StorageConfig.from(new JsonObject().put("backend", "sqlite").put("dataDir", dataDir.toString())
                .put("sqlite", new JsonObject().put("trajectoriesDb", dataDir.resolve("trajectories.db").toString())));
    }

    @Override
    protected TrajectoryRepository openForReading() throws Exception {
        return TrajectoryDatabase.openReadOnly(config.sqliteTrajectoriesDb());
    }
}
