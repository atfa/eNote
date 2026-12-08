// Headless bench for the on-device polish engine: same MNN LLM path the IME uses, run from a terminal
// against the model backup in Download. Prints load time, prefill/decode throughput, peak RSS and text.
#include <cstdio>
#include <cstring>
#include <fstream>
#include <sstream>
#include <string>
#include <vector>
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
    if (argc < 2) {
        fprintf(stderr, "usage: %s <modelDir> [maxTokens] [threads] [promptFile]\n", argv[0]);
        return 2;
    }
    std::string dir = argv[1];
    int maxTokens = argc > 2 ? atoi(argv[2]) : 128;
    int threads = argc > 3 ? atoi(argv[3]) : 4;
    std::string promptFile = argc > 4 ? argv[4] : "";

    std::string config = dir + "/config.json";
    long long t0 = now_ms();
    std::unique_ptr<Llm> llm(Llm::createLLM(config));
    if (llm == nullptr) { fprintf(stderr, "createLLM failed: %s\n", config.c_str()); return 1; }
    std::ostringstream extra;
    extra << "{\"async\":false,\"thread_num\":" << threads
          << ",\"temperature\":0.2,\"topP\":0.9,\"min_p\":0.05,\"penalty\":1.05"
          << ",\"jinja\":{\"context\":{\"enable_thinking\":false}}}";
    llm->set_config(extra.str());
    long long t1 = now_ms();
    bool loaded = llm->load();
    long long t2 = now_ms();
    printf("load: create=%lldms weights=%lldms ok=%d peak_rss=%dMB\n", t1 - t0, t2 - t1, (int) loaded, peak_rss_mb());
    if (!loaded) return 1;

    const auto* context = llm->getContext();
    std::string system = read_file((dir + "/polish-prompt.txt").c_str());
    if (promptFile.empty()) {
        std::vector<std::string> samples;
        {
            std::ifstream file((dir + "/polish-inputs.txt").c_str());
            std::string line;
            while (std::getline(file, line)) if (!line.empty()) samples.push_back(line);
        }
        if (samples.empty()) samples = {
            "嗯那个我们今天下午三点开会吧然后呢把上周的报表也带上",
            "我想问一下这个快递什么时候能到啊已经等了五天了",
            "帮我把这个文件发给张三然后把会议纪要更新一下谢谢",
        };
        std::stringstream warm;
        ChatMessages hello{{"user", "\u4f60\u597d"}};
        llm->response(hello, &warm, "<eop>", 1);
        printf("warmup done peak_rss=%dMB\n", peak_rss_mb());
        for (const std::string& sample : samples) {
            ChatMessages messages;
            if (!system.empty()) messages.emplace_back("system", system);
            messages.emplace_back("user", sample);
            if (getenv("KEEP") == nullptr) llm->reset();
            // The prebuilt runtime can leave the previous round in a finished state; without this the next
            // prefill replays the whole history (68 s instead of 0.5 s on a 40-character input).
            const_cast<LlmContext*>(llm->getContext())->status = LlmStatus::RUNNING;
            long long s0 = now_ms();
            std::stringstream out;
            llm->response(messages, &out, "<eop>", maxTokens);
            long long s1 = now_ms();
            double decode_s = context->decode_us / 1e6;
            printf("\n-- input: %s\n", sample.c_str());
            printf("   wall=%lldms ttfa=%.0fms prompt=%d gen=%d prefill=%.0fms decode=%.0fms decode_tps=%.2f\n",
                   s1 - s0, context->ttfa_us / 1000.0, context->prompt_len, context->gen_seq_len,
                   context->prefill_us / 1000.0, context->decode_us / 1000.0,
                   decode_s > 0 ? context->gen_seq_len / decode_s : 0.0);
            std::string text = out.str();
            for (size_t at = text.find("<eop>"); at != std::string::npos; at = text.find("<eop>", at)) text.erase(at, 5);
            printf("   out: %s\n   peak_rss=%dMB\n", text.c_str(), peak_rss_mb());
        }
        return 0;
    }

    std::string input = read_file(promptFile.c_str());
    ChatMessages messages;
    if (!system.empty()) messages.emplace_back("system", system);
    messages.emplace_back("user", input);
    llm->reset();
    long long s0 = now_ms();
    std::stringstream out;
    llm->response(messages, &out, "<eop>", maxTokens);
    long long s1 = now_ms();
    double decode_s = context->decode_us / 1e6;
    printf("\n-- input chars=%zu\n", input.size());
    printf("   wall=%lldms ttfa=%.0fms prompt=%d gen=%d prefill=%.0fms decode=%.0fms decode_tps=%.2f peak_rss=%dMB\n",
           s1 - s0, context->ttfa_us / 1000.0, context->prompt_len, context->gen_seq_len,
           context->prefill_us / 1000.0, context->decode_us / 1000.0,
           decode_s > 0 ? context->gen_seq_len / decode_s : 0.0, peak_rss_mb());
    std::string text = out.str();
    for (size_t at = text.find("<eop>"); at != std::string::npos; at = text.find("<eop>", at)) text.erase(at, 5);
    printf("   out: %s\n", text.c_str());
    return 0;
}
