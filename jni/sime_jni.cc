// JNI bridge for the vendored Sime engine (Apache-2.0, see LICENSE).
//
// Adapted from SimeApp's sime_jni.cc: the T9 syllable helper and the next-word
// prediction call are dropped because this keyboard only needs sentence decoding,
// prefix completion and user-sentence learning. Decode results are kept in a
// process-wide vector and read back through typed accessors, so no String[]
// marshalling happens per keystroke.

// pi-lens-ignore: clang:pp_hash_error, clang:pp_file_not_found
#include "sime.h"

#include <jni.h>
#include <android/log.h>

#include <memory>
#include <string>
#include <vector>

#define TAG "LazyTypeSime"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

std::unique_ptr<sime::Sime> g_sime;
std::vector<sime::DecodeResult> g_results;

std::string jstringToString(JNIEnv* env, jstring js) {
    if (!js) return {};
    const char* chars = env->GetStringUTFChars(js, nullptr);
    if (!chars) return {};
    std::string result(chars);
    env->ReleaseStringUTFChars(js, chars);
    return result;
}

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_io_github_atfa_lazytype_SimeEngine_nativeInit(
    JNIEnv* env, jclass /*clazz*/, jstring dictPath, jstring modelPath) {

    auto dict = jstringToString(env, dictPath);
    auto model = jstringToString(env, modelPath);
    if (dict.empty() || model.empty()) return JNI_FALSE;
    g_results.clear();
    g_sime.reset();
    try {
        auto engine = std::make_unique<sime::Sime>(dict, model);
        if (!engine->Ready()) {
            LOGE("load failed dict=%s model=%s", dict.c_str(), model.c_str());
            return JNI_FALSE;
        }
        g_sime = std::move(engine);
        LOGI("loaded dict=%s model=%s context=%d", dict.c_str(), model.c_str(),
             g_sime->ContextSize());
        return JNI_TRUE;
    } catch (const std::exception& ex) {
        LOGE("load threw: %s", ex.what());
        return JNI_FALSE;
    }
}

JNIEXPORT jboolean JNICALL
Java_io_github_atfa_lazytype_SimeEngine_nativeReady(
    JNIEnv* /*env*/, jclass /*clazz*/) {
    return (g_sime && g_sime->Ready()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_io_github_atfa_lazytype_SimeEngine_nativeContextSize(
    JNIEnv* /*env*/, jclass /*clazz*/) {
    return (g_sime && g_sime->Ready()) ? g_sime->ContextSize() : 2;
}

JNIEXPORT void JNICALL
Java_io_github_atfa_lazytype_SimeEngine_nativeResetCaches(
    JNIEnv* /*env*/, jclass /*clazz*/) {
    if (g_sime && g_sime->Ready()) g_sime->ResetCaches();
}

JNIEXPORT jint JNICALL
Java_io_github_atfa_lazytype_SimeEngine_nativeDecodeSentence(
    JNIEnv* env, jclass /*clazz*/, jstring input, jint extra) {

    if (!g_sime || !g_sime->Ready()) { g_results.clear(); return 0; }
    auto text = jstringToString(env, input);
    std::size_t more = extra > 0 ? static_cast<std::size_t>(extra) : 0;
    g_results = g_sime->DecodeSentence(text, more);
    return static_cast<jint>(g_results.size());
}

JNIEXPORT jint JNICALL
Java_io_github_atfa_lazytype_SimeEngine_nativeDecodeSentenceWithContext(
    JNIEnv* env, jclass /*clazz*/, jstring input, jintArray contextIds, jint extra) {

    if (!g_sime || !g_sime->Ready()) { g_results.clear(); return 0; }
    auto text = jstringToString(env, input);
    jsize len = contextIds ? env->GetArrayLength(contextIds) : 0;
    std::vector<sime::TokenID> ctx(static_cast<std::size_t>(len));
    if (len > 0) {
        env->GetIntArrayRegion(contextIds, 0, len, reinterpret_cast<jint*>(ctx.data()));
    }
    std::size_t more = extra > 0 ? static_cast<std::size_t>(extra) : 0;
    g_results = g_sime->DecodeSentence(text, ctx, more);
    return static_cast<jint>(g_results.size());
}

JNIEXPORT jint JNICALL
Java_io_github_atfa_lazytype_SimeEngine_nativeGetTokens(
    JNIEnv* env, jclass /*clazz*/, jstring prefix, jint limit, jboolean enOnly) {

    if (!g_sime || !g_sime->Ready()) { g_results.clear(); return 0; }
    auto text = jstringToString(env, prefix);
    std::size_t count = limit > 0 ? static_cast<std::size_t>(limit) : 0;
    g_results = g_sime->GetTokens(text, count, static_cast<bool>(enOnly));
    return static_cast<jint>(g_results.size());
}

JNIEXPORT jstring JNICALL
Java_io_github_atfa_lazytype_SimeEngine_nativeResultText(
    JNIEnv* env, jclass /*clazz*/, jint index) {
    auto i = static_cast<std::size_t>(index);
    if (i >= g_results.size()) return env->NewStringUTF("");
    return env->NewStringUTF(g_results[i].text.c_str());
}

JNIEXPORT jstring JNICALL
Java_io_github_atfa_lazytype_SimeEngine_nativeResultUnits(
    JNIEnv* env, jclass /*clazz*/, jint index) {
    auto i = static_cast<std::size_t>(index);
    if (i >= g_results.size()) return env->NewStringUTF("");
    return env->NewStringUTF(g_results[i].units.c_str());
}

JNIEXPORT jint JNICALL
Java_io_github_atfa_lazytype_SimeEngine_nativeResultConsumed(
    JNIEnv* /*env*/, jclass /*clazz*/, jint index) {
    auto i = static_cast<std::size_t>(index);
    if (i >= g_results.size()) return 0;
    return static_cast<jint>(g_results[i].cnt);
}

JNIEXPORT jfloat JNICALL
Java_io_github_atfa_lazytype_SimeEngine_nativeResultScore(
    JNIEnv* /*env*/, jclass /*clazz*/, jint index) {
    auto i = static_cast<std::size_t>(index);
    if (i >= g_results.size()) return 0.0f;
    return static_cast<jfloat>(g_results[i].score);
}

JNIEXPORT jintArray JNICALL
Java_io_github_atfa_lazytype_SimeEngine_nativeResultTokenIds(
    JNIEnv* env, jclass /*clazz*/, jint index) {
    auto i = static_cast<std::size_t>(index);
    if (i >= g_results.size()) return env->NewIntArray(0);
    const auto& tokens = g_results[i].tokens;
    jintArray arr = env->NewIntArray(static_cast<jsize>(tokens.size()));
    if (!tokens.empty()) {
        env->SetIntArrayRegion(arr, 0, static_cast<jsize>(tokens.size()),
            reinterpret_cast<const jint*>(tokens.data()));
    }
    return arr;
}

JNIEXPORT jboolean JNICALL
Java_io_github_atfa_lazytype_SimeEngine_nativeLoadUserSentence(
    JNIEnv* env, jclass /*clazz*/, jstring path) {
    if (!g_sime || !g_sime->Ready()) return JNI_FALSE;
    auto p = jstringToString(env, path);
    return g_sime->LoadUserSentence(p) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_io_github_atfa_lazytype_SimeEngine_nativeSaveUserSentence(
    JNIEnv* env, jclass /*clazz*/, jstring path) {
    if (!g_sime || !g_sime->Ready()) return JNI_FALSE;
    auto p = jstringToString(env, path);
    return g_sime->SaveUserSentence(p) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_io_github_atfa_lazytype_SimeEngine_nativeSetUserSentenceEnabled(
    JNIEnv* /*env*/, jclass /*clazz*/, jboolean enabled) {
    if (g_sime && g_sime->Ready()) g_sime->SetUserSentenceEnabled(static_cast<bool>(enabled));
}

JNIEXPORT void JNICALL
Java_io_github_atfa_lazytype_SimeEngine_nativeLearnUserSentence(
    JNIEnv* env, jclass /*clazz*/, jintArray contextIds, jintArray tokenIds) {
    if (!g_sime || !g_sime->Ready() || !tokenIds) return;

    jsize ctxLen = contextIds ? env->GetArrayLength(contextIds) : 0;
    std::vector<sime::TokenID> ctx(static_cast<std::size_t>(ctxLen));
    if (ctxLen > 0) {
        env->GetIntArrayRegion(contextIds, 0, ctxLen, reinterpret_cast<jint*>(ctx.data()));
    }
    jsize len = env->GetArrayLength(tokenIds);
    std::vector<sime::TokenID> tokens(static_cast<std::size_t>(len));
    if (len > 0) {
        env->GetIntArrayRegion(tokenIds, 0, len, reinterpret_cast<jint*>(tokens.data()));
    }
    g_sime->LearnUserSentence(ctx, tokens);
}

} // extern "C"
