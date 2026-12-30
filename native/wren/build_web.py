"""Build the freestanding SIMD kernel for the pinned Wren 340M CT2 checkpoint."""
import json
import os
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parent
web = root.parents[1] / 'web/src/translation'
index = json.loads((web / 'wren-index.json').read_text())
tensors = index['tensors']


def tensor(key, *shape):
    t = tensors[key]
    if t['shape'] != list(shape) or t['dtype'] != ('int8' if len(shape) == 2 else 'float32'):
        raise ValueError(f'Unexpected shape or type for {key}')
    return t['offset']


def matrix(key, rows, cols):
    weight = tensor(key + '/weight', rows, cols)
    scale = tensor(key + '/weight_scale', rows)
    return f'{{{weight},{scale}}}'


def layer(side, i):
    path = f'{side}/layer_{i}/'
    attn = path + 'self_attention/'
    ffn = path + 'ffn/'
    fields = [
        matrix(attn + 'linear_0', 1536, 640), matrix(attn + 'linear_1', 640, 1024),
        matrix(ffn + 'linear_0', 2048, 640), matrix(ffn + 'linear_0_noact', 2048, 640),
        matrix(ffn + 'linear_1', 640, 2048),
        matrix(attn + 'memory_kv', 512, 640) if side == 'decoder' else '{0,0}',
        tensor(attn + 'q_norm/gamma', 256), tensor(attn + 'k_norm/gamma', 256),
        *(tensor(path + n + '_layer_norm/gamma', 640)
          for n in ('input', 'post_attention', 'pre_feedforward', 'post_feedforward')),
        tensors[attn + 'rotary_base']['value'], tensors[attn + 'rotary_scaling_factor']['value'],
    ]
    return '{' + ','.join(map(str, fields)) + '}'


def header():
    yield f'#define MODEL_BYTES {index["source"]["size"]}'
    yield 'static const Matrix shared = ' + matrix('decoder/embeddings', 270144, 640) + ';'
    for side, n in [('encoder', 18), ('decoder', 12)]:
        yield f'static const Layer {side}[] = {{'
        for i in range(n):
            yield layer(side, i) + ','
        yield '};'
        yield f'static const float {side}_scale = {tensors[side + "/scale_embeddings"]["value"]}f;'
        yield f'static const int {side}_norm = {tensor(side + "/layer_norm/gamma", 640)};'


if __name__ == '__main__':
    cache = root / '.cache'
    cache.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=cache) as tmp:
        Path(tmp, 'layout.h').write_text('\n'.join(header())+'\n')
        subprocess.run([os.environ.get('CC', 'clang'), '--target=wasm32', '-std=c11', '-O3',
                        '-ffast-math', '-msimd128', '-ffreestanding', '-nostdlib', '-I'+tmp,
                        '-c', root / 'wren_web.c', '-o', Path(tmp, 'wren.o')], check=True)
        subprocess.run([os.environ.get('WASM_LD', 'wasm-ld'), '--no-entry', '--export-memory',
                        '--strip-all', Path(tmp, 'wren.o'), '-o', web / 'wren.wasm'], check=True)
