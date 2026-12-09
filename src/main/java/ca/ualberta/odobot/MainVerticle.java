package ca.ualberta.odobot;


import ca.ualberta.odobot.guidance.TokenUsageRecord;
import ca.ualberta.odobot.modelconstruction.ModelConstructionVerticle;
import ca.ualberta.odobot.common.ConfigurableVerticle;
import ca.ualberta.odobot.dataentry2label.DataEntry2LabelVerticle;
import ca.ualberta.odobot.debugger.TrajectoryDebuggerVerticle;
import ca.ualberta.odobot.explorer.ExplorerVerticle;
import ca.ualberta.odobot.guidance.GuidanceVerticle;
import ca.ualberta.odobot.logpreprocessor.LogPreprocessor;
import ca.ualberta.odobot.mind2web.Mind2WebService;
import ca.ualberta.odobot.snippet2xml.Snippet2XMLVerticle;
import ca.ualberta.odobot.snippets.Extractor;
import ca.ualberta.odobot.taskplanner.TaskPlannerVerticle;
import ca.ualberta.odobot.telemetry.TelemetryVerticle;
import ca.ualberta.odobot.tpg.TPGVerticle;
import ca.ualberta.odobot.web.OdoSightSupport;
import ca.ualberta.odobot.storage.StorageConfig;
import io.reactivex.rxjava3.core.Completable;
import io.vertx.core.DeploymentOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.TimeUnit;

public class MainVerticle extends ConfigurableVerticle {
    private static final Logger log = LoggerFactory.getLogger(MainVerticle.class);
    public static String ELASTICSEARCH_HOST = "localhost";
    public static String MODEL_OVERRIDE = null;


    @Override
    public String configFilePath() {
        return "config/main.yaml";
    }

    @Override
    public String serviceName() {
        return "Main Verticle";
    }

    @Override
    public Completable onStart() {

        if(_config.containsKey("modelOverride")){
            MODEL_OVERRIDE = _config.getString("modelOverride");
        }

        log.info("MainVerticle starting!");

        if(_config.containsKey("elasticsearchHost")){
            ELASTICSEARCH_HOST = _config.getString("elasticsearchHost");
        }

        //Storage first: every service below reads it. With postgres the server must be reachable, there is no fallback.
        StorageConfig storage;
        try{
            storage = StorageConfig.from(_config.getJsonObject("storage"));
        }catch (IllegalArgumentException e){
            log.error("Invalid storage configuration in {}: {}", configFilePath(), e.getMessage());
            stop(1);
            return Completable.complete();
        }
        StorageConfig.init(storage);
        log.info("Storage: {}", storage);

        if(storage.isPostgres()){
            vertx.getDelegate().<Void>executeBlocking(()->{
                checkPostgres(storage);
                return null;
            }, false)
                    .onSuccess(v->deployServices())
                    .onFailure(err->{
                        log.error("Postgres at {} unreachable: {}. OdoBot is stopping; it does not fall back to SQLite.", storage.describe(), err.getMessage());
                        stop(1);
                    });
        }else{
            deployServices();
        }

        return Completable.complete();
    }

    /**
     * Connect to the configured Postgres database and make sure it has pgvector.
     */
    private static void checkPostgres(StorageConfig storage) throws SQLException {
        try(Connection connection = storage.openConnection(); Statement statement = connection.createStatement()){
            statement.execute("SELECT 1");
            try{
                statement.execute("CREATE EXTENSION IF NOT EXISTS vector");
            }catch (SQLException e){
                throw new SQLException("the pgvector extension is not available (" + e.getMessage() + "); start the server with docker compose up -d postgres (docker-compose.yml)", e);
            }
        }
    }

    private void stop(int status){
        vertx.getDelegate().close().onComplete(r->System.exit(status));
    }

    private void deployServices(){

        if(_config.getBoolean("LogPreProcessor")){
            LogPreprocessor logPreprocessor = new LogPreprocessor();
            vertx.deployVerticle(logPreprocessor);
        }

        if(_config.getBoolean("TrajectoryDebugger", false)){
            vertx.deployVerticle(new TrajectoryDebuggerVerticle());
        }

        if(_config.getBoolean("OdoSightSupport")){
            OdoSightSupport odoSightSupport = new OdoSightSupport();
            vertx.deployVerticle(odoSightSupport);
        }

        if(_config.getBoolean("TPG")){
            TPGVerticle tpgVerticle = new TPGVerticle();
            vertx.deployVerticle(tpgVerticle);
        }

        if(_config.getBoolean("Explorer")){
            ExplorerVerticle explorerVerticle = new ExplorerVerticle();
            vertx.deployVerticle(explorerVerticle, new DeploymentOptions()
                    .setWorkerPoolName("explorer-pool")
                    .setWorkerPoolSize(8)
                    .setMaxWorkerExecuteTime(1)
                    .setMaxWorkerExecuteTimeUnit(TimeUnit.HOURS) //TODO: make this configrable?
            );
        }

        if(_config.getBoolean("SnippetExtractor")){
            Extractor extractor = new Extractor();
            vertx.deployVerticle(extractor);
        }

        if(_config.getBoolean("Guidance")){
            GuidanceVerticle guidanceVerticle = new GuidanceVerticle();
            vertx.deployVerticle(guidanceVerticle, new DeploymentOptions()
                    .setWorkerPoolName("guidance-pool")
                    .setWorkerPoolSize(8)
                    .setMaxWorkerExecuteTime(1)
                    .setMaxWorkerExecuteTimeUnit(TimeUnit.HOURS) //TODO: make this configrable?);
            );
        }

        if(_config.getBoolean("Mind2Web")){
            Mind2WebService mind2WebService = new Mind2WebService();
            vertx.deployVerticle(mind2WebService, new DeploymentOptions()
                    .setWorkerPoolName("mind2web-pool")
                    .setWorkerPoolSize(8)
                    .setMaxWorkerExecuteTime(1)
                    .setMaxWorkerExecuteTimeUnit(TimeUnit.HOURS) //TODO: make this configrable?
            );
        }

        if(_config.getBoolean("Snippet2XML")){
            Snippet2XMLVerticle snippet2XMLVerticle = new Snippet2XMLVerticle();
            vertx.deployVerticle(snippet2XMLVerticle, new DeploymentOptions()
                    .setWorkerPoolName("snippet2xml-pool")
                    .setWorkerPoolSize(8)
                    .setMaxWorkerExecuteTime(1)
                    .setMaxWorkerExecuteTimeUnit(TimeUnit.HOURS) //TODO: make this configrable?
            );
        }

        if(_config.getBoolean("DataEntry2Label")){
            DataEntry2LabelVerticle dataEntry2LabelVerticle = new DataEntry2LabelVerticle();
            vertx.deployVerticle(dataEntry2LabelVerticle);
        }


        if(_config.getBoolean("TaskPlanner")){
            TaskPlannerVerticle taskPlannerVerticle = new TaskPlannerVerticle();
            vertx.deployVerticle(taskPlannerVerticle, new DeploymentOptions()
                    .setWorkerPoolName("task-planner-pool")
                    .setWorkerPoolSize(8)
                    .setMaxWorkerExecuteTime(1)
                    .setMaxWorkerExecuteTimeUnit(TimeUnit.HOURS)
            );
        }

        if(_config.getBoolean("ModelConstruction")){
            ModelConstructionVerticle modelConstructionVerticle = new ModelConstructionVerticle();
            vertx.deployVerticle(modelConstructionVerticle);
        }

        if(_config.getBoolean("Telemetry")){
            TelemetryVerticle telemetryVerticle = new TelemetryVerticle();
            vertx.deployVerticle(telemetryVerticle);
        }

        TokenUsageRecord.active = new TokenUsageRecord();
    }
}
