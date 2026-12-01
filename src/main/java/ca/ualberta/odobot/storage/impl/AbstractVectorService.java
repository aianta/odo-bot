package ca.ualberta.odobot.storage.impl;

import ca.ualberta.odobot.common.LlmCallType;
import ca.ualberta.odobot.guidance.TokenUsageRecord;
import ca.ualberta.odobot.storage.StorageConfig;
import ca.ualberta.odobot.storage.VectorService;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.models.embeddings.CreateEmbeddingResponse;
import com.openai.models.embeddings.Embedding;
import com.openai.models.embeddings.EmbeddingCreateParams;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/**
 * The synthetic-task vectors: embeddings of synthetic tasks from OpenAI, and the nearest of them to a query. Embedding
 * and its token accounting are the same for every backend; {@link SqliteVectorStore} and {@link PgVectorStore} store
 * and search the vectors.
 *
 * <p>The vector configuration ({@code vectorConfig} in model-construction.yaml) holds {@code secretKey},
 * {@code embeddingModel}, {@code dimensions}, {@code distance}, {@code type} and {@code syntheticTaskVectorTable}. Where
 * the vectors are stored comes from {@link StorageConfig}.</p>
 */
public abstract class AbstractVectorService implements VectorService {

    private static final Logger log = LoggerFactory.getLogger(AbstractVectorService.class);

    /**
     * The one connection the vectors are stored and searched through. Only used one job at a time, see {@link #query}.
     */
    protected Connection connection;

    protected final JsonObject config;

    protected final StorageConfig storage;

    private OpenAIClient openAIClient;

    /**
     * Runs the lookups' embedding calls and queries on worker threads. Null to run them on the caller's thread.
     */
    private final Vertx vertx;

    protected AbstractVectorService(Vertx vertx, JsonObject config, StorageConfig storage) {
        this.vertx = vertx;
        this.config = config;
        this.storage = storage;
        init();
    }

    private void init() {
        log.info("Initializing {} on {}...", getClass().getSimpleName(), storage.describe());

        log.info("Setting up openAI client...");
        //Setup the OpenAI client for generating vector embeddings.
        openAIClient = OpenAIOkHttpClient.builder()
                .apiKey(this.config.getString("secretKey"))
                .build();

        try {
            connection = openConnection();

            log.info("Creating {} table if not exists...", table());
            createTable();

            //As before the split: a failure here (e.g. sqlite-vector on an empty table) is logged, not fatal.
            log.info("Preparing any existing vectors for querying...");
            readyVectorsForQuerying();
        } catch (SQLException e) {
            log.error(e.getMessage(), e);
            throw new RuntimeException(e);
        }
    }

    // ---------------------------------------------------------------- what differs between backends

    /**
     * @return a connection to the database the vectors are kept in, ready to store and search them.
     */
    protected abstract Connection openConnection() throws SQLException;

    /**
     * Create the vector table, {@code (trajectory_id, embedding)}, if it does not exist.
     */
    protected abstract void createTable() throws SQLException;

    /**
     * Get the stored vectors ready to be searched, e.g. build an index.
     */
    protected abstract void prepareForQuerying() throws SQLException;

    /**
     * Store one synthetic task's embedding.
     */
    protected abstract void insert(String trajectoryId, List<Float> embedding) throws SQLException;

    /**
     * @return the k stored vectors nearest the query, nearest first, as {@code {trajectoryId, distance}}.
     */
    protected abstract List<JsonObject> nearest(int k, List<Float> query) throws SQLException;

    protected String table() {
        return config.getString("syntheticTaskVectorTable");
    }

    /**
     * @return the vector as a JSON array, {@code [0.1,0.2,...]}, which both backends parse.
     */
    protected static String vectorText(List<Float> vector) {
        return vector.stream().collect(JsonArray::new, JsonArray::add, JsonArray::addAll).encode();
    }

    // ---------------------------------------------------------------- the service

    public Future<Void> embedSyntheticTasks(JsonObject tasks) {
        return Future.succeededFuture();
    }

    public Future<Void> readyVectorsForQuerying() {
        try {
            prepareForQuerying();
        } catch (SQLException e) {
            log.error(e.getMessage(), e);
            return Future.failedFuture(e);
        }
        return Future.succeededFuture();
    }

    public Future<List<JsonObject>> topK(int k, String queryString){
        return embed(queryString, true).compose(embeddings->query(k, embeddings));
    }

    /**
     * Like {@link #topK(int, String)}, but the embedding call is not reported to {@link TokenUsageRecord#active}. Its
     * usage is returned with the results instead, so the caller can count it toward its own task.
     *
     * @return {@code {"results": [...], "usage": {"inputTokens": ..., "totalTokens": ...}}}
     */
    public Future<JsonObject> topKWithUsage(int k, String queryString){
        return embed(queryString, false).compose(embeddings->query(k, embeddings).map(results->new JsonObject()
                .put("results", new JsonArray(results))
                .put("usage", new JsonObject()
                        .put("inputTokens", embeddings.usage().promptTokens())
                        .put("totalTokens", embeddings.usage().totalTokens()))));
    }

    /**
     * Embed a lookup's query. The embedding call waits on the API, so with a Vert.x instance it runs on an unordered
     * worker job: lookups of concurrent tasks overlap instead of queuing behind each other.
     */
    private Future<CreateEmbeddingResponse> embed(String queryString, boolean reportToActive){
        if(vertx == null){
            return Future.succeededFuture(createEmbeddings(LlmCallType.SIMILAR_TASK_EMBEDDING, queryString, reportToActive));
        }
        return vertx.executeBlocking(()->createEmbeddings(LlmCallType.SIMILAR_TASK_EMBEDDING, queryString, reportToActive), false);
    }

    /**
     * Find the k nearest synthetic tasks. The service has a single connection, so with a Vert.x instance the query runs
     * on an ordered worker job, one at a time.
     */
    private Future<List<JsonObject>> query(int k, CreateEmbeddingResponse embeddings){
        if(vertx == null){
            return topK(k, embeddings);
        }
        return vertx.<Future<List<JsonObject>>>executeBlocking(()->topK(k, embeddings), true).compose(result->result);
    }

    private Future<List<JsonObject>> topK(int k, CreateEmbeddingResponse embeddings){
        Embedding item = embeddings.data().get(0);
        try {
            List<JsonObject> topKTrajectories = nearest(k, item.embedding());
            topKTrajectories.forEach(t->log.info("trajectory: {} distance: {}", t.getString("trajectoryId"), t.getValue("distance")));
            return Future.succeededFuture(topKTrajectories);
        }catch (SQLException e){
            log.error(e.getMessage(),e);
            return Future.failedFuture(e);
        }
    }

    public Future<Void> embedSyntheticTask(String trajectoryId, String task) {
        log.info("Computing embedding for synthetic task for trajectory {}:\n{}", trajectoryId, task);

        CreateEmbeddingResponse embeddings = createEmbeddings(LlmCallType.OTHER_EMBEDDING, task, true);

        for (Embedding item : embeddings.data()) {
            log.info("Embedding vector of length: {}", item.embedding().size());
            log.info("Got embedding: {}", item.embedding().subList(0,10));
            try{
                insert(trajectoryId, item.embedding());
            }catch (SQLException e){
                log.error(e.getMessage(), e);
                return Future.failedFuture(e);
            }
        }

        CreateEmbeddingResponse.Usage usage = embeddings.usage();
        log.info("Usage: number of prompt token is {}, and number of total tokens in request and response is {}",
                usage.promptTokens(), usage.totalTokens());

        return Future.succeededFuture();

    }

    /**
     * @param callType the context of this call, used to break down token usage.
     * @param reportToActive whether to time and count the call in {@link TokenUsageRecord#active}. False when the caller
     *                       counts it toward its own task.
     */
    private CreateEmbeddingResponse createEmbeddings(LlmCallType callType, String input, boolean reportToActive){
        TokenUsageRecord.InferenceSpan span = reportToActive? TokenUsageRecord.begin(callType) : TokenUsageRecord.InferenceSpan.NONE;
        CreateEmbeddingResponse response;
        try{
            response = openAIClient.embeddings().create(EmbeddingCreateParams.builder()
                    .model(config.getString("embeddingModel"))
                    .input(input)
                    .dimensions(config.getInteger("dimensions"))
                    .build());
            span.end();
        }catch (RuntimeException e){
            span.fail();
            throw e;
        }

        //Embeddings have no output tokens.
        if(reportToActive){
            TokenUsageRecord.report(callType, response.usage().promptTokens(), 0, response.usage().totalTokens());
        }
        return response;
    }
}
