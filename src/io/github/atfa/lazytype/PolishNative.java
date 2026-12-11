package io.github.atfa.lazytype;

/**
 * The only bridge to the prebuilt MNN LLM engine. Every entry point runs on the polish worker thread;
 * cancel is the one call that may arrive from elsewhere.
 */
final class PolishNative {
    /** Token-level stream while a unit is being rewritten, so the preview can grow before the result lands. */
    interface TokenSink { void onToken(String text); }

    private static boolean loaded;

    static synchronized boolean load() {
        if (loaded) return true;
        try {
            // Explicit order: the engine links the shared C++ runtime and the core runtime by name.
            System.loadLibrary("c++_shared");
            System.loadLibrary("MNN");
            System.loadLibrary("MNN_Express");
            System.loadLibrary("llm");
            System.loadLibrary("lazytype_polish");
            loaded = true;
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    static native long nativeCreate(String configPath);

    static native boolean nativeLoad(long handle, String extraConfig);

    static native boolean nativeWarmup(long handle);

    /** One rewrite: system rules, an optional previous user/assistant pair for context, then this unit. */
    static native String nativePolish(long handle, String systemPrompt, String previousSource,
            String previousPolished, String input, int maxTokens, TokenSink sink);

    static native String nativeStats(long handle);

    static native void nativeCancel(long handle);

    static native void nativeDestroy(long handle);

    private PolishNative() {}
}
