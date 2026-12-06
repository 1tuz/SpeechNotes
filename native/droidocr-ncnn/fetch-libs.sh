#!/usr/bin/env bash
# Prebuilt native dependencies of the OCR engine for arm64-v8a, CPU only. They are fetched, not
# vendored: the pinned archives are verified by SHA-256 and only the arm64 pieces are kept.
set -euo pipefail

readonly ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
readonly CACHE="$ROOT/.cache"
readonly NCNN_VERSION="20250916"
readonly OPENCV_VERSION="4.12.0"
readonly NCNN_DIR="ncnn-$NCNN_VERSION-android"
readonly OPENCV_DIR="opencv-mobile-$OPENCV_VERSION-android"
mkdir -p "$CACHE"

fetch() {
    local name="$1" sha="$2" url="$3"
    local archive="$CACHE/$name.zip"
    if ! printf '%s  %s\n' "$sha" "$archive" | shasum -a 256 --check --status 2>/dev/null; then
        rm -f "$archive"
        curl --fail --location --retry 2 --silent --show-error "$url" -o "$archive"
        printf '%s  %s\n' "$sha" "$archive" | shasum -a 256 --check --status || {
            rm -f "$archive"
            printf 'error: checksum mismatch for %s\n' "$name" >&2
            return 1
        }
    fi
}

fetch ncnn 29bee787a120f2410708bca4e9450975ce084861ff92d9e79d0e39c92291248e \
    "https://github.com/Tencent/ncnn/releases/download/$NCNN_VERSION/ncnn-$NCNN_VERSION-android.zip"
fetch opencv-mobile d2561021f763ec45b81ebf20681460f9bbcde5c97ac0af9a367c1e3c82caf56a \
    "https://github.com/nihui/opencv-mobile/releases/download/v34/opencv-mobile-$OPENCV_VERSION-android.zip"

# Extract into a scratch folder first so the cache only ends up with what the build links.
rm -rf "$CACHE/unpack"
mkdir -p "$CACHE/unpack"
unzip -q "$CACHE/ncnn.zip" "$NCNN_DIR/arm64-v8a/include/*" "$NCNN_DIR/arm64-v8a/lib/libncnn.a" -d "$CACHE/unpack"
unzip -q "$CACHE/opencv-mobile.zip" \
    "$OPENCV_DIR/LICENSE" "$OPENCV_DIR/sdk/etc/licenses/*" "$OPENCV_DIR/sdk/native/jni/include/*" \
    "$OPENCV_DIR/sdk/native/staticlibs/arm64-v8a/libopencv_core.a" \
    "$OPENCV_DIR/sdk/native/staticlibs/arm64-v8a/libopencv_imgproc.a" \
    "$OPENCV_DIR/sdk/native/3rdparty/libs/arm64-v8a/*" -d "$CACHE/unpack"

rm -rf "$CACHE/ncnn" "$CACHE/opencv"
mkdir -p "$CACHE/ncnn/lib" "$CACHE/opencv/lib"
mv "$CACHE/unpack/$NCNN_DIR/arm64-v8a/include" "$CACHE/ncnn/include"
mv "$CACHE/unpack/$NCNN_DIR/arm64-v8a/lib/libncnn.a" "$CACHE/ncnn/lib/libncnn.a"
mv "$CACHE/unpack/$OPENCV_DIR/sdk/native/jni/include" "$CACHE/opencv/include"
mv "$CACHE/unpack/$OPENCV_DIR/sdk/native/staticlibs/arm64-v8a/"*.a "$CACHE/opencv/lib/"
mv "$CACHE/unpack/$OPENCV_DIR/sdk/native/3rdparty/libs/arm64-v8a/"*.a "$CACHE/opencv/lib/"
mv "$CACHE/unpack/$OPENCV_DIR/LICENSE" "$CACHE/opencv/LICENSE"
mkdir -p "$CACHE/opencv/licenses"
mv "$CACHE/unpack/$OPENCV_DIR/sdk/etc/licenses/"* "$CACHE/opencv/licenses/"
rm -rf "$CACHE/unpack"

printf 'Ready: %s\n' "$CACHE"
ls -l "$CACHE/ncnn/lib" "$CACHE/opencv/lib"
