#!/usr/bin/env bash
set -euo pipefail

readonly ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
readonly CACHE="$ROOT/.cache/models"
readonly REVISION="5fea3f090665ecec763589a5b1c5af43595e3e6d"
readonly ARCHIVE_SHA256="bdbe2aa4284e50a3e925e9d691288dfc1a5e30ae17a4239683029a191ba773c5"
readonly MODEL_SHA256="866dcbc28e0c02df2ef06bed564d0b94ccb7c680baa835fcc3f06ab01e7c123b"
readonly ARCHIVE="$CACHE/tinylid.bin.gz"
readonly MODEL="$CACHE/tinylid.bin"
mkdir -p "$CACHE"
if ! printf '%s  %s\n' "$ARCHIVE_SHA256" "$ARCHIVE" | shasum -a 256 --check --status 2>/dev/null; then
    rm -f "$ARCHIVE"
    curl --fail --location --retry 2 --silent --show-error \
        "https://raw.githubusercontent.com/dkaraush/tinylid/$REVISION/tinylid.bin.gz" -o "$ARCHIVE"
fi
printf '%s  %s\n' "$ARCHIVE_SHA256" "$ARCHIVE" | shasum -a 256 --check --status
if ! printf '%s  %s\n' "$MODEL_SHA256" "$MODEL" | shasum -a 256 --check --status 2>/dev/null; then
    gzip -dc "$ARCHIVE" > "$MODEL.tmp"
    printf '%s  %s\n' "$MODEL_SHA256" "$MODEL.tmp" | shasum -a 256 --check --status || {
        rm -f "$MODEL.tmp"
        printf 'error: checksum mismatch for tinylid model\n' >&2
        exit 1
    }
    mv "$MODEL.tmp" "$MODEL"
fi
printf 'Fetched and verified %s (%s bytes)\n' "$MODEL" "$(wc -c < "$MODEL" | tr -d ' ')"
