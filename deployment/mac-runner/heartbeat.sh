#!/bin/bash
# Says that this Mac is online, for .github/workflows/gallery-pick-mac-runner.yml: writes the time to a repository variable
# while GitHub reports the runner online. launchd runs it every two minutes, and not while the Mac sleeps, so the time goes
# stale by itself.
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
# shellcheck source=/dev/null
source "$here/config" # REPO, RUNNER_NAME, GH_ACCOUNT
export PATH="/opt/homebrew/bin:/usr/local/bin:$PATH"

GH_TOKEN=$(gh auth token --hostname github.com --user "$GH_ACCOUNT")
export GH_TOKEN

status=$(gh api "repos/$REPO/actions/runners?per_page=100" --jq ".runners[] | select(.name == \"$RUNNER_NAME\") | .status")
if [ "$status" = online ]; then
  gh variable set MAC_RUNNER_SEEN --repo "$REPO" --body "$(date +%s)" >/dev/null
fi
