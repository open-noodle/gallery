#!/bin/bash
# Makes this Mac a GitHub Actions runner for the iOS workflows, or updates it. See README.md.
set -euo pipefail

REPO=${REPO:-open-noodle/gallery}
RUNNER_DIR=${RUNNER_DIR:-$HOME/actions-runner-gallery}
RUNNER_NAME=${RUNNER_NAME:-macbook}
GH_ACCOUNT=${GH_ACCOUNT:-$(gh api user --jq .login)}
TRUSTED_ACTORS=${TRUSTED_ACTORS:-$GH_ACCOUNT}
VERSION=2.339.1
SHA256=7858ee3f0b31047857e4d2a5ab1858ac57dc585152033cc3c806434376826962
HEARTBEAT=de.opennoodle.gallery-runner-heartbeat

[ "$(uname -sm)" = 'Darwin arm64' ] || { echo 'Needs a Mac with Apple silicon.' >&2; exit 1; }
xcodebuild -version | grep '^Xcode 27' >/dev/null || { echo 'Needs Xcode 27 as the selected Xcode.' >&2; exit 1; }

here=$(cd "$(dirname "$0")" && pwd)
guard="$RUNNER_DIR/guard"
mkdir -p "$guard"
install -m 755 "$here/job-started.sh" "$here/heartbeat.sh" "$guard/"
{
  printf 'REPO=%q\n' "$REPO"
  printf 'RUNNER_NAME=%q\n' "$RUNNER_NAME"
  printf 'GH_ACCOUNT=%q\n' "$GH_ACCOUNT"
  printf 'TRUSTED_ACTORS=%q\n' "$TRUSTED_ACTORS"
} >"$guard/config"

cd "$RUNNER_DIR"
if [ ! -x config.sh ]; then
  curl -fsSLo runner.tar.gz \
    "https://github.com/actions/runner/releases/download/v$VERSION/actions-runner-osx-arm64-$VERSION.tar.gz"
  echo "$SHA256  runner.tar.gz" | shasum -a 256 -c -
  tar xzf runner.tar.gz
  rm runner.tar.gz
fi

# Before the runner is registered, so it never takes a job without the guard.
cat >.env <<ENV
LANG=en_US.UTF-8
ACTIONS_RUNNER_HOOK_JOB_STARTED=$guard/job-started.sh
ENV

if [ ! -f .runner ]; then
  token=$(gh api -X POST "repos/$REPO/actions/runners/registration-token" --jq .token)
  ./config.sh --unattended --replace --url "https://github.com/$REPO" --token "$token" \
    --name "$RUNNER_NAME" --labels gallery-mac --work _work
fi

# Jobs get this PATH, not that of the shell config.sh ran in.
echo '/opt/homebrew/bin:/opt/homebrew/sbin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin' >.path

[ -f .service ] || ./svc.sh install
./svc.sh stop >/dev/null 2>&1 || true
# The service's file asks for a security session of its own, where the login keychain is locked and codesign fails with
# errSecInternalComponent. Without it the runner is in the user's session.
plutil -remove SessionCreate "$(cat .service)" 2>/dev/null || true
./svc.sh start

plist="$HOME/Library/LaunchAgents/$HEARTBEAT.plist"
cat >"$plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>$HEARTBEAT</string>
  <key>ProgramArguments</key><array><string>$guard/heartbeat.sh</string></array>
  <key>RunAtLoad</key><true/>
  <key>StartInterval</key><integer>120</integer>
  <key>StandardErrorPath</key><string>$guard/heartbeat.log</string>
</dict>
</plist>
PLIST
launchctl bootout "gui/$UID/$HEARTBEAT" 2>/dev/null || true
launchctl bootstrap "gui/$UID" "$plist"
echo "Runner $RUNNER_NAME is installed in $RUNNER_DIR, for jobs of: $TRUSTED_ACTORS"
