package io.github.atfa.lazytype;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import com.k2fsa.sherpa.onnx.*;
import java.io.File;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One shared serial decoder, bounded in-memory audio, no network or audio files.
 * The microphone opens on press; the recognizer is created lazily on the decoder thread,
 * so a press that ends as a tap never pays for engine initialization.
 * Audio lives in one growable PCM buffer, and previews decode only its tail so an open tap-to-talk
 * session cannot turn every refresh into an ever-growing transcribe pass.
 */
final class VoiceRecorder {
    interface Listener {
        /** {@code truncated} is true when older speech fell outside the preview window. */
        void partial(String text, boolean truncated); void done(String text); void failure(String message); void volume(float level);
        /** The take hit the documented limit and ended by itself, so the caller must release its gate. */
        void capped();
    }
    private static final ExecutorService DECODER = Executors.newSingleThreadExecutor();
    private static final int RATE = 16000;
    /**
     * The recognizer survives between takes: loading the 239 MB SenseVoice model costs seconds,
     * and paying it on every press made the first preview of a session arrive long after the
     * words were spoken. It is released only after the engine sat idle for a while.
     */
    private static OfflineRecognizer engine;
    private static String engineError;
    /**
     * What the model directory looked like when {@link #engineError} was written. A failed load is a
     * fact about that directory at that moment, not about the app forever: on a fresh install the
     * first warm-up runs before the 239 MB model exists, and remembering the failure made every
     * later take fail identically until the process was restarted. When the directory changes
     * (model downloaded, re-imported, deleted) the memo has to go.
     */
    private static String engineErrorKey;
    private static long lastUse;
    private static final long IDLE_RELEASE_MS = 5 * 60 * 1000;
    private static String engineModelKey = "";
    private static final Handler SCHEDULER = new Handler(Looper.getMainLooper());
    private static final Runnable RELEASE_WHEN_IDLE = () -> DECODER.execute(() -> {
        synchronized (DECODER) {
            if (engine != null && SystemClock.elapsedRealtime() - lastUse >= IDLE_RELEASE_MS) {
                try { engine.release(); } catch (RuntimeException ignored) { }
                engine = null;
            }
        }
    });
    /**
     * A tap-to-talk session has no finger to end it, so the buffer, not a timer, is the hard stop. Three minutes of
     * speech stays well inside the Java heap (about 6 MB of PCM plus 12 MB of floats for the final pass), and
     * reaching the cap writes what was heard instead of dropping it.
     */
    static final int LIMIT_SECONDS = 180;
    private static final int MAX_BYTES = RATE * 2 * LIMIT_SECONDS;
    /**
     * The preview re-decodes everything the user said so far, so the window has to be long enough that speech
     * does not silently drop out of it; past this it decodes only the tail and flags the cut.
     */
    private static final int PREVIEW_SECONDS = 60;
    private static final int PREVIEW_BYTES = RATE * 2 * PREVIEW_SECONDS;
    /** Skip a preview pass until at least this much new audio arrived, so long takes stay cheap. */
    private static final int PREVIEW_STEP_BYTES = RATE * 2;
    /** Cadence of the preview queueing check; the step gate above is the real throttle. */
    private static final long PREVIEW_PERIOD_MS = 350;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context context;
    private final Listener listener;
    /** Growable, bounded PCM buffer and its own monitor; the tail view keeps preview decodes cheap. */
    private final Object lock = new Object();
    private byte[] pcm = new byte[RATE * 4];
    private int size;
    private final AtomicBoolean partialPending = new AtomicBoolean();
    private volatile int decoded;
    private volatile boolean recording = true, cancelled;
    private volatile AudioRecord mic;
    private volatile String error;
    private final CountDownLatch released = new CountDownLatch(1);

    VoiceRecorder(Context c, Listener listener) { context = c.getApplicationContext(); this.listener = listener; }

    /** Loads the model ahead of the first press, on the decoder thread, so a tap does not pay for it. */
    static void warmUp(Context c) {
        // Without the model the first attempt can only fail, and a failure used to be remembered forever
        // (see engineError below), so a fresh install warmed up into a dead engine until the process died.
        if (!VoiceModel.installed(c)) return;
        DECODER.execute(() -> engine(c.getApplicationContext()));
    }

    void start() { new Thread(this::capture, "voice-mic").start(); }

    void stop(boolean discard) {
        if (discard) cancelled = true;
        recording = false;
        released.countDown();
        AudioRecord r = mic;
        if (r != null) try { r.stop(); } catch (IllegalStateException ignored) { }
    }

    private void capture() {
        boolean capped = false;
        try {
            int size = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (size <= 0) throw new IllegalStateException("不支持录音格式");
            AudioRecord r = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(size, 32000));
            mic = r;
            if (r.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("麦克风不可用");
            if (!recording) return;
            r.startRecording();
            byte[] buffer = new byte[1600]; long next = android.os.SystemClock.elapsedRealtime() + PREVIEW_PERIOD_MS;
            while (recording) {
                int n = r.read(buffer, 0, buffer.length);
                if (n < 0) { if (recording) throw new IllegalStateException("录音读取失败"); break; }
                if (n == 0) continue;
                final float level = VoiceWaveView.level(buffer, n);
                main.post(() -> { if (!cancelled) listener.volume(level); });
                append(buffer, n);
                long now = android.os.SystemClock.elapsedRealtime();
                if (now >= next) { next = now + PREVIEW_PERIOD_MS; queuePartial(); }
                if (full()) { capped = true; break; }
            }
        } catch (Throwable e) { if (recording && !cancelled) error = "录音失败：" + e.getClass().getSimpleName(); }
        finally {
            AudioRecord r = mic; mic = null;
            if (r != null) { try { r.stop(); } catch (RuntimeException ignored) { } r.release(); }
            // The cap ends the capture the same way a release does, so the take is written instead of lost.
            if (capped) stop(false);
            if (recording && error == null) {
                try { released.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); cancelled = true; }
            }
            final boolean limit = capped;
            DECODER.execute(() -> {
                try {
                    if (cancelled) return;
                    if (error != null || !engine()) {
                        String message = error != null ? error
                                : engineError != null ? engineError : "语音引擎不可用";
                        main.post(() -> { if (!cancelled) listener.failure(message); });
                    } else {
                        // Release first: the final pass can take a while, and a new press during it must keep this take.
                        if (limit) main.post(() -> { if (!cancelled) listener.capped(); });
                        String text = decode(everything());
                        main.post(() -> { if (!cancelled) listener.done(text); });
                    }
                } catch (Throwable e) {
                    main.post(() -> { if (!cancelled) listener.failure("识别失败"); });
                }
            });
        }
    }

    private void queuePartial() {
        int total = bytes();
        if (total - decoded < PREVIEW_STEP_BYTES) return;
        if (!partialPending.compareAndSet(false, true)) return;
        decoded = total;
        final boolean truncated = total > PREVIEW_BYTES;
        DECODER.execute(() -> {
            try {
                if (!cancelled && recording && engine()) {
                    String text = decode(recent());
                    main.post(() -> { if (!cancelled && recording) listener.partial(text, truncated); });
                }
            } catch (Throwable ignored) { } finally { partialPending.set(false); }
        });
    }

    /** Append-only under the monitor, never past the documented limit. */
    private void append(byte[] source, int count) {
        synchronized (lock) {
            int take = Math.min(count, MAX_BYTES - size);
            if (take <= 0) return;
            if (size + take > pcm.length) {
                long want = Math.max(size + take, Math.min((long) MAX_BYTES, (long) pcm.length * 2));
                pcm = Arrays.copyOf(pcm, (int) want);
            }
            System.arraycopy(source, 0, pcm, size, take);
            size += take;
        }
    }

    private boolean full() { synchronized (lock) { return size >= MAX_BYTES; } }

    private int bytes() { synchronized (lock) { return size; } }

    private float[] everything() { synchronized (lock) { return samples(0, size); } }

    private float[] recent() { synchronized (lock) { return samples(Math.max(0, size - PREVIEW_BYTES), size); } }

    /** Mono s16 little-endian PCM to the [-1, 1] floats the recognizer wants; called with the monitor held. */
    private float[] samples(int from, int to) {
        float[] result = new float[Math.max(0, to - from) / 2];
        for (int i = 0; i < result.length; i++) {
            int at = from + i * 2;
            result[i] = (short)((pcm[at] & 255) | (pcm[at + 1] << 8)) / 32768f;
        }
        return result;
    }

    /** Created on the decoder thread once real audio has to be transcribed; kept warm between takes. */
    private boolean engine() {
        return engine(context) != null;
    }

    /** The shared recognizer, built at most once per process and refreshed by activity. */
    private static OfflineRecognizer engine(Context context) {
        synchronized (DECODER) {
            lastUse = SystemClock.elapsedRealtime();
            SCHEDULER.removeCallbacks(RELEASE_WHEN_IDLE);
            SCHEDULER.postDelayed(RELEASE_WHEN_IDLE, IDLE_RELEASE_MS);
            String key = EngineMemo.key(VoiceModel.dir(context).getAbsolutePath(),
                    VoiceModel.MODEL_SIZES_KEY);
            if (EngineMemo.stale(engineError, engineErrorKey, key)) { engineError = null; }
            if (engine != null && !key.equals(engineModelKey)) {
                engine.release();
                engine = null;
            }
            if (engine != null || engineError != null) return engine;
            try {
                OfflineSenseVoiceModelConfig sense = new OfflineSenseVoiceModelConfig();
                sense.setModel(new File(VoiceModel.dir(context), VoiceModel.MODEL).getPath());
                sense.setLanguage("zh"); sense.setUseInverseTextNormalization(true);
                OfflineModelConfig model = new OfflineModelConfig();
                model.setSenseVoice(sense); model.setTokens(new File(VoiceModel.dir(context), VoiceModel.TOKENS).getPath());
                model.setNumThreads(4); model.setProvider("cpu");
                OfflineRecognizerConfig config = new OfflineRecognizerConfig();
                config.setModelConfig(model); config.setDecodingMethod("greedy_search");
                engine = new OfflineRecognizer(null, config);
                engineModelKey = key;
                // A success clears the memo: the failure it described no longer holds.
                engineError = null;
                return engine;
            } catch (Throwable e) {
                engineError = "语音引擎初始化失败：" + e.getClass().getSimpleName();
                engineErrorKey = key;
                return null;
            }
        }
    }

    private String decode(float[] samples) {
        if (samples.length < 2) return "";
        OfflineRecognizer recognizer = engine;
        if (recognizer == null) return "";
        OfflineStream stream = recognizer.createStream();
        try {
            stream.acceptWaveform(samples, RATE); recognizer.decode(stream);
            OfflineRecognizerResult result = recognizer.getResult(stream);
            return result == null || result.getText() == null ? "" : result.getText().trim();
        } finally { stream.release(); }
    }
}
