#!/usr/bin/env bash
# Publishes the runtime bundles in dist/runtime-bundles/ as a GitHub release so the
# ORQEN app can download them on first run.
#
# Usage:
#   scripts/publish-runtime-release.sh                 # uses gh, tag runtime-2026.09.4
#   TAG=runtime-2026.09.5 scripts/publish-runtime-release.sh
#
# Requires: gh (logged in), the bundles already built, and dist/runtime-bundles/manifest.json
# describing exactly these files (names + sha256 must match, or the app rejects them).
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
BUNDLE_DIR="$ROOT_DIR/dist/runtime-bundles"
TAG="${TAG:-runtime-2026.09.4}"
REPO="${REPO:-EnJirad/Orqen-Harness}"

command -v gh >/dev/null || { echo "gh CLI is required" >&2; exit 1; }

[ -f "$BUNDLE_DIR/manifest.json" ] || { echo "Missing $BUNDLE_DIR/manifest.json" >&2; exit 1; }

shopt -s nullglob
files=("$BUNDLE_DIR"/*.tar.zst)
if [ ${#files[@]} -eq 0 ]; then
  echo "No .tar.zst bundles in $BUNDLE_DIR" >&2
  echo "Build them with the scripts in scripts/runtime-bundles/ first." >&2
  exit 1
fi

echo "Publishing ${#files[@]} bundle(s) to $REPO as release $TAG"
if gh release view "$TAG" --repo "$REPO" >/dev/null 2>&1; then
  echo "Release exists: uploading/overwriting assets"
  gh release upload "$TAG" "${files[@]}" --repo "$REPO" --clobber
else
  gh release create "$TAG" "${files[@]}" \
    --repo "$REPO" \
    --title "Runtime bundles $TAG" \
    --notes "ORQEN private development runtime ($TAG). Download-only release used by first-run setup."
fi

echo
echo "Done. Verify with:"
echo "  curl -sI https://github.com/$REPO/releases/latest/download/$(basename "${files[0]}") | head -1"
echo
echo "The app also resolves bundles from any release by asset name, so the exact tag does not matter."
