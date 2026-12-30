#include <ctranslate2/translator.h>
#include <ctranslate2/models/model_reader.h>
#include <algorithm>
#include <cstdio>
#include <iostream>
#include <sstream>

namespace ct = ctranslate2;
using namespace std;

static void replaceAll(string& text, const string& from, const string& to) {
    for (size_t i = 0; (i = text.find(from, i)) != string::npos; i += to.size())
        text.replace(i, from.size(), to);
}

static string tag(const string& code) {
    // ELEJOAI's GEMMA_ORDER, offset by 100.
    if (code == "en") return "<unused114>";
    if (code == "ru") return "<unused150>";
    if (code == "uk") return "<unused163>";
    throw invalid_argument("Unsupported Wren language");
}

class Wren {
    shared_ptr<const ct::models::SequenceToSequenceModel> model;
    ct::Translator translator;
    vector<uint64_t> ranks;

    vector<size_t> encode(string text) const {
        for (auto q : {"’", "‘", "‚"}) replaceAll(text, q, "'");
        for (auto q : {"“", "”", "„"}) replaceAll(text, q, "\"");
        replaceAll(text, "–", "-");
        replaceAll(text, " ", "▁");
        const auto& vocab = model->get_source_vocabulary();
        vector<size_t> ids;
        for (size_t i = 0; i < text.size();) {
            size_t end = i + 1;
            while (end < text.size() && (text[end] & 0xc0) == 0x80) ++end;
            const auto part = text.substr(i, end - i);
            if (vocab.contains(part)) ids.push_back(vocab.to_id(part));
            else for (unsigned char byte : part) {
                char hex[7];
                snprintf(hex, sizeof(hex), "<0x%02X>", unsigned(byte));
                ids.push_back(vocab.to_id(hex, false));
            }
            i = end;
        }

        // After each BPE merge only the two neighbouring ranks can change.
        constexpr uint64_t mask = (1ULL << 20) - 1;
        auto rank = [&](size_t i) {
            uint64_t pair = (uint64_t(ids[i]) << 40) | (uint64_t(ids[i+1]) << 20);
            auto it = lower_bound(ranks.begin(), ranks.end(), pair);
            return it != ranks.end() && (*it & ~mask) == pair ? (*it & mask) : mask;
        };
        vector<uint64_t> priorities;
        for (size_t i = 0; i + 1 < ids.size(); ++i) priorities.push_back(rank(i));
        while (!priorities.empty()) {
            auto best = min_element(priorities.begin(), priorities.end());
            if (*best == mask) break;
            size_t i = best - priorities.begin();
            ids[i] = vocab.to_id(vocab.to_token(ids[i]) + vocab.to_token(ids[i+1]), false);
            ids.erase(ids.begin() + i + 1);
            priorities.erase(best);
            if (i > 0) priorities[i-1] = rank(i-1);
            if (i < priorities.size()) priorities[i] = rank(i);
        }
        return ids;
    }

public:
    explicit Wren(ct::models::ModelReader& reader)
        : model(dynamic_pointer_cast<const ct::models::SequenceToSequenceModel>(
              ct::models::Model::load(reader, ct::Device::CPU, 0, ct::ComputeType::INT8_FLOAT32))),
          translator(model, ct::ReplicaPoolConfig{3}) {
        auto stream = reader.get_required_file("merges.bin", true);
        stream->seekg(0, ios::end);
        auto bytes = stream->tellg();
        if (bytes <= 0 || bytes % 8 || bytes > 8 * 1024 * 1024)
            throw runtime_error("Invalid BPE table size");
        ranks.resize(bytes / 8);
        stream->seekg(0);
        if (!stream->read(reinterpret_cast<char*>(ranks.data()), bytes))
            throw runtime_error("Incomplete BPE table");
    }

    string translate(const string& from, const string& to, const string& text) {
        const auto ids = encode(text);
        const auto& vocab = model->get_source_vocabulary();
        string output;
        for (size_t start = 0; start < ids.size();) {
            size_t end = min(start + 254, ids.size());
            if (end < ids.size()) {
                for (auto i = end; i > start + 127; --i) {
                    if (vocab.to_token(ids[i]).find("▁") == 0) { end = i; break; }
                }
            }
            vector<string> source{tag(from)};
            for (; start < end; ++start) source.push_back(vocab.to_token(ids[start]));
            source.emplace_back("<eos>");
            ct::TranslationOptions opts;
            opts.beam_size = 2;
            opts.max_decoding_length = size_t(source.size() * 2.2) + 25;
            auto batch = translator.translate_batch({source}, {{tag(to)}}, opts);
            string part;
            for (const auto& token : batch.at(0).hypotheses.at(0)) {
                if (token == tag(to)) continue;
                if (token.size() == 6 && token.compare(0, 3, "<0x") == 0 && token.back() == '>')
                    part += char(strtoul(token.c_str()+3, nullptr, 16));
                else part += token;
            }
            replaceAll(part, "▁", " ");
            for (string q : {"«", "“", "《"}) replaceAll(part, q + " ", q);
            for (string q : {"»", "”", "》"}) replaceAll(part, " " + q, q);
            if (part.empty()) throw runtime_error("Empty Wren translation");
            if (!output.empty() && part.front() != ' ') output += ' ';
            output += part;
        }
        return output;
    }
};

#ifdef __ANDROID__
#include <jni.h>
#include <android/log.h>

static string javaString(JNIEnv* env, jstring value) {
    const char* p = env->GetStringUTFChars(value, nullptr);
    if (!p) throw runtime_error("Invalid string");
    string result(p);
    env->ReleaseStringUTFChars(value, p);
    return result;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_speechnotes_speech_native_Translator_openWren(JNIEnv* env, jobject, jstring directory) {
    try {
        ct::models::ModelFileReader reader(javaString(env, directory));
        return reinterpret_cast<jlong>(new Wren(reader));
    } catch (const exception& e) {
        __android_log_print(ANDROID_LOG_ERROR, "Wren", "Load failed: %s", e.what());
        return 0;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_speechnotes_speech_native_Translator_closeWren(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Wren*>(handle);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_example_speechnotes_speech_native_Translator_translateWren(
    JNIEnv* env, jobject, jlong handle, jstring from, jstring to, jbyteArray input) {
    try {
        string text(env->GetArrayLength(input), 0);
        env->GetByteArrayRegion(input, 0, text.size(), reinterpret_cast<jbyte*>(text.data()));
        auto result = reinterpret_cast<Wren*>(handle)->translate(javaString(env, from), javaString(env, to), text);
        auto bytes = env->NewByteArray(result.size());
        if (bytes) env->SetByteArrayRegion(bytes, 0, result.size(), reinterpret_cast<const jbyte*>(result.data()));
        return bytes;
    } catch (const exception&) {
        __android_log_print(ANDROID_LOG_ERROR, "Wren", "Translation failed");
        return nullptr;
    }
}
#else
int main(int argc, char** argv) {
    if (argc != 2) return 1;
    ct::models::ModelFileReader reader(argv[1]);
    Wren wren(reader);
    string from, to, text;
    while (cin >> from >> to && getline(cin, text))
        cout << wren.translate(from, to, text.substr(1)) << endl;
}
#endif
