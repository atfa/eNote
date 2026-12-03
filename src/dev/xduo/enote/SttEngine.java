package dev.xduo.enote;

import android.content.Context;
import android.util.Log;

import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult;
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig;
import com.k2fsa.sherpa.onnx.OfflineStream;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Offline ASR: SenseVoice-Small (int8 ONNX, 239 MB) driven by sherpa-onnx's Java API.
 *
 * SenseVoice is a whole-utterance model, not a streaming one, so the session PCM is buffered
 * here and re-decoded on a timer: every PARTIAL_MS of audio (and once more at stop) the whole
 * buffer goes through the encoder. At RTF 0.029 that costs ~30 ms per 2 s of speech, which is
 * cheap enough to keep the live partial line alive without stealing the mic thread.
 *
 * The model is not shipped inside the apk. It is taken from
 *   1. filesDir/stt-sensevoice/            (already there)
 *   2. getExternalFilesDir()/stt-sensevoice/  (sideloaded / dev drop, moved in)
 *   3. downloaded once from MODEL_BASE       (hf-mirror works from CN networks)
 *
 * Not thread-safe by contract (SttHelper serialises sessions); the only concurrency inside is
 * the single decode executor, so a partial decode and the final decode never overlap.
 */
public class SttEngine {
    static final String TAG = "enote-stt";

    /** SenseVoice-Small int8 ONNX + vocabulary, pinned to one revision of the upstream repo. */
    static final String MODEL_BASE =
            "https://hf-mirror.com/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main/";
    static final String MODEL_SHA256 =
            "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51";
    static final long MODEL_BYTES = 239233841L;
    static final String TOKENS_SHA256 =
            "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc";
    static final long TOKENS_BYTES = 315894L;
    static final String VERSION = "sensevoice-small-int8 / sherpa-onnx 2.0.3";

    /** How often the buffered audio is re-decoded for the live partial line. */
    static final int PARTIAL_MS = 600;
    /** SenseVoice is trained on <=30 s clips; longer sessions are decoded in windows. */
    static final int WINDOW_MS = 30000;
    static final int SAMPLE_RATE = 16000;
    static final int BYTES_PER_MS = SAMPLE_RATE * 2 / 1000;

    public interface Listener {
        /** A (possibly partial) transcript came in. isFinal=true = this utterance is done. */
        void onResult(String text, boolean isFinal);
    }

    /**
     * Structured download state, so the settings page can draw a bar instead of a string.
     * One instance per engine, mutated in place and handed to {@link Progress}; the consumer
     * must copy what it needs (SttHelper snapshots it into a JSON string).
     */
    public static final class Dl {
        public static final String IDLE = "idle", DOWNLOADING = "downloading",
                VERIFYING = "verifying", READY = "ready", FAILED = "failed";

        public volatile String state = IDLE;
        public volatile String file = "";
        public volatile int pct;
        public volatile long got, total, bytesPerSec;
        public volatile String error = "";
        /** One-line form for the mic overlay, which still shows plain text. */
        public volatile String text = "";
        /** When the current file's download began; 0 = not downloading. */
        volatile long startedAt;

        public String toJson() {
            try {
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("state", state);
                o.put("file", file);
                o.put("pct", pct);
                o.put("got", got);
                o.put("total", total);
                o.put("bytesPerSec", bytesPerSec);
                o.put("error", error);
                o.put("text", text);
                return o.toString();
            } catch (org.json.JSONException e) {
                return "{\"state\":\"" + state + "\"}";
            }
        }
    }

    /** Called whenever {@link Dl} changes. */
    public interface Progress {
        void onProgress(Dl dl);
    }

    private static volatile boolean loaded;
    private static volatile String loadError = "";

    private OfflineRecognizer rec;
    /** 用户主动停止：和真失败区分开，否则 UI 会从「已停止」跳回「下载失败」。 */
    static class Cancelled extends IOException {
        Cancelled() { super("已取消"); }
    }

    private volatile Listener lis;
    private volatile Progress progress;
    /** 用户点了「停止」：下载循环在下一块数据前退出，.part 留着，下次点下载续传。 */
    private volatile boolean cancelReq;

    /** 取消正在进行的下载/校验；对已就绪的引擎无作用（录音取消走 cancel()）。 */
    void cancelDownload() {
        cancelReq = true;
    }

    /** 模型是否已在本地（不下载、不加载）。设置页和录音入口用它判断该不该提示去下载。 */
    static boolean hasModel(Context ctx) {
        return complete(new File(ctx.getFilesDir(), "stt-sensevoice"))
                || complete(new File(ctx.getExternalFilesDir(null), "stt-sensevoice"));
    }

    private static boolean complete(File dir) {
        return new File(dir, "model.int8.onnx").length() == MODEL_BYTES
                && new File(dir, "tokens.txt").length() == TOKENS_BYTES;
    }
    private final Dl dl = new Dl();
    private volatile boolean inited;
    private volatile String lastError = "";

    /* Session audio. Written by the capture thread, read by the decode executor: every
       mutation happens on the decode executor or under pcmLock, and a decode snapshots. */
    private final Object pcmLock = new Object();
    private final ByteArrayOutputStream pcm = new ByteArrayOutputStream(WINDOW_MS * BYTES_PER_MS);
    private final ExecutorService decode = Executors.newSingleThreadExecutor();
    private volatile Future<?> pending;
    private volatile long lastPartialAt;
    private volatile boolean cancelled;

    /** Loads libsherpa-onnx-jni.so once (its NEEDED chain pulls in libonnxruntime.so). */
    public static boolean isLoaded() {
        if (!loaded) {
            try {
                System.loadLibrary("sherpa-onnx-jni");
                loaded = true;
                loadError = "";
            } catch (Throwable t) {
                Log.e(TAG, "load libsherpa-onnx-jni failed", t);
                loadError = t.toString();
            }
        }
        return loaded;
    }

    public static String loadError() {
        return loadError;
    }

    public void setListener(Listener l) {
        lis = l;
    }

    public void setProgress(Progress p) {
        progress = p;
    }

    /** Build the recognizer once. Returns false when the model or the native lib is unusable. */
    public boolean init(Context ctx) throws IOException {
        if (inited && rec != null) return true;
        cancelReq = false;   // 上一轮的停止不影响这一轮
        if (!isLoaded()) {
            lastError = loadError;
            return false;
        }
        try {
            long t0 = System.currentTimeMillis();
            File dir = ensureModel(ctx);
            OfflineSenseVoiceModelConfig sv = new OfflineSenseVoiceModelConfig();
            sv.setModel(dir + "/model.int8.onnx");
            sv.setLanguage("zh");
            sv.setUseInverseTextNormalization(true);

            OfflineModelConfig m = new OfflineModelConfig();
            m.setSenseVoice(sv);
            m.setTokens(dir + "/tokens.txt");
            m.setNumThreads(4);
            m.setProvider("cpu");

            OfflineRecognizerConfig cfg = new OfflineRecognizerConfig();
            cfg.setModelConfig(m);
            cfg.setDecodingMethod("greedy_search");

            /* assetManager MUST be null for filesystem paths: with a non-null one sherpa-onnx
               looks the absolute path up as an asset, fails, and abort()s the whole process
               (logcat: F/sherpa-onnx "Read binary file ... failed") — the app just vanishes. */
            rec = new OfflineRecognizer(null, cfg);
            inited = true;
            Log.i(TAG, "engine ready: " + VERSION + " (" + (System.currentTimeMillis() - t0) + "ms)");
            return true;
        } catch (Cancelled e) {
            throw e;                       // 用户停止：不当失败报
        } catch (Throwable t) {
            Log.e(TAG, "stt init failed", t);
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            say(Dl.FAILED, "初始化异常: " + t);
            return false;
        }
    }

    /**
     * Resolve the model directory, downloading the 239 MB weight file on first use.
     * Files land in filesDir/stt-sensevoice/; the download goes to .part and is renamed only
     * after size + sha256 match, so an interrupted pull never looks like a usable model.
     */
    private File ensureModel(Context ctx) throws IOException {
        File dir = new File(ctx.getFilesDir(), "stt-sensevoice");
        File model = new File(dir, "model.int8.onnx");
        File tokens = new File(dir, "tokens.txt");
        if (model.length() == MODEL_BYTES && tokens.length() == TOKENS_BYTES) return dir;

        File ext = new File(ctx.getExternalFilesDir(null), "stt-sensevoice");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("mkdirs " + dir);
        copyIn(new File(ext, "model.int8.onnx"), model, MODEL_BYTES, MODEL_SHA256);
        copyIn(new File(ext, "tokens.txt"), tokens, TOKENS_BYTES, TOKENS_SHA256);
        if (model.length() == MODEL_BYTES && tokens.length() == TOKENS_BYTES) return dir;

        download(MODEL_BASE + "tokens.txt", tokens, TOKENS_BYTES, TOKENS_SHA256);
        download(MODEL_BASE + "model.int8.onnx", model, MODEL_BYTES, MODEL_SHA256);
        return dir;
    }

    /**
     * Move a sideloaded file into place, reporting progress. The HTTP path reports every 500 ms;
     * this path used to report nothing, so a sideloaded 239 MB model showed a bar stuck at 0%
     * (the exact symptom the settings page was built to avoid).
     */
    private void copyIn(File src, File dst, long wantBytes, String sha) throws IOException {
        if (!src.isFile() || src.length() != wantBytes) return;
        File tmp = new File(dst.getPath() + ".part");
        long lastReport = 0;
        try (InputStream i = new FileInputStream(src); OutputStream o = new FileOutputStream(tmp)) {
            byte[] buf = new byte[1 << 16];
            long got = 0;
            int n;
            while ((n = i.read(buf)) > 0) {
                if (cancelReq) throw new Cancelled();
                o.write(buf, 0, n);
                got += n;
                long now = System.currentTimeMillis();
                if (now - lastReport > 500 || got == wantBytes) {
                    lastReport = now;
                    say(Dl.DOWNLOADING, dst.getName(), got, wantBytes,
                            "导入 " + dst.getName() + " " + (got * 100 / wantBytes) + "% ("
                                    + (got >> 20) + "/" + (wantBytes >> 20) + " MB)");
                }
            }
        }
        say(Dl.VERIFYING, dst.getName(), wantBytes, wantBytes, "校验 " + dst.getName() + "…");
        verify(tmp, wantBytes, sha);
        rename(tmp, dst);
    }

    private void download(String url, File dst, long wantBytes, String sha)
            throws IOException {
        File tmp = new File(dst.getPath() + ".part");
        long have = tmp.length();
        // A .part that already holds the whole file must not be ranged again: asking for
        // bytes=<len>- on a <len>-byte resource makes the CDN answer 416, which used to
        // surface as 「引擎初始化失败：IOException: http 416」 on every later launch.
        if (have == wantBytes) {
            say(Dl.VERIFYING, dst.getName(), wantBytes, wantBytes, "校验 " + dst.getName() + "…");
            verify(tmp, wantBytes, sha);
            rename(tmp, dst);
            return;
        }
        dl.startedAt = System.currentTimeMillis();
        dl.bytesPerSec = 0;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("Range", "bytes=" + have + "-");
            int code = c.getResponseCode();
            boolean append = code == 206 && have > 0;
            if (code == 416) { // server says our range is past EOF -> the file is complete
                say(Dl.VERIFYING, dst.getName(), wantBytes, wantBytes, "校验 " + dst.getName() + "…");
                verify(tmp, wantBytes, sha);
                rename(tmp, dst);
                return;
            }
            if (code != 200 && code != 206) throw new IOException("http " + code + " for " + url);
            if (code == 200) have = 0; // server ignored the range
            long total = append ? have + c.getContentLength() : c.getContentLength();
            try (InputStream in = c.getInputStream();
                 OutputStream out = new FileOutputStream(tmp, append)) {
                byte[] buf = new byte[1 << 16];
                long got = have;
                long lastReport = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancelReq) throw new Cancelled();
                    out.write(buf, 0, n);
                    got += n;
                    long now = System.currentTimeMillis();
                    if (now - lastReport > 500 || got == total) {
                        lastReport = now;
                        say(Dl.DOWNLOADING, dst.getName(), got, total,
                                "下载 " + dst.getName() + " " + (got * 100 / total) + "% ("
                                        + (got >> 20) + "/" + (total >> 20) + " MB)");
                    }
                }
            }
            say(Dl.VERIFYING, dst.getName(), total, total, "校验 " + dst.getName() + "…");
            verify(tmp, wantBytes, sha);
            rename(tmp, dst);
        } catch (Cancelled e) {
            throw e; // 不报 FAILED：.part 留着，状态由 SttHelper 回到 idle
        } catch (IOException e) {
            // Keep a truncated .part so the next attempt resumes instead of restarting.
            say(Dl.FAILED, dst.getName(), 0, 0, "下载失败: " + e);
            throw e;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static void verify(File f, long wantBytes, String sha) throws IOException {
        if (f.length() != wantBytes) throw new IOException("size " + f.length() + " != " + wantBytes);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (InputStream in = new FileInputStream(f)) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            }
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format("%02x", b));
            if (sha != null && !sha.equals(sb.toString())) {
                throw new IOException("sha256 mismatch: " + sb);
            }
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private static void rename(File from, File to) throws IOException {
        if (!from.renameTo(to)) throw new IOException("rename " + from + " -> " + to);
    }

    /** Update the shared Dl and notify. `text` doubles as the error when state is FAILED. */
    private void say(String state, String file, long got, long total, String text) {
        dl.state = state;
        dl.file = file == null ? "" : file;
        dl.got = got;
        dl.total = total;
        dl.pct = total > 0 ? (int) Math.max(0, Math.min(100, got * 100 / total)) : 0;
        dl.error = Dl.FAILED.equals(state) ? text : "";
        dl.text = text;
        if (Dl.DOWNLOADING.equals(state) && dl.startedAt > 0) {
            long ms = System.currentTimeMillis() - dl.startedAt;
            if (ms > 200 && got > 0) dl.bytesPerSec = got * 1000 / ms;
        }
        Progress p = progress;
        if (p != null) p.onProgress(dl);
    }

    /** Plain-text phase message (preparing, initializing, failed) with no byte counters. */
    private void say(String state, String text) {
        say(state, dl.file, Dl.DOWNLOADING.equals(state) ? dl.got : 0,
                Dl.DOWNLOADING.equals(state) ? dl.total : 0, text);
    }

    public boolean isInited() {
        return inited && rec != null;
    }

    public String getVersion() {
        return VERSION;
    }

    /** Why the last init() failed, so the UI can say more than 「初始化失败」. */
    public String lastError() {
        return lastError;
    }

    /** Start a recognition session. Returns 0 on success. */
    public int start() {
        if (!isInited()) return 1;
        synchronized (pcmLock) {
            pcm.reset();
        }
        cancelled = false;
        lastPartialAt = 0;
        return 0;
    }

    /** Feed PCM (16kHz/16-bit/mono). The caller's array is reused, so the bytes are copied. */
    public int writeData(byte[] buf, int len) {
        OfflineRecognizer r = rec;
        if (r == null || cancelled || len <= 0) return 0;
        final byte[] snapshot;
        final long ms;
        synchronized (pcmLock) {
            pcm.write(buf, 0, len);
            ms = pcm.size() / BYTES_PER_MS;
            if (ms - lastPartialAt < PARTIAL_MS) return 0;
            snapshot = pcm.toByteArray();
        }
        lastPartialAt = ms;
        // Drop the tick if the previous decode has not finished: a stale partial beats a queue.
        Future<?> p = pending;
        if (p != null && !p.isDone()) return 0;
        final OfflineRecognizer fr = r;
        pending = decode.submit(new Runnable() {
            public void run() {
                Listener l = lis;
                if (l == null || cancelled) return;
                try {
                    String t = decodeAll(fr, snapshot);
                    if (t.length() > 0 && !cancelled) l.onResult(t, false);
                } catch (Throwable ignored) {
                }
            }
        });
        return 0;
    }

    /** Stop and finalise the session: the last decode is synchronous, so stop() implies it. */
    public int stop() {
        OfflineRecognizer r = rec;
        if (r == null) return 1;
        final byte[] snapshot;
        synchronized (pcmLock) {
            snapshot = pcm.toByteArray();
        }
        try {
            Future<?> p = pending;
            if (p != null) {
                try {
                    p.get(3, TimeUnit.SECONDS);
                } catch (Throwable ignored) {
                }
            }
            if (snapshot.length == 0) return 0;
            final String text = decodeAll(r, snapshot);
            Listener l = lis;
            if (l != null && text.length() > 0 && !cancelled) l.onResult(text, true);
            return 0;
        } catch (Throwable t) {
            Log.w(TAG, "stop failed", t);
            return 1;
        }
    }

    public void cancel() {
        cancelled = true;
        synchronized (pcmLock) {
            pcm.reset();
        }
    }

    public void destroy() {
        try {
            decode.shutdown();
            OfflineRecognizer r = rec;
            rec = null;
            inited = false;
            if (r != null) r.release();
        } catch (Throwable ignored) {
        }
    }

    /** SenseVoice handles at most ~30 s, so long sessions are decoded per window. */
    private static String decodeAll(OfflineRecognizer r, byte[] pcm) {
        int window = WINDOW_MS * BYTES_PER_MS;
        if (pcm.length <= window) {
            String t = decodeOne(r, pcm, 0, pcm.length);
            return t == null ? "" : t;
        }
        List<String> parts = new ArrayList<String>();
        for (int off = 0; off < pcm.length; off += window) {
            int n = Math.min(window, pcm.length - off);
            String t = decodeOne(r, pcm, off, n);
            if (t != null && t.length() > 0) parts.add(t);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    private static String decodeOne(OfflineRecognizer r, byte[] pcm, int off, int len) {
        OfflineStream s = r.createStream();
        try {
            s.acceptWaveform(toFloat(pcm, off, len), SAMPLE_RATE);
            r.decode(s);
            OfflineRecognizerResult res = r.getResult(s);
            return res == null || res.getText() == null ? "" : res.getText();
        } finally {
            s.release();
        }
    }

    private static float[] toFloat(byte[] pcm, int off, int len) {
        int n = len / 2;
        float[] f = new float[n];
        for (int i = 0; i < n; i++) {
            int lo = pcm[off + i * 2] & 0xff;
            int hi = pcm[off + i * 2 + 1];
            f[i] = (short) (lo | (hi << 8)) / 32768f;
        }
        return f;
    }
}
