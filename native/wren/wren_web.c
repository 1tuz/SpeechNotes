// Text-only T5Gemma2, Wren 340M. The checkpoint remains in CT2's original
// row-wise INT8 representation. No libc, allocator or browser-specific APIs.
#include <wasm_simd128.h>
#include <stdint.h>
#define API(name) __attribute__((export_name(name)))
#define IMPORT(name) __attribute__((import_module("math"), import_name(name)))
IMPORT("exp") float expf(float);
IMPORT("sin") float sinf(float);
IMPORT("cos") float cosf(float);
IMPORT("pow") float powf(float, float);
IMPORT("tanh") float tanhf(float);

enum { D=640, H=256, Q=4*H, F=2048, V=270144, SRC=256, MAX_STEP=512, BEAMS=2 };
typedef struct { int w, scale; } Matrix;
typedef struct {
    Matrix qkv, out, gate, up, down, memory;
    int qnorm, knorm, in, post, pre_ff, post_ff;
    float base, factor;
} Layer;
#include "layout.h"

typedef struct { float k[H], v[H]; } KV;
typedef float unaligned_f32 __attribute__((aligned(1)));
static int8_t model[MODEL_BYTES];
static int tokens[SRC], length;
static float state[SRC][D], query[SRC][Q];
static KV source[SRC], memory[12][SRC], history[BEAMS][12][MAX_STEP];
static float logits[V];

API("model") int8_t *weights(void) { return model; }
API("input") int *input(void) { return tokens; }

static const unaligned_f32 *floats(int offset) {
    return (const unaligned_f32 *)(model + offset);
}

static void rms(float *y, const float *x, int gamma, int n) {
    float sum = 0;
    for (int i=0; i<n; i++) sum += x[i]*x[i];
    float scale = 1.f / __builtin_sqrtf(sum/n + 1.e-6f);
    const unaligned_f32 *g = floats(gamma);
    for (int i=0; i<n; i++) y[i] = x[i]*scale*g[i];
}

static inline int dot8(const int8_t *a, const int8_t *b, int n) {
    v128_t lo = wasm_i32x4_splat(0), hi = lo;
    for (int i=0; i<n; i+=16) {
        v128_t x = wasm_v128_load(a+i), y = wasm_v128_load(b+i);
        lo = wasm_i32x4_add(lo, wasm_i32x4_dot_i16x8(
            wasm_i16x8_extend_low_i8x16(x), wasm_i16x8_extend_low_i8x16(y)));
        hi = wasm_i32x4_add(hi, wasm_i32x4_dot_i16x8(
            wasm_i16x8_extend_high_i8x16(x), wasm_i16x8_extend_high_i8x16(y)));
    }
    v128_t s = wasm_i32x4_add(lo, hi);
    return wasm_i32x4_extract_lane(s,0)+wasm_i32x4_extract_lane(s,1)
         + wasm_i32x4_extract_lane(s,2)+wasm_i32x4_extract_lane(s,3);
}

static void linear(float *y, const float *x, Matrix m, int rows, int cols) {
    int8_t q[F];
    float peak = 0;
    for (int i=0; i<cols; i++) peak = __builtin_fmaxf(peak, __builtin_fabsf(x[i]));
    float scale = peak ? 127.f/peak : 1.f;
    for (int i=0; i<cols; i++) q[i] = (int8_t)__builtin_nearbyintf(x[i]*scale);
    const unaligned_f32 *scales = floats(m.scale);
    for (int r=0; r<rows; r++)
        y[r] = dot8(q, model+m.w+r*cols, cols) * (1.f/scale) / scales[r];
}

static void embed(float *x, int id, float scale) {
    const int8_t *row = model + shared.w + id*D;
    scale /= floats(shared.scale)[id];
    for (int i=0; i<D; i++) x[i] = row[i]*scale;
}

static void project_kv(const Layer *l, const float *x, int pos, float *q, KV *kv) {
    float norm[D], packed[Q+2*H];
    rms(norm, x, l->in, D);
    linear(packed, norm, l->qkv, Q+2*H, D);
    for (int j=0; j<Q; j+=H) rms(q+j, packed+j, l->qnorm, H);
    rms(kv->k, packed+Q, l->knorm, H);
    for (int j=0; j<H; j++) kv->v[j] = packed[Q+H+j];

    // Non-interleaved RoPE. The two halves of each head form complex pairs.
    for (int i=0; i<H/2; i++) {
        float a = pos/l->factor * powf(l->base, -2.f*i/H);
        float c = cosf(a), s = sinf(a);
        for (int j=0; j<=Q; j+=H) {
            float *p = j==Q ? kv->k : q+j;
            float re = p[i], im = p[i+H/2];
            p[i] = re*c-im*s;
            p[i+H/2] = im*c+re*s;
        }
    }
}

// One softmax over causal self attention and non-rotated encoder memory.
// At most 256 source and 512 decoder tokens, within the sliding window.
static void finish_layer(const Layer *l, float *x, const float *q,
                         const KV *self, int n, const KV *cross) {
    float att[Q], scores[SRC+MAX_STEP], temp[D], gate[F], up[F];
    int count = n + (cross ? length : 0);
    for (int h=0; h<Q; h+=H) {
        float peak = -1.e30f;
        for (int j=0; j<count; j++) {
            const float *k = (j<n ? self+j : cross+(j-n))->k;
            float sum = 0;
            for (int i=0; i<H; i++) sum += k[i]*q[h+i];
            scores[j] = sum*(1.f/16);
            peak = __builtin_fmaxf(peak, scores[j]);
        }
        float denom = 0;
        for (int j=0; j<count; j++) denom += (scores[j] = expf(scores[j]-peak));
        for (int i=0; i<H; i++) att[h+i] = 0;
        for (int j=0; j<count; j++) {
            const float *v = (j<n ? self+j : cross+(j-n))->v;
            float p = scores[j]/denom;
            for (int i=0; i<H; i++) att[h+i] += p*v[i];
        }
    }
    linear(temp, att, l->out, D, Q);
    rms(temp, temp, l->post, D);
    for (int i=0; i<D; i++) x[i] += temp[i];
    rms(temp, x, l->pre_ff, D);
    linear(gate, temp, l->gate, F, D);
    linear(up, temp, l->up, F, D);
    for (int i=0; i<F; i++) {
        float a = gate[i];
        gate[i] = 0.5f*a*(1.f+tanhf(0.79788456f*a*(1.f+0.044715f*a*a)))*up[i];
    }
    linear(temp, gate, l->down, D, F);
    rms(temp, temp, l->post_ff, D);
    for (int i=0; i<D; i++) x[i] += temp[i];
}

API("encode") int encode(int n) {
    if (n<1 || n>SRC) return 0;
    length = n;
    for (int i=0; i<n; i++) {
        if ((unsigned)tokens[i]>=V) return 0;
        embed(state[i], tokens[i], encoder_scale);
    }
    for (int l=0; l<18; l++) {
        for (int i=0; i<n; i++) project_kv(encoder+l,state[i],i,query[i],source+i);
        for (int i=0; i<n; i++) finish_layer(encoder+l,state[i],query[i],source,n,0);
    }
    for (int i=0; i<n; i++) {
        rms(state[i],state[i],encoder_norm,D);
        for (int l=0; l<12; l++) {
            float packed[2*H];
            linear(packed,state[i],decoder[l].memory,2*H,D);
            rms(memory[l][i].k,packed,decoder[l].knorm,H);
            for (int j=0; j<H; j++) memory[l][i].v[j]=packed[H+j];
        }
    }
    return 1;
}

// JS owns the beam scores. A split copies only the prefix that will be read.
API("fork") void copy_prefix(int dst, int src, int n) {
    if ((unsigned)dst>=BEAMS || (unsigned)src>=BEAMS || (unsigned)n>MAX_STEP) return;
    for (int l=0; l<12; l++) for (int t=0; t<n; t++) {
        const KV *a=&history[src][l][t];
        KV *b=&history[dst][l][t];
        for (int i=0; i<H; i++) { b->k[i]=a->k[i]; b->v[i]=a->v[i]; }
    }
}

static float best[8];
API("step") float *step(int beam, int pos, int id) {
    if ((unsigned)beam>=BEAMS || (unsigned)pos>=MAX_STEP || (unsigned)id>=V) return 0;
    float x[D], q[Q];
    embed(x, id, decoder_scale);
    for (int l=0; l<12; l++) {
        KV *cache=history[beam][l];
        project_kv(decoder+l,x,pos,q,cache+pos);
        finish_layer(decoder+l,x,q,cache,pos+1,memory[l]);
    }
    if (!pos) return best; // BOS, followed by forced target language.
    rms(x,x,decoder_norm,D);
    linear(logits,x,shared,V,D);
    // Return four candidates, leaving room for EOS and a repetition filter.
    for (int i=0; i<4; i++) best[2*i+1]=-1.e30f;
    for (int i=0; i<V; i++) {
        if (logits[i]<=best[7]) continue;
        int j=3;
        while (j>0 && logits[i]>best[2*j-1]) {
            best[2*j]=best[2*j-2]; best[2*j+1]=best[2*j-1]; j--;
        }
        best[2*j]=(float)i; best[2*j+1]=logits[i];
    }
    double sum=0;
    for (int i=0; i<V; i++) sum+=expf(logits[i]-best[1]);
    float max=best[1];
    for (int j=0; j<4; j++) best[2*j+1]=expf(best[2*j+1]-max)/sum;
    return best;
}
