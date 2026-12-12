// Headless runner for the on-device MNN LLM: same engine path the eNote app will use,
// but from a Termux shell so prompt/quality/timing questions can be answered without an APK.
//
// usage: llm-run <modelDir> <systemFile|-> <userFile> [maxTokens] [threads] [extraConfigJSON]
//
// extraConfigJSON is spliced into set_config after the defaults, so one build can sweep
// sampling parameters without recompiling: '{"temperature":0}' beats the file's 0.2.
// prints a small JSON header line then the raw text, so a caller can pipe it into python.
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <cstring>
#include <streambuf>
#include <string>
#include <chrono>
#include <memory>

#include <llm.hpp>

using namespace MNN::Transformer;

static long long now_ms() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now().time_since_epoch()).count();
}

// 不用 ifstream / stringstream：Termux 的 clang 链 Termux 那份 libc++，MNN 预编译库
// 是按 NDK 的 libc++ 编的，fstream/sstream 的 vtable 符号两家对不上，ld 阶段就报
// undefined symbol（enote_llm.cpp 里的 SinkBuf 是同一个坑的另一半）。
static int peak_rss_mb() {
    FILE* f = fopen("/proc/self/status", "r");
    if (f == nullptr) return -1;
    char line[512];
    int mb = -1;
    while (fgets(line, sizeof line, f)) {
        if (!strncmp(line, "VmHWM:", 6)) { mb = atoi(line + 6) / 1024; break; }
    }
    fclose(f);
    return mb;
}

static std::string read_file(const char* path) {
    FILE* f = fopen(path, "rb");
    if (f == nullptr) return std::string();
    std::string out;
    char buf[1 << 16];
    size_t n;
    while ((n = fread(buf, 1, sizeof buf, f)) > 0) out.append(buf, n);
    fclose(f);
    return out;
}

/** 把 ostream 写进来的内容收进 string，替掉 std::stringstream（理由同上）。 */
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

int main(int argc, char** argv) {
    if (argc < 4) {
        fprintf(stderr, "usage: %s <modelDir> <systemFile|-> <userFile> [maxTokens] [threads]\n", argv[0]);
        return 2;
    }
    std::string dir = argv[1];
    int maxTokens = argc > 4 ? atoi(argv[4]) : 512;
    int threads = argc > 5 ? atoi(argv[5]) : 4;
    std::string extra = argc > 6 ? argv[6] : "";

    long long t0 = now_ms();
    std::unique_ptr<Llm> llm(Llm::createLLM(dir + "/config.json"));
    if (llm == nullptr) { fprintf(stderr, "createLLM failed\n"); return 1; }
    char cfg[512];
    snprintf(cfg, sizeof cfg,
             "{\"async\":false,\"thread_num\":%d"
             ",\"temperature\":0.2,\"topP\":0.9,\"min_p\":0.05,\"penalty\":1.15"
             ",\"max_new_tokens\":%d"
             ",\"jinja\":{\"context\":{\"enable_thinking\":false}}}",
             threads, maxTokens);
    std::string full(cfg);
    if (!extra.empty()) {
        // 合并方式：extra 是完整 JSON 时覆盖，否则按对象片段拼进去。
        if (extra.front() == '{') {
            full = extra;
            if (full.find("max_new_tokens") == std::string::npos) {
                full.insert(full.size() - 1, ",\"max_new_tokens\":" + std::to_string(maxTokens));
            }
            if (full.find("thread_num") == std::string::npos) {
                full.insert(full.size() - 1, ",\"thread_num\":" + std::to_string(threads));
            }
        }
    }
    fprintf(stderr, "config: %s\n", full.c_str());
    llm->set_config(full);
    bool loaded = llm->load();
    long long t1 = now_ms();
    if (!loaded) { fprintf(stderr, "load failed\n"); return 1; }

    std::string system = strcmp(argv[2], "-") == 0 ? "" : read_file(argv[2]);
    std::string user = read_file(argv[3]);

    ChatMessages messages;
    if (!system.empty()) messages.emplace_back("system", system);
    messages.emplace_back("user", user);
    const auto* context = llm->getContext();
    const_cast<LlmContext*>(context)->status = LlmStatus::RUNNING;
    long long s0 = now_ms();
    SinkBuf sink;
    std::ostream out(&sink);
    llm->response(messages, &out, "<eop>", maxTokens);
    long long s1 = now_ms();
    std::string text = sink.text;
    for (size_t at = text.find("<eop>"); at != std::string::npos; at = text.find("<eop>", at)) text.erase(at, 5);
    double decode_s = context->decode_us / 1e6;
    printf("{\"loadMs\":%lld,\"wallMs\":%lld,\"prefillMs\":%.0f,\"decodeMs\":%.0f,\"promptTokens\":%d,"
           "\"genTokens\":%d,\"tps\":%.1f,\"peakRssMb\":%d}\n",
           t1 - t0, s1 - s0, context->prefill_us / 1000.0, context->decode_us / 1000.0,
           context->prompt_len, context->gen_seq_len,
           decode_s > 0 ? context->gen_seq_len / decode_s : 0.0, peak_rss_mb());
    fwrite(text.data(), 1, text.size(), stdout);
    fputc('\n', stdout);
    return 0;
}
