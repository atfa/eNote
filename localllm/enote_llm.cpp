// enote_llm.cpp — thin C shim over the MNN LLM engine (libllm.so / libMNN.so), used by
// eNote's Go side through dlopen(). Everything below is our own code; the engine is the
// pinned MNN 3.6.2 prebuilt Android runtime (see mnn-deps.py for the exact release).
//
// Why a C shim instead of linking MNN into the Go binary:
//   * Go's cgo would need a C++ toolchain in the c-shared link step and would make
//     libllm.so a hard DT_NEEDED of libenote.so — a missing/broken engine then fails the
//     whole app at startup instead of degrading to "本机模型不可用".
//   * dlopen gives us a clean unload path: the weights are 0.5–1.1 GB, so the app must be
//     able to hand the memory back (see enote_llm_unload) without restarting.
//
// Contract with Go (all return 0 on success, negative on failure; n_* are byte lengths):
//   int32_t enote_llm_open  (char* err, int32_t cap)           dlopen + resolve
//   int32_t enote_llm_load  (const char* config, int32_t threads, int32_t maxTokens, char* err, int32_t cap)
//   int32_t enote_llm_generate(const char* system, const char* user, int32_t maxTokens,
//                              char* out, int32_t outCap, char* err, int32_t cap)  -> chars written
//   int32_t enote_llm_stats (char* out, int32_t cap)   JSON: perf counters of the last run
//   int32_t enote_llm_loaded(void)
//   void    enote_llm_cancel(void)                     ask the decode loop to stop
//   void    enote_llm_unload(void)                     free the engine + weights
#include <atomic>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <chrono>
#include <memory>
#include <mutex>
#include <streambuf>
#include <string>

#include <llm.hpp>

namespace {

using MNN::Transformer::ChatMessages;

/**
 * 把 ostream 写进来的内容收进一个 string，替掉 std::stringstream。
 *
 * 为什么不用 stringstream：APK 里只有一份 libc++_shared.so，而它的两个消费者要的东西不一样——
 * quickbird 的 opencv 4.5.3 要 `__sfp_handle_exceptions`，MNN 时代的库要 sstream 那一族的
 * VTT/VTV 表（basic_stringstream / basic_ostringstream / basic_stringbuf::str）。
 * 手机上 10 份平台 libc++（libc++_shared_n1..n10）里没有任何一份同时有这两样：
 * sfp 在 n3/n5，VTT 在 n2/n4/n6/n8。原来 APK 里带的是 MNN 时代那份（有 VTT、没 sfp），
 * 为了 opencv 换成 n5 之后，shim 就在 dlopen 时报 "cannot locate symbol _ZTTV...ostringstream"。
 * 与其再塞第二份 libc++（两份各自的静态状态更容易出事），不如让这 34 KB 的 shim 自己不用它们。
 */
class SinkBuf : public std::streambuf {
public:
  std::string text;

protected:
  std::streamsize xsputn(const char* s, std::streamsize n) override {
    text.append(s, (size_t) n);
    return n;
  }
  int_type overflow(int_type c) override {
    if (c != traits_type::eof()) text.push_back((char) c);
    return c;
  }
};
using MNN::Transformer::Llm;
using MNN::Transformer::LlmContext;
using MNN::Transformer::LlmStatus;

std::mutex g_mutex;                       // one engine, one generation at a time
std::unique_ptr<Llm> g_llm;
std::string g_error;
long long g_load_ms = 0;
long long g_last_ms = 0;
std::atomic<int> g_generating{0};

long long now_ms() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
                   std::chrono::steady_clock::now().time_since_epoch())
            .count();
}

int peak_rss_mb() {
    FILE* f = fopen("/proc/self/status", "r");
    if (f == nullptr) return -1;
    char line[256];
    int mb = -1;
    while (fgets(line, sizeof line, f) != nullptr) {
        if (strncmp(line, "VmHWM:", 6) == 0) {
            mb = atoi(line + 6) / 1024;
            break;
        }
    }
    fclose(f);
    return mb;
}

int fail(char* err, int cap, const std::string& msg) {
    g_error = msg;
    if (err != nullptr && cap > 0) {
        snprintf(err, (size_t) cap, "%s", msg.c_str());
    }
    return -1;
}

void set_error(char* err, int cap, const std::string& msg) {
    g_error = msg;
    if (err != nullptr && cap > 0) snprintf(err, (size_t) cap, "%s", msg.c_str());
}

// <eop> is the export's end-of-prompt marker; it must never reach the caller.
void strip_end_token(std::string& text) {
    for (size_t at = text.find("<eop>"); at != std::string::npos; at = text.find("<eop>", at)) {
        text.erase(at, 5);
    }
}

}  // namespace

extern "C" {

// -fvisibility=hidden 让所有符号默认隐藏（我们只想导出这 8 个）。这不是可选的：
// 漏了 ENOTE_API，Go 侧 dlsym 全是 NULL，报「缺少导出符号」。
#define ENOTE_API __attribute__((visibility("default")))

ENOTE_API const char* enote_llm_version(void) { return "mnn-3.6.2"; }

ENOTE_API int32_t enote_llm_open(char* err, int32_t cap) {
    // Nothing to dlopen here: this file *is* the library Go dlopen()s, and libllm/libMNN
    // are its DT_NEEDED, so reaching this line already proves the engine resolved.
    // Go uses it as a cheap "the shim actually loaded" probe before touching weights.
    (void) err;
    (void) cap;
    return 0;
}

ENOTE_API int32_t enote_llm_load(const char* config, int32_t threads, int32_t maxTokens, char* err, int32_t cap) {
    if (config == nullptr || *config == '\0') return fail(err, cap, "缺少模型配置路径");
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_generating.load() != 0) return fail(err, cap, "正在生成，请稍后再试");
    if (threads < 1) threads = 1;
    if (threads > 8) threads = 8;
    if (maxTokens < 16) maxTokens = 16;
    if (g_llm != nullptr) {
        g_llm.reset();
    }
    long long t0 = now_ms();
    try {
        g_llm.reset(Llm::createLLM(std::string(config)));
    } catch (const std::exception& e) {
        return fail(err, cap, std::string("createLLM 异常: ") + e.what());
    } catch (...) {
        return fail(err, cap, "createLLM 未知异常");
    }
    if (g_llm == nullptr) return fail(err, cap, "createLLM 失败（配置读不出来或模型文件缺失）");
    // 手写而不是 ostringstream：见上面 SinkBuf 的注释（少依赖 sstream 一族符号）。
    // penalty 1.05 → 1.15 是端侧实测的结论（localllm/sweep）：同一份提示词、21 次推理里
    // JSON 合法 18→20、待办命中 14→24、凭空数字 6→2；temperature 0 会让 2B 直接吐乱码，不要试。
    char cfg[512];
    snprintf(cfg, sizeof cfg,
             "{\"async\":false,\"thread_num\":%d"
             ",\"temperature\":0.2,\"topP\":0.9,\"min_p\":0.05,\"penalty\":1.15"
             ",\"max_new_tokens\":%d"
             ",\"jinja\":{\"context\":{\"enable_thinking\":false}}}",
             threads, maxTokens);
    g_llm->set_config(cfg);
    bool ok = false;
    try {
        ok = g_llm->load();
    } catch (const std::exception& e) {
        g_llm.reset();
        return fail(err, cap, std::string("load 异常: ") + e.what());
    } catch (...) {
        g_llm.reset();
        return fail(err, cap, "load 未知异常");
    }
    if (!ok) {
        g_llm.reset();
        return fail(err, cap, "模型加载失败：检查 model/weight/tokenizer 是否齐全，"
                              "llm_config.json 里 is_visual 必须是 false");
    }
    g_load_ms = now_ms() - t0;
    g_error.clear();
    return 0;
}

ENOTE_API int32_t enote_llm_generate(const char* system, const char* user, int32_t maxTokens,
                           char* out, int32_t outCap, char* err, int32_t cap) {
    if (out == nullptr || outCap <= 1) return fail(err, cap, "输出缓冲区无效");
    out[0] = '\0';
    if (user == nullptr || *user == '\0') return fail(err, cap, "输入为空");
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_llm == nullptr) return fail(err, cap, "模型未加载");
    if (maxTokens < 16) maxTokens = 16;

    ChatMessages messages;
    if (system != nullptr && *system != '\0') messages.emplace_back("system", std::string(system));
    messages.emplace_back("user", std::string(user));

    const auto* context = g_llm->getContext();
    if (context == nullptr) return fail(err, cap, "引擎没有 context");
    // Stateless per note: drop the previous round's KV cache, then mark the context RUNNING.
    // Without the status write the prebuilt runtime can keep the finished state and replay
    // the whole history (measured: 68 s instead of 0.5 s for a 40-char prompt).
    g_llm->reset();
    const_cast<LlmContext*>(context)->status = LlmStatus::RUNNING;
    g_generating.store(1);
    long long t0 = now_ms();
    SinkBuf sink;
    std::ostream stream(&sink);
    try {
        g_llm->response(messages, &stream, "<eop>", maxTokens);
    } catch (const std::exception& e) {
        g_generating.store(0);
        const_cast<LlmContext*>(context)->status = LlmStatus::RUNNING;
        return fail(err, cap, std::string("生成异常: ") + e.what());
    } catch (...) {
        g_generating.store(0);
        const_cast<LlmContext*>(context)->status = LlmStatus::RUNNING;
        return fail(err, cap, "生成未知异常");
    }
    g_generating.store(0);
    g_last_ms = now_ms() - t0;
    if (context->status == LlmStatus::USER_CANCEL) {
        const_cast<LlmContext*>(context)->status = LlmStatus::RUNNING;
        return fail(err, cap, "已取消");
    }
    std::string text = sink.text;
    strip_end_token(text);
    int32_t n = (int32_t) text.size();
    if (n > outCap - 1) n = outCap - 1;
    memcpy(out, text.data(), (size_t) n);
    out[n] = '\0';
    g_error.clear();
    return n;
}

ENOTE_API int32_t enote_llm_stats(char* out, int32_t cap) {
    if (out == nullptr || cap <= 1) return -1;
    int promptTokens = 0, genTokens = 0;
    double prefillMs = 0, decodeMs = 0, ttfaMs = 0;
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        if (g_llm != nullptr) {
            const auto* context = g_llm->getContext();
            if (context != nullptr) {
                promptTokens = context->prompt_len;
                genTokens = context->gen_seq_len;
                prefillMs = context->prefill_us / 1000.0;
                decodeMs = context->decode_us / 1000.0;
                ttfaMs = context->ttfa_us / 1000.0;
            }
        }
    }
    int n = snprintf(out, (size_t) cap,
                     "{\"engine\":\"mnn-3.6.2\",\"loaded\":%s,\"loadMs\":%lld,\"lastMs\":%lld,"
                     "\"promptTokens\":%d,\"genTokens\":%d,\"prefillMs\":%.0f,\"decodeMs\":%.0f,"
                     "\"ttfaMs\":%.0f,\"tps\":%.2f,\"peakRssMb\":%d}",
                     g_llm != nullptr ? "true" : "false", g_load_ms, g_last_ms, promptTokens,
                     genTokens, prefillMs, decodeMs, ttfaMs,
                     decodeMs > 0 ? genTokens / (decodeMs / 1000.0) : 0.0, peak_rss_mb());
    return n;
}

ENOTE_API int32_t enote_llm_loaded(void) { return g_llm != nullptr ? 1 : 0; }

ENOTE_API const char* enote_llm_error(void) { return g_error.c_str(); }

ENOTE_API void enote_llm_cancel(void) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_llm == nullptr || g_generating.load() == 0) return;
    const auto* context = g_llm->getContext();
    if (context != nullptr) const_cast<LlmContext*>(context)->status = LlmStatus::USER_CANCEL;
}

ENOTE_API void enote_llm_unload(void) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_generating.load() != 0) return;
    g_llm.reset();
}

}  // extern "C"
