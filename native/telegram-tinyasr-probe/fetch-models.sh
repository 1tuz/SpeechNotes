#!/usr/bin/env bash
set -euo pipefail

readonly ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
readonly MODELS="$ROOT/.cache/models"
readonly REVISION="70dc7786290e6481693242ab9f296b6e446576e1"
mkdir -p "$MODELS"

fetch_and_unpack() {
    local name="$1" sha="$2"
    local compressed="$MODELS/$name.gz"
    local url="https://raw.githubusercontent.com/dkaraush/tinyasr/$REVISION/models/$name.gz"
    if ! printf '%s  %s\n' "$sha" "$compressed" | shasum -a 256 --check --status 2>/dev/null; then
        rm -f "$compressed"
        curl --fail --location --retry 2 --silent --show-error "$url" -o "$compressed"
        printf '%s  %s\n' "$sha" "$compressed" | shasum -a 256 --check --status || {
            rm -f "$compressed"
            printf 'error: checksum mismatch for %s\n' "$name" >&2
            return 1
        }
    fi
    gzip -dc "$compressed" > "$MODELS/$name"
    rm "$compressed"
    printf 'Fetched and verified %s\n' "$MODELS/$name"
}

fetch_and_unpack en-ru-uk.tzf 5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53
fetch_and_unpack silero_vad.onnx 4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13
