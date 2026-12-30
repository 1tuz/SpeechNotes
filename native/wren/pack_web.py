#!/usr/bin/env python3
"""Index raw CTranslate2 v6 tensors without copying model weights."""

import argparse
import hashlib
import json
import math
from pathlib import Path
import struct
import sys


DTYPES = {0: ("float32", 4), 1: ("int8", 1), 2: ("int16", 2),
          3: ("int32", 4), 4: ("float16", 2), 5: ("bfloat16", 2)}


def index_model(path):
    size = path.stat().st_size
    with path.open("rb") as source:
        def read(count):
            if count > size - source.tell():
                raise ValueError("unexpected end of model.bin")
            data = source.read(count)
            if len(data) != count:
                raise ValueError("unexpected end of model.bin")
            return data

        def number(fmt):
            return struct.unpack("<" + fmt, read(struct.calcsize(fmt)))[0]

        def string():
            data = read(number("H"))
            if not data or data[-1] != 0 or b"\0" in data[:-1]:
                raise ValueError("invalid string")
            return data[:-1].decode("utf-8")

        version = number("I")
        if version != 6:
            raise ValueError(f"unsupported binary version: {version}")
        spec, revision = string(), number("I")
        if spec != "TransformerSpec" or revision != 7:
            raise ValueError(f"unsupported model spec: {spec} revision {revision}")
        count = number("I")
        if count > (size - source.tell()) // 9:
            raise ValueError("invalid tensor count")
        tensors = {}
        for _ in range(count):
            name = string()
            shape = [number("I") for _ in range(number("B"))]
            type_id, nbytes = number("B"), number("I")
            if not name or name in tensors or type_id not in DTYPES:
                raise ValueError(f"invalid tensor name or dtype: {name!r}")
            dtype, itemsize = DTYPES[type_id]
            if any(dim == 0 for dim in shape) or math.prod(shape) * itemsize != nbytes:
                raise ValueError(f"invalid tensor shape or size: {name}")
            offset = source.tell()
            if nbytes > size - offset:
                raise ValueError(f"truncated tensor: {name}")
            tensors[name] = {"dtype": dtype, "shape": shape, "offset": offset, "nbytes": nbytes}
            if shape in ([], [1]):
                raw = read(nbytes)
                if dtype == "bfloat16":
                    value = struct.unpack("<f", b"\0\0" + raw)[0]
                else:
                    value = struct.unpack("<" + {"float32": "f", "int8": "b", "int16": "h", "int32": "i", "float16": "e"}[dtype], raw)[0]
                if isinstance(value, float) and not math.isfinite(value):
                    raise ValueError(f"non-finite scalar: {name}")
                tensors[name]["value"] = value
            else:
                source.seek(nbytes, 1)
        alias_count = number("I")
        if alias_count > (size - source.tell()) // 6:
            raise ValueError("invalid alias count")
        aliases = {}
        for _ in range(alias_count):
            alias, target = string(), string()
            if not alias or alias in tensors or alias in aliases or target not in tensors:
                raise ValueError(f"invalid alias: {alias!r} -> {target!r}")
            aliases[alias] = target
        if source.tell() != size:
            raise ValueError("trailing bytes after aliases")
    hashes = {}
    for filename in ("model.bin", "shared_vocabulary.json", "config.json", "merges.bin"):
        file_path = path if filename == "model.bin" else path.parent / filename
        digest = hashlib.sha256()
        with file_path.open("rb") as asset:
            for block in iter(lambda: asset.read(1024 * 1024), b""):
                digest.update(block)
        hashes[filename] = digest.hexdigest()
    return {"format": "ctranslate2-tensor-index-v1", "sha256": hashes,
            "source": {"file": path.name, "size": size, "binary_version": version,
                       "spec": spec, "spec_revision": revision},
            "tensors": tensors, "aliases": aliases}


def main():
    base = Path(__file__).resolve().parent
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", nargs="?", type=Path, default=base / ".cache/assets/wren/model.bin")
    parser.add_argument("output", nargs="?", type=Path, default=base.parent.parent / "web/src/translation/wren-index.json")
    args = parser.parse_args()
    if args.model.resolve() == args.output.resolve():
        parser.error("output must not overwrite the model")
    try:
        index = index_model(args.model)
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(index, ensure_ascii=False, allow_nan=False, separators=(",", ":")) + "\n", encoding="utf-8")
    except (OSError, ValueError, UnicodeError, struct.error) as error:
        print(f"pack_web: {error}", file=sys.stderr)
        return 1
    print(f"Indexed {len(index['tensors'])} tensors and {len(index['aliases'])} aliases in {args.output}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
