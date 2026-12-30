"""Pack an authorized, local Wren-Translate-340M-12L checkpoint for SpeechNotes."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import struct
import subprocess
import sys

parser = argparse.ArgumentParser()
parser.add_argument("source", type=Path, help="Local HF checkpoint, revision 7b4224ce")
args = parser.parse_args()
root = Path(__file__).resolve().parent / ".cache"
out = root / "assets" / "wren"
out.parent.mkdir(parents=True, exist_ok=True)

# Never mix the frozen language tags and vocabulary with another checkpoint.
for name, digest in {
    "model.safetensors": "c4beda6729a7b6789df45e9cfdd145c2d497ec461b335f762aca2ebdc4f638ac",
    "tokenizer.json": "0e55351bfd86d71277fc918a2bf80b44e5de90c2803acba3e00dc69fee00e45b",
}.items():
    with (args.source / name).open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != digest:
            raise ValueError(f"Unexpected Wren 340M file: {name}")

subprocess.run([
    str(Path(sys.executable).with_name("ct2-transformers-converter")),
    "--model", str(args.source), "--output_dir", str(out), "--quantization", "int8", "--force",
], env=dict(os.environ, HF_HUB_OFFLINE="1"), check=True)

# tokenizer.json redundantly stores all the token strings in the merge table.
# Store sorted (left id, right id, rank) triples in little-endian 64-bit words.
model = json.loads((args.source / "tokenizer.json").read_text())["model"]
vocab = model["vocab"]
shared = out / "shared_vocabulary.json"
tokens = json.loads(shared.read_text())
if (max(len(tokens), len(model["merges"])) >= 1 << 20 or len(tokens) != len(vocab)
        or any(tokens[i] != word for word, i in vocab.items())):
    raise ValueError("Incompatible tokenizer")
shared.write_text(json.dumps(tokens, ensure_ascii=False, separators=(",", ":")))
ranks = sorted((vocab[a] << 40) | (vocab[b] << 20) | i
               for i, (a, b) in enumerate(model["merges"]))
with (out / "merges.bin").open("wb") as stream:
    for rank in ranks:
        stream.write(struct.pack("<Q", rank))
for filename in ("LICENSE", "LICENSE_NOTICE.md", "NOTICE"):
    shutil.copyfile(args.source / filename, out / filename)
print(out, sum(f.stat().st_size for f in out.iterdir()), "bytes")
