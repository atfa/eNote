// Does MNN's set_config take effect *after* load()? The IME loads one engine per process and
// switches between three polish levels; re-loading 1 GB of weights on every level change is not an
// option, so the per-level sampling parameters can only ship if a live set_config is honoured.
//
// Test shape: same prompt, three phases. Phase A is squeezed to near-determinism (topP 0.01),
// phase C is wide open (topP 1.0, temperature 1.2); if the outputs of A repeat themselves and C
// does not, the runtime re-read the sampling pipeline between phases.
//
//   cfg-switch <modelDir> <promptFile> [maxTokens] [threads]
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <streambuf>
#include <string>
#include <memory>

#include <llm.hpp>

using namespace MNN::Transformer;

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

static std::string turn(Llm* llm, const std::string& system, const std::string& user, int maxTokens) {
    ChatMessages messages;
    if (!system.empty()) messages.emplace_back("system", system);
    messages.emplace_back("user", user);
    auto* context = const_cast<LlmContext*>(llm->getContext());
    context->status = LlmStatus::RUNNING;
    llm->reset();
    context->status = LlmStatus::RUNNING;
    SinkBuf sink;
    std::ostream out(&sink);
    llm->response(messages, &out, "<eop>", maxTokens);
    std::string text = sink.text;
    for (size_t at = text.find("<eop>"); at != std::string::npos; at = text.find("<eop>", at)) text.erase(at, 5);
    return text;
}

int main(int argc, char** argv) {
    if (argc < 3) {
        fprintf(stderr, "usage: %s <modelDir> <promptFile> [maxTokens] [threads]\n", argv[0]);
        return 2;
    }
    std::string dir = argv[1];
    std::string user = read_file(argv[2]);
    int maxTokens = argc > 3 ? atoi(argv[3]) : 48;
    int threads = argc > 4 ? atoi(argv[4]) : 4;

    std::unique_ptr<Llm> llm(Llm::createLLM(dir + "/config.json"));
    if (llm == nullptr) { fprintf(stderr, "createLLM failed\n"); return 1; }
    char cfg[512];
    snprintf(cfg, sizeof cfg,
             "{\"async\":false,\"thread_num\":%d,\"temperature\":0.01,\"topP\":0.01,\"min_p\":0.0,"
             "\"penalty\":1.0,\"max_new_tokens\":%d,\"jinja\":{\"context\":{\"enable_thinking\":false}}}",
             threads, maxTokens);
    llm->set_config(cfg);
    if (!llm->load()) { fprintf(stderr, "load failed\n"); return 1; }

    // A: topP 0.01 at load time.
    std::string a1 = turn(llm.get(), "", user, maxTokens);
    std::string a2 = turn(llm.get(), "", user, maxTokens);
    // B: live switch to a wide sampler.
    snprintf(cfg, sizeof cfg,
             "{\"async\":false,\"thread_num\":%d,\"temperature\":1.2,\"topP\":1.0,\"min_p\":0.0,"
             "\"penalty\":1.0,\"max_new_tokens\":%d,\"jinja\":{\"context\":{\"enable_thinking\":false}}}",
             threads, maxTokens);
    bool applied = llm->set_config(cfg);
    std::string b1 = turn(llm.get(), "", user, maxTokens);
    std::string b2 = turn(llm.get(), "", user, maxTokens);
    // C: live switch back to the narrow sampler.
    snprintf(cfg, sizeof cfg,
             "{\"async\":false,\"thread_num\":%d,\"temperature\":0.01,\"topP\":0.01,\"min_p\":0.0,"
             "\"penalty\":1.0,\"max_new_tokens\":%d,\"jinja\":{\"context\":{\"enable_thinking\":false}}}",
             threads, maxTokens);
    bool applied2 = llm->set_config(cfg);
    std::string c1 = turn(llm.get(), "", user, maxTokens);
    std::string c2 = turn(llm.get(), "", user, maxTokens);

    printf("set_config_after_load: %d/%d\n", applied ? 1 : 0, applied2 ? 1 : 0);
    printf("A same=%d\n  A1=%s\n  A2=%s\n", a1 == a2, a1.c_str(), a2.c_str());
    printf("B same=%d\n  B1=%s\n  B2=%s\n", b1 == b2, b1.c_str(), b2.c_str());
    printf("C same=%d\n  C1=%s\n  C2=%s\n", c1 == c2, c1.c_str(), c2.c_str());
    return 0;
}
