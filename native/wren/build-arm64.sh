#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to an installed NDK}"
mkdir -p .cache
fetch() {
    local repo="$1" rev="$2" dest="$3"
    [[ -f "$dest/.revision" && "$(cat "$dest/.revision")" == "$rev" ]] && return 0
    mkdir -p "$dest"
    curl -fsSL --retry 3 "https://codeload.github.com/$repo/tar.gz/$rev" | tar -xz --strip-components=1 -C "$dest"
    echo "$rev" > "$dest/.revision"
}
src=.cache/runtime
fetch OpenNMT/CTranslate2 9682411cc1fe1251617838ea02e70fa91112159b "$src"
fetch gabime/spdlog 27cb4c76708608465c413f6d0e6b8d99a4d84302 "$src/third_party/spdlog"
fetch google/ruy 922de128296c181e812eba5a1038898e04b51253 "$src/third_party/ruy"
fetch pytorch/cpuinfo 082deffc80ce517f81dc2f3aebe6ba671fcd09c9 "$src/third_party/ruy/third_party/cpuinfo"
# Bionic has no pthread_setaffinity_np. Keep CT2's default unpinned worker.
file="$src/src/thread_pool.cc"
if grep -q '^#if !defined(__linux__) || defined(_OPENMP)$' "$file"; then
    sed 's/^#if !defined(__linux__) || defined(_OPENMP)$/#if defined(__ANDROID__) || !defined(__linux__) || defined(_OPENMP)/' "$file" > "$file.tmp"
    mv "$file.tmp" "$file"
fi
cmake -S . -B .cache/android -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 \
    -DANDROID_STL=c++_static -DCMAKE_BUILD_TYPE=Release -DCMAKE_POLICY_VERSION_MINIMUM=3.10
cmake --build .cache/android --target wren -j6
licenses=.cache/runtime-assets/licenses/wren
mkdir -p "$licenses"
cp "$src/LICENSE" "$licenses/ctranslate2.txt"
cp "$src/third_party/spdlog/LICENSE" "$licenses/spdlog.txt"
cp "$src/third_party/ruy/LICENSE" "$licenses/ruy.txt"
cp "$src/third_party/ruy/third_party/cpuinfo/LICENSE" "$licenses/cpuinfo.txt"
