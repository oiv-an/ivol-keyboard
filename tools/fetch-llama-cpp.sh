#!/bin/sh
# Downloads the llama.cpp sources used for on-device Hy-MT2 translation.
# Both trees are pinned to one commit and are not committed to this repository:
#   llama.cpp       - official release, runs the full model (Q4_K_M)
#   llama.cpp-2bit  - PR #19357 (2-bit kernels, not merged upstream), runs only the light model
#
# Usage: ./tools/fetch-llama-cpp.sh
set -eu

ROOT=$(cd "$(dirname "$0")/.." && pwd)

fetch() { # name commit url
    DEST="${ROOT}/third_party/$1"
    if [ -d "${DEST}/.git" ] && [ "$(git -C "${DEST}" rev-parse --verify -q HEAD 2>/dev/null || true)" = "$2" ]; then
        echo "$1 already present in third_party/"
        return
    fi
    echo "Downloading $1 ..."
    rm -rf "${DEST}"
    mkdir -p "${DEST}"
    git init -q "${DEST}"
    git -C "${DEST}" fetch -q --depth 1 "$3" "$2"
    git -C "${DEST}" -c advice.detachedHead=false checkout -q FETCH_HEAD
    echo "Saved to third_party/$1"
}

fetch llama.cpp 7b923e60af99239b876f33c192b736623ab573cf https://github.com/ggml-org/llama.cpp.git # v1.2.0
fetch llama.cpp-2bit 2af64dd00a6689a7bfaf69b4768a944d0ec6bade https://github.com/chaxu01/llama.cpp.git
