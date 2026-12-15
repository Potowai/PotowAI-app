// PotowAI — llama.cpp JNI bridge (arm64 Android, CPU backend).
//
// Contract with Kotlin (com.assistant.potowai.inference.EmbeddedLlamaNative):
//   String nativeChat(String modelPath, String messagesJson,
//                     String toolsJson, int maxTokens, float temperature)
// messagesJson: JSON array [{"role":"system","content":"..."}, ...]
// toolsJson:    OpenAI-style tools array JSON, or "" / "[]" when unused.
// Returns the raw generated text, or "ERROR: <message>" on failure.
//
// Tool definitions are appended to the system prompt as JSON instructions:
// the low-level llama_chat_apply_template API has no tools parameter, so the
// model is asked to answer tool requests as a JSON object, which the Kotlin
// provider then parses into structured tool_calls (same recovery path as the
// HTTP provider). One model/context is cached at a time; calls are serialised
// with a mutex (the agent loop is sequential by design).

#include <jni.h>

#include <mutex>
#include <string>
#include <vector>
#include <cstring>
#include <cstdlib>
#include <exception>

#include "llama.h"

namespace {

std::mutex g_mutex;
llama_model * g_model = nullptr;
llama_context * g_ctx = nullptr;
std::string g_path;
bool g_backend_ready = false;

constexpr int32_t kNCtx = 8192;
constexpr int32_t kNThreads = 6;

// ---------- minimal JSON string extraction (messages only) ----------

void appendUtf8(std::string & out, unsigned int cp) {
    if (cp < 0x80) {
        out.push_back(static_cast<char>(cp));
    } else if (cp < 0x800) {
        out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
    } else {
        out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
    }
}

// p points at the opening quote. On success returns the decoded string and
// advances p past the closing quote.
bool parseJsonString(const char *& p, std::string & out) {
    if (*p != '"') return false;
    p++;
    out.clear();
    while (*p) {
        char c = *p++;
        if (c == '"') return true;
        if (c == '\\') {
            char e = *p++;
            switch (e) {
                case '"': out.push_back('"'); break;
                case '\\': out.push_back('\\'); break;
                case '/': out.push_back('/'); break;
                case 'b': out.push_back('\b'); break;
                case 'f': out.push_back('\f'); break;
                case 'n': out.push_back('\n'); break;
                case 'r': out.push_back('\r'); break;
                case 't': out.push_back('\t'); break;
                case 'u': {
                    unsigned int cp = 0;
                    for (int i = 0; i < 4 && *p; i++, p++) {
                        cp <<= 4;
                        if (*p >= '0' && *p <= '9') cp += *p - '0';
                        else if (*p >= 'a' && *p <= 'f') cp += *p - 'a' + 10;
                        else if (*p >= 'A' && *p <= 'F') cp += *p - 'A' + 10;
                    }
                    appendUtf8(out, cp);
                    break;
                }
                default: out.push_back(e); break;
            }
        } else {
            out.push_back(c);
        }
    }
    return false;
}

// Find `"key" : "value"` starting at or after p; value is parsed as a JSON
// string. Content may be null -> empty. Advances p past the value (or leaves
// p at the null token). Returns false if key not found before limit.
bool findJsonStringField(const char *& p, const char * limit, const char * key, std::string & out) {
    const std::string needle = std::string("\"") + key + "\"";
    while (p < limit) {
        const char * hit = std::strstr(p, needle.c_str());
        if (!hit || hit >= limit) return false;
        const char * q = hit + needle.size();
        while (q < limit && (*q == ':' || *q == ' ' || *q == '\t' || *q == '\n' || *q == '\r')) q++;
        if (q >= limit) return false;
        if (*q == '"') {
            p = q;
            return parseJsonString(p, out);
        }
        // null / number / object: treat as empty and continue after the key.
        out.clear();
        p = q;
        return true;
    }
    return false;
}

struct ChatMsg {
    std::string role;
    std::string content;
};

std::vector<ChatMsg> parseMessages(const std::string & json) {
    std::vector<ChatMsg> msgs;
    const char * p = json.c_str();
    const char * end = p + json.size();
    while (p < end) {
        ChatMsg m;
        if (!findJsonStringField(p, end, "role", m.role)) break;
        if (!findJsonStringField(p, end, "content", m.content)) {
            m.content.clear();
        }
        if (!m.role.empty()) msgs.push_back(std::move(m));
    }
    return msgs;
}

std::string manualChatMlPrompt(const std::vector<ChatMsg> & msgs) {
    std::string out;
    for (const auto & m : msgs) {
        out += "<|im_start|>";
        out += m.role;
        out += "\n";
        out += m.content;
        out += "<|im_end|>\n";
    }
    out += "<|im_start|>assistant\n";
    return out;
}

// ---------- model / context lifecycle ----------

std::string ensureLoaded(const std::string & path) {
    if (g_ctx && g_path == path) return "";
    if (g_ctx) {
        llama_free(g_ctx);
        g_ctx = nullptr;
    }
    if (g_model) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
    g_path.clear();

    if (!g_backend_ready) {
        llama_backend_init();
        g_backend_ready = true;
    }

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0;
    g_model = llama_model_load_from_file(path.c_str(), mparams);
    if (!g_model) return "ERROR: could not load model file (corrupt or unsupported?)";

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = kNCtx;
    cparams.n_threads = kNThreads;
    cparams.n_threads_batch = kNThreads;
    cparams.n_ubatch = 512;
    g_ctx = llama_init_from_model(g_model, cparams);
    if (!g_ctx) {
        llama_model_free(g_model);
        g_model = nullptr;
        return "ERROR: could not create llama context";
    }
    g_path = path;
    return "";
}

std::string runChat(const std::string & modelPath, const std::string & messagesJson,
                    const std::string & toolsJson, int32_t maxTokens, float temperature) {
    std::string err = ensureLoaded(modelPath);
    if (!err.empty()) return err;

    std::vector<ChatMsg> msgs = parseMessages(messagesJson);
    if (msgs.empty()) return "ERROR: no messages to send to the model";

    // Inject tool definitions into the system prompt (see file header).
    if (!toolsJson.empty() && toolsJson != "[]" && toolsJson != "null") {
        std::string instr =
            "\n\nTools available. When the user asks you to use one, reply ONLY "
            "with a JSON object like: {\"tool_calls\":[{\"id\":\"call_1\","
            "\"function\":{\"name\":\"TOOL_NAME\",\"arguments\":\"{}\"}}]} "
            "where arguments is a JSON string. Do not explain the JSON. "
            "Tools: " + toolsJson;
        bool injected = false;
        for (auto & m : msgs) {
            if (m.role == "system") {
                m.content += instr;
                injected = true;
                break;
            }
        }
        if (!injected) {
            msgs.insert(msgs.begin(), ChatMsg{"system", "You are a concise voice assistant." + instr});
        }
    }

    const llama_vocab * vocab = llama_model_get_vocab(g_model);

    // Build the prompt via the model's chat template when available.
    std::string prompt;
    const char * tmpl = llama_model_chat_template(g_model, nullptr);
    bool templated = false;
    if (tmpl) {
        std::vector<llama_chat_message> chat;
        chat.reserve(msgs.size());
        for (const auto & m : msgs) chat.push_back({m.role.c_str(), m.content.c_str()});
        size_t totalLen = 8192;
        for (const auto & m : msgs) totalLen += 2 * (m.role.size() + m.content.size());
        for (int attempt = 0; attempt < 3 && !templated; attempt++) {
            std::vector<char> buf(totalLen);
            int32_t written = llama_chat_apply_template(
                tmpl, chat.data(), chat.size(), true, buf.data(), (int32_t) buf.size());
            if (written < 0) break;
            if ((size_t) written >= buf.size()) {
                totalLen = (size_t) written + 1024;
                continue;
            }
            prompt.assign(buf.data(), (size_t) written);
            templated = true;
        }
    }
    if (!templated) prompt = manualChatMlPrompt(msgs);

    // Tokenize (special tokens like <|im_start|> must parse as specials).
    std::vector<llama_token> tokens(prompt.size() + 64);
    int32_t nTokens = llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(),
                                     tokens.data(), (int32_t) tokens.size(),
                                     false, true);
    if (nTokens < 0) {
        tokens.resize(prompt.size() * 2 + 64);
        nTokens = llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(),
                                 tokens.data(), (int32_t) tokens.size(), false, true);
    }
    if (nTokens <= 0) return "ERROR: could not tokenize the prompt";
    tokens.resize((size_t) nTokens);

    // Ensure BOS first (templates may or may not include it).
    llama_token bos = llama_vocab_bos(vocab);
    if (bos != LLAMA_TOKEN_NULL && (tokens.empty() || tokens[0] != bos)) {
        tokens.insert(tokens.begin(), bos);
    }

    // Keep prompt + generation inside the context window (middle truncation).
    const int32_t budget = kNCtx - maxTokens;
    if ((int32_t) tokens.size() > budget && budget > 256) {
        const size_t keepHead = 64;
        const size_t keepTail = (size_t) budget - keepHead;
        std::vector<llama_token> trimmed;
        trimmed.insert(trimmed.end(), tokens.begin(), tokens.begin() + keepHead);
        trimmed.insert(trimmed.end(), tokens.end() - keepTail, tokens.end());
        tokens = std::move(trimmed);
    }

    llama_memory_clear(llama_get_memory(g_ctx), false);

    llama_batch batch = llama_batch_init((int32_t) tokens.size() + maxTokens, 0, 1);
    auto fillBatch = [&](const llama_token * toks, int32_t n, int32_t pos0, bool lastLogits) {
        batch.n_tokens = n;
        for (int32_t i = 0; i < n; i++) {
            batch.token[i] = toks[i];
            batch.pos[i] = pos0 + i;
            batch.n_seq_id[i] = 1;
            batch.seq_id[i][0] = 0;
            batch.logits[i] = lastLogits && (i == n - 1);
        }
    };

    fillBatch(tokens.data(), (int32_t) tokens.size(), 0, true);
    if (llama_decode(g_ctx, batch) != 0) {
        llama_batch_free(batch);
        return "ERROR: llama_decode failed on the prompt";
    }

    // Sampler: greedy for near-zero temperature, else temp + dist.
    llama_sampler * smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (temperature <= 0.05f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(42));
    }

    const llama_token eos = llama_vocab_eos(vocab);
    std::string output;
    int32_t nPast = (int32_t) tokens.size();
    char pieceBuf[512];

    for (int32_t step = 0; step < maxTokens; step++) {
        llama_token id = llama_sampler_sample(smpl, g_ctx, -1);
        if (id == eos) break;
        int32_t plen = llama_token_to_piece(vocab, id, pieceBuf, (int32_t) sizeof(pieceBuf), 0, false);
        if (plen < 0) {
            std::vector<char> big((size_t) -plen);
            plen = llama_token_to_piece(vocab, id, big.data(), (int32_t) big.size(), 0, false);
            if (plen > 0) output.append(big.data(), (size_t) plen);
        } else if (plen > 0) {
            output.append(pieceBuf, (size_t) plen);
        }
        // Stop at an end-of-turn marker that is not the EOS id (ChatML models).
        size_t imEnd = output.find("<|im_end|>");
        if (imEnd != std::string::npos) {
            output.erase(imEnd);
            break;
        }
        if (output.size() > 16384) break;
        if (nPast >= kNCtx - 1) break;

        fillBatch(&id, 1, nPast, true);
        if (llama_decode(g_ctx, batch) != 0) break;
        nPast++;
    }

    llama_sampler_free(smpl);
    llama_batch_free(batch);
    return output;
}

} // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_assistant_potowai_inference_EmbeddedLlamaNative_nativeChat(
    JNIEnv * env, jclass /*clazz*/,
    jstring modelPath, jstring messagesJson, jstring toolsJson,
    jint maxTokens, jfloat temperature) {

    std::string path, messages, tools;
    if (modelPath) {
        const char * s = env->GetStringUTFChars(modelPath, nullptr);
        path = s ? s : "";
        if (s) env->ReleaseStringUTFChars(modelPath, s);
    }
    if (messagesJson) {
        const char * s = env->GetStringUTFChars(messagesJson, nullptr);
        messages = s ? s : "";
        if (s) env->ReleaseStringUTFChars(messagesJson, s);
    }
    if (toolsJson) {
        const char * s = env->GetStringUTFChars(toolsJson, nullptr);
        tools = s ? s : "";
        if (s) env->ReleaseStringUTFChars(toolsJson, s);
    }

    std::string result;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        int32_t capped = maxTokens <= 0 ? 512 : (maxTokens > 2048 ? 2048 : maxTokens);
        result = runChat(path, messages, tools, capped, temperature);
    } catch (const std::exception & e) {
        // Never let a C++ exception cross the JNI boundary (crash): report
        // its exact message so the app's Test engine can show it.
        result = std::string("ERROR: C++ exception during inference: ") + e.what();
    } catch (...) {
        result = "ERROR: unknown C++ exception during inference";
    }
    return env->NewStringUTF(result.c_str());
}
