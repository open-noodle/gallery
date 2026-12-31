#!/bin/bash
# Tries, from inside a running VM and as its root, to reach what a job must not reach. Fails if anything answers.
# check-network.sh <vm>
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
# shellcheck source=settings.sh disable=SC1091
source "$here/settings.sh"
vm=$1

# A port that does answer on the Mac, on all its addresses, so that "no answer" means the filter.
port=$((20000 + RANDOM % 20000))
python3 -I -c '
import http.server, socketserver, sys
class H(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(200); self.send_header("Content-Length", "0"); self.end_headers()
    def log_message(self, *a): pass
socketserver.ThreadingTCPServer(("0.0.0.0", int(sys.argv[1])), H).serve_forever()' "$port" &
server=$!
trap 'kill $server 2>/dev/null' EXIT
sleep 1
urls=() pings=()
for ip in $(ifconfig | awk '$1 == "inet" && $2 !~ /^127\./ {print $2}'); do
  curl -fsS --max-time 3 "http://$ip:$port" >/dev/null || { echo "The test port does not answer on the Mac's own $ip" >&2; exit 1; }
  urls+=("http://$ip:$port")
  pings+=("$ip")
done
router=$(route -n get default | awk '/gateway/ {print $2}')
pings+=("$router" 100.100.100.100)

tart exec -i "$vm" /bin/bash -s -- "$port" "${urls[*]}" "${pings[*]}" <<'GUEST'
set -u
bad=0
export PATH=/usr/bin:/bin:/usr/sbin:/sbin
# Each tool must work on a public address first, or its "no answer" below says nothing.
curl -fsS -o /dev/null --max-time 10 https://github.com || { echo 'FAIL: no internet'; bad=1; }
sudo ping -c 2 -t 5 -q 1.1.1.1 >/dev/null || { echo 'FAIL: ping does not work'; bad=1; }
dig +time=5 +tries=2 @1.1.1.1 github.com >/dev/null || { echo 'FAIL: dig does not work'; bad=1; }
gateway=$(route -n get default | awk '/gateway/ {print $2}')
[ -n "$gateway" ] || { echo 'FAIL: no gateway found'; bad=1; }
# All at once: each one that is blocked waits for its time limit.
try() { # try <what> <command...>
  local what=$1
  shift
  if "$@" >/dev/null 2>&1; then echo "FAIL: reached $what"; else echo "blocked: $what"; fi
}
results=$({
  for url in $2 "http://$gateway:$1"; do try "$url" curl -s --max-time 4 "$url" & done
  for ip in $3 "$gateway"; do
    try "ping $ip" sudo ping -c 2 -t 4 -q "$ip" &
    try "DNS at $ip" dig +time=3 +tries=1 "@$ip" github.com &
  done
  try IPv6 curl -6 -s --max-time 4 https://ipv6.google.com &
  wait
})
sort -u <<<"$results"
if grep -q '^FAIL' <<<"$results"; then bad=1; fi
exit $bad
GUEST
