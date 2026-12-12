#!/usr/bin/env bash
#
# Writes the translations the app ships to <out>/: upstream's i18n/, folded with the Gallery overlay
# (i18n/gallery/merge.mjs) and branded. It runs patch_i18n() of branding/scripts/apply-branding.sh, the function the
# Flutter builds run, on a copy, so the two apps cannot drift and the working tree is not touched. On a tree that is
# branded already (CI ran apply-branding) it changes nothing.
#
#   gallery-android/tools/brand-i18n.sh <out>
#
set -euo pipefail

out="$1"
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
for tool in jq node; do
  command -v "$tool" >/dev/null || { echo "brand-i18n.sh needs $tool on the PATH" >&2; exit 1; }
done

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/i18n/gallery"
cp "$repo"/i18n/*.json "$work/i18n/"
# An already branded tree has no overlay left.
find "$repo/i18n/gallery" -maxdepth 1 \( -name '*.json' -o -name overrides.txt -o -name merge.mjs \) \
  -exec cp {} "$work/i18n/gallery/" \;

# Sourcing only defines functions and reads config (the script guards its main). FORK_VERSION keeps it from asking git.
FORK_VERSION=0.0.0
export FORK_VERSION
# shellcheck disable=SC1091
source "$repo/branding/scripts/apply-branding.sh"
# shellcheck disable=SC2034  # read by patch_i18n
REPO_ROOT="$work"
patch_i18n >/dev/null

rm -rf "$out"
mkdir -p "$out"
cp "$work"/i18n/*.json "$out/"
rm -f "$out/package.json" "$out/package-lock.json"
