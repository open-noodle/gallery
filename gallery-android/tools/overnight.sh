#!/usr/bin/env bash
# A night on battery: docs/overnight.md. tools/overnight.sh prepare|status|collect|clean [SERIAL] [--network] [--hours N] [--photos N]
set -euo pipefail
cd "$(dirname "$0")/.."
export ANDROID_HOME="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"
exec python3 tools/overnight.py "$@"
