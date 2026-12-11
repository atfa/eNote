package io.github.atfa.lazytype;

/**
 * A failed engine load must not outlive the model layout it failed against.
 *
 * On a fresh install the keyboard is created before the 239 MB speech model exists, so the
 * warm-up failed and the failure was remembered for the whole process: the user then downloaded
 * the model, spoke, heard nothing, and only a restart fixed it. These cases pin the recovery.
 */
public final class VoiceEngineMemoTest {
    private static final String NO_MODEL = "/data/sensevoice-v1:0,0";
    private static final String WITH_MODEL = "/data/sensevoice-v1:239233841,315894";

    public static void main(String[] args) {
        // Nothing has failed yet, so nothing can go stale.
        check(!EngineMemo.stale(null, NO_MODEL, WITH_MODEL));
        check(!EngineMemo.stale(null, null, null));

        // A failure recorded while the model was missing is stale the moment it appears: retry.
        check(EngineMemo.stale("语音引擎初始化失败：IOException", NO_MODEL, WITH_MODEL));

        // The same layout keeps the memo, so a genuinely unavailable model is not retried on every take.
        check(!EngineMemo.stale("语音引擎初始化失败：IOException", NO_MODEL, NO_MODEL));
        check(!EngineMemo.stale("语音引擎初始化失败：IOException", WITH_MODEL, WITH_MODEL));

        // Deleting the model again also invalidates the memo, so a re-download recovers without a restart.
        check(EngineMemo.stale("语音引擎初始化失败：IOException", WITH_MODEL, NO_MODEL));

        // A missing key is a failure of unknown vintage; treating it as stale costs one retry, not a dead engine.
        check(EngineMemo.stale("语音引擎初始化失败：IOException", null, WITH_MODEL));

        System.out.println("VoiceEngineMemo tests passed");
    }

    private static void check(boolean value) { if (!value) throw new AssertionError(); }
}