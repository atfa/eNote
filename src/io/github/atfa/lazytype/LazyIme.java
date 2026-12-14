package io.github.atfa.lazytype;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.InputConnection;
import android.widget.LinearLayout;
import android.widget.Toast;

public final class LazyIme extends android.inputmethodservice.InputMethodService {
    private static LazyIme instance;
    private LetterKeyboard bottomPanel;
    private boolean inputVisible;
    private Boolean floatingView;
    /** 1 = floating overlay, 2 = bottom panel; -1 until the first input view. */
    private int inputKind = -1;
    private static final int KIND_OVERLAY = 1, KIND_BOTTOM = 2;
    private final VoiceSession voiceSession = new VoiceSession();
    /** Room noise sits near 0.2 on the recorder's perceptual curve; real speech is well above this. */
    private static final float HEARD_LEVEL = 0.3f;

    private VoiceRecorder voiceRecorder;
    private PolishSession polishSession;
    private PendingPolish pendingPolish;
    private volatile boolean voiceHeard;
    private long voiceToken, editorGeneration;
    private int selectionStart = -1, selectionEnd = -1;
    private final SelectionCycle selectionCycle = new SelectionCycle();
    private final A11yLifecycle.Listener lifecycleListener = (state, retries) -> refreshMode();

    @Override public void onCreate() {
        super.onCreate(); instance = this;
        allowDisplayCutout();
        A11yLifecycle.get(this).watch(lifecycleListener);
    }
    @Override public void onDestroy() {
        cancelVoice(); inputVisible = false; instance = null; updateOverlay();
        KeyFeedback.dispose();
        PolishEngine.get().close();
        A11yLifecycle.get(this).unwatch(lifecycleListener);
        super.onDestroy();
    }
    static LazyIme current() { return instance; }
    private boolean active() { return inputVisible && isInputViewShown() && ImeSettings.ownId(this).equals(ImeSettings.selected(this)); }
    boolean activeOn(Display display) {
        // The bottom panel is part of this IME window. Its display is captured when the view is built,
        // which can be before the window is attached, so the editor connection is the real authority.
        if (inputKind == KIND_BOTTOM) {
            return inputVisible && ImeSettings.ownId(this).equals(ImeSettings.selected(this));
        }
        if (!active()) return false;
        Display editorDisplay = getWindow().getWindow().getDecorView().getDisplay();
        return editorDisplay != null && display != null
                && editorDisplay.getDisplayId() == display.getDisplayId();
    }
    long editorGeneration(Display display) {
        return activeOn(display) && getCurrentInputConnection() != null ? editorGeneration : -1;
    }

    boolean quickEdit(Display display, QuickAction action, long expectedEditor) {
        if (action == QuickAction.HIDDEN) return false;
        cancelVoice();
        if (action == QuickAction.COLLAPSE) {
            requestHideSelf(0);
            return true;
        }
        if (action == QuickAction.SETTINGS) {
            openSettings();
            return true;
        }
        if (action == QuickAction.TOGGLE_PANEL) return togglePanel();
        if (action == QuickAction.SWITCH_IME) {
            // The same event the mic's horizontal swipe fires: borrow the configured text keyboard.
            borrowFromOverlay(display);
            return true;
        }
        if (action == QuickAction.STRENGTH) return cyclePolishLevel();
        if (action == QuickAction.SELECT) return selectAround(display);
        long current = editorGeneration(display);
        if (current < 0 || (expectedEditor >= 0 && current != expectedEditor)) return false;
        InputConnection connection = getCurrentInputConnection();
        if (connection == null) return false;
        try {
            boolean selectedText = selectionStart >= 0 && selectionEnd >= 0 && selectionStart != selectionEnd;
            boolean accepted;
            if (action == QuickAction.ENTER) {
                accepted = sendEnter(connection, getCurrentInputEditorInfo());
            } else if (action == QuickAction.UNDO || action == QuickAction.REDO) {
                // Key events keep the editor's own history instead of a private text snapshot.
                accepted = sendKey(connection, KeyEvent.KEYCODE_Z,
                        action == QuickAction.REDO ? KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON
                                | KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON
                                : KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON);
            } else if (action == QuickAction.SELECT_ALL) {
                accepted = connection.performContextMenuAction(android.R.id.selectAll);
            } else if (action == QuickAction.CUT) {
                accepted = connection.performContextMenuAction(android.R.id.cut);
            } else if (action.movesCaret()) {
                // Arrow key events keep editor-side selection and wrapping semantics; committing
                // the caret by our own bookkeeping broke both in multi-line fields.
                accepted = sendKey(connection, action == QuickAction.LEFT ? KeyEvent.KEYCODE_DPAD_LEFT
                        : action == QuickAction.RIGHT ? KeyEvent.KEYCODE_DPAD_RIGHT
                        : action == QuickAction.UP ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN);
            } else if (action == QuickAction.COPY) {
                accepted = copySelection(connection);
            } else if (action == QuickAction.PASTE) {
                accepted = pasteClipboard(connection);
            } else if (action != QuickAction.DELETE) {
                accepted = connection.commitText(action.text, 1);
            } else {
                accepted = deleteOne(connection, getCurrentInputEditorInfo(), selectedText);
            }
            if (accepted && selectedText) selectionStart = selectionEnd = Math.min(selectionStart, selectionEnd);
            if (accepted && inputKind == KIND_BOTTOM && typesText(action)) {
                android.app.Dialog dialog = getWindow();
                if (dialog != null && dialog.getWindow() != null) KeyFeedback.press(dialog.getWindow().getDecorView());
            }
            if (!accepted) Log.i(KeyboardReturnService.TAG, "quick-edit-rejected");
            return accepted;
        } catch (RuntimeException e) {
            Log.i(KeyboardReturnService.TAG, "quick-edit-connection-error");
            return false;
        }
    }

    /**
     * Grows the selection from the sentence to the paragraph to the whole field. Each step is planned
     * from the caret that started the sequence, so the second tap does not pivot on the first range's
     * end. Editors stop reporting text (a terminal) simply make this a no-op.
     */
    private boolean selectAround(Display display) {
        if (editorGeneration(display) < 0) return false;
        InputConnection connection = getCurrentInputConnection();
        if (connection == null) return false;
        try {
            ExtractedText extracted = connection.getExtractedText(new ExtractedTextRequest(), 0);
            if (extracted == null || extracted.text == null) return false;
            int start = extracted.startOffset + extracted.selectionStart;
            int end = extracted.startOffset + extracted.selectionEnd;
            SelectionCycle.Range range = selectionCycle.next(extracted.text.toString(), start, end);
            if (range == null) return false;
            selectionCycle.applied(range);
            // Selecting "everything" must go through the editor's own select-all: a range past the
            // end is rejected by many editors, which is why the third tap used to do nothing.
            boolean accepted;
            if (range.all()) {
                accepted = connection.performContextMenuAction(android.R.id.selectAll);
                if (!accepted) accepted = connection.setSelection(0, extracted.text.length());
            } else {
                accepted = connection.setSelection(range.start, range.end);
            }
            Log.i(KeyboardReturnService.TAG, "select level=" + (range.all() ? 3 : range.end - range.start)
                    + " accepted=" + accepted);
            return accepted || range.all();
        } catch (RuntimeException e) {
            Log.i(KeyboardReturnService.TAG, "select-error");
            return false;
        }
    }

    /** Only keys that commit real characters tick; copy, paste and pure functions stay silent. */
    private static boolean typesText(QuickAction action) {
        return action.text != null || action == QuickAction.ENTER || action == QuickAction.DELETE;
    }

    /**
     * 键盘上的「设置」键：拉起 app 并让它展开「键盘设置」（WebView 那一套）。
     * 旧的 SettingsActivity 只留给「键盘外观与分栏」与语音模型安装引导，不再是这个键的入口。
     * CLEAR_TOP 让 intent 一定落到 MainActivity 上（singleTop 且不在栈顶时 NEW_TASK 会把
     * 附加参数丢掉，用户看到的就是旧页）。
     */
    private void openSettings() {
        KeyboardSettings.open(this);
    }

    /** The key face follows the field: 搜索 / 发送 only where the editor asked for that action. */
    String enterLabel() {
        EditorInfo info = getCurrentInputEditorInfo();
        return EnterPolicy.label(info != null
                && (info.inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0,
                info == null ? EnterPolicy.UNSPECIFIED : info.imeOptions & EditorInfo.IME_MASK_ACTION);
    }

    /** Enter prefers the editor's own action (send/next/go) and falls back to a real enter key. */
    private static boolean sendEnter(InputConnection connection, EditorInfo info) {
        int inputType = info == null ? 0 : info.inputType;
        int action = info == null ? EnterPolicy.UNSPECIFIED : info.imeOptions & EditorInfo.IME_MASK_ACTION;
        boolean multiline = (inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0;
        if (EnterPolicy.preferNewline(multiline, action)) {
            // A real key event keeps editor-side behaviour (auto indent, list markers); text commit is the fallback.
            return sendKey(connection, KeyEvent.KEYCODE_ENTER) || connection.commitText("\n", 1);
        }
        return connection.performEditorAction(action) || sendKey(connection, KeyEvent.KEYCODE_ENTER);
    }

    /** Copies the current selection; an empty selection is a silent no-op (clipboard contents are never logged). */
    private boolean copySelection(InputConnection connection) {
        CharSequence selected = connection.getSelectedText(0);
        if (selected == null || selected.length() == 0) return false;
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        if (clipboard == null) return false;
        clipboard.setPrimaryClip(ClipData.newPlainText("懒得敲", selected));
        return true;
    }

    /** Pastes the first text item of the clipboard at the cursor, replacing any selection. */
    private boolean pasteClipboard(InputConnection connection) {
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        if (clipboard == null || !clipboard.hasPrimaryClip()) return false;
        ClipData clip = clipboard.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return false;
        CharSequence text = clip.getItemAt(0).coerceToText(this);
        if (text == null || text.length() == 0) return false;
        return connection.commitText(text, 1);
    }

    private static boolean deleteOne(InputConnection connection, EditorInfo info, boolean selectedText) {
        // Termux advertises a text editor in some builds, but its editable is only a staging
        // buffer for the terminal. A successful code-point deletion can leave the PTY untouched.
        if (staging(packageName(info)) || (info != null && info.inputType == InputType.TYPE_NULL)) {
            return sendKey(connection, KeyEvent.KEYCODE_DEL);
        }
        if (selectedText) return connection.commitText("", 1) || sendKey(connection, KeyEvent.KEYCODE_DEL);
        return connection.deleteSurroundingTextInCodePoints(1, 0)
                || sendKey(connection, KeyEvent.KEYCODE_DEL);
    }

    /**
     * Editors that stage text for something behind them, a terminal above all: they advertise a text
     * field but only hand text to their own buffer, so neither a reported selection nor a read-back
     * of what precedes the caret can be trusted there. What we committed ourselves is the only record.
     */
    static boolean staging(String packageName) {
        return "com.termux".equals(packageName) || "com.termux.demo".equals(packageName);
    }

    /**
     * Erases the text that ends at the caret. A terminal that stages its buffer reports a deletion it
     * never performs, so it is walked back one key event at a time; every other editor deletes the
     * confirmed range in one call.
     */
    private static boolean eraseBeforeCaret(InputConnection connection, String text, boolean confirmed) {
        if (confirmed) return connection.deleteSurroundingTextInCodePoints(text.codePointCount(0, text.length()), 0);
        int count = text.codePointCount(0, text.length());
        boolean deleted = true;
        for (int i = 0; i < count; i++) deleted &= sendKey(connection, KeyEvent.KEYCODE_DEL);
        return deleted;
    }

    /** Quotes text for the log, so an empty read-back and a null one stay distinguishable. */
    private static String quote(CharSequence text) {
        return text == null ? "null" : "\"" + text + "\"";
    }

    private static boolean sendKey(InputConnection connection, int keyCode) {
        return sendKey(connection, keyCode, 0);
    }

    /** Meta state carries ctrl/shift for undo, redo and editor-side caret commands. */
    private static boolean sendKey(InputConnection connection, int keyCode, int metaState) {
        long now = SystemClock.uptimeMillis();
        int flags = KeyEvent.FLAG_SOFT_KEYBOARD | KeyEvent.FLAG_KEEP_TOUCH_MODE;
        boolean down = connection.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN,
                keyCode, 0, metaState, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags));
        boolean up = connection.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP,
                keyCode, 0, metaState, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags));
        return down || up;
    }

    boolean startVoiceFromOverlay(Display display) { return startVoiceFromOverlay(display, true); }

    /**
     * Recording begins on press, so the quiet variant must not nag: setup prompts wait for a real hold.
     */
    boolean startVoiceFromOverlay(Display display, boolean prompt) {
        if (pendingPolish != null || (voiceRecorder != null && voiceSession.settling(voiceToken))) {
            if (prompt) Toast.makeText(this, "请等待当前语音处理完成", Toast.LENGTH_SHORT).show();
            return false;
        }
        supersede();
        if (!activeOn(display) || getCurrentInputConnection() == null) {
            Log.i(KeyboardReturnService.TAG, "voice-start-blocked active=" + activeOn(display)
                    + " connection=" + (getCurrentInputConnection() != null) + " kind=" + inputKind);
            if (prompt) {
                Toast.makeText(this, "输入法还没有连上输入框，请先点一下输入框", Toast.LENGTH_SHORT).show();
            }
            return false;
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED
                || !VoiceModel.installed(this)) {
            if (!prompt) return false;
            Toast.makeText(this, "请先在设置中授权麦克风并下载语音模型", Toast.LENGTH_LONG).show();
            KeyboardSettings.openEngine(this);
            return false;
        }
        final InputConnection connection = getCurrentInputConnection();
        if (connection == null) return false;
        // Loading overlaps with speaking, so the first stop can already rewrite instead of waiting a second.
        int level = polishLevel();
        if (level != PolishEngine.OFF && PolishModel.installed(this)) {
            PolishEngine.get().prepare(PolishModel.dir(this));
            Log.i(KeyboardReturnService.TAG, "polish-level " + PolishEngine.rulesName(level));
            polishSession = new PolishSession(level, PolishEngine.rules(ImeSettings.polishRules(this, level), level));
        }
        voiceHeard = false;
        final long token = voiceToken = voiceSession.start();
        voiceRecorder = new VoiceRecorder(this, new VoiceRecorder.Listener() {
            public void partial(String text, boolean truncated) {
                if (!voiceSession.partial(token) || !activeOn(display)
                        || getCurrentInputConnection() != connection) return;
                PolishSession session = polishSession;
                CharSequence shown = session == null ? text : styled(session.observePreview(text));
                // Older speech is outside the preview window; say so instead of silently dropping it.
                pushPreview(truncated ? new SpannableStringBuilder("…\u2009").append(shown) : shown);
            }
            public void volume(float level) {
                if (token != voiceToken) return;
                // The preview only appears once something was actually said, so a slow tap cannot flash it.
                if (!voiceHeard && level > HEARD_LEVEL) {
                    voiceHeard = true;
                    pushLive();
                }
                if (voiceHeard) pushVolume(level);
            }
            public void done(String text) {
                boolean accept = voiceSession.finish(token);
                boolean wrote = accept && activeOn(display) && getCurrentInputConnection() == connection
                        && !text.isEmpty();
                if (token == voiceToken) voiceRecorder = null;
                if (!wrote) {
                    setBusy(false);
                    hideVoicePreview();
                    return;
                }
                PolishSession session = polishSession;
                String composed = session == null ? text : session.finishText(text);
                if (session == null) {
                    connection.commitText(text, 1);
                    setBusy(false);
                    hideVoicePreview();
                    return;
                }
                PendingPolish pending = new PendingPolish(connection, display, text, composed,
                        editorGeneration, selectionStart, selectionEnd);
                pendingPolish = pending;
                if (localVoice()) bottomPanel.polishing(true);
                else voiceFeedback(VoicePreviewOverlay.Phase.POLISHING, 0f);
                pushPreview(composed);
                boolean waiting = session.finish((raw, polished) -> getMainExecutor().execute(() -> {
                    String result = pending.composed;
                    if (result.endsWith(raw)) result = result.substring(0, result.length() - raw.length()) + polished;
                    finishPendingPolish(pending, result);
                }));
                if (!waiting) finishPendingPolish(pending, composed);
            }
            public void failure(String error) {
                if (token == voiceToken) { cancelVoice(); Toast.makeText(LazyIme.this, error, Toast.LENGTH_LONG).show(); }
            }
            public void capped() {
                if (token != voiceToken) return;
                // The recorder stopped on its own, so nothing will call stopVoice(): release the gate here.
                voiceSession.release(token);
                Toast.makeText(LazyIme.this, "已达单次录音上限，先写入已识别的部分", Toast.LENGTH_LONG).show();
            }
        });
        voiceRecorder.start();
        setBusy(true);
        return true;
    }
    /**
     * A new press supersedes a running capture, but a released take that is only being transcribed keeps its
     * transcript: dictating a long paragraph and tapping again before the result lands must not throw it away.
     */
    private void supersede() {
        if (voiceRecorder != null && voiceSession.settling(voiceToken)) { hideVoicePreview(); return; }
        cancelVoice();
    }
    /** Green for what the model already rewrote, dimmed white for what is still the recognizer's text. */
    private static CharSequence styled(java.util.List<PolishScheduler.Merged> parts) {
        SpannableStringBuilder text = new SpannableStringBuilder();
        for (PolishScheduler.Merged part : parts) {
            int start = text.length();
            text.append(part.text);
            text.setSpan(new ForegroundColorSpan(part.polished ? VoicePreviewOverlay.POLISHED : VoicePreviewOverlay.RAW),
                    start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return text;
    }

    /** Voice feedback lives in the embedded keyboard surface in bottom mode, otherwise in the overlay. */
    private boolean localVoice() { return inputKind == KIND_BOTTOM && bottomPanel != null; }

    private void pushPreview(CharSequence text) {
        if (localVoice()) { bottomPanel.voicePreview(text); return; }
        KeyboardReturnService service = A11yLifecycle.get(this).readyService();
        if (service != null) { service.voicePreview(text); return; }
        if (bottomPanel != null) bottomPanel.voicePreview(text);
    }

    private void pushLive() {
        if (localVoice()) { bottomPanel.voiceLive(); return; }
        KeyboardReturnService service = A11yLifecycle.get(this).readyService();
        if (service != null) { service.voiceLive(); return; }
        if (bottomPanel != null) bottomPanel.voiceLive();
    }

    private void pushVolume(float level) {
        if (localVoice()) { bottomPanel.voiceVolume(level); return; }
        KeyboardReturnService service = A11yLifecycle.get(this).readyService();
        if (service != null) { service.voiceVolume(level); return; }
        if (bottomPanel != null) bottomPanel.voiceVolume(level);
    }

    /** Gesture phases go through the same choice, so only one preview card exists at a time. */
    void voiceFeedback(VoicePreviewOverlay.Phase phase, float progress) {
        if (localVoice()) { bottomPanel.voicePhase(phase, progress); return; }
        KeyboardReturnService service = A11yLifecycle.get(this).readyService();
        if (service != null) { service.voicePhase(phase, progress); return; }
        if (bottomPanel != null) bottomPanel.voicePhase(phase, progress);
    }

    void dismissVoicePreview() { hideVoicePreview(); }

    /** 0 when the level is off or the model is missing; otherwise the level this editor will actually use. */
    int polishState() {
        int level = polishLevel();
        return level != PolishEngine.OFF && PolishModel.installed(this) ? level : PolishEngine.OFF;
    }

    /** Pushes the level to the overlay dots without rebuilding the panel. */
    void refreshPolishState() {
        int level = polishState();
        KeyboardReturnService service = A11yLifecycle.get(this).readyService();
        if (service != null) {
            service.polishState(level);
            // The strength key prints the level on its face, so repaint the keys with the dots.
            service.reloadOverlayQuickActions();
        }
        if (bottomPanel != null) {
            bottomPanel.polishState(level);
            bottomPanel.reload();
        }
    }

    /** Settings changed a key while the bottom panel was already built. */
    void reloadPanel() {
        if (bottomPanel != null) bottomPanel.reload();
    }

    /** Appearance settings changed: the metrics live in the views, so rebuild the keyboard. */
    void rebuildKeyboard() {
        // The settings page leaves the input view hidden. Rebuild it anyway: font size and
        // spacing are final fields of the views, so reloading slots alone kept the old metrics.
        if (inputKind == KIND_BOTTOM && bottomPanel != null) {
            if (isInputViewShown()) resetGesture();
            setInputView(onCreateInputView());
        } else {
            reloadPanel();
        }
    }

    /** The settings page changed the personal dictionary; refresh the bottom panel's cache. */
    void reloadDictionary() {
        if (bottomPanel != null) bottomPanel.reloadDictionary();
    }

    /** 不润色 → 轻度 → 中档 → 高档 → 不润色; the microphone dots refresh from the same call. */
    private boolean cyclePolishLevel() {
        int next = (ImeSettings.polishLevel(this) + 1) % (PolishEngine.MAX + 1);
        ImeSettings.setPolishLevel(this, next);
        refreshPolishState();
        String message = next == PolishEngine.OFF ? "润色：关闭（原文直出）"
                : "润色强度：" + PolishEngine.rulesName(next)
                        + (PolishModel.installed(this) ? "" : "（模型未导入，暂不生效）");
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        return true;
    }

    /** Global setting, capped by the field: strong needs multiple lines, otherwise medium does the work. */
    private int polishLevel() {
        EditorInfo info = getCurrentInputEditorInfo();
        boolean multiline = info != null && (info.inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0;
        return PolishEngine.effective(ImeSettings.polishLevel(this), multiline);
    }

    private static final class PendingPolish {
        final InputConnection connection;
        final Display display;
        final String original, composed;
        final long generation;
        final int start, end;
        PendingPolish(InputConnection connection, Display display, String original, String composed,
                      long generation, int start, int end) {
            this.connection = connection;
            this.display = display;
            this.original = original;
            this.composed = composed;
            this.generation = generation;
            this.start = start;
            this.end = end;
        }
    }

    void cancelPolishAndCommit() {
        PendingPolish pending = pendingPolish;
        if (pending == null) return;
        PolishSession session = polishSession;
        finishPendingPolish(pending, pending.original);
        if (session != null) session.reset();
    }

    private void finishPendingPolish(PendingPolish pending, String text) {
        if (pendingPolish != pending) return;
        pendingPolish = null;
        boolean sameSelection = pending.start < 0 || pending.end < 0
                || (pending.start == selectionStart && pending.end == selectionEnd);
        if (pending.generation == editorGeneration && activeOn(pending.display)
                && getCurrentInputConnection() == pending.connection && sameSelection) {
            pending.connection.commitText(text, 1);
        } else {
            Toast.makeText(this, "输入位置已改变，语音文字未上屏", Toast.LENGTH_LONG).show();
        }
        polishSession = null;
        setBusy(false);
        hideVoicePreview();
    }

    /** The mic ring: a take is still being transcribed or rewritten, so sending now may send nothing. */
    private void setBusy(boolean value) {
        if (bottomPanel != null) bottomPanel.busy(value);
        KeyboardReturnService service = A11yLifecycle.get(this).readyService();
        if (service != null) service.busy(value);
    }

    /** The package an editor reports, or null when the editor itself is unknown. */
    private static String packageName(EditorInfo info) {
        return info == null ? null : info.packageName;
    }

    /** Whether the current host stages its text behind a buffer of its own, a terminal above all. */
    boolean staging() {
        return staging(packageName(getCurrentInputEditorInfo()));
    }

    /** Replaces an English prefix only while the editor can confirm it is still at the cursor. */
    boolean replaceBefore(Display display, String prefix, String text) {
        if (!activeOn(display) || selectionStart != selectionEnd) return false;
        EditorInfo info = getCurrentInputEditorInfo();
        InputConnection connection = getCurrentInputConnection();
        if (connection == null) return false;
        try {
            CharSequence before = connection.getTextBeforeCursor(prefix.length(), 0);
            boolean confirmed = prefix.contentEquals(before == null ? "" : before);
            // A staging editor reports deletions it never performs, so it is walked back over what we
            // committed ourselves with key events; any other editor gets the range deleted in one call.
            boolean terminal = staging(packageName(info));
            if (!confirmed && !terminal) return false;
            boolean deleted;
            boolean accepted;
            if (terminal) {
                // Key events must not sit inside a batch: a terminal drops the first one there.
                deleted = eraseBeforeCaret(connection, prefix, true);
                accepted = deleted && connection.commitText(text, 1);
            } else {
                connection.beginBatchEdit();
                try {
                    deleted = eraseBeforeCaret(connection, prefix, confirmed);
                    accepted = deleted && connection.commitText(text, 1);
                } finally {
                    connection.endBatchEdit();
                }
            }
            Log.i(KeyboardReturnService.TAG, "replace-before prefix=" + prefix + " confirmed=" + confirmed
                    + " terminal=" + terminal + " deleted=" + deleted + " accepted=" + accepted
                    + " residue=" + quote(connection.getTextBeforeCursor(prefix.length(), 0)));
            return accepted;
        } catch (RuntimeException e) {
            Log.i(KeyboardReturnService.TAG, "replace-before-error");
            return false;
        }
    }

    boolean stopVoice() {
        if (voiceRecorder == null) return false;
        voiceSession.release(voiceToken);
        voiceRecorder.stop(false);
        return true;
    }
    boolean voiceHeard() { return voiceHeard && voiceRecorder != null; }
    /** Whether a capture is still running, which the overlay needs to tell a stale latch from a live one. */
    boolean voiceActive() { return voiceRecorder != null; }

    void cancelVoice() {
        voiceHeard = false;
        pendingPolish = null;
        setBusy(false);
        if (polishSession != null) { polishSession.reset(); polishSession = null; }
        voiceSession.cancel();
        if (voiceRecorder != null) {
            voiceRecorder.stop(true);
            voiceRecorder = null;
        }
        hideVoicePreview();
    }
    private void hideVoicePreview() {
        if (bottomPanel != null) bottomPanel.hideVoicePreview();
        KeyboardReturnService service = A11yLifecycle.get(this).readyService();
        if (service != null) service.hideVoicePreview();
    }
    void borrowFromOverlay(Display display) { if (activeOn(display)) borrow(display, true); }
    private boolean floating() {
        return ImeSettings.floating(this) && panelAvailable();
    }

    /** Whether the accessibility service is up and owns a floating panel right now. */
    private boolean panelAvailable() {
        KeyboardReturnService service = A11yLifecycle.get(this).readyService();
        return service != null && service.floatingAvailable();
    }

    /** The docked keyboard and the floating panel are two shapes of one IME; this key swaps them. */
    private boolean togglePanel() {
        boolean next = !floating();
        if (next && !panelAvailable()) {
            Toast.makeText(this, "悬浮面板需要「回切服务」的无障碍能力，请先在设置里开启", Toast.LENGTH_SHORT).show();
            return false;
        }
        ImeSettings.setFloating(this, next);
        refreshMode();
        return true;
    }
    void refreshMode() {
        int kind = floating() ? KIND_OVERLAY : KIND_BOTTOM;
        if (inputKind >= 0 && inputKind != kind) {
            resetGesture();
            setInputView(onCreateInputView());
        }
        updateOverlay();
    }
    private void updateOverlay() {
        KeyboardReturnService service = A11yLifecycle.get(this).readyService();
        if (service != null) service.updateOverlay();
    }
    /**
     * The keyboard is full width by design, so it must be allowed into the camera cutout; otherwise
     * the window manager insets the whole panel (and the floating dot) away from the camera.
     */
    private void allowDisplayCutout() {
        if (getWindow() == null || getWindow().getWindow() == null) return;
        Window window = getWindow().getWindow();
        WindowManager.LayoutParams params = window.getAttributes();
        params.layoutInDisplayCutoutMode = Build.VERSION.SDK_INT >= 30
                ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        window.setAttributes(params);
        // Edge-to-edge for the IME window even when the app's targetSdk predates enforcement
        // (eNote targets 33): without this the window manager pads the input area by the
        // navigation-bar inset AND LetterKeyboard pads again for it, and the keyboard grows a
        // dead band above the gesture pill. Fitting inside the bars is this window's own job —
        // the 26dp bottom padding in LetterKeyboard already keeps keys clear of the pill.
        if (Build.VERSION.SDK_INT >= 30) {
            try { window.setDecorFitsSystemWindows(false); } catch (Throwable ignored) {}
        }
        // Same window, same problem as the cutout: with targetSdk 33 the framework draws an
        // opaque navigation-bar background (white-ish on vivo) under our keyboard, while the
        // panel below it is dark. Edge-to-edge makes the nav area transparent and the IME's
        // own windowBackground (jade gradient via the keyboard view) shows through.
        window.setStatusBarColor(0x00000000);
        window.setNavigationBarColor(0x00000000);
    }

    /**
     * Bottom navigation/gesture bar height, resolved before the panel is measured. The IME window's own
     * insets only arrive after its first relayout, which made the panel grow a moment later; the display's
     * maximum metrics already know the navigation inset.
     */
    private boolean landscape() {
        return getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
    }

    private int navigationBottomInset() {
        // Landscape does not mean "no bottom inset": gesture navigation keeps its bar at the bottom.
        // Use the per-orientation value learned from the phone's own WindowInsets.
        return ImeSettings.dp(this, ImeSettings.panelBottomDp(this, landscape()));
    }

    /** The display this IME window runs on; the bottom panel passes it to every key and the mic. */
    private Display display() {
        if (getWindow() != null && getWindow().getWindow() != null) {
            Display display = getWindow().getWindow().getDecorView().getDisplay();
            if (display != null) return display;
        }
        return getSystemService(android.hardware.display.DisplayManager.class)
                .getDisplay(Display.DEFAULT_DISPLAY);
    }

    @Override public View onCreateInputView() {
        allowDisplayCutout();
        floatingView = floating();
        bottomPanel = null;
        if (floatingView) {
            inputKind = KIND_OVERLAY;
            LinearLayout transparent = new LinearLayout(this);
            transparent.addView(new View(this), 1, 1);
            return transparent;
        }
        // No degraded bar: while the floating service is unavailable the real bottom panel takes over.
        inputKind = KIND_BOTTOM;
        // The voice model loads on the decoder thread ahead of the first dictation, so the
        // embedded microphone previews from the first spoken word.
        VoiceRecorder.warmUp(this);
        // The typing engine unpacks its models on first run and then decodes in a few milliseconds;
        // doing that here keeps the first typed letter responsive.
        Composition.warmUp(this);
        KeyFeedback.warmUp(this);
        bottomPanel = new LetterKeyboard(this, display(), navigationBottomInset());
        bottomPanel.polishState(polishState());
        // The framework adds the input view with WRAP_CONTENT. Fill the space supplied by
        // the IME window, but keep the visible keyboard at its natural height at the bottom.
        android.widget.FrameLayout root = new android.widget.FrameLayout(this) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                if (MeasureSpec.getMode(heightSpec) == MeasureSpec.AT_MOST) {
                    heightSpec = MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(heightSpec), MeasureSpec.EXACTLY);
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        root.addView(bottomPanel, new android.widget.FrameLayout.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        return root;
    }

    @Override public void onConfigureWindow(Window window, boolean fullscreen, boolean candidatesOnly) {
        if (inputKind == KIND_BOTTOM && !candidatesOnly) {
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        } else {
            super.onConfigureWindow(window, fullscreen, candidatesOnly);
        }
    }

    @Override public void setInputView(View view) {
        super.setInputView(view);
        // An in-place switch between bottom and floating modes need not trigger configuration.
        if (getWindow() != null && getWindow().getWindow() != null) {
            onConfigureWindow(getWindow().getWindow(), isFullscreenMode(), false);
        }
    }

    @Override public void onComputeInsets(Insets outInsets) {
        super.onComputeInsets(outInsets);
        if (Boolean.TRUE.equals(floatingView)) {
            int bottom = getWindow().getWindow().getDecorView().getHeight();
            outInsets.contentTopInsets = bottom;
            outInsets.visibleTopInsets = bottom;
            outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION;
            outInsets.touchableRegion.setEmpty();
            return;
        }
        if (inputKind == KIND_BOTTOM && bottomPanel != null && bottomPanel.isShown()
                && bottomPanel.getHeight() > 0) {
            int[] origin = new int[2];
            bottomPanel.getLocationInWindow(origin);
            outInsets.contentTopInsets = origin[1];
            outInsets.visibleTopInsets = origin[1];
            outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION;
            outInsets.touchableRegion.set(origin[0], origin[1], origin[0] + bottomPanel.getWidth(),
                    origin[1] + bottomPanel.getHeight());
        }
    }
    @Override public boolean onEvaluateFullscreenMode() { return false; }
    @Override public void onStartInput(EditorInfo info, boolean restarting) {
        resetGesture();
        refreshPolishState();
        selectionStart = info == null ? -1 : info.initialSelStart;
        selectionEnd = info == null ? -1 : info.initialSelEnd;
        // Terminals and web views describe themselves in ways that decide what this IME may do; one
        // line per focus makes the next surprise readable instead of guessed.
        if (info != null) Log.i(KeyboardReturnService.TAG, "editor=" + info.packageName
                + " type=" + info.inputType + " options=" + info.imeOptions
                + " sel=" + info.initialSelStart + "," + info.initialSelEnd);
        super.onStartInput(info, restarting);
    }
    @Override public void onUpdateSelection(int oldStart, int oldEnd, int newStart, int newEnd,
            int candidateStart, int candidateEnd) {
        super.onUpdateSelection(oldStart, oldEnd, newStart, newEnd, candidateStart, candidateEnd);
        selectionStart = newStart;
        selectionEnd = newEnd;
        // A caret move or manual selection ends the sentence/paragraph sequence.
        selectionCycle.observe(newStart, newEnd);
    }
    @Override public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        inputVisible = true;
        if (bottomPanel != null) {
            bottomPanel.reload();
            bottomPanel.updateEnterFace();
            bottomPanel.polishState(polishState());
            bottomPanel.hideVoicePreview();
        }
        updateOverlay();
    }
    @Override public void onFinishInputView(boolean finishingInput) { inputVisible = false; resetGesture(); KeyFeedback.cancelSound(); super.onFinishInputView(finishingInput); updateOverlay(); }
    @Override public void onFinishInput() { inputVisible = false; resetGesture(); KeyFeedback.cancelSound(); super.onFinishInput(); updateOverlay(); }
    /** Rotation/fold changes the window width and the navigation-bar inset; rebuild the panel for it. */
    @Override public void onConfigurationChanged(android.content.res.Configuration configuration) {
        super.onConfigurationChanged(configuration);
        if (bottomPanel != null) {
            resetGesture();
            setInputView(onCreateInputView());
        }
        updateOverlay();
    }

    @Override public void onWindowShown() {
        super.onWindowShown();
        getWindow().getWindow().getDecorView().post(this::updateOverlay);
        getWindow().getWindow().getDecorView().postDelayed(this::logSettledGeometry, 600);
    }

    private void logSettledGeometry() {
        if (getWindow() == null || getWindow().getWindow() == null) return;
        android.view.View decor = getWindow().getWindow().getDecorView();
        int[] decorLoc = new int[2];
        decor.getLocationOnScreen(decorLoc);
        if (bottomPanel == null || !bottomPanel.isShown()) return;
        int[] panelLoc = new int[2];
        bottomPanel.getLocationOnScreen(panelLoc);
        Log.i(KeyboardReturnService.TAG,
                "ime-settled decor=" + decor.getWidth() + "x" + decor.getHeight()
                        + "@" + decorLoc[0] + "," + decorLoc[1]
                        + " panel=" + bottomPanel.getWidth() + "x" + bottomPanel.getHeight()
                        + "@" + panelLoc[0] + "," + panelLoc[1]);
    }
    @Override public void onWindowHidden() { inputVisible = false; resetGesture(); super.onWindowHidden(); updateOverlay(); }
    private void resetGesture() {
        editorGeneration++;
        selectionCycle.reset();
        cancelVoice();
        if (bottomPanel != null) bottomPanel.reset();
        KeyboardReturnService service = A11yLifecycle.get(this).readyService();
        if (service != null) service.cancelOverlayGesture();
    }
    private void borrow(Display display, boolean fromOverlay) {
        if (!active()) return;
        String target = ImeSettings.target(this);
        if (ImeSettings.ownId(this).equals(target) || !ImeSettings.enabled(this, target)) {
            Toast.makeText(this, R.string.no_target, Toast.LENGTH_SHORT).show();
            ImeSettings.manager(this).showInputMethodPicker(); return;
        }
        KeyboardReturnService watcher = A11yLifecycle.get(this).readyService();
        boolean tracked = display != null && watcher != null
                && watcher.beginBorrow(display.getDisplayId(), target, fromOverlay);
        try { switchInputMethod(target); }
        catch (IllegalArgumentException | SecurityException e) {
            if (tracked) watcher.clear("outbound-switch-failed");
            Log.w(KeyboardReturnService.TAG, "outbound-switch-failed");
            Toast.makeText(this, R.string.switch_failed, Toast.LENGTH_SHORT).show(); return;
        }
        if (!tracked) Toast.makeText(this, R.string.manual_return, Toast.LENGTH_SHORT).show();
    }
}
