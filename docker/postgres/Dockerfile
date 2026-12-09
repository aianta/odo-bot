# OdoBot's Postgres: the official postgres:19 alpine image with pgvector built in, for the
# synthetic-task vectors (VectorService) when storage.backend is postgres in config/main.yaml.
#
# Built and run by docker-compose.yml at the repository root (service "postgres", container odobot-postgres).
FROM postgres:19-alpine3.24

ARG PGVECTOR_VERSION=v0.8.7

# with_llvm=no: the alpine image's PGXS is configured for LLVM JIT bitcode, which would need clang and llvm.
# pgvector works without its bitcode; only JIT inlining of its functions is lost.
RUN apk add --no-cache --virtual .build build-base git \
    && git clone --depth 1 --branch "${PGVECTOR_VERSION}" https://github.com/pgvector/pgvector /tmp/pgvector \
    && make -C /tmp/pgvector with_llvm=no OPTFLAGS="" \
    && make -C /tmp/pgvector install with_llvm=no \
    && rm -rf /tmp/pgvector \
    && apk del .build

# Creates the vector extension in POSTGRES_DB on a new data volume (an existing volume is left as it is).
COPY init-odobot.sql /docker-entrypoint-initdb.d/
