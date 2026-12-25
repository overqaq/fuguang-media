#!/usr/bin/env bash
# Idempotent installer for the crowd latency report service (Ubuntu 22.04).
#
# What it does:
#   * installs only missing apt packages
#   * creates the service user + data dir
#   * downloads + sha256-verifies the pinned free QQWry database
#   * syncs app code, creates the venv, installs pinned deps only when they change
#   * installs systemd units / nginx configs, showing a diff and keeping a
#     timestamped backup before replacing any file that differs
#   * enables nginx, ufw port 80, the daily retention timer, restarts the service
#
# Safe to re-run.  Run as root:  sudo bash server/crowd_latency/deploy/install.sh
set -euo pipefail

APP_NAME="crowd-latency"
SERVICE_USER="crowdlatency"
APP_DIR="/opt/crowd-latency"
DATA_DIR="/var/lib/crowd-latency"
DB_PATH="${DATA_DIR}/reports.db"
# Free QQWry database (metowolf mirror). Pinned version + sha256 so the
# download is reproducible; the file itself never enters git.
QQWRY_VERSION="20261202"
QQWRY_URL="https://github.com/metowolf/qqwry.dat/releases/download/${QQWRY_VERSION}/qqwry.dat"
QQWRY_SHA256="238c818b1e1851b488103807ef7cd541b7bbd746e6cc4f41b09a626176cdcbdb"
GEOIP_PATH="${DATA_DIR}/qqwry.dat"
SRC_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

log() { printf '[install] %s\n' "$*"; }
die() { printf '[install] ERROR: %s\n' "$*" >&2; exit 1; }

[ "$(id -u)" -eq 0 ] || die "must run as root"
# shellcheck disable=SC1091
. /etc/os-release
[ "${ID:-}" = "ubuntu" ] || log "warning: written for Ubuntu 22.04, found ${PRETTY_NAME:-unknown}"

export DEBIAN_FRONTEND=noninteractive
apt-get update -qq

ensure_pkg() {
    if dpkg -s "$1" >/dev/null 2>&1; then
        log "package present: $1"
    else
        log "installing package: $1"
        apt-get install -y --no-install-recommends "$1"
    fi
}

for pkg in python3 python3-venv python3-pip nginx sqlite3 curl; do
    ensure_pkg "$pkg"
done

if ! id -u "$SERVICE_USER" >/dev/null 2>&1; then
    log "creating system user: $SERVICE_USER"
    useradd --system --home-dir "$DATA_DIR" --shell /usr/sbin/nologin "$SERVICE_USER"
fi

install -d -m 755 "$APP_DIR"
install -d -m 750 -o "$SERVICE_USER" -g "$SERVICE_USER" "$DATA_DIR"

fetch_geoip() {
    local actual tmp
    if [ -f "$GEOIP_PATH" ]; then
        actual="$(sha256sum "$GEOIP_PATH" | cut -d' ' -f1)"
        if [ "$actual" = "$QQWRY_SHA256" ]; then
            log "GeoIP database present, sha256 ok ($(du -h "$GEOIP_PATH" | cut -f1))"
            return 0
        fi
        log "GeoIP database checksum mismatch, re-downloading"
    fi
    tmp="${GEOIP_PATH}.download.$$"
    log "downloading QQWry ${QQWRY_VERSION} -> ${GEOIP_PATH}"
    if ! curl -fsSL --retry 3 --connect-timeout 15 -o "$tmp" "$QQWRY_URL"; then
        rm -f "$tmp"
        die "failed to download GeoIP database from $QQWRY_URL"
    fi
    actual="$(sha256sum "$tmp" | cut -d' ' -f1)"
    if [ "$actual" != "$QQWRY_SHA256" ]; then
        rm -f "$tmp"
        die "GeoIP checksum mismatch: expected $QQWRY_SHA256, got $actual"
    fi
    mv "$tmp" "$GEOIP_PATH"
    log "GeoIP database downloaded and verified ($actual)"
}

fetch_geoip
chown "$SERVICE_USER:$SERVICE_USER" "$GEOIP_PATH"
chmod 644 "$GEOIP_PATH"

log "syncing application code -> $APP_DIR/app"
rm -rf "$APP_DIR/app"
cp -a "$SRC_DIR/app" "$APP_DIR/app"
find "$APP_DIR/app" -name '__pycache__' -type d -prune -exec rm -rf {} + 2>/dev/null || true
chown -R root:root "$APP_DIR/app"
chmod -R a+rX "$APP_DIR/app"

if [ ! -x "$APP_DIR/venv/bin/python" ]; then
    log "creating virtualenv"
    python3 -m venv "$APP_DIR/venv"
fi

REQ_HASH="$(sha256sum "$SRC_DIR/requirements.txt" | cut -d' ' -f1)"
REQ_MARK="$APP_DIR/venv/.requirements.sha256"
if [ "$(cat "$REQ_MARK" 2>/dev/null || true)" != "$REQ_HASH" ]; then
    log "installing python requirements (hash changed)"
    "$APP_DIR/venv/bin/pip" install --no-cache-dir -r "$SRC_DIR/requirements.txt"
    printf '%s\n' "$REQ_HASH" >"$REQ_MARK"
else
    log "python requirements unchanged, skipping pip install"
fi

install_managed() {
    local src="$1" dst="$2" mode="${3:-644}"
    install -d -m 755 "$(dirname "$dst")"
    if [ -f "$dst" ] && ! cmp -s "$src" "$dst"; then
        local backup="${dst}.bak.$(date +%Y%m%d%H%M%S)"
        log "managed file differs, diff follows; backup -> $backup"
        diff -u "$dst" "$src" || true
        cp -a "$dst" "$backup"
    fi
    install -m "$mode" "$src" "$dst"
}

install_managed "$SRC_DIR/deploy/crowd-latency.service" \
    "/etc/systemd/system/${APP_NAME}.service" 644
install_managed "$SRC_DIR/deploy/crowd-latency-cleanup.service" \
    "/etc/systemd/system/${APP_NAME}-cleanup.service" 644
install_managed "$SRC_DIR/deploy/crowd-latency-cleanup.timer" \
    "/etc/systemd/system/${APP_NAME}-cleanup.timer" 644
# deploy zone-sync (2026-12-11): the repo limit file is the single-source
# equivalent of everything production previously spread across
# crowd-latency-limit{,-l2a,-vod}.conf -- 6 limit_req_zone blocks plus the
# map $http_x_crowd_key $crowd_key_bucket block in ONE file.  Installing it to
# conf.d/crowd-latency-limit.conf keeps a fresh machine nginx -t clean (the
# crowd_key zone needs the map in the same file).
install_managed "$SRC_DIR/deploy/nginx-crowd-latency-limit.conf" \
    "/etc/nginx/conf.d/${APP_NAME}-limit.conf" 644
install_managed "$SRC_DIR/deploy/nginx-crowd-latency.conf" \
    "/etc/nginx/sites-available/${APP_NAME}.conf" 644

ln -sfn "/etc/nginx/sites-available/${APP_NAME}.conf" \
    "/etc/nginx/sites-enabled/${APP_NAME}.conf"
if [ -e /etc/nginx/sites-enabled/default ]; then
    log "disabling stock nginx default site (file kept in sites-available)"
    rm -f /etc/nginx/sites-enabled/default
fi

log "validating nginx config"
nginx -t
systemctl enable --now nginx >/dev/null
systemctl reload nginx

log "starting ${APP_NAME}.service"
systemctl daemon-reload
systemctl enable "${APP_NAME}.service" >/dev/null
systemctl restart "${APP_NAME}.service"
systemctl enable --now "${APP_NAME}-cleanup.timer" >/dev/null

if command -v ufw >/dev/null 2>&1 && ufw status | grep -q 'Status: active'; then
    if ufw status | grep -qE '^80/tcp[[:space:]]+ALLOW'; then
        log "ufw already allows 80/tcp"
    else
        log "ufw allow 80/tcp"
        ufw allow 80/tcp
    fi
fi

log "waiting for service health"
for _ in $(seq 1 20); do
    if curl -fsS http://127.0.0.1:8000/healthz >/dev/null 2>&1; then
        break
    fi
    sleep 0.5
done
curl -fsS http://127.0.0.1:8000/healthz && printf '\n'
curl -fsS http://127.0.0.1/healthz && printf '\n'

log "service RSS: $(systemctl show -p MemoryCurrent --value "${APP_NAME}.service") bytes"
log "database: $DB_PATH"
log "done. rollback steps: server/crowd_latency/README.md"
