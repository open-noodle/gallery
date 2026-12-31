#!/bin/bash
# Makes this Mac run the iOS workflows' jobs, each in a virtual machine of its own, or updates that. See README.md.
# Run it in a terminal: the first time it asks for the Mac's password, to install softnet as root.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
# shellcheck source=settings.sh disable=SC1091
source "$here/settings.sh"

DIR=$HOME/gallery-vm-runner
SERVICE=de.opennoodle.gallery-vm-runner
GH_ACCOUNT=${GH_ACCOUNT:-$(gh api user --jq .login)}
TRUSTED_ACTORS=${TRUSTED_ACTORS:-$GH_ACCOUNT}

[ "$(uname -sm)" = 'Darwin arm64' ] || { echo 'Needs a Mac with Apple silicon.' >&2; exit 1; }
(($(sw_vers -productVersion | cut -d. -f1) >= 26)) || { echo 'Needs macOS 26 or newer (softnet).' >&2; exit 1; }

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
fetch() { # <name> <version> <sha256>
  curl -fsSLo "$tmp/$1.tar.gz" "https://github.com/openai/$1/releases/download/$2/$1.tar.gz"
  echo "$3  $tmp/$1.tar.gz" | shasum -a 256 -c -
  mkdir "$tmp/$1"
  tar xzf "$tmp/$1.tar.gz" -C "$tmp/$1"
}

mkdir -p "$DIR"
if [ "$("$DIR/tart.app/Contents/MacOS/tart" --version 2>/dev/null)" != "$TART_VERSION" ]; then
  fetch tart "$TART_VERSION" "$TART_SHA256"
  rm -rf "$DIR/tart.app"
  mv "$tmp/tart/tart.app" "$DIR/"
fi
if ! softnet_ok || [[ "$("$SOFTNET_DIR/softnet" --version)" != "softnet $SOFTNET_VERSION"* ]]; then
  fetch softnet "$SOFTNET_VERSION" "$SOFTNET_SHA256"
  echo 'softnet needs root to make the network of a VM; it drops that right before the VM starts.'
  sudo install -d -o root -g wheel -m 755 "$SOFTNET_DIR"
  sudo install -o root -g wheel -m 4755 "$tmp/softnet/softnet" "$SOFTNET_DIR/softnet"
fi

install -m 755 "$here/settings.sh" "$here/runner.sh" "$here/job-started.sh" "$here/mac-runner.sh" "$DIR/"
{
  printf 'GH_ACCOUNT=%q\n' "$GH_ACCOUNT"
  printf 'TRUSTED_ACTORS=%q\n' "$TRUSTED_ACTORS"
} >"$DIR/config"

# gallery-base stays until settings.sh names another image or runner.
made_from=$(shasum -a 256 "$here/build-image.sh" "$here/settings.sh" | shasum -a 256)
if [ "$(cat "$DIR/made-from" 2>/dev/null)" != "$made_from" ]; then
  "$here/build-image.sh"
  echo "$made_from" >"$DIR/made-from"
fi

plist=$HOME/Library/LaunchAgents/$SERVICE.plist
cat >"$plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>$SERVICE</string>
  <key>ProgramArguments</key><array><string>$DIR/runner.sh</string></array>
  <key>RunAtLoad</key><true/>
  <key>KeepAlive</key><true/>
  <key>ThrottleInterval</key><integer>60</integer>
  <key>ExitTimeOut</key><integer>30</integer>
  <key>ProcessType</key><string>Interactive</string>
  <key>StandardErrorPath</key><string>$DIR/errors.log</string>
</dict>
</plist>
PLIST
launchctl bootout "gui/$UID/$SERVICE" 2>/dev/null || true
until ! launchctl print "gui/$UID/$SERVICE" >/dev/null 2>&1; do sleep 1; done
launchctl enable "gui/$UID/$SERVICE"
launchctl bootstrap "gui/$UID" "$plist"
echo "This Mac runs the iOS jobs of: $TRUSTED_ACTORS"
