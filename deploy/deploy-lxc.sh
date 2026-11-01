#!/bin/sh
# =============================================================================
# deploy-lxc.sh - runs on the PROXMOX HOST
#
# Called by auto_deploy.sh over SSH. Pushes the image archive, the production
# compose file and the inner script into the LXC, then runs the inner script
# there. Every file is expected in REMOTE_DIR on the host (auto_deploy.sh scp'd
# them there) and ends up at the same path inside the container.
#
#   LXC_ID=120 REMOTE_DIR=/opt/sunset-vlog TAG=1.0.0 APP_PORT=4200 \
#     ARCHIVE=sunset-vlog-1.0.0.tar sh /opt/sunset-vlog/deploy-lxc.sh
# =============================================================================
set -eu

LXC_ID="${LXC_ID:?LXC_ID is required}"
REMOTE_DIR="${REMOTE_DIR:-/opt/sunset-vlog}"
TAG="${TAG:-1.0.0}"
APP_PORT="${APP_PORT:-4200}"
ARCHIVE="${ARCHIVE:-sunset-vlog-$TAG.tar}"
SKIP_LOAD="${SKIP_LOAD:-no}"

banner() {
    printf '\n=== %s\n' "$1"
}

command -v pct >/dev/null 2>&1 || {
    echo "ERROR: pct was not found - run this script on the Proxmox host" >&2
    exit 1
}

banner "LXC $LXC_ID: checking state"
if ! pct status "$LXC_ID" 2>/dev/null | grep -q running; then
    echo "    container is not running, starting it"
    pct start "$LXC_ID"
    i=0
    while [ "$i" -lt 30 ]; do
        pct status "$LXC_ID" | grep -q running && break
        i=$((i + 1))
        sleep 1
    done
    pct status "$LXC_ID" | grep -q running || {
        echo "ERROR: LXC $LXC_ID did not start" >&2
        exit 1
    }
fi
echo "    running"

banner "LXC $LXC_ID: pushing the release"
pct exec "$LXC_ID" -- mkdir -p "$REMOTE_DIR"

# The compose file and the inner script are always pushed; the archive only
# when the images are not already present in the LXC.
PUSH_FILES="docker-compose-prod.yml deploy-inside-lxc.sh"
if [ "$SKIP_LOAD" != "yes" ]; then
    PUSH_FILES="$ARCHIVE $PUSH_FILES"
fi
for file in $PUSH_FILES; do
    if [ ! -f "$REMOTE_DIR/$file" ]; then
        echo "ERROR: $REMOTE_DIR/$file is missing on the Proxmox host" >&2
        echo "       rerun auto_deploy.sh (it copies the release before calling this script)" >&2
        exit 1
    fi
    echo "    push $file"
    pct push "$LXC_ID" "$REMOTE_DIR/$file" "$REMOTE_DIR/$file"
done

if [ -f "$REMOTE_DIR/.env" ]; then
    echo "    push .env"
    pct push "$LXC_ID" "$REMOTE_DIR/.env" "$REMOTE_DIR/.env"
fi

banner "LXC $LXC_ID: docker load + compose up"
pct exec "$LXC_ID" -- env \
    LXC_ID="$LXC_ID" \
    REMOTE_DIR="$REMOTE_DIR" \
    TAG="$TAG" \
    APP_PORT="$APP_PORT" \
    ARCHIVE="$ARCHIVE" \
    SKIP_LOAD="$SKIP_LOAD" \
    sh "$REMOTE_DIR/deploy-inside-lxc.sh"

echo
echo "LXC $LXC_ID is healthy on port $APP_PORT (image tag $TAG)."
