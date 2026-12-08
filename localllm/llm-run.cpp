// Headless runner for the on-device MNN LLM: same engine path the eNote app will use,
// but from a Termux shell so prompt/quality/timing questions can be answered without an APK.
//
// usage: llm-run <modelDir> <systemFile|-> <userFile> [maxTokens] [threads]
// prints a small JSON header line then the raw text, so a caller can pipe it into python.
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <sstream>
#include <string>
#include <chrono>
#include <memory>

#include <llm.hpp>

using namespace MNN::Transformer;

static long long now_ms() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now().time_since_epoch()).count();
}

static int peak_rss_mb() {
    std::ifstream status("/proc/self/status");
    std::string line;
    while (std::getline(status, line)) {
        if (line.compare(0, 6, "VmHWM:") == 0) return atoi(line.c_str() + 6) / 1024;
    }
    return -1;
}

static std::string read_file(const char* path) {
    std::ifstream in(path);
    std::stringstream ss;
    ss << in.rdbuf();
    return ss.str();
}

int main(int argc, char** argv) {
    if (argc < 4) {
        fprintf(stderr, "usage: %s <modelDir> <systemFile|-> <userFile> [maxTokens] [threads]\n", argv[0]);
        return 2;
    }
    std::string dir = argv[1];
    int maxTokens = argc > 4 ? atoi(argv[4]) : 512;
    int threads = argc > 5 ? atoi(argv[5]) : 4;

    long long t0 = now_ms();
    std::unique_ptr<Llm> llm(Llm::createLLM(dir + "/config.json"));
    if (llm == nullptr) { fprintf(stderr, "createLLM failed\n"); return 1; }
    std::ostringstream extra;
    extra << "{\"async\":false,\"thread_num\":" << threads
          << ",\"temperature\":0.2,\"topP\":0.9,\"min_p\":0.05,\"penalty\":1.05"
          << ",\"jinja\":{\"context\":{\"enable_thinking\":false}}}";
    llm->set_config(extra.str());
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
    std::stringstream out;
    llm->response(messages, &out, "<eop>", maxTokens);
    long long s1 = now_ms();
    std::string text = out.str();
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
