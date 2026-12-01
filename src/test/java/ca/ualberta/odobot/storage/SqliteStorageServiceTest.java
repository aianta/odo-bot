package ca.ualberta.odobot.storage;

import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

class SqliteStorageServiceTest extends StorageServiceContractTest {

    @TempDir
    Path dir;

    @Override
    protected StorageConfig newStore() {
        return StorageConfig.from(new JsonObject().put("backend", "sqlite").put("dataDir", dir.toString())
                .put("sqlite", new JsonObject().put("odobotDb", dir.resolve("odobot.db").toString())));
    }
}
