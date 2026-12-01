package ca.ualberta.odobot.storage;

import ca.ualberta.odobot.storage.impl.PgVectorStore;
import ca.ualberta.odobot.storage.impl.SqliteVectorStore;
import io.vertx.codegen.annotations.GenIgnore;
import io.vertx.codegen.annotations.ProxyGen;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;

import java.util.List;

/**
 * The synthetic-task vectors: embed synthetic tasks, and find those nearest a query, whichever database holds them.
 */
@ProxyGen
public interface VectorService {

    /**
     * The embedding calls of lookups are made on worker threads, so a lookup doesn't block the event loop that serves
     * the service.
     */
    static VectorService create(Vertx vertx, JsonObject config){
        return create(vertx, config, StorageConfig.current());
    }

    /**
     * @param config the embedding settings, {@code vectorConfig} in model-construction.yaml.
     * @param storage where the vectors are kept.
     */
    @GenIgnore
    static VectorService create(Vertx vertx, JsonObject config, StorageConfig storage){
        return storage.isPostgres() ? new PgVectorStore(vertx, config, storage) : new SqliteVectorStore(vertx, config, storage);
    }

    static VectorService createProxy(Vertx vertx, String address){
        return new VectorServiceVertxEBProxy(vertx, address);
    }

    Future<Void> readyVectorsForQuerying();

    Future<List<JsonObject>> topK(int k, String queryString);

    /**
     * Like {@link #topK}, but the embedding call's token usage is returned with the results for the caller to count,
     * rather than reported to the process-wide record.
     *
     * @return {@code {"results": [...], "usage": {"inputTokens": ..., "totalTokens": ...}}}
     */
    Future<JsonObject> topKWithUsage(int k, String queryString);

    Future<Void> embedSyntheticTasks(JsonObject tasks);

    Future<Void> embedSyntheticTask(String trajectoryId, String task);
}
