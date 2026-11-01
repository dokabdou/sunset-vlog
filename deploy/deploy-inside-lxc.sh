#!/bin/sh
# =============================================================================
# deploy-inside-lxc.sh - runs INSIDE the LXC (via pct exec)
#
# Loads the image archive, recreates the stack with the production compose file
# and waits for the containers to become healthy. Refuses to deploy when a
# DIFFERENT container already publishes APP_PORT, so a wrong LXC or a taken
# port is reported instead of producing a crash-loop.
#
#   TAG=1.0.0 APP_PORT=4200 REMOTE_DIR=/opt/sunset-vlog \
#     ARCHIVE=sunset-vlog-1.0.0.tar sh /opt/sunset-vlog/deploy-inside-lxc.sh
# =============================================================================
set -eu

REMOTE_DIR="${REMOTE_DIR:-/opt/sunset-vlog}"
TAG="${TAG:-1.0.0}"
APP_PORT="${APP_PORT:-4200}"
ARCHIVE="${ARCHIVE:-sunset-vlog-$TAG.tar}"
LXC_ID="${LXC_ID:-?}"

FRONTEND_CONTAINER="sunset-vlog-frontend"
BACKEND_CONTAINER="sunset-vlog-backend"
# Names this application has used before; excluded from the port conflict check
# so a redeploy does not abort on the port it publishes itself.
SELF_NAMES='^(sunset-vlog-frontend|frontend_sunset_vlog)$'

banner() {
    printf '\n=== %s\n' "$1"
}

die() {
    echo "ERROR: $*" >&2
    exit 1
}

[ -d "$REMOTE_DIR" ] || die "$REMOTE_DIR does not exist"
cd "$REMOTE_DIR"
[ -f docker-compose-prod.yml ] || die "docker-compose-prod.yml is missing in $REMOTE_DIR"

# --- compose v2 (the plugin) ----------------------------------------------
if ! docker compose version >/dev/null 2>&1; then
    die "the docker compose v2 plugin is required (docker-compose v1 cannot read this stack)"
fi
COMPOSE="docker compose"
echo "using: $COMPOSE"

# A wedged daemon makes every docker command hang forever; fail fast instead.
if ! timeout 20 docker info >/dev/null 2>&1; then
    echo "ERROR: the Docker daemon in this LXC is not responding (docker info timed out)." >&2
    echo "       check: df -h /var/lib/docker ; systemctl status docker --no-pager" >&2
    echo "       then:  systemctl restart docker   (or reboot the LXC)" >&2
    exit 1
fi
echo "storage driver: $(docker info --format '{{.Driver}}' 2>/dev/null || echo unknown)"

MEM_MB=$(awk '/MemTotal/ {printf "%d", $2/1024}' /proc/meminfo 2>/dev/null || true)
echo "memory: ${MEM_MB:-unknown} MB"
if [ -n "${MEM_MB:-}" ] && [ "$MEM_MB" -lt 1800 ]; then
    echo "WARNING: ${MEM_MB} MB of RAM is low for this stack - the backend JVM alone"
    echo "         needs about 1 GB. Enlarge it:"
    echo "             pct set $LXC_ID --memory 2048 --swap 1024"
    echo "             pct reboot $LXC_ID"
fi

# --- first deploy: bootstrap .env with a random administrator password -----
banner "LXC $LXC_ID: environment"
GENERATED_PASSWORD=""
if [ ! -f .env ]; then
    GENERATED_PASSWORD=$(head -c 32 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | cut -c1-24)
    {
        echo "VLOG_ADMIN_USERNAME=admin"
        echo "VLOG_ADMIN_PASSWORD=$GENERATED_PASSWORD"
        echo "TZ=${TZ:-UTC}"
    } > .env
    chmod 600 .env
    echo "    created .env (chmod 600)"
elif ! grep -q '^VLOG_ADMIN_PASSWORD=' .env; then
    GENERATED_PASSWORD=$(head -c 32 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | cut -c1-24)
    printf 'VLOG_ADMIN_PASSWORD=%s\n' "$GENERATED_PASSWORD" >> .env
    echo "    added VLOG_ADMIN_PASSWORD to the existing .env"
else
    echo "    keeping the existing .env"
fi

# A .env edited on Windows can arrive with CRLF line endings, which would leave
# a trailing \r inside the password and break the login.
sed -i 's/\r$//' .env 2>/dev/null || true

# --- port conflict, excluding this application ----------------------------
banner "LXC $LXC_ID: port $APP_PORT"
PORT_OWNERS=$(docker ps --filter "publish=$APP_PORT" --format '{{.Names}}' \
    | grep -v -E "$SELF_NAMES" || true)
if [ -n "$PORT_OWNERS" ]; then
    echo "ERROR: port $APP_PORT is already published in this LXC by another container:" >&2
    printf '       %s\n' $PORT_OWNERS >&2
    echo "       · wrong LXC?  pass --lxc <id>" >&2
    echo "       · port taken? pass --port 8095 (then use it in the NPM Proxy Host)" >&2
    exit 1
fi
echo "    free"

# --- image archive ---------------------------------------------------------
banner "LXC $LXC_ID: loading $ARCHIVE"
SKIP_LOAD="${SKIP_LOAD:-no}"
if [ "$SKIP_LOAD" = "yes" ]; then
    echo "    skipped: the LXC already has these exact images (IDs match)"
else
    [ -f "$ARCHIVE" ] || die "$ARCHIVE is missing in $REMOTE_DIR (was it transferred?)"
    ARCHIVE_SIZE=$(du -h "$ARCHIVE" 2>/dev/null | cut -f1)
    FREE_MB=$(df -Pm /var/lib/docker 2>/dev/null | awk 'NR==2 {print $4}')
    echo "    archive: $ARCHIVE (${ARCHIVE_SIZE:-unknown})"
    echo "    free space: ${FREE_MB:-unknown} MB in /var/lib/docker"
    if [ -n "${FREE_MB:-}" ] && [ "$FREE_MB" -lt 3072 ]; then
        die "only ${FREE_MB} MB free - the image layers need ~3 GB (free space or enlarge the LXC disk)"
    fi
    echo "    writing it into Docker's storage - the first load can take a minute"
    LOAD_STARTED=$(date +%s)
    if ! timeout 900 docker load -i "$ARCHIVE"; then
        die "docker load failed or timed out after 15 minutes - check disk space and the Docker daemon"
    fi
    LOAD_SECONDS=$(( $(date +%s) - LOAD_STARTED ))
    echo "    docker load finished in ${LOAD_SECONDS}s"
fi

for image in "sunset-vlog-backend:$TAG" "sunset-vlog-frontend:$TAG"; do
    docker image inspect "$image" >/dev/null 2>&1 \
        || die "image $image is not loaded - check the archive tag"
done

# --- recreate --------------------------------------------------------------
banner "LXC $LXC_ID: compose down + up (tag $TAG, port $APP_PORT)"
TAG="$TAG" APP_PORT="$APP_PORT" $COMPOSE -f docker-compose-prod.yml down --remove-orphans || true
TAG="$TAG" APP_PORT="$APP_PORT" $COMPOSE -f docker-compose-prod.yml up -d
TAG="$TAG" APP_PORT="$APP_PORT" $COMPOSE -f docker-compose-prod.yml ps

# --- health gate -----------------------------------------------------------
wait_healthy() {
    container=$1
    limit=$2
    i=0
    while [ "$i" -lt "$limit" ]; do
        status=$(docker inspect -f \
            '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' \
            "$container" 2>/dev/null || echo missing)
        case "$status" in
            healthy|running) return 0 ;;
            unhealthy|exited|dead|restarting) return 1 ;;
        esac
        i=$((i + 1))
        sleep 2
    done
    return 1
}

fail_gate() {
    container=$1
    echo "ERROR: $container did not become healthy" >&2
    echo "--- docker compose ps" >&2
    TAG="$TAG" APP_PORT="$APP_PORT" $COMPOSE -f docker-compose-prod.yml ps >&2 || true
    echo "--- container state" >&2
    docker inspect -f '{{json .State}}' "$container" >&2 2>&1 || true
    echo "--- logs ($container)" >&2
    docker logs --tail=120 "$container" >&2 2>&1 || true
    echo "--- resources" >&2
    docker info --format 'storage driver: {{.Driver}}' >&2 2>&1 || true
    free -m >&2 2>&1 || true
    df -h / /var/lib/docker >&2 2>&1 || true
    exit 1
}

banner "LXC $LXC_ID: health gate"
echo "    waiting for $BACKEND_CONTAINER (up to 4 min)"
if ! wait_healthy "$BACKEND_CONTAINER" 120; then
    fail_gate "$BACKEND_CONTAINER"
fi
echo "    $BACKEND_CONTAINER healthy"
echo "    waiting for $FRONTEND_CONTAINER"
if ! wait_healthy "$FRONTEND_CONTAINER" 60; then
    fail_gate "$FRONTEND_CONTAINER"
fi
echo "    $FRONTEND_CONTAINER healthy"

docker image prune -f >/dev/null 2>&1 || true

echo
if [ -n "$GENERATED_PASSWORD" ]; then
    echo "FIRST DEPLOY - administrator credentials (store them now):"
    echo "    username: admin"
    echo "    password: $GENERATED_PASSWORD"
    echo "    (only used while the account is created; change it in Admin -> Settings)"
    echo
fi
echo "Deployed tag $TAG on port $APP_PORT inside LXC $LXC_ID."
echo "Rollback: TAG=<previous-tag> $COMPOSE -f docker-compose-prod.yml up -d"
