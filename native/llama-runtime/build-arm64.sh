#!/usr/bin/env bash
set -euo pipefail

# Builds the pinned llama.cpp revision for Android arm64-v8a and copies the static
# libraries and public headers into .cache, mirroring native/telegram-tinyasr-probe.
# The app's CMake then links mtllama against libllama.a + libggml*.a.
readonly ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
readonly CACHE="$ROOT/.cache"
# This revision supports the hunyuan-dense architecture used by HY-MT, plus the
# greedy-decode and tokenizer APIs this wrapper uses. Pinned to keep the ABI stable.
readonly REVISION="7f6ead10de4fdc3ddd5028db4de6d1dd3d8694b2"
readonly API="${ANDROID_API_LEVEL:-26}"

fail() { printf 'error: %s\n' "$*" >&2; exit 1; }

ndk="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [[ -z "$ndk" ]]; then
    sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
    if [[ -n "$sdk" && -d "$sdk/ndk" ]]; then
        ndk="$(find "$sdk/ndk" -mindepth 1 -maxdepth 1 -type d | sort | tail -n 1)"
    fi
fi
[[ -n "$ndk" && -d "$ndk/toolchains/llvm/prebuilt" ]] || fail 'Android NDK not found; set ANDROID_NDK_HOME to an installed NDK directory'

mkdir -p "$CACHE/source"
if [[ ! -d "$CACHE/source/.git" ]]; then
    git clone --filter=blob:none https://github.com/ggml-org/llama.cpp.git "$CACHE/source"
fi
if [[ "$(git -C "$CACHE/source" rev-parse HEAD)" != "$REVISION" ]]; then
    git -C "$CACHE/source" fetch --depth=1 origin "$REVISION"
    git -C "$CACHE/source" checkout --detach "$REVISION"
fi

build="$CACHE/build-arm64"
cmake -S "$CACHE/source" -B "$build" \
    -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a \
    -DANDROID_PLATFORM=android-$API \
    -DCMAKE_BUILD_TYPE=Release \
    -DGGML_NATIVE=OFF -DGGML_CPU_ARM_ARCH=armv8-a -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
    -DBUILD_SHARED_LIBS=OFF \
    -DLLAMA_BUILD_TESTS=OFF \
    -DLLAMA_BUILD_EXAMPLES=OFF \
    -DLLAMA_BUILD_SERVER=OFF \
    -DLLAMA_BUILD_TOOLS=OFF \
    -DLLAMA_CURL=OFF \
    -DGGML_OPENMP=OFF
cmake --build "$build" --target llama ggml -j"$(sysctl -n hw.ncpu 2>/dev/null || nproc)"

mkdir -p "$CACHE/lib" "$CACHE/include"
cp "$build"/src/libllama.a "$CACHE/lib/"
cp "$build"/ggml/src/libggml{,-base,-cpu}.a "$CACHE/lib/"
cp "$CACHE/source/include/llama.h" "$CACHE/source/ggml/include/"*.h "$CACHE/include/"
