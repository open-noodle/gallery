#!/bin/bash
# Runs on the Mac before every job (ACTIONS_RUNNER_HOOK_JOB_STARTED). The Mac is somebody's own computer and jobs run as
# their user, so this decides what may run on it. It is installed outside the checkout: a pull request can point any
# workflow at this runner, but it cannot change this file.
#
# A refusal kills the runner's worker instead of only failing: after a failed hook, steps with `if: always()` still run.
set -uo pipefail

here=$(cd "$(dirname "$0")" && pwd)
# shellcheck source=/dev/null
source "$here/config" # REPO, TRUSTED_ACTORS

worker=$PPID
while [ "${worker:-0}" -gt 1 ] && [[ "$(ps -o comm= -p "$worker")" != *Runner.Worker ]]; do
  worker=$(ps -o ppid= -p "$worker" | tr -d ' ')
done

refuse() {
  echo "::error::This Mac does not take this job: $1"
  echo "$(date '+%F %T') refused ${GITHUB_WORKFLOW_REF:-?} run ${GITHUB_RUN_ID:-?} by ${GITHUB_ACTOR:-?}: $1" >>"$here/jobs.log"
  if [ "${worker:-0}" -gt 1 ]; then
    sleep 1
    kill -9 "$worker"
  fi
  exit 1
}

trusted() {
  [ -n "$1" ] && [[ " $TRUSTED_ACTORS " == *" $1 "* ]]
}

[ "${GITHUB_REPOSITORY:-}" = "$REPO" ] || refuse "repository ${GITHUB_REPOSITORY:-unknown}"

case "${GITHUB_WORKFLOW_REF:-}" in
  "$REPO/.github/workflows/gallery-ios.yml@"* | "$REPO/.github/workflows/gallery-ios-kills.yml@"*) ;;
  "$REPO/.github/workflows/gallery-release-native-mobile.yml@"*)
    # It gets the store secrets: never for a pull request.
    [ "${GITHUB_EVENT_NAME:-}" = workflow_dispatch ] || refuse "release by ${GITHUB_EVENT_NAME:-unknown}"
    ;;
  *) refuse "workflow ${GITHUB_WORKFLOW_REF:-unknown}" ;;
esac

case "${GITHUB_EVENT_NAME:-}" in
  schedule)
    # Runs main as it is; its actor is whoever last touched the cron line.
    [ "${GITHUB_REF:-}" = refs/heads/main ] || refuse "schedule on ${GITHUB_REF:-unknown}"
    ;;
  workflow_dispatch)
    trusted "${GITHUB_ACTOR:-}" || refuse "started by ${GITHUB_ACTOR:-unknown}"
    trusted "${GITHUB_TRIGGERING_ACTOR:-}" || refuse "re-run by ${GITHUB_TRIGGERING_ACTOR:-unknown}"
    ;;
  pull_request)
    head=$(/usr/bin/jq -r '.pull_request.head.repo.full_name // ""' "$GITHUB_EVENT_PATH") || refuse 'unreadable event'
    author=$(/usr/bin/jq -r '.pull_request.user.login // ""' "$GITHUB_EVENT_PATH") || refuse 'unreadable event'
    [ "$head" = "$REPO" ] || refuse "pull request from ${head:-a deleted fork}"
    trusted "$author" || refuse "pull request by ${author:-unknown}"
    trusted "${GITHUB_ACTOR:-}" || refuse "pushed by ${GITHUB_ACTOR:-unknown}"
    trusted "${GITHUB_TRIGGERING_ACTOR:-}" || refuse "re-run by ${GITHUB_TRIGGERING_ACTOR:-unknown}"
    ;;
  *) refuse "event ${GITHUB_EVENT_NAME:-unknown}" ;;
esac

# No idle sleep while the job runs. Closing the lid still sleeps the Mac.
if [ "${worker:-0}" -gt 1 ]; then
  /usr/bin/caffeinate -ims -w "$worker" </dev/null >/dev/null 2>&1 &
fi
echo "$(date '+%F %T') accepted ${GITHUB_WORKFLOW_REF} run ${GITHUB_RUN_ID:-?} by ${GITHUB_ACTOR:-?}" >>"$here/jobs.log"
echo 'This Mac takes the job.'
