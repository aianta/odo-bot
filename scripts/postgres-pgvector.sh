#!/usr/bin/env bash
# Build OdoBot's Postgres image (postgres:19 + pgvector, docker/postgres/Dockerfile) and run it as odobot-postgres:
# port 5432 on localhost, on odobot-net (OdoBot containers reach it as odobot-postgres:5432), data in volume odobot-pg,
# with database "odobot" and the vector extension created.
#
#   scripts/postgres-pgvector.sh              build, and create the container if there is none
#   scripts/postgres-pgvector.sh --recreate   also replace an existing odobot-postgres container. Its volumes are kept
#                                             (docker rm without -v); an anonymous volume is left dangling, not deleted.
#
# Env: ODOBOT_PG_PASSWORD (default odobot).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
IMAGE="odobot-postgres:19-pgvector"
NAME="odobot-postgres"
VOLUME="odobot-pg"
NETWORK="odobot-net"
# A fixed address away from 172.23.0.x, which OdoBot (172.23.0.2) and hand-started pairs use.
IP="${ODOBOT_PG_IP:-172.23.250.10}"
PASSWORD="${ODOBOT_PG_PASSWORD:-odobot}"
RECREATE=false
[[ "${1:-}" == "--recreate" ]] && RECREATE=true

docker build -t "$IMAGE" "$ROOT/docker/postgres"

if docker container inspect "$NAME" >/dev/null 2>&1; then
    current="$(docker container inspect -f '{{.Config.Image}}' "$NAME")"
    if [[ "$current" != "$IMAGE" ]]; then
        echo "Container $NAME exists from image $current, with these mounts:"
        docker container inspect -f '{{range .Mounts}}  {{.Type}} {{.Name}} -> {{.Destination}}{{println}}{{end}}' "$NAME"
        if ! $RECREATE; then
            echo "Not replacing it. Run again with --recreate to replace it (its volumes are kept)." >&2
            exit 1
        fi
        docker rm -f "$NAME" >/dev/null
    fi
fi

docker network inspect "$NETWORK" >/dev/null 2>&1 || docker network create "$NETWORK" >/dev/null

if ! docker container inspect "$NAME" >/dev/null 2>&1; then
    # Postgres 18+ images keep their data under /var/lib/postgresql/<major>/docker.
    docker run -d --name "$NAME" --restart unless-stopped \
        -p 5432:5432 -e POSTGRES_PASSWORD="$PASSWORD" \
        -v "$VOLUME":/var/lib/postgresql \
        --network "$NETWORK" --ip "$IP" "$IMAGE" >/dev/null
elif [[ "$(docker container inspect -f '{{.State.Running}}' "$NAME")" != "true" ]]; then
    docker start "$NAME" >/dev/null
fi

for _ in $(seq 1 60); do
    docker exec "$NAME" pg_isready -U postgres -q && break
    sleep 1
done

if [[ -z "$(docker exec "$NAME" psql -U postgres -Atc "SELECT 1 FROM pg_database WHERE datname = 'odobot'")" ]]; then
    docker exec "$NAME" psql -U postgres -qc "CREATE DATABASE odobot"
fi
docker exec "$NAME" psql -U postgres -d odobot -qc "CREATE EXTENSION IF NOT EXISTS vector"

echo "$NAME ready: postgres $(docker exec "$NAME" psql -U postgres -d odobot -Atc "SHOW server_version"), pgvector $(docker exec "$NAME" psql -U postgres -d odobot -Atc "SELECT extversion FROM pg_extension WHERE extname = 'vector'"), on $NETWORK ($IP) and localhost:5432"
