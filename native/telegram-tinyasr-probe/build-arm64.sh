#!/usr/bin/env bash
set -euo pipefail

readonly ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
readonly CACHE="$ROOT/.cache"
# e20edf8 (2026-12-19) is the last upstream revision with the multilingual session API
# (langs CSV + start_lang + "language" events); the single-language rework that followed
# would break the app's language architecture. tinylid is merged into the tinyasr crate
# since 4e02e90, so one static library carries both tinyasr.h and tinylid.h.
readonly REVISION="e20edf8ddb7e5b29e5565ad5bbf35b15285e59f0"
readonly TARGET="aarch64-linux-android"
readonly API="${ANDROID_API_LEVEL:-24}"
readonly TOOLCHAIN="${RUSTUP_TOOLCHAIN:-stable}"

fail() { printf 'error: %s\n' "$*" >&2; exit 1; }

rustup_bin="$(command -v rustup || true)"
if [[ -z "$rustup_bin" && -x /opt/homebrew/bin/rustup ]]; then
    rustup_bin=/opt/homebrew/bin/rustup
fi
[[ -x "$rustup_bin" ]] || fail 'rustup is required to install and use the Android Rust target'
"$rustup_bin" target list --toolchain "$TOOLCHAIN" --installed | grep -qx "$TARGET" || \
    fail "Rust target $TARGET is missing from toolchain $TOOLCHAIN; run: rustup target add $TARGET --toolchain $TOOLCHAIN"

ndk="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [[ -z "$ndk" ]]; then
    sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
    if [[ -n "$sdk" && -d "$sdk/ndk" ]]; then
        ndk="$(find "$sdk/ndk" -mindepth 1 -maxdepth 1 -type d | sort | tail -n 1)"
    fi
fi
[[ -n "$ndk" && -d "$ndk/toolchains/llvm/prebuilt" ]] || fail 'Android NDK not found; set ANDROID_NDK_HOME to an installed NDK directory'

case "$(uname -s)-$(uname -m)" in
    Darwin-arm64)
        if [[ -d "$ndk/toolchains/llvm/prebuilt/darwin-arm64" ]]; then
            host=darwin-arm64
        else
            host=darwin-x86_64
        fi
        ;;
    Darwin-x86_64) host=darwin-x86_64 ;;
    Linux-x86_64) host=linux-x86_64 ;;
    Linux-aarch64) host=linux-aarch64 ;;
    *) fail "unsupported NDK host: $(uname -s)-$(uname -m)" ;;
esac
toolchain="$ndk/toolchains/llvm/prebuilt/$host/bin"
linker="$toolchain/${TARGET}${API}-clang"
[[ -x "$linker" ]] || fail "NDK linker not found: $linker (check NDK host tag and ANDROID_API_LEVEL)"

mkdir -p "$CACHE/source"
if [[ ! -d "$CACHE/source/.git" ]]; then
    git -C "$CACHE/source" init -q
fi
git -C "$CACHE/source" config remote.origin.promisor true
git -C "$CACHE/source" config remote.origin.partialclonefilter blob:none
if git -C "$CACHE/source" remote get-url origin >/dev/null 2>&1; then
    git -C "$CACHE/source" remote set-url origin https://github.com/dkaraush/tinyasr.git
else
    git -C "$CACHE/source" remote remove origin 2>/dev/null || true
    git -C "$CACHE/source" remote add origin https://github.com/dkaraush/tinyasr.git
fi
git -C "$CACHE/source" fetch --filter=blob:none --depth 1 origin "$REVISION"
git -C "$CACHE/source" sparse-checkout init --cone
git -C "$CACHE/source" sparse-checkout set include src
# An older build flow installed tinylid.h here by hand from the separate (now archived)
# tinylid repository; checkout refuses to overwrite it, which would pin the stale header
# against a newer revision. Remove it so the revision's own include/tinylid.h lands.
rm -f "$CACHE/source/include/tinylid.h"
git -C "$CACHE/source" checkout --detach -q FETCH_HEAD

# One crate, one static library: tinylid ships inside tinyasr since the upstream merge
# (include/tinylid.h arrives with the sparse checkout above), so there is no second Rust
# staticlib to bundle and no duplicated Rust runtime symbols at the final Android link.
(
    cd "$CACHE/source"
    RUSTC="$("$rustup_bin" which rustc --toolchain "$TOOLCHAIN")" \
        CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$linker" \
        "$rustup_bin" run "$TOOLCHAIN" cargo rustc --release --target "$TARGET" --lib --features c-api --crate-type staticlib
)
install -m 0644 "$CACHE/source/target/$TARGET/release/libtinyasr.a" "$CACHE/libtinyasr.a"
printf 'Built %s\n' "$CACHE/libtinyasr.a"
