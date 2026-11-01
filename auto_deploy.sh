#!/usr/bin/env sh
# =============================================================================
# Sunset Vlogs - one-command deployment to the Proxmox LXC
#
#   sh auto_deploy.sh                  build both images, test, ship, deploy
#   sh auto_deploy.sh --check          docker + SSH probe only, no build
#   sh auto_deploy.sh --tag 1.0.1      deploy a new version
#   sh auto_deploy.sh --port 8095      when 4200 is already taken in that LXC
#   sh auto_deploy.sh --lxc 120        target another container
#   sh auto_deploy.sh --no-cache       ignore the Docker build cache
#   sh auto_deploy.sh --help           all options
#
# Pipeline (no registry, no CI):
#   1. checks           docker, scp/ssh, and an SSH port probe without a password
#   2. docker build     backend (Maven + tests) and frontend (Angular production)
#   3. local smoke test both images on 127.0.0.1:18080/18081, tag label check
#   4. docker save      dist/sunset-vlog-<tag>.tar  (both images)
#   5. scp              archive + deploy/ files to /opt/sunset-vlog on the host
#   6. pct push         into the LXC, docker load, compose up, health gate
#
# Fill in the two sections below, then run `sh auto_deploy.sh`.
# =============================================================================
set -e

# Git Bash rewrites Unix-looking arguments (ssh/scp remote paths) by default;
# the remote paths in this script must reach the host unchanged.
MSYS_NO_PATHCONV=1
export MSYS_NO_PATHCONV

# =============================================================================
# 1. LXC  <<< FILL IN
# =============================================================================
PROXMOX_HOST="${PROXMOX_HOST:-root@192.168.1.55}"   # Proxmox host (SSH)
SSH_PORT="${SSH_PORT:-2222}"                        # sshd port of the host
LXC_ID="${LXC_ID:-114}"                        # <<< FILL IN: e.g. 120
LXC_IP="${LXC_IP:-}"                                # empty = 10.10.10.<LXC_ID>
REMOTE_DIR="${REMOTE_DIR:-/opt/sunset-vlog}"        # on the host and in the LXC
APP_PORT="${APP_PORT:-4200}"                        # published port (NPM forwards here)

# =============================================================================
# 2. CLOUDFLARE + NGINX PROXY MANAGER  <<< FILL IN
# =============================================================================
SUBDOMAIN="${SUBDOMAIN:-sunset-vlogs}"               # <<< FILL IN
DOMAIN="${DOMAIN:-abdoudiallo.fr}"                  # <<< FILL IN
CLOUDFLARE_TUNNEL="${CLOUDFLARE_TUNNEL:-Proxmox-Server}"
NPM_HOST="${NPM_HOST:-10.10.10.7}"                  # Nginx Proxy Manager
NPM_ADMIN_PORT="${NPM_ADMIN_PORT:-81}"

# =============================================================================
# 3. APP  (usually fine as-is)
# =============================================================================
TAG="${TAG:-1.0.0}"
BACKEND_IMAGE="sunset-vlog-backend"
FRONTEND_IMAGE="sunset-vlog-frontend"
SMOKE_BACKEND_PORT="${SMOKE_BACKEND_PORT:-18081}"
SMOKE_FRONTEND_PORT="${SMOKE_FRONTEND_PORT:-18080}"

CHECK_ONLY="${CHECK_ONLY:-no}"
LOCAL_TEST="${LOCAL_TEST:-yes}"
NO_CACHE="${NO_CACHE:-no}"
SETUP_KEY="${SETUP_KEY:-no}"
SKIP_VERIFY="${SKIP_VERIFY:-no}"

# OpenSSH binaries: Git for Windows' MSYS ssh/scp show their password prompt
# immediately; C:\Windows\System32\OpenSSH\ssh.exe can wait for a stray ENTER
# when the script runs under cmd.exe / cmder. Override with SSH_BIN / SCP_BIN.
if [ -z "${SSH_BIN:-}" ]; then
    if [ -x /usr/bin/ssh ]; then SSH_BIN=/usr/bin/ssh; else SSH_BIN=ssh; fi
fi
if [ -z "${SCP_BIN:-}" ]; then
    if [ -x /usr/bin/scp ]; then SCP_BIN=/usr/bin/scp; else SCP_BIN=scp; fi
fi

APP_NAME="Sunset Vlogs"

usage() {
    cat <<HELP
${APP_NAME} - build, transfer and deploy to the LXC

  sh auto_deploy.sh [options]

Options:
  --check                 checks docker + SSH, then stops (no build)
  --setup-key             installs your public key on the Proxmox host
  --no-cache              ignores the Docker build cache
  --tag <tag>             image tag                        (default ${TAG})
  --port <port>           port published in the LXC        (default ${APP_PORT})
  --ssh-port <port>       ssh port of the Proxmox host     (default ${SSH_PORT})
  --lxc <id>              target LXC container             (default ${LXC_ID})
  --host <user@host>      Proxmox host                     (default ${PROXMOX_HOST})
  --remote-dir <path>     remote directory                 (default ${REMOTE_DIR})
  --no-local-test         skips the local container tests
  --skip-verify           skips the public URL probe
  -h, --help              shows this help

Cloudflare / NPM targets used by the summary:
  public URL              https://${SUBDOMAIN}.${DOMAIN}
  tunnel                  ${CLOUDFLARE_TUNNEL}
  NPM                     ${NPM_HOST}:${NPM_ADMIN_PORT}

The same settings exist as environment variables (PROXMOX_HOST, SSH_PORT,
LXC_ID, APP_PORT, TAG, ...). Under cmd.exe, use the options or
"set TAG=1.0.1 && sh auto_deploy.sh" - "VAR=value sh ..." does not work there.

First time only:
  sh auto_deploy.sh --setup-key     (then no more password prompts)
HELP
}

POSITIONALS=0
while [ "$#" -gt 0 ]; do
    case "$1" in
        --check)          CHECK_ONLY="yes" ;;
        --setup-key)      SETUP_KEY="yes" ;;
        --no-cache)       NO_CACHE="yes" ;;
        --no-local-test)  LOCAL_TEST="no" ;;
        --skip-verify)    SKIP_VERIFY="yes" ;;
        --tag)            shift; TAG="${1:?--tag expects a value}" ;;
        --port|--app-port) shift; APP_PORT="${1:?--port expects a value}" ;;
        --ssh-port)       shift; SSH_PORT="${1:?--ssh-port expects a value}" ;;
        --lxc)            shift; LXC_ID="${1:?--lxc expects a value}" ;;
        --host)           shift; PROXMOX_HOST="${1:?--host expects a value}" ;;
        --remote-dir)     shift; REMOTE_DIR="${1:?--remote-dir expects a value}" ;;
        -h|--help)        usage; exit 0 ;;
        -*)               echo "Unknown option: $1" >&2; usage >&2; exit 1 ;;
        *)                if [ "$POSITIONALS" -eq 0 ]; then TAG="$1"; POSITIONALS=1
                          elif [ "$POSITIONALS" -eq 1 ]; then APP_PORT="$1"; POSITIONALS=2
                          else echo "Too many arguments: $1" >&2; exit 1; fi ;;
    esac
    shift
done

# Derived values, recomputed after the options were parsed.
if [ -z "$LXC_IP" ]; then LXC_IP="10.10.10.${LXC_ID}"; fi
PUBLIC_URL="https://${SUBDOMAIN}.${DOMAIN}"
LAN_URL="http://${LXC_IP}:${APP_PORT}"
ARCHIVE="sunset-vlog-${TAG}.tar"

banner() {
    printf '\n=== %s\n' "$1"
}

die() {
    echo "ERROR: $*" >&2
    exit 1
}

case "$LXC_ID" in
    ""|"<LXC_ID>")
        echo "LXC_ID is not set." >&2
        echo "  edit the CONFIG section of auto_deploy.sh, or pass --lxc <id>" >&2
        exit 1
        ;;
    *[!0-9]*)
        echo "LXC_ID must be a number, got '$LXC_ID'" >&2
        exit 1
        ;;
esac

# ---------------------------------------------------------------------------
# --setup-key
# ---------------------------------------------------------------------------
if [ "$SETUP_KEY" = "yes" ]; then
    echo "Copying the public key to $PROXMOX_HOST (port $SSH_PORT)."
    if command -v ssh-copy-id >/dev/null 2>&1; then
        ssh-copy-id -p "$SSH_PORT" "$PROXMOX_HOST"
    else
        PUB=$(ls "$HOME"/.ssh/*.pub 2>/dev/null | head -n 1)
        [ -n "$PUB" ] || die "no public key found - generate one first: ssh-keygen -t ed25519"
        "$SSH_BIN" -p "$SSH_PORT" "$PROXMOX_HOST" \
            "mkdir -p ~/.ssh && chmod 700 ~/.ssh && cat >> ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys && echo 'key installed'" \
            < "$PUB"
    fi
    exit 0
fi

ROOT_DIR=$(cd "$(dirname "$0")" && pwd)
cd "$ROOT_DIR"

# ---------------------------------------------------------------------------
# 1/6 Checks
# ---------------------------------------------------------------------------
banner "1/6 Checks"
command -v docker >/dev/null 2>&1 || die "docker was not found in the PATH"
command -v "$SSH_BIN" >/dev/null 2>&1 || die "ssh was not found - install Git for Windows or set SSH_BIN"
command -v "$SCP_BIN" >/dev/null 2>&1 || die "scp was not found - install Git for Windows or set SCP_BIN"
docker info >/dev/null 2>&1 || die "the Docker daemon is not responding - start Docker Desktop"

echo "    docker OK"
echo "    target: $PROXMOX_HOST:$SSH_PORT - LXC $LXC_ID - $REMOTE_DIR"
echo "    image : tag $TAG, port $APP_PORT"

# The SSH *port* is probed without authenticating, so this fails in one second
# (instead of after a two-minute build) when sshd listens on another port.
PROBE=$("$SSH_BIN" -p "$SSH_PORT" -o ConnectTimeout=8 -o BatchMode=yes \
    -o PreferredAuthentications=none "$PROXMOX_HOST" true 2>&1 || true)
case "$PROBE" in
    *"Permission denied"*|*"denied"*)
        echo "    SSH reachable on port $SSH_PORT"
        ;;
    *)
        echo "    SSH unreachable at $PROXMOX_HOST (port $SSH_PORT)" >&2
        echo "      response: $(printf '%s' "$PROBE" | head -n 1)" >&2
        echo "      - sshd may listen on another port: sh auto_deploy.sh --ssh-port 22" >&2
        echo "      - another host?                   sh auto_deploy.sh --host root@10.0.0.5" >&2
        echo "      - accept the host key once:       ssh -p $SSH_PORT $PROXMOX_HOST" >&2
        exit 1
        ;;
esac

if [ "$CHECK_ONLY" = "yes" ]; then
    echo "    --check: all good, stopping before the build."
    exit 0
fi

# ---------------------------------------------------------------------------
# 2/6 Build
# ---------------------------------------------------------------------------
banner "2/6 Building the images (tag $TAG)"
BUILD_OPTS=""
if [ "$NO_CACHE" = "yes" ]; then
    BUILD_OPTS="--no-cache"
fi

echo "    backend  (Maven build + tests run inside the image)"
# shellcheck disable=SC2086
docker build $BUILD_OPTS --build-arg "VERSION=$TAG" \
    -t "${BACKEND_IMAGE}:${TAG}" -t "${BACKEND_IMAGE}:latest" ./backend

echo "    frontend (Angular production build)"
# shellcheck disable=SC2086
docker build $BUILD_OPTS --build-arg "VERSION=$TAG" \
    -t "${FRONTEND_IMAGE}:${TAG}" -t "${FRONTEND_IMAGE}:latest" ./frontend

# ---------------------------------------------------------------------------
# 3/6 Local smoke tests
# ---------------------------------------------------------------------------
SMOKE_BACKEND="sunset-vlog-smoke-backend"
SMOKE_FRONTEND="sunset-vlog-smoke-frontend"
SMOKE_VOLUME="sunset-vlog-smoke-data"

cleanup_smoke() {
    docker rm -f "$SMOKE_BACKEND" >/dev/null 2>&1 || true
    docker rm -f "$SMOKE_FRONTEND" >/dev/null 2>&1 || true
    docker volume rm "$SMOKE_VOLUME" >/dev/null 2>&1 || true
}
trap cleanup_smoke EXIT INT TERM

poll_url() {
    url=$1
    limit=$2
    i=0
    while [ "$i" -lt "$limit" ]; do
        if curl -fsS --max-time 2 "$url" >/dev/null 2>&1; then
            return 0
        fi
        i=$((i + 1))
        sleep 1
    done
    return 1
}

banner "3/6 Local smoke tests"
if [ "$LOCAL_TEST" = "no" ]; then
    echo "    skipped (--no-local-test)"
elif ! command -v curl >/dev/null 2>&1; then
    echo "    skipped: curl is missing from this shell"
else
    cleanup_smoke

    echo "    backend 127.0.0.1:${SMOKE_BACKEND_PORT}/api/health"
    docker run -d --rm --name "$SMOKE_BACKEND" \
        -p "127.0.0.1:${SMOKE_BACKEND_PORT}:8080" \
        -e VLOG_ADMIN_PASSWORD=smoke-test-only \
        -v "${SMOKE_VOLUME}:/data" \
        "${BACKEND_IMAGE}:${TAG}" >/dev/null
    if ! poll_url "http://127.0.0.1:${SMOKE_BACKEND_PORT}/api/health" 90; then
        docker logs --tail=60 "$SMOKE_BACKEND" >&2 || true
        die "the backend image did not answer /api/health"
    fi
    echo "    backend healthy"

    echo "    frontend 127.0.0.1:${SMOKE_FRONTEND_PORT}/healthz"
    docker run -d --rm --name "$SMOKE_FRONTEND" \
        -p "127.0.0.1:${SMOKE_FRONTEND_PORT}:8080" \
        "${FRONTEND_IMAGE}:${TAG}" >/dev/null
    if ! poll_url "http://127.0.0.1:${SMOKE_FRONTEND_PORT}/healthz" 30; then
        docker logs --tail=60 "$SMOKE_FRONTEND" >&2 || true
        die "the frontend image did not answer /healthz"
    fi
    if ! curl -fsS "http://127.0.0.1:${SMOKE_FRONTEND_PORT}/" | grep -q '<app-root>'; then
        die "the frontend image does not serve the Angular shell"
    fi
    echo "    frontend healthy and serving the SPA shell"

    cleanup_smoke
fi

# A stale build cache produces an image with the wrong label; that is the signal
# to rerun with --no-cache.
for image in "${BACKEND_IMAGE}:${TAG}" "${FRONTEND_IMAGE}:${TAG}"; do
    label=$(docker inspect -f '{{index .Config.Labels "org.opencontainers.image.version"}}' "$image" 2>/dev/null || true)
    if [ "$label" != "$TAG" ]; then
        die "$image is labelled '$label' instead of '$TAG' - rebuild with --no-cache"
    fi
done
echo "    image labels match tag $TAG"

# Images are content-addressed: when the LXC already holds these exact IDs,
# there is nothing to transfer or load (a full archive per redeploy avoided).
# The same SSH call also creates the remote directory, so this costs no extra
# password prompt when no key is installed yet.
SKIP_IMAGES="no"
LOCAL_BACKEND_ID=$(docker images -q "${BACKEND_IMAGE}:${TAG}" | head -n 1)
LOCAL_FRONTEND_ID=$(docker images -q "${FRONTEND_IMAGE}:${TAG}" | head -n 1)
if [ -n "$LOCAL_BACKEND_ID" ] && [ -n "$LOCAL_FRONTEND_ID" ]; then
    REMOTE_IDS=$("$SSH_BIN" -p "$SSH_PORT" "$PROXMOX_HOST" \
        "mkdir -p '$REMOTE_DIR'; \
         pct exec '$LXC_ID' -- timeout 15 docker images -q '${BACKEND_IMAGE}:${TAG}'; \
         pct exec '$LXC_ID' -- timeout 15 docker images -q '${FRONTEND_IMAGE}:${TAG}'" \
        2>/dev/null || true)
    REMOTE_BACKEND_ID=$(printf '%s\n' "$REMOTE_IDS" | sed -n '1p' | tr -d '\r')
    REMOTE_FRONTEND_ID=$(printf '%s\n' "$REMOTE_IDS" | sed -n '2p' | tr -d '\r')
    if [ "$LOCAL_BACKEND_ID" = "$REMOTE_BACKEND_ID" ] && [ "$LOCAL_FRONTEND_ID" = "$REMOTE_FRONTEND_ID" ]; then
        SKIP_IMAGES="yes"
        echo "    images already loaded in LXC $LXC_ID (IDs match) - transfer and load skipped"
    fi
fi

trap - EXIT INT TERM

# ---------------------------------------------------------------------------
# 4/6 Save
# ---------------------------------------------------------------------------
if [ "$SKIP_IMAGES" = "yes" ]; then
    banner "4/6 Skipping the image export (LXC already has these images)"
else
    banner "4/6 Exporting both images to dist/${ARCHIVE}"
    mkdir -p dist
    docker save -o "dist/${ARCHIVE}" "${BACKEND_IMAGE}:${TAG}" "${FRONTEND_IMAGE}:${TAG}"
    ls -lh "dist/${ARCHIVE}" | sed 's/^/    /'
fi

# ---------------------------------------------------------------------------
# 5/6 Transfer
# ---------------------------------------------------------------------------
banner "5/6 Sending to $PROXMOX_HOST:$REMOTE_DIR"

set -- deploy/docker-compose-prod.yml deploy/deploy-lxc.sh deploy/deploy-inside-lxc.sh
if [ "$SKIP_IMAGES" != "yes" ]; then
    set -- "dist/${ARCHIVE}" "$@"
fi
if [ -f .env ]; then
    echo "    including .env (bootstrap credentials)"
    set -- "$@" .env
fi
"$SCP_BIN" -P "$SSH_PORT" "$@" "$PROXMOX_HOST:$REMOTE_DIR/"

# ---------------------------------------------------------------------------
# 6/6 pct push, load, compose up, health gate
# ---------------------------------------------------------------------------
SKIP_LOAD="no"
if [ "$SKIP_IMAGES" = "yes" ]; then
    SKIP_LOAD="yes"
fi

banner "6/6 Deploying into LXC $LXC_ID"
"$SSH_BIN" -p "$SSH_PORT" "$PROXMOX_HOST" \
    "LXC_ID='$LXC_ID' REMOTE_DIR='$REMOTE_DIR' TAG='$TAG' APP_PORT='$APP_PORT' ARCHIVE='$ARCHIVE' SKIP_LOAD='$SKIP_LOAD' sh '$REMOTE_DIR/deploy-lxc.sh'"

# ---------------------------------------------------------------------------
# Optional probes (never fail the deploy: DNS / NPM may not be configured yet)
# ---------------------------------------------------------------------------
if [ "$SKIP_VERIFY" != "yes" ] && command -v curl >/dev/null 2>&1; then
    banner "Verification"
    printf '    LAN    %s/healthz ... ' "$LAN_URL"
    if curl -fsS --max-time 5 "$LAN_URL/healthz" >/dev/null 2>&1; then
        echo "OK"
    else
        echo "unreachable from this machine (fine if you are not on the LAN)"
    fi
    printf '    public %s/healthz ... ' "$PUBLIC_URL"
    if curl -fsS --max-time 10 "$PUBLIC_URL/healthz" >/dev/null 2>&1; then
        echo "OK"
    else
        echo "not reachable yet (Cloudflare route / NPM Proxy Host may be missing)"
    fi
fi

cat <<SUMMARY

    image tag     : $TAG
    archive       : dist/${ARCHIVE}
    LXC           : $LXC_ID  ($REMOTE_DIR)
    published port: $APP_PORT
    LAN           : $LAN_URL
    public        : $PUBLIC_URL

    First time only - Cloudflare and Nginx Proxy Manager:

      1. Cloudflare - Zero Trust > Networks > Tunnels > ${CLOUDFLARE_TUNNEL}
         > Add route > Published application
             Subdomain : $SUBDOMAIN
             Domain    : $DOMAIN
             Service   : http://${NPM_HOST}:80

      2. Nginx Proxy Manager (http://${NPM_HOST}:${NPM_ADMIN_PORT}) > Hosts > Proxy Hosts
             Domain Names          : $SUBDOMAIN.$DOMAIN
             Scheme                : http
             Forward Hostname / IP : $LXC_IP
             Forward Port          : $APP_PORT
             Block Common Exploits : on
         Advanced tab (required for video uploads - NPM defaults to 1 MB):
             client_max_body_size 0;
         SSL tab: Request a new certificate, Force SSL, HTTP/2, Save.
         Admin UI through the tunnel:
             ssh -p $SSH_PORT -L ${NPM_ADMIN_PORT}:${NPM_HOST}:${NPM_ADMIN_PORT} $PROXMOX_HOST

    Note: Cloudflare caps a request at 100 MB. The import page sends 4 MiB chunks so
    that is fine; the admin bulk importer sends one request per batch and needs the
    LAN URL for very large batches.

    Logs / restart / rollback (inside the LXC):
      pct enter $LXC_ID
      cd $REMOTE_DIR
      docker compose -f docker-compose-prod.yml logs -f
      docker compose -f docker-compose-prod.yml restart
      TAG=<previous-tag> docker compose -f docker-compose-prod.yml up -d
SUMMARY
