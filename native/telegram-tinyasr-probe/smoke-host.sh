#!/usr/bin/env bash
set -euo pipefail

readonly ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
readonly CACHE="$ROOT/.cache"
readonly SOURCE="$CACHE/source"
readonly MODELS="$CACHE/models"
readonly WAV="${1:?usage: smoke-host.sh input.wav [start-language]}"
readonly START_LANG="${2:-en}"
readonly PCM="$CACHE/input.f32le"
readonly RUNNER="$CACHE/tinyasr-smoke"

[[ -f "$MODELS/en-ru-uk.tzf" && -f "$MODELS/silero_vad.onnx" ]] || "$ROOT/fetch-models.sh"

python3 - "$WAV" "$PCM" <<'PY'
import array
import sys
import wave

with wave.open(sys.argv[1], "rb") as wav:
    if wav.getframerate() != 16_000 or wav.getnchannels() != 1 or wav.getsampwidth() != 2:
        raise SystemExit("expected 16 kHz, mono, signed PCM16 WAV")
    samples = array.array("h")
    samples.frombytes(wav.readframes(wav.getnframes()))
    if sys.byteorder != "little":
        samples.byteswap()
with open(sys.argv[2], "wb") as out:
    for sample in samples:
        out.write(__import__("struct").pack("<f", sample / 32768.0))
PY

(cd "$SOURCE" && cargo build --release --features c-api)
rustc --edition 2024 "$ROOT/smoke-host.rs" \
    -L "native=$SOURCE/target/release" \
    -l static=tinyasr \
    -o "$RUNNER"
"$RUNNER" "$MODELS" "$PCM" "$START_LANG"
