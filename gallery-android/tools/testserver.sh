#!/usr/bin/env bash
#
# Throwaway servers for the native app's tests, each with its own database, cache, volumes and identity provider:
#
#   gallery   the current Gallery release                     http://127.0.0.1:24811   IdP :24821
#   old       a Gallery from before features.syncRequestTypes http://127.0.0.1:24812   IdP :24822
#   immich    stock Immich at the base version                http://127.0.0.1:24813   IdP :24823
#
#   testserver.sh up|down|stop|start|status|reverse [variant …]   (all variants when none is named)
#
# Two sessions on one machine do not share them: GNA_SET=name makes a set of its own and GNA_PORT_OFFSET=100 moves its ports.
#
# GNA_BIND=0.0.0.0 lets a phone on the same network reach the server (tools/overnight.sh): its passwords are known, so change them.
#
# "up" also creates the accounts below. "stop" and "start" take the server away and bring it back with its data. "reverse"
# makes the same addresses work on the emulator $ANDROID_SERIAL names, and lets its Chrome skip the welcome screens. "down" removes this script's projects and nothing else.
#
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PASSWORD=password
set_name="${GNA_SET:+-$GNA_SET}"
offset="${GNA_PORT_OFFSET:-0}"

config() {
  case "$1" in
    gallery) image="${GNA_GALLERY_IMAGE:-ghcr.io/open-noodle/gallery-server:v5.11.1}" port=$((24811 + offset)) idp=$((24821 + offset)) ;;
    old) image="${GNA_OLD_IMAGE:-ghcr.io/open-noodle/gallery-server:v5.2.0}" port=$((24812 + offset)) idp=$((24822 + offset)) ;;
    immich) image="${GNA_IMMICH_IMAGE:-ghcr.io/immich-app/immich-server:v3.4.2}" port=$((24813 + offset)) idp=$((24823 + offset)) ;;
    *) echo "unknown variant $1" >&2; exit 1 ;;
  esac
}

compose() {
  local variant="$1"; shift
  config "$variant"
  GNA_IMAGE="$image" GNA_PORT="$port" GNA_IDP_PORT="$idp" \
    docker compose -p "gna-testserver$set_name-$variant" -f "$here/testserver/compose.yml" "$@"
}

call() { # method path token [json]
  curl -fsS --max-time 20 -X "$1" "http://127.0.0.1:$port/api$2" \
    ${3:+-H "Authorization: Bearer $3"} ${4:+-H 'Content-Type: application/json' -d "$4"}
}

wait_up() {
  for _ in $(seq 1 180); do
    if call GET /server/ping '' >/dev/null 2>&1; then return; fi
    sleep 1
  done
  echo "$1 did not start" >&2
  exit 1
}

# alice is the administrator, bob an ordinary user, carol one whose password must be changed at the next sign-in.
seed() {
  if [ "$(call GET /server/config '' | jq .isInitialized)" = true ]; then return; fi
  call POST /auth/admin-sign-up '' "{\"email\":\"alice@test.local\",\"password\":\"$PASSWORD\",\"name\":\"Alice\"}" >/dev/null
  local token oauth
  token="$(call POST /auth/login '' "{\"email\":\"alice@test.local\",\"password\":\"$PASSWORD\"}" | jq -r .accessToken)"
  call POST /admin/users "$token" "{\"email\":\"bob@test.local\",\"password\":\"$PASSWORD\",\"name\":\"Bob\",\"shouldChangePassword\":false}" >/dev/null
  call POST /admin/users "$token" "{\"email\":\"carol@test.local\",\"password\":\"$PASSWORD\",\"name\":\"Carol\",\"shouldChangePassword\":true}" >/dev/null
  oauth="$(call GET /system-config "$token" | jq --arg issuer "http://127.0.0.1:$idp/.well-known/openid-configuration" '.oauth += {
    enabled: true, issuerUrl: $issuer, clientId: "gallery-native", clientSecret: "gallery-native-secret",
    buttonText: "Sign in with Test IdP", autoRegister: true, allowInsecureRequests: true }')"
  call PUT /system-config "$token" "$oauth" >/dev/null
}

action="${1:-}"
shift || true
[ $# -gt 0 ] || set -- gallery old immich
for variant in "$@"; do
  config "$variant"
  case "$action" in
    up)
      compose "$variant" up -d --quiet-pull
      wait_up "$variant"
      seed
      echo "$variant $(call GET /server/version '' | jq -r '"\(.major).\(.minor).\(.patch)"') http://127.0.0.1:$port"
      ;;
    down) compose "$variant" down -v --remove-orphans ;;
    stop) compose "$variant" stop -t 2 server ;;
    start) compose "$variant" start server && compose "$variant" restart -t 1 idp && wait_up "$variant" ;;
    status) compose "$variant" ps ;;
    reverse)
      adb="${ANDROID_HOME:?}/platform-tools/adb"
      "$adb" -s "${ANDROID_SERIAL:?}" reverse "tcp:$port" "tcp:$port" >/dev/null
      "$adb" -s "$ANDROID_SERIAL" reverse "tcp:$idp" "tcp:$idp" >/dev/null
      "$adb" -s "$ANDROID_SERIAL" shell "echo '_ --disable-fre --no-default-browser-check --no-first-run' > /data/local/tmp/chrome-command-line"
      "$adb" -s "$ANDROID_SERIAL" shell am set-debug-app --persistent com.android.chrome
      ;;
    *) echo "usage: testserver.sh up|down|stop|start|status|reverse [gallery|old|immich …]" >&2; exit 1 ;;
  esac
done
