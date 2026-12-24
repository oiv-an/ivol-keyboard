#!/bin/sh
# Downloads the llama.cpp sources used for on-device Hy-MT2 translation.
# The sources are pinned to one commit and are not committed to this repository.
#
# Usage: ./tools/fetch-llama-cpp.sh
set -eu

TAG="v1.2.0"
COMMIT="7b923e60af99239b876f33c192b736623ab573cf"
URL="https://github.com/ggml-org/llama.cpp.git"

ROOT=$(cd "$(dirname "$0")/.." && pwd)
DEST="${ROOT}/third_party/llama.cpp"

if [ "$(git -C "${DEST}" rev-parse --verify -q HEAD 2>/dev/null || true)" = "${COMMIT}" ] && [ -d "${DEST}/.git" ]; then
    echo "llama.cpp ${TAG} already present in third_party/"
    exit 0
fi

echo "Downloading llama.cpp ${TAG} ..."
rm -rf "${DEST}"
mkdir -p "${DEST}"
git init -q "${DEST}"
git -C "${DEST}" fetch -q --depth 1 "${URL}" "${COMMIT}"
git -C "${DEST}" -c advice.detachedHead=false checkout -q FETCH_HEAD
echo "Saved to third_party/llama.cpp"
