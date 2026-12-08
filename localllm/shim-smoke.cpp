// shim-smoke.cpp — 在 Termux 里直接按 Go 的调用顺序打一遍 libenote_llm.so。
//
// 目的：把「dlopen → open → load → generate ×2 → stats → unload → 再 load」这段
// Go 侧逻辑（go/localllm.go）先在手机上验一遍，不用等 APK 装好才发现 shim 自己的 bug
// （KV 缓存没清、状态没重置、卸载后再加载崩溃这几类）。调用顺序/参数与 Go 那侧一致。
//
//   clang++ -std=c++17 -O2 -o bench/shim-smoke shim-smoke.cpp -ldl
//   ./bench/shim-smoke localllm/out/arm64-v8a/libenote_llm.so work/qwen05b-txt prompts/system.txt
#include <dlfcn.h>

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <sstream>
#include <string>
#include <chrono>

using fn_open = int32_t (*)(char*, int32_t);
using fn_load = int32_t (*)(const char*, int32_t, int32_t, char*, int32_t);
using fn_generate = int32_t (*)(const char*, const char*, int32_t, char*, int32_t, char*, int32_t);
using fn_stats = int32_t (*)(char*, int32_t);
using fn_loaded = int32_t (*)();
using fn_cancel = void (*)();
using fn_unload = void (*)();

static std::string read_file(const char* path) {
    std::ifstream in(path);
    std::stringstream ss;
    ss << in.rdbuf();
    return ss.str();
}

int main(int argc, char** argv) {
    if (argc < 4) {
        fprintf(stderr, "usage: %s <shim.so> <modelDir> <system.txt> [user.txt]\n", argv[0]);
        return 2;
    }
    void* h = dlopen(argv[1], RTLD_NOW | RTLD_LOCAL);
    if (h == nullptr) { fprintf(stderr, "dlopen: %s\n", dlerror()); return 1; }
    auto open_ = (fn_open) dlsym(h, "enote_llm_open");
    auto load = (fn_load) dlsym(h, "enote_llm_load");
    auto generate = (fn_generate) dlsym(h, "enote_llm_generate");
    auto stats = (fn_stats) dlsym(h, "enote_llm_stats");
    auto loaded = (fn_loaded) dlsym(h, "enote_llm_loaded");
    auto cancel = (fn_cancel) dlsym(h, "enote_llm_cancel");
    auto unload = (fn_unload) dlsym(h, "enote_llm_unload");
    if (!open_ || !load || !generate || !stats || !loaded || !unload) {
        fprintf(stderr, "缺导出符号\n");
        return 1;
    }
    char err[1024] = {0};
    if (open_(err, sizeof err) != 0) { fprintf(stderr, "open: %s\n", err); return 1; }
    std::string dir = argv[2];
    std::string cfg = dir + "/config.json";
    std::string system = read_file(argv[3]);
    std::string user = argc > 4 ? read_file(argv[4]) : "用一句话说明你是谁。";

    auto t0 = std::chrono::steady_clock::now();
    if (load(cfg.c_str(), 4, 512, err, sizeof err) != 0) { fprintf(stderr, "load: %s\n", err); return 1; }
    auto ms = [](auto a, auto b) {
        return (long long) std::chrono::duration_cast<std::chrono::milliseconds>(b - a).count();
    };
    printf("load ok, %lld ms, loaded=%d\n", ms(t0, std::chrono::steady_clock::now()), loaded());

    char out[256 << 10];
    for (int round = 1; round <= 2; ++round) {
        auto s0 = std::chrono::steady_clock::now();
        int32_t n = generate(system.c_str(), user.c_str(), 400, out, sizeof out, err, sizeof err);
        if (n < 0) { fprintf(stderr, "generate #%d: %s\n", round, err); return 1; }
        printf("\n===== round %d (%lld ms, %d chars)\n%s\n", round, ms(s0, std::chrono::steady_clock::now()), n, out);
        stats(err, sizeof err);
        printf("-- stats: %s\n", err);
    }

    // 卸载再加载：app 里「空闲 5 分钟释放权重」走的就是这条路
    unload();
    printf("\nafter unload: loaded=%d\n", loaded());
    if (load(cfg.c_str(), 4, 256, err, sizeof err) != 0) { fprintf(stderr, "reload: %s\n", err); return 1; }
    int32_t n = generate(system.c_str(), "说一句「重启成功」。", 32, out, sizeof out, err, sizeof err);
    if (n < 0) { fprintf(stderr, "generate #3: %s\n", err); return 1; }
    printf("reload + generate ok: %s\n", out);
    if (cancel) cancel();  // 没在生成时调用必须是无操作
    unload();
    dlclose(h);
    printf("\nall good\n");
    return 0;
}
