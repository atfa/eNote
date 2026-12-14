package io.github.atfa.lazytype;

import android.content.Context;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Message;
import android.os.Trace;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.View;

/**
 * One-shot haptic tick and optional click for every key press.
 *
 * The click is synthesised locally instead of using {@code View.playSoundEffect}: the system effect is
 * gated by the "touch sounds" setting and the system volume stream, which is silent on some ROMs even
 * when the user turned it on here. A shared ToneGenerator follows the media volume instead.
 *
 * Sound no longer touches the typing path: the UI thread only enqueues a click. One audio thread
 * owns ToneGenerator construction, playback and release, and keeps at most one pending click.
 */
final class KeyFeedback {
    private static final Object LOCK = new Object();
    private static final int MSG_CLICK = 1;
    private static volatile AudioState audioState;
    private static volatile boolean soundEnabled = true;
    private static volatile boolean vibrationEnabled = true;

    private static final class AudioState {
        final HandlerThread thread;
        final Handler handler;
        ToneGenerator tone;
        int generation;

        AudioState() {
            thread = new HandlerThread("lazytype-key-audio");
            thread.start();
            handler = new Handler(thread.getLooper(), this::handle);
        }

        private boolean handle(Message message) {
            if (message.what == MSG_CLICK) {
                if (this != audioState || message.arg1 != generation) return true;
                Context context = (Context) message.obj;
                if (context == null || !soundEnabled || !ImeSettings.keySound(context)) return true;
                Trace.beginSection("lazytype.keyTone");
                try {
                    if (tone == null) tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 55);
                    tone.startTone(ToneGenerator.TONE_PROP_BEEP, 20);
                } catch (RuntimeException ignored) {
                    tone = null;
                } finally {
                    Trace.endSection();
                }
            }
            return true;
        }
    }

    private KeyFeedback() { }

    static void warmUp(Context context) {
        if (context == null) return;
        soundEnabled = ImeSettings.keySound(context);
        vibrationEnabled = ImeSettings.keyVibration(context);
        if (!soundEnabled) return;
        AudioState state = ensureAudio();
        state.handler.post(() -> {
            if (state != audioState || state.tone != null) return;
            try {
                Trace.beginSection("lazytype.keyToneInit");
                state.tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 55);
            } catch (RuntimeException ignored) {
                state.tone = null;
            } finally {
                Trace.endSection();
            }
        });
    }

    static void press(View source) {
        Context context = source == null ? null : source.getContext();
        if (context == null) return;
        Trace.beginSection("lazytype.keyFeedback");
        try {
            if (vibrationEnabled) {
                Trace.beginSection("lazytype.keyVibrate");
                try {
                    vibrate(context);
                } finally {
                    Trace.endSection();
                }
            }
            if (soundEnabled) {
                Trace.beginSection("lazytype.keySoundEnqueue");
                try {
                    enqueue(context.getApplicationContext());
                } finally {
                    Trace.endSection();
                }
            }
        } finally {
            Trace.endSection();
        }
    }

    static void settingsChanged(Context context) {
        if (context == null) return;
        soundEnabled = ImeSettings.keySound(context);
        vibrationEnabled = ImeSettings.keyVibration(context);
        if (soundEnabled) warmUp(context);
        else cancelSound();
    }

    static void cancelSound() {
        synchronized (LOCK) {
            AudioState state = audioState;
            if (state == null) return;
            state.generation++;
            state.handler.removeMessages(MSG_CLICK);
        }
    }

    static void dispose() {
        synchronized (LOCK) {
            AudioState state = audioState;
            if (state == null) return;
            audioState = null;
            state.generation++;
            state.handler.removeCallbacksAndMessages(null);
            state.handler.post(() -> {
                if (state.tone != null) {
                    state.tone.release();
                    state.tone = null;
                }
                state.thread.quitSafely();
            });
        }
    }

    private static AudioState ensureAudio() {
        synchronized (LOCK) {
            if (audioState == null) audioState = new AudioState();
            return audioState;
        }
    }

    private static void enqueue(Context context) {
        AudioState state = ensureAudio();
        // Coalesce rapid taps: no catch-up beeps after the user has stopped typing.
        state.handler.removeMessages(MSG_CLICK);
        Message message = state.handler.obtainMessage(MSG_CLICK, state.generation, 0, context);
        state.handler.sendMessage(message);
    }

    private static void vibrate(Context context) {
        vibrate(context, 12, VibrationEffect.DEFAULT_AMPLITUDE);
    }

    /**
     * 状态变化的提示振动（开始/结束语音识别），与按键反馈分开：
     * 按键那个开关管的是「按一下要不要震」，这里是「进入某个状态了」，一律给一次。
     */
    static void notice(Context context, long millis, int amplitude) {
        vibrate(context, millis, amplitude);
    }

    private static void vibrate(Context context, long millis, int amplitude) {
        try {
            Vibrator vibrator = (Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
            if (vibrator != null && vibrator.hasVibrator()) {
                vibrator.vibrate(VibrationEffect.createOneShot(millis, amplitude));
            }
        } catch (RuntimeException ignored) { }
    }
}
