#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
export UNSIGNED=1
export ANDROID_SDK="${ANDROID_HOME:-$HOME/workspace/tools/android-sdk}"
export EXT_TOOLS="${EXT_TOOLS:-$HOME/workspace/zulmanga/extensions/tools}"
bash build.sh
