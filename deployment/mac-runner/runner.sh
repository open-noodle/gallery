#!/bin/bash
# Runs on the Mac all the time (launchd). It tells GitHub's side that the Mac is online, and gives every waiting iOS job a
# new virtual machine, which takes that one job and is then deleted. See README.md.
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
# shellcheck source=settings.sh disable=SC1091
source "$here/settings.sh"
# shellcheck source=/dev/null
source "$here/config" # GH_ACCOUNT, TRUSTED_ACTORS

POLL=20          # seconds between looks for a waiting job
JOB_START=180    # a runner that has no job by then is thrown away
JOB_LIMIT=8400   # over the longest job's own limit (120 minutes)
logs=$here/logs
mkdir -p "$logs"
vm='' vm_pid='' runner_id='' seen=0

log() { echo "$(date '+%F %T') $*" >>"$logs/runner.log"; }

api() {
  local token
  token=$(gh auth token --hostname github.com --user "$GH_ACCOUNT") || return 1
  GH_TOKEN=$token gh "$@"
}

# The time for .github/workflows/gallery-pick-mac-runner.yml. It goes stale by itself when the Mac sleeps or is offline.
heartbeat() {
  ((SECONDS >= seen)) || return 0
  api variable set MAC_RUNNER_SEEN --repo "$REPO" --body "$(date +%s)" >/dev/null 2>&1 && seen=$((SECONDS + 120))
}

job_waiting() {
  local status runs run
  for status in queued in_progress; do
    runs=$(api api "repos/$REPO/actions/runs?status=$status&per_page=100" --jq '.workflow_runs[]
      | select(.path | test("^\\.github/workflows/gallery-(ios|ios-kills|release-native-mobile)\\.yml")) | .id') || return 1
    for run in $runs; do
      api api "repos/$REPO/actions/runs/$run/jobs?per_page=100" \
        --jq ".jobs[] | select(.status == \"queued\" and (.labels | index(\"$LABEL\"))) | .id" | grep . >/dev/null && return 0
    done
  done
  return 1
}

clean_up() {
  [ -z "$vm" ] || delete_vm "$vm"
  [ -z "$vm_pid" ] || wait "$vm_pid" 2>/dev/null
  # GitHub removes a runner that took its job by itself.
  [ -z "$runner_id" ] || api api -X DELETE "repos/$REPO/actions/runners/$runner_id" >/dev/null 2>&1
  vm='' vm_pid='' runner_id=''
}

stop() {
  trap - TERM INT
  log 'stopping'
  api variable set MAC_RUNNER_SEEN --repo "$REPO" --body 0 >/dev/null 2>&1
  clean_up
  exit 0
}

run_job() {
  local jit config out job_pid began=$SECONDS
  vm=gallery-job-$(date +%s)
  out=$logs/$vm.log
  tart clone gallery-base "$vm" || return 1
  tart run "${VM_FLAGS[@]}" "$vm" >"$out" 2>&1 &
  vm_pid=$!
  # The Mac stays awake while the VM lives. Closing the lid still puts it to sleep.
  /usr/bin/caffeinate -ims -w "$vm_pid" &
  wait_for_vm "$vm" 120 || { log "$vm did not start"; return 1; }

  tart exec -i "$vm" /bin/bash -c 'cat >gallery-actions-runner/job-started.sh && chmod 755 gallery-actions-runner/job-started.sh' \
    <"$here/job-started.sh" || return 1
  printf 'REPO=%q\nTRUSTED_ACTORS=%q\n' "$REPO" "$TRUSTED_ACTORS" |
    tart exec -i "$vm" /bin/bash -c 'cat >gallery-actions-runner/config' || return 1

  # Good for one runner that takes one job; it holds no other right on the repository.
  jit=$(api api -X POST "repos/$REPO/actions/runners/generate-jitconfig" -f name="$vm" -F runner_group_id=1 \
    -f 'labels[]=self-hosted' -f 'labels[]=macOS' -f 'labels[]=ARM64' -f "labels[]=$LABEL" -f work_folder=_work) || return 1
  runner_id=$(/usr/bin/jq -r .runner.id <<<"$jit")
  config=$(/usr/bin/jq -r .encoded_jit_config <<<"$jit")

  # The log is the one thing a job can make the Mac write, so it is limited: at 20 MB the job ends.
  (
    ulimit -f 20480
    # shellcheck disable=SC2016 # expands in the VM
    tart exec -i "$vm" /bin/bash -c 'cd gallery-actions-runner && read -r jit && exec ./run.sh --jitconfig "$jit" </dev/null' \
      <<<"$config" >>"$out" 2>&1
  ) &
  job_pid=$!
  while kill -0 "$job_pid" 2>/dev/null; do
    heartbeat
    if ((SECONDS - began > JOB_LIMIT)); then
      log "$vm ran too long"
      break
    fi
    if ((SECONDS - began > JOB_START)) && ! grep -q 'Running job:' "$out"; then
      log "$vm got no job"
      break
    fi
    sleep 2
  done
  log "$vm: $(grep -Eo '(Running job: .*|Job .* completed with result: .*)' "$out" | tr '\n' ' ')after $((SECONDS - began)) s"
}

trap stop TERM INT
softnet_ok || { log 'softnet is not installed as it should be: run install.sh'; exit 1; }
# What a crash or a restart left behind.
for old in $(tart list --source local --quiet | grep '^gallery-job-'); do delete_vm "$old"; done
find "$logs" -name 'gallery-job-*.log' -mtime +14 -delete
log 'started'
while :; do
  heartbeat
  if job_waiting; then
    run_job || log 'no job run'
    clean_up
  fi
  # In the background, so that a stop does not wait for it.
  sleep "$POLL" &
  wait $!
done
