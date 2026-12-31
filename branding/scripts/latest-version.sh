#!/usr/bin/env bash
# The newest Gallery release, e.g. 6.0.1: the tag "Release Gallery Server" makes. Both native apps carry it as their version unless
# a release is given its own, and compare it with their server's. Immich's tags are in here too, and are lower.
# 0.0.0 in a checkout without tags, as CI's, whose builds nobody is given.
set -euo pipefail
tags=$(git -C "$(dirname "$0")" tag --list 'v*' --sort=-v:refname)
version=$(grep -m1 -E '^v[0-9]+\.[0-9]+\.[0-9]+$' <<<"$tags" || true)
version=${version#v}
echo "${version:-0.0.0}"
