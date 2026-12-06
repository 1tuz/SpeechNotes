#!/usr/bin/env bash
set -euo pipefail

readonly ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
readonly CACHE="$ROOT/.cache"
readonly REVISION="70dc7786290e6481693242ab9f296b6e446576e1"
readonly TINYLID_REVISION="5fea3f090665ecec763589a5b1c5af43595e3e6d"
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
git -C "$CACHE/source" checkout --detach -q FETCH_HEAD

mkdir -p "$CACHE/tinylid-source"
if [[ ! -d "$CACHE/tinylid-source/.git" ]]; then
    git -C "$CACHE/tinylid-source" init -q
fi
if git -C "$CACHE/tinylid-source" remote get-url origin >/dev/null 2>&1; then
    git -C "$CACHE/tinylid-source" remote set-url origin https://github.com/dkaraush/tinylid.git
else
    git -C "$CACHE/tinylid-source" remote add origin https://github.com/dkaraush/tinylid.git
fi
git -C "$CACHE/tinylid-source" fetch --depth 1 origin "$TINYLID_REVISION"
git -C "$CACHE/tinylid-source" sparse-checkout init --cone
git -C "$CACHE/tinylid-source" sparse-checkout set include src
git -C "$CACHE/tinylid-source" checkout --detach -q FETCH_HEAD

# Both Rust C APIs share one static archive. Building separate Rust staticlibs duplicates the
# Rust runtime symbols at the final Android link, so bundle the two crates in a small wrapper.
mkdir -p "$CACHE/rust-bundle/src"
cat > "$CACHE/rust-bundle/Cargo.toml" <<'CARGO'
[package]
name = "tinyasr_bundle"
version = "0.1.0"
edition = "2024"

[lib]
crate-type = ["staticlib"]

[dependencies]
tinyasr = { path = "../source", features = ["c-api"] }
tinylid = { path = "../tinylid-source", features = ["c-api"] }
CARGO
cat > "$CACHE/rust-bundle/src/lib.rs" <<'RUST'
pub use tinyasr as tinyasr_api;
pub use tinylid as tinylid_api;
RUST

(
    cd "$CACHE/rust-bundle"
    RUSTC="$("$rustup_bin" which rustc --toolchain "$TOOLCHAIN")" \
        CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$linker" \
        "$rustup_bin" run "$TOOLCHAIN" cargo rustc --release --target "$TARGET" --lib --crate-type staticlib
)
install -m 0644 "$CACHE/rust-bundle/target/$TARGET/release/libtinyasr_bundle.a" "$CACHE/libtinyasr.a"
install -m 0644 "$CACHE/tinylid-source/include/tinylid.h" "$CACHE/source/include/tinylid.h"
printf 'Built %s\n' "$CACHE/libtinyasr.a"
