# The image packages the shadow jar built on the host; it does not compile OdoBot itself. Build the jar first:
#   gradlew shadowJar            (build/libs/odo-bot-<version>-all.jar)
#   docker build -t aianta/odobot:latest -f docker-gradle/Dockerfile .
# A stale jar is packaged as it is, so rebuild it after every code change.
FROM eclipse-temurin:26-noble
ENV APP_DIR=/application
ENV APP_FILE=odobot.jar
ENV MAIN_VERTICLE=ca.ualberta.odobot.MainVerticle
ENV LAUNCHER_CLASS=ca.ualberta.odobot.Launcher
# Prevent interactive prompts during installation
ENV DEBIAN_FRONTEND=noninteractive

# Setup python for evaluation scripts
# python-is-python3 provides /usr/bin/python. The evaluation step shells out to
# "python" (see ExplorerVerticle/EvaluateTask), which on Ubuntu does not otherwise
# exist - without it every run ends in
# 'Cannot run program "python": error=2, No such file or directory' and the
# /api/evaluate request returns HTTP 500 after the tasks have already executed.
RUN apt-get update && \
    apt-get install -y --no-install-recommends python3 python3-pip python-is-python3 && \
    rm -rf /var/lib/apt/lists/*


# https://stackoverflow.com/questions/75608323/how-do-i-solve-error-externally-managed-environment-every-time-i-use-pip-3
RUN python3 -m pip config set global.break-system-packages true

WORKDIR $APP_DIR
# Exactly one *-all.jar may be in build/libs (gradlew clean shadowJar if an old version is left over).
COPY build/libs/*-all.jar $APP_DIR/$APP_FILE

# Move over
# Evaluation scripts
COPY canvas-evaluation-scripts $APP_DIR/canvas-evaluation-scripts
COPY neo4j-plugins $APP_DIR/neo4j-plugins
# NOTE: config files shouldn't be included here as they contain secret API keys and we don't want those bundled into the image.
# Copy over ssl files
COPY ./ssl $APP_DIR/ssl
# OdoX firefox extension
COPY ./odo-sight.xpi $APP_DIR
# Trajectory processing pipeline configuration
COPY ./odo-pipelines.json $APP_DIR



WORKDIR $APP_DIR/canvas-evaluation-scripts
RUN ls $APP_DIR
RUN pwd && ls $APP_DIR/canvas-evaluation-scripts
RUN pip install -r requirements.txt

WORKDIR $APP_DIR

ENTRYPOINT ["sh","-c"]
CMD ["exec java -jar $APP_FILE run $MAIN_VERTICLE --launcher-class=$LAUNCHER_CLASS"]
