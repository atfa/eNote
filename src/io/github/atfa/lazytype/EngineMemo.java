package io.github.atfa.lazytype;

/**
 * Decides whether a remembered recognizer failure still describes the model that is there now.
 *
 * A fresh install builds the keyboard before the 239 MB speech model exists, so the first warm-up
 * failed and the failure was cached for the whole process: the user downloaded the model, spoke,
 * heard nothing, and only a restart recovered. This class is deliberately free of Android state so
 * the rule can be tested on its own.
 */
final class EngineMemo {
    /** Identity of a model layout: where it lives and which sizes it must have. */
    static String key(String dir, String sizes) { return dir + ":" + sizes; }

    /**
     * True when the failure was recorded against a different layout than the one present now, which
     * is exactly the "model appeared" transition. A missing key means the failure is of unknown
     * vintage, so it is treated as stale: one extra load beats a permanently dead engine.
     */
    static boolean stale(String error, String errorKey, String key) {
        return error != null && !key.equals(errorKey);
    }

    private EngineMemo() {}
}