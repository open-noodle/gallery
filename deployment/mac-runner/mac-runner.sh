#!/bin/bash
# Turns this Mac's iOS runner on or off: mac-runner.sh on | off [--now] | status. See README.md.
# Off stays off after a restart of the Mac.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
# shellcheck source=settings.sh disable=SC1091
source "$here/settings.sh"

SERVICE=de.opennoodle.gallery-vm-runner
target=gui/$UID/$SERVICE

is_on() { launchctl print "$target" >/dev/null 2>&1; }

# The job in a machine right now, if any.
job() {
  local vm
  vm=$(tart list --source local --quiet | grep '^gallery-job-' | tail -1) || return 0
  sed -n 's/.*Running job: //p' "$HOME/gallery-vm-runner/logs/$vm.log" 2>/dev/null | tail -1 | grep . || echo 'a job that is starting'
}

status() {
  if ! is_on; then
    echo 'Off: new iOS jobs run on the hosted runner.'
    return
  fi
  local running
  running=$(job)
  echo "On: new iOS jobs run on this Mac. Now: ${running:-no job}."
}

case "${1:-status}" in
  on)
    launchctl enable "$target"
    is_on || launchctl bootstrap "gui/$UID" "$HOME/Library/LaunchAgents/$SERVICE.plist"
    status
    ;;
  off)
    running=$(job)
    if is_on && [ -n "$running" ] && [ "${2:-}" != --now ]; then
      echo "Still on: this Mac is running \"$running\". Try again when it is done, or stop it with: $0 off --now" >&2
      exit 1
    fi
    launchctl disable "$target"
    ! is_on || launchctl bootout "$target" 2>/dev/null || true
    for _ in $(seq 40); do is_on || break; sleep 1; done
    ! is_on || { echo 'The service did not stop.' >&2; exit 1; }
    status
    echo 'A job already sent to this Mac waits until it is on again; cancel the run and re-run all jobs to move it.'
    ;;
  status) status ;;
  *)
    echo "Usage: $0 on | off [--now] | status" >&2
    exit 2
    ;;
esac
