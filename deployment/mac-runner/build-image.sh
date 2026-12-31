#!/bin/bash
# Makes the VM every job starts from: the pinned image with the Actions runner and the job check added. See README.md.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
# shellcheck source=settings.sh disable=SC1091
source "$here/settings.sh"
softnet_ok || { echo "softnet is not installed: run install.sh" >&2; exit 1; }

VM=gallery-base
new=$VM-new
trap 'delete_vm "$new"; delete_vm "$new-check"' EXIT
delete_vm "$new"
delete_vm "$new-check"

# 70 GB the first time. More streams than tart's default of 4, which is slow on a line with some latency.
tart clone --concurrency 24 "${IMAGE_SOURCE:-$IMAGE}" "$new"
# Two thirds of the Mac's cores and a quarter of its memory.
tart set "$new" --cpu $(($(sysctl -n hw.ncpu) * 2 / 3)) --memory $(($(sysctl -n hw.memsize) / 1048576 / 4))

tart run "${VM_FLAGS[@]}" "$new" &
wait_for_vm "$new" 180 || { echo 'The VM did not start.' >&2; exit 1; }

tart exec -i "$new" /bin/bash -s -- "$DNS_SERVERS" "$ACTIONS_RUNNER_VERSION" "$ACTIONS_RUNNER_SHA256" <<'GUEST'
set -euo pipefail
read -ra dns <<<"$1"
networksetup -listallnetworkservices | tail -n +2 | while IFS= read -r service; do
  sudo networksetup -setdnsservers "$service" "${dns[@]}" </dev/null
done
for _ in $(seq 30); do curl -fsS -o /dev/null --max-time 5 https://github.com && break; sleep 1; done

runner=$HOME/gallery-actions-runner
mkdir -p "$runner"
cd "$runner"
curl -fsSLo runner.tar.gz "https://github.com/actions/runner/releases/download/v$2/actions-runner-osx-arm64-$2.tar.gz"
echo "$3  runner.tar.gz" | shasum -a 256 -c -
tar xzf runner.tar.gz
rm runner.tar.gz
cat >.env <<ENV
LANG=en_US.UTF-8
HOMEBREW_NO_AUTO_UPDATE=1
HOMEBREW_NO_INSTALL_CLEANUP=1
ACTIONS_RUNNER_HOOK_JOB_STARTED=$runner/job-started.sh
ENV
echo '/opt/homebrew/bin:/opt/homebrew/sbin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin' >.path

export PATH="/opt/homebrew/bin:$PATH" HOMEBREW_NO_AUTO_UPDATE=1
simulator=$(mktemp -d)
xcodebuild -downloadPlatform iOS -exportPath "$simulator" >/dev/null &
download=$!
brew install --quiet xcodegen webp
xcodebuild -version | grep '^Xcode 27'

# The image's iOS simulator is one macOS downloaded for that machine, and it is gone in a copy. An exported and imported
# one stays.
wait "$download" || [ $? -eq 70 ] # 70 also after a good export
for id in $(xcrun simctl runtime list -j | jq -r '.[] | select(.platformIdentifier == "com.apple.platform.iphonesimulator") | .identifier'); do
  sudo xcrun simctl runtime delete "$id"
done
for runtime in "$simulator"/*; do sudo xcodebuild -importPlatform "$runtime"; done
sudo rm -rf "$simulator"
sync
GUEST

tart exec "$new" sudo /sbin/shutdown -h now >/dev/null 2>&1 || true
wait

# What a job gets is a copy, so look there.
tart clone "$new" "$new-check"
tart run "${VM_FLAGS[@]}" "$new-check" &
wait_for_vm "$new-check" 180 || { echo 'A copy of the VM did not start.' >&2; exit 1; }
# shellcheck disable=SC2016 # expands in the VM
tart exec "$new-check" /bin/bash -c 'for _ in $(seq 30); do xcrun simctl list runtimes | grep "^iOS 27" && exit; sleep 2; done; exit 1' ||
  { echo 'A copy of the VM has no iOS 27 simulator.' >&2; exit 1; }
"$here/check-network.sh" "$new-check"
delete_vm "$new-check"
wait

delete_vm "$VM"
tart rename "$new" "$VM"
echo "The image is ready: $VM"
