"""Reproduce the versioned arm64 engine archives from the full native build."""
from hashlib import sha256
from pathlib import Path
from sys import argv
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

# The CPU LiteRT-LM entry point needs libLiteRt but not the GPU or TFLite JNI adapters.
engines = {
    'wren': ['wren'],
    'llama': ['mtllama'],
    'litert': ['LiteRt', 'litertlm_jni'],
    'ocr': ['ocr_jni'],
    'speakers': ['onnxruntime', 'onnxruntime4j_jni', 'speaker_cluster_jni'],
}

out = Path(__file__).resolve().parents[1] / 'app/build/outputs/engines'
out.mkdir(parents=True, exist_ok=True)
with ZipFile(argv[1]) as apk:
    for engine, libs in engines.items():
        dest = out / f'{engine}-arm64-v1.zip'
        with ZipFile(dest, 'w') as archive:
            for lib in libs:
                name = f'lib{lib}.so'
                binary = apk.read('lib/arm64-v8a/' + name)
                archive.writestr(ZipInfo(name), binary, ZIP_DEFLATED, compresslevel=9)
                print(name, len(binary), sha256(binary).hexdigest())
        print(dest.name, dest.stat().st_size, sha256(dest.read_bytes()).hexdigest())
