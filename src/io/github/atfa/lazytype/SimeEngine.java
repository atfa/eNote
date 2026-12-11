package io.github.atfa.lazytype;

import android.content.Context;
import android.os.Trace;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * JNI facade over the vendored Sime engine plus the first-run unpacking of its model bundle.
 *
 * The engine is a single global instance with a shared result buffer, so every native call is
 * serialized here. Callers use it from a worker thread: loading maps ~58 MB of model data and a
 * decode costs a few milliseconds, which is too much for the keyboard's UI thread.
 */
final class SimeEngine {
    /** One decode result: display text, the pinyin it consumed, and the LM tokens it maps to. */
    static final class Candidate {
        final String text, units;
        final int consumed;
        final int[] tokens;
        final String repairedSpelling;
        final float score;
        /** Text came from the user's own dictionary, not merely from the shared engine model. */
        final boolean personal;

        Candidate(String text, String units, int consumed, int[] tokens) {
            this(text, units, consumed, tokens, null, 0f, false);
        }

        Candidate(String text, String units, int consumed, int[] tokens, String repairedSpelling) {
            this(text, units, consumed, tokens, repairedSpelling, 0f, false);
        }

        Candidate(String text, String units, int consumed, int[] tokens, String repairedSpelling,
                float score) {
            this(text, units, consumed, tokens, repairedSpelling, score, false);
        }

        Candidate(String text, String units, int consumed, int[] tokens, String repairedSpelling,
                float score, boolean personal) {
            this.text = text;
            this.units = units;
            this.consumed = consumed;
            this.tokens = tokens;
            this.repairedSpelling = repairedSpelling;
            this.score = score;
            this.personal = personal;
        }

        @Override public String toString() { return text; }
    }

    /** Bumped when the bundled model changes, so an old unpacked copy is replaced. */
    private static final String MODEL_VERSION = "57aefac2";
    private static final String[] MODEL_FILES = {"sime.dict", "sime.cnt"};
    private static final String TAG = KeyboardReturnService.TAG;

    private static boolean libLoaded, engineReady;
    private static final Object LOCK = new Object();

    private SimeEngine() {}

    /** Unpacks the bundled models on first run and loads the engine; safe to call repeatedly. */
    static boolean prepare(Context context) {
        if (engineReady) return true;
        synchronized (LOCK) {
            if (engineReady) return true;
            if (!libLoaded) {
                try {
                    System.loadLibrary("c++_shared");
                    System.loadLibrary("lazytype_sime");
                    libLoaded = true;
                } catch (Throwable e) {
                    Log.i(TAG, "sime-library-missing " + e);
                    return false;
                }
            }
            File dir = new File(context.getFilesDir(), "sime");
            if (!modelsReady(context, dir)) return false;
            long started = System.currentTimeMillis();
            engineReady = nativeInit(new File(dir, MODEL_FILES[0]).getAbsolutePath(),
                    new File(dir, MODEL_FILES[1]).getAbsolutePath());
            Log.i(TAG, "sime-load ready=" + engineReady + " ms=" + (System.currentTimeMillis() - started));
            return engineReady;
        }
    }

    static boolean ready() { return engineReady; }

    /** Sentence decode of the current pinyin/English buffer. */
    static List<Candidate> decode(String buffer, int extra) {
        return decode(buffer, null, extra);
    }

    /** Same decode with the tokens already committed, so a partially picked word ranks its续字. */
    static List<Candidate> decode(String buffer, int[] contextIds, int extra) {
        return decodeBefore(buffer, contextIds, extra, Long.MAX_VALUE);
    }

    static List<Candidate> decodeBefore(String buffer, int[] contextIds, int extra, long deadline) {
        Trace.beginSection("lazytype.simeDecode");
        try {
            synchronized (LOCK) {
                if (!engineReady || System.nanoTime() >= deadline) return new ArrayList<>();
                int count = contextIds == null || contextIds.length == 0
                        ? nativeDecodeSentence(buffer, extra)
                        : nativeDecodeSentenceWithContext(buffer, contextIds, extra);
                return collect(count);
            }
        } finally {
            Trace.endSection();
        }
    }

    /** Prefix completion: English words, or both dictionaries when {@code englishOnly} is false. */
    static List<Candidate> completions(String prefix, int limit, boolean englishOnly) {
        synchronized (LOCK) {
            if (!engineReady) return new ArrayList<>();
            return collect(nativeGetTokens(prefix, limit, englishOnly));
        }
    }

    static void learn(int[] contextIds, int[] tokens) {
        synchronized (LOCK) {
            if (engineReady) nativeLearnUserSentence(contextIds, tokens);
        }
    }

    static void setLearning(boolean enabled) {
        synchronized (LOCK) {
            if (engineReady) nativeSetUserSentenceEnabled(enabled);
        }
    }

    static boolean loadUserSentences(String path) {
        synchronized (LOCK) {
            return engineReady && nativeLoadUserSentence(path);
        }
    }

    static boolean saveUserSentences(String path) {
        synchronized (LOCK) {
            return engineReady && nativeSaveUserSentence(path);
        }
    }

    static int contextSize() {
        synchronized (LOCK) {
            return engineReady ? nativeContextSize() : 2;
        }
    }

    static void trim() {
        synchronized (LOCK) {
            if (engineReady) nativeResetCaches();
        }
    }

    private static List<Candidate> collect(int count) {
        List<Candidate> out = new ArrayList<>(Math.max(0, count));
        for (int i = 0; i < count; i++) {
            String text = nativeResultText(i);
            if (text == null || text.isEmpty()) continue;
            out.add(new Candidate(text, nativeResultUnits(i), nativeResultConsumed(i),
                    nativeResultTokenIds(i), null, nativeResultScore(i)));
        }
        return out;
    }

    /**
     * Copies the APK's model files into private storage once. The marker records the model version,
     * so an app update with a new bundle replaces the stale copy instead of loading a mismatched one.
     */
    private static boolean modelsReady(Context context, File dir) {
        File marker = new File(dir, "version");
        if (marker.isFile() && MODEL_VERSION.equals(readMarker(marker))) return true;
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) return false;
            for (String name : MODEL_FILES) {
                File target = new File(dir, name);
                if (target.isFile() && target.length() > 0) continue;
                if (!copyAsset(context, "sime/" + name, target)) return false;
            }
            try (FileOutputStream out = new FileOutputStream(marker)) {
                out.write(MODEL_VERSION.getBytes("UTF-8"));
            }
            return true;
        } catch (IOException e) {
            Log.i(TAG, "sime-model-unpack-failed " + e.getMessage());
            return false;
        }
    }

    private static String readMarker(File marker) {
        try (InputStream in = new java.io.FileInputStream(marker)) {
            byte[] bytes = new byte[32];
            int read = in.read(bytes);
            return read <= 0 ? "" : new String(bytes, 0, read, "UTF-8");
        } catch (IOException e) {
            return "";
        }
    }

    private static boolean copyAsset(Context context, String asset, File target) throws IOException {
        File temp = new File(target.getParentFile(), target.getName() + ".part");
        try (InputStream in = context.getAssets().open(asset);
             FileOutputStream out = new FileOutputStream(temp)) {
            byte[] buffer = new byte[1 << 16];
            int read;
            while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
        }
        if (!temp.renameTo(target)) {
            temp.delete();
            return false;
        }
        return true;
    }

    private static native boolean nativeInit(String dictPath, String modelPath);

    private static native int nativeDecodeSentence(String input, int extra);

    private static native int nativeDecodeSentenceWithContext(String input, int[] contextIds, int extra);

    private static native int nativeGetTokens(String prefix, int limit, boolean englishOnly);

    private static native String nativeResultText(int index);

    private static native String nativeResultUnits(int index);

    private static native int nativeResultConsumed(int index);

    private static native float nativeResultScore(int index);

    private static native int[] nativeResultTokenIds(int index);

    private static native int nativeContextSize();

    private static native void nativeResetCaches();

    private static native void nativeLearnUserSentence(int[] contextIds, int[] tokenIds);

    private static native void nativeSetUserSentenceEnabled(boolean enabled);

    private static native boolean nativeLoadUserSentence(String path);

    private static native boolean nativeSaveUserSentence(String path);
}
