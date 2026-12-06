#!/usr/bin/env bash
set -euo pipefail

readonly ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
readonly MODELS="$ROOT/.cache/lid-models"
readonly REVISION="bf21c4f59503dc182ab4d69328889b93c51bf70f"
mkdir -p "$MODELS"

fetch() {
    local name="$1" sha="$2"
    local file="$MODELS/$name"
    local url="https://huggingface.co/deepghs/silero-lang95-onnx/resolve/$REVISION/$name?download=true"
    if ! printf '%s  %s\n' "$sha" "$file" | shasum -a 256 --check --status 2>/dev/null; then
        rm -f "$file"
        curl --fail --location --retry 2 --silent --show-error "$url" -o "$file"
        printf '%s  %s\n' "$sha" "$file" | shasum -a 256 --check --status || {
            rm -f "$file"
            printf 'error: checksum mismatch for %s\n' "$name" >&2
            return 1
        }
    fi
    printf 'Fetched and verified %s\n' "$file"
}

fetch lang_classifier_95.onnx 12a91f706ad6ca5a5eba4e84a96739d077e56f121ec71db86a752f62e218a227
fetch lang_dict_95.json 70b62ef4939d712b960a8ed8aaea9e0d7117b10877e917a97cc4e8bbb7bd340f
fetch lang_group_dict_95.json 615dd33fcf7aae4d7bd16591dced12bb734773faec408991e696bc0874cd984f
