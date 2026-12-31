#!/usr/bin/env bash
# CI entry (workflow runs this file; no yml edit needed to add extensions).
# Builds every zulmeo extension unsigned as a sanity check, then publishes
# signed APKs (base64 under extensions/<slug>/release/) and icons to
# store/apk + store/icon for jsDelivr CDN serving.
set -euo pipefail
cd "$(dirname "$0")/.."   # extensions/
export UNSIGNED=1
export ANDROID_SDK="${ANDROID_HOME:-$HOME/workspace/tools/android-sdk}"
export EXT_TOOLS="${EXT_TOOLS:-$HOME/workspace/zulmanga/extensions/tools}"
for d in */; do
  slug="${d%/}"
  [ -f "$slug/build.sh" ] || continue
  echo "=== build $slug ==="
  (cd "$slug" && bash build.sh)
done

if [ "${GITHUB_ACTIONS:-}" = "true" ] && [ -n "${GITHUB_WORKSPACE:-}" ]; then
  shopt -s nullglob
  mkdir -p "$GITHUB_WORKSPACE/store/apk" "$GITHUB_WORKSPACE/store/icon"
  for b64 in "$GITHUB_WORKSPACE"/extensions/*/release/*.apk.b64; do
    apk="$(basename "${b64%.b64}")"
    base64 -d "$b64" > "$GITHUB_WORKSPACE/store/apk/$apk"
    ls -la "$GITHUB_WORKSPACE/store/apk/$apk"
  done
  for b64 in "$GITHUB_WORKSPACE"/extensions/*/icon/ic_launcher.png.b64; do
    slug="$(basename "$(dirname "$(dirname "$b64")")")"
    base64 -d "$b64" > "$GITHUB_WORKSPACE/store/icon/$slug.png"
  done
  printf '*.apk binary\n' > "$GITHUB_WORKSPACE/store/apk/.gitattributes"
  printf '*.png binary\n' > "$GITHUB_WORKSPACE/store/icon/.gitattributes"
  cd "$GITHUB_WORKSPACE"
  git config user.name "zulmeo-ci"
  git config user.email "zulmeo-ci@users.noreply.github.com"
  git add store/apk store/icon
  if ! git diff --cached --quiet; then
    git commit -m "Publish signed zulmeo extension APKs/icons to store for CDN [skip ci]"
    git push origin HEAD:main
  else
    echo "store/apk+icon already up to date"
  fi
fi
