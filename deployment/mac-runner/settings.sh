# Read by install.sh, build-image.sh and runner.sh.
# shellcheck shell=bash disable=SC2034
REPO=open-noodle/gallery
LABEL=gallery-mac

TART_VERSION=2.43.0
TART_SHA256=5816bc7d7c292bea1255a0f6a394d3765b07fe776ed899cf8e8de4459a2c1411
SOFTNET_VERSION=0.26.0
SOFTNET_SHA256=8469759f9cdfaaba52a150b629877985129308461702bc074c3ad7727837db82
ACTIONS_RUNNER_VERSION=2.339.1
ACTIONS_RUNNER_SHA256=7858ee3f0b31047857e4d2a5ab1858ac57dc585152033cc3c806434376826962

# macOS 27 with Xcode 27.3 (tag 27.3), by digest: a tag can be moved.
IMAGE=ghcr.io/cirruslabs/macos-golden-gate-xcode@sha256:94b7a957fc748b3e0a8c70a13f51bd81500cd7114b08669525b50446275fc896

# softnet has to be root's own to make the VM's network, so it is outside the home folder.
SOFTNET_DIR=/usr/local/libexec/gallery-runner

# The VM reaches public addresses only. softnet drops IPv6 and private IPv4 by itself; this adds the Mac (@host), and says
# the local ranges and Tailscale's (100.64.0.0/10) outright. The VM asks a public resolver (build-image.sh), so it needs
# no DNS from the Mac.
NET_BLOCK='@host,10.0.0.0/8,100.64.0.0/10,127.0.0.0/8,169.254.0.0/16,172.16.0.0/12,192.168.0.0/16,224.0.0.0/4'
DNS_SERVERS='1.1.1.1 9.9.9.9'

# No shared folders (--dir), clipboard, sound, USB or window.
VM_FLAGS=(--no-graphics --no-audio --no-clipboard --no-usb-accessories --net-softnet "--net-softnet-block=$NET_BLOCK")

# tart starts the softnet it finds first in PATH.
export PATH="$SOFTNET_DIR:/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin"
export TART_HOME="$HOME/gallery-vm-runner/tart" TART_NO_AUTO_PRUNE=1

tart() {
  "$HOME/gallery-vm-runner/tart.app/Contents/MacOS/tart" "$@"
}

# softnet is what keeps a job off the local network: it must be the pinned one, and only root may change it.
softnet_ok() {
  [ "$(stat -f '%Su %Mp%Lp' "$SOFTNET_DIR/softnet" 2>/dev/null)" = 'root 4755' ] &&
    [ "$(stat -f '%Su %Mp%Lp' "$SOFTNET_DIR" 2>/dev/null)" = 'root 0755' ]
}

# Waits until a VM answers: wait_for_vm <name> <seconds>
wait_for_vm() {
  local end=$((SECONDS + $2))
  until tart exec "$1" true >/dev/null 2>&1; do
    ((SECONDS < end)) || return 1
    sleep 1
  done
}

delete_vm() {
  tart stop --timeout 5 "$1" >/dev/null 2>&1 || true
  tart delete "$1" >/dev/null 2>&1 || true
}
