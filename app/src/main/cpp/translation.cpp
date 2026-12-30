#include "llama.h"
#include <memory>
#include <string>
#include <vector>

// The pinned HY-MT template has three markers. Never parse control tokens in speech.
static std::string translate(const char *path, const std::string &instruction) {
    static const bool initialized = [] { llama_backend_init(); return true; }();
    auto mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(
        llama_model_load_from_file(path, mp), llama_model_free);
    if (!model) return {};
    auto vocab = llama_model_get_vocab(model.get());
    std::vector<llama_token> ids;
    auto append = [&](const std::string &s, bool special) {
        llama_token tokens[1024];
        int n = llama_tokenize(vocab, s.data(), s.size(), tokens, 1024, false, special);
        if (n <= 0) return false;
        ids.insert(ids.end(), tokens, tokens + n);
        return true;
    };
    if (!append("<｜hy_begin▁of▁sentence｜><｜hy_User｜>", true) ||
        !append(instruction, false) || !append("<｜hy_Assistant｜>", true) || ids.size() > 1024) return {};
    auto cp = llama_context_default_params();
    cp.n_ctx = 2048;
    cp.n_batch = 1024;
    cp.n_ubatch = 64;
    cp.n_threads = cp.n_threads_batch = 4;
    std::unique_ptr<llama_context, decltype(&llama_free)> ctx(
        llama_init_from_model(model.get(), cp), llama_free);
    if (!ctx || llama_decode(ctx.get(), llama_batch_get_one(ids.data(), ids.size()))) return {};
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
        llama_sampler_init_greedy(), llama_sampler_free);
    std::string out;
    for (int i = 0; i < 1024; ++i) {
        auto id = llama_sampler_sample(sampler.get(), ctx.get(), -1);
        if (llama_vocab_is_eog(vocab, id) || llama_vocab_is_control(vocab, id)) return out;
        char piece[512];
        int n = llama_token_to_piece(vocab, id, piece, sizeof(piece), 0, false);
        if (n <= 0) return {};
        out.append(piece, n);
        if (llama_decode(ctx.get(), llama_batch_get_one(&id, 1))) return {};
    }
    return {};
}

#ifdef __ANDROID__
#include <jni.h>
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_example_speechnotes_speech_native_Translator_infer(
        JNIEnv *env, jobject, jstring file, jbyteArray input) {
    try {
        std::string prompt(env->GetArrayLength(input), 0);
        env->GetByteArrayRegion(input, 0, prompt.size(), reinterpret_cast<jbyte *>(prompt.data()));
        const char *path = env->GetStringUTFChars(file, nullptr);
        if (!path) return nullptr;
        std::string filename(path);
        env->ReleaseStringUTFChars(file, path);
        auto result = translate(filename.c_str(), prompt);
        auto bytes = env->NewByteArray(result.size());
        if (bytes) env->SetByteArrayRegion(bytes, 0, result.size(), reinterpret_cast<const jbyte *>(result.data()));
        return bytes;
    } catch (...) { return nullptr; }
}
#endif
