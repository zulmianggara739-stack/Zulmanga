#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
export UNSIGNED=1
export ANDROID_SDK="${ANDROID_HOME:-$HOME/workspace/tools/android-sdk}"
export EXT_TOOLS="${EXT_TOOLS:-$HOME/workspace/zulmanga/extensions/tools}"
bash build.sh

# Publish the signed APK (committed base64 under release/) into the repo
# at store/apk/ so the Zulmeo Extensions store can serve it via the
# jsDelivr CDN (github.com release downloads are blocked/slow on some
# ISPs, same as raw.githubusercontent.com was for the store index).
# Only store/apk/** is committed, which does not retrigger this workflow
# (it triggers on extensions/** only).
if [ "${GITHUB_ACTIONS:-}" = "true" ] && [ -n "${GITHUB_WORKSPACE:-}" ]; then
  shopt -s nullglob
  mkdir -p "$GITHUB_WORKSPACE/store/apk"
  for b64 in "$GITHUB_WORKSPACE"/extensions/doujindesu/release/*.apk.b64; do
    apk="$(basename "${b64%.b64}")"
    base64 -d "$b64" > "$GITHUB_WORKSPACE/store/apk/$apk"
    ls -la "$GITHUB_WORKSPACE/store/apk/$apk"
  done
  # Mark APKs binary so Git does not strip CRLF bytes inside them
  # (repo-wide text=auto corrupted the first published APK by 18 bytes).
  printf '*.apk binary\n' > "$GITHUB_WORKSPACE/store/apk/.gitattributes"
  cd "$GITHUB_WORKSPACE"
  git config user.name "zulmeo-ci"
  git config user.email "zulmeo-ci@users.noreply.github.com"
  git add store/apk
  if ! git diff --cached --quiet; then
    git commit -m "Publish signed extension APK to store/apk for CDN serving [skip ci]"
    git push origin HEAD:main
  else
    echo "store/apk already up to date"
  fi
fi
