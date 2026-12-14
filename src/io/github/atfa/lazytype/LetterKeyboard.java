package io.github.atfa.lazytype;

import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Trace;
import android.os.VibrationEffect;
import android.view.Display;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.inputmethod.InputConnection;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * The bottom typing surface: one control row, three letter rows and a punctuation row.
 * Row 0 carries the fixed microphone plus eight customizable slots (four per side). Rows 1-3
 * type letters; holding a letter (or swiping it up) floats an UPPERCASE-symbol-lowercase
 * picker that is chosen by sliding and committed on release. Shift is a caps-lock toggle.
 * The 123 key swaps the control row for a digit strip and the letters for their symbols.
 * Backspace repeats while held. The microphone tap opens or closes the embedded voice
 * surface, which docks inside this window and disappears with the keyboard.
 */
final class LetterKeyboard extends LinearLayout {
    /**
     * Row-0 defaults in reading order: settings, microphone, language, thinking level, selection,
     * then the editing keys and the way out. The microphone appears twice on purpose and both keys
     * are live (see {@link #mics}); it can be remapped or hidden per slot like any other.
     */
    static final QuickAction[] KB_DEFAULTS = {
            QuickAction.SETTINGS, QuickAction.MICROPHONE, QuickAction.LANGUAGE, QuickAction.STRENGTH,
            QuickAction.SELECT, QuickAction.COPY, QuickAction.PASTE, QuickAction.UNDO,
            QuickAction.MICROPHONE, QuickAction.COLLAPSE};
    static final int KB_SLOTS = KB_DEFAULTS.length;
    /** Where the old fixed microphone sat, kept only so pre-0.9.7 {@code kb_slot_*} prefs still map. */
    static final int DEFAULT_MIC_SLOT = 8;

    private static final String[] ROW1 = {"Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P"};
    private static final String[] ROW2 = {"A", "S", "D", "F", "G", "H", "J", "K", "L"};
    private static final String[] ROW3 = {"Z", "X", "C", "V", "B", "N", "M"};
    private static final String[] DIG1 = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "0"};
    /** Extended glyphs the three rows do not carry, reached by holding a digit-layer symbol. */
    private static final String[] SHEET1 = {"¥", "€", "£", "°", "℃", "‰", "µ", "π", "±", "≠"};
    private static final String[] SHEET2 = {"×", "÷", "≈", "≤", "≥", "∞", "√", "☆", "★"};
    private static final String[] SHEET3 = {"→", "←", "↑", "↓", "●", "○", "◆"};

    private static final int PAD_DP = 5, GAP_DP = 3, KEY_H_DP = 46;

    /** Appearance comes from settings; a wide screen additionally splits the rows in two. */
    private final int keyHeightPx, gapPx, splitGapPx, sideMarginPx, keyColor, fontSp;
    private final boolean keyBorder, split;
    /** How long a letter must stay pressed before its corner symbol takes over the key. */
    private static final long HOLD_MS = 380;

    private final LazyIme ime;
    private final Display display;
    private final java.util.ArrayList<LetterKey> letterKeys = new java.util.ArrayList<>();
    private final QuickEditButton[] slots = new QuickEditButton[KB_SLOTS];
    private Button shiftKey, layerKey, backspace;
    /** Every microphone on row 0: the layout may carry more than one, and all of them must track state. */
    private final java.util.ArrayList<Button> mics = new java.util.ArrayList<>();
    private LinearLayout letters;
    private boolean shift, numeric, sheet;
    private final Composition composition;
    private final LinearLayout keyRows;
    private final android.widget.FrameLayout topRow, candidateSlot;
    private LinearLayout controlRow;
    /** English mode types straight into the editor; this tracks the word being completed. */
    private final StringBuilder englishWord = new StringBuilder();

    /** Completions behind the current English prefix; the space key accepts the first improving one. */
    private List<SimeEngine.Candidate> englishPicks = java.util.Collections.emptyList();
    private CandidateBar candidates;
    /** Idle delay before a repair preview runs; a new keystroke cancels it. */
    private static final long REPAIR_PREVIEW_DELAY_MS = 220;
    private volatile Composition.Snapshot current;
    private final List<SimeEngine.Candidate> cachedRepairs = new java.util.ArrayList<>();
    // A new snapshot gets its own set so an in-flight decode cannot mark its spellings as tried.
    private java.util.Set<String> triedRepairSpellings;
    // One optional decode at a time, with at most the latest pending snapshot waiting.
    private static final java.util.concurrent.Executor INLINE_REPAIR_WORKER = new java.util.concurrent.ThreadPoolExecutor(
            1, 1, 0, java.util.concurrent.TimeUnit.MILLISECONDS,
            new java.util.concurrent.ArrayBlockingQueue<>(1),
            run -> new Thread(run, "lazytype-inline-repair"),
            new java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy());
    /** True when the text last committed ends with an ASCII letter, so English words keep their spaces. */
    private boolean lastAscii;

    LetterKeyboard(LazyIme ime, Display display, int bottomInset) {
        super(ime);
        this.ime = ime;
        this.display = display;
        composition = new Composition(ime);
        android.util.DisplayMetrics metrics = ime.getResources().getDisplayMetrics();
        keyHeightPx = dp(ImeSettings.kbKeyHeight(ime));
        gapPx = dp(ImeSettings.kbKeyGap(ime));
        keyColor = ImeSettings.kbKeyColor(ime);
        fontSp = ImeSettings.kbFontSize(ime);
        keyBorder = ImeSettings.kbKeyBorder(ime);
        split = KeyboardLayout.split(ImeSettings.kbSplitMode(ime),
                Math.round(metrics.widthPixels / metrics.density));
        splitGapPx = Math.round(metrics.widthPixels * ImeSettings.kbSplitPercent(ime) / 100f);
        /* 左右留白只在宽屏生效（与分栏同一个 600dp 阈值）：竖屏手机与折叠屏未展开时
           键盘贴满宽度，窄屏返回 0，此时两侧仍留 PAD_DP 作为圆角的最小内边距。 */
        int widthDp = Math.round(metrics.widthPixels / metrics.density);
        sideMarginPx = Math.max(dp(PAD_DP), KeyboardLayout.sideMarginPx(
                metrics.widthPixels, widthDp, ImeSettings.kbSideMargin(ime), dp(PAD_DP)));
        keyRows = new LinearLayout(ime);
        keyRows.setOrientation(VERTICAL);
        setOrientation(VERTICAL);
        GradientDrawable background = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF0A1517, 0xFF122E28});
        background.setStroke(1, 0x14FFFFFF);
        setBackground(background);
        int pad = dp(PAD_DP);
        setPadding(sideMarginPx, pad, sideMarginPx, bottomInset + dp(2));
        topRow = new android.widget.FrameLayout(ime);
        candidateSlot = new android.widget.FrameLayout(ime);
        int rowHeight = keyHeightPx + 2 * gapPx;
        addView(topRow, new LayoutParams(-1, rowHeight));
        candidates = new CandidateBar(ime, keyRows, new CandidateBar.Host() {
            @Override public void pickCandidate(SimeEngine.Candidate candidate) { commitCandidate(candidate); }

            @Override public void requestMoreCandidates() { showAllCandidates(true); }
        });
        candidates.setVisibility(GONE);
        candidateSlot.addView(candidates, new android.widget.FrameLayout.LayoutParams(-1, -1));
        topRow.addView(candidateSlot, new android.widget.FrameLayout.LayoutParams(-1, -1));
        android.widget.FrameLayout keyArea = new android.widget.FrameLayout(ime);
        keyArea.addView(keyRows, new android.widget.FrameLayout.LayoutParams(-1, -1));
        keyArea.addView(candidates.expandedPanel(), new android.widget.FrameLayout.LayoutParams(-1, -1));
        buildVoiceSurface(keyArea);
        // Both previews use the space below the fixed toolbar.
        addView(keyArea, new LayoutParams(-1, 4 * rowHeight));
        composition.attach(this::renderComposition);
        rebuildBody();
    }

    /** Rebuilds the controls and keys for the current layer. */
    private void rebuildBody() {
        keyRows.removeAllViews();
        buildControlRow();
        letters = new LinearLayout(ime);
        letters.setOrientation(VERTICAL);
        keyRows.addView(letters, new LayoutParams(-1, -2));
        buildLetterRows();
        buildPunctuationRow();
        updateTopRow();
    }

    private void updateTopRow() {
        /* 候选栏与第零排共用 topRow，同一时刻只能显示一个。
           优先级：标点层（Shift）> 候选栏 > 第零排。
           标点层必须压过候选栏：中文打拼音时按 Shift 想输入标点，若候选栏继续占着这一行，
           标点层就看不见，Shift 按了等于没按。数字层同理（numeric 时它自己占这一行）。 */
        boolean punctuationLayer = shift && !numeric && !voiceMode;
        boolean hasCandidates = !voiceMode && !numeric && !punctuationLayer
                && candidates.getVisibility() == VISIBLE;
        boolean showControl = punctuationLayer || !hasCandidates;
        controlRow.setVisibility(showControl ? VISIBLE : INVISIBLE);
        candidateSlot.setVisibility(showControl ? INVISIBLE : VISIBLE);
        keyRows.setVisibility(voiceMode || candidates.expanded() ? INVISIBLE : VISIBLE);
        voiceSurface.setVisibility(voiceMode ? VISIBLE : INVISIBLE);
    }

    // ---------------------------------------------------------------- composition

    private void renderComposition(Composition.Snapshot snapshot) {
        Trace.beginSection("lazytype.renderComposition");
        try {
            renderCompositionTraced(snapshot);
        } finally {
            Trace.endSection();
        }
    }

    private void renderCompositionTraced(Composition.Snapshot snapshot) {
        current = snapshot;
        cachedRepairs.clear();
        triedRepairSpellings = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
        if (snapshot.buffer.isEmpty()) {
            candidates.clear();
        } else {
            candidates.fill(snapshot);
            if (candidates.expanded()) showAllCandidates(false);
        }
        updateTopRow();
        // Look for a word-strength repair shortly after typing stops. Waiting avoids competing
        // with the decode of the next keystroke for the engine lock.
        removeCallbacks(inlineRepairTick);
        if (snapshot.offerRepair) postDelayed(inlineRepairTick, REPAIR_PREVIEW_DELAY_MS);
    }

    // A method reference, not a lambda: the lambda form cannot read the blank final field
    // `composition` from a field initializer.
    private final Runnable inlineRepairTick = this::runInlineRepairPreview;

    private void runInlineRepairPreview() {
        Composition.Snapshot snapshot = current;
        if (snapshot == null || !snapshot.offerRepair || composition.isEmpty()) return;
        requestInlineRepair(snapshot);
    }

    private void requestInlineRepair(Composition.Snapshot snapshot) {
        java.util.Set<String> tried = triedRepairSpellings;
        long deadline = Composition.repairDeadline();
        INLINE_REPAIR_WORKER.execute(() -> {
            if (current != snapshot) return;
            List<SimeEngine.Candidate> repaired = Composition.repairCandidates(snapshot,
                    Composition.onlyLiteral(snapshot.buffer, snapshot.candidates), deadline, tried,
                    composition.touchEvidence());
            post(() -> {
                if (current != snapshot || repaired.isEmpty() || !isAttachedToWindow()) return;
                Composition.mergeRepairs(cachedRepairs, repaired);
                candidates.showRepairPreview(snapshot, Composition.previewRepairs(snapshot, repaired), repaired);
            });
        });
    }

    /**
     * Commits the tapped candidate. A candidate that covers only part of the input keeps the rest as
     * pending pinyin (xie|xin → pick 谢 → 心 is still offered), which is how character-by-character
     * picking works for names and uncommon words.
     */
    private void commitCandidate(SimeEngine.Candidate candidate) {
        if (english()) {
            replaceEnglishWord(candidate.text);
            return;
        }
        acceptCandidate(candidate, true);
    }

    private boolean acceptCandidate(SimeEngine.Candidate candidate, boolean explicit) {
        boolean repaired = candidate.repairedSpelling != null;
        boolean full = candidate.consumed == composition.text().length();
        // A repaired pick teaches the canonical spelling, never the typo that produced it.
        String spelling = repaired ? candidate.repairedSpelling : composition.consumedSpelling(candidate.consumed);
        if (composition.isEmpty() || (repaired && (!explicit || !full)) || !commit(candidate.text, this)) return false;
        composition.pushContext(candidate.tokens, SimeEngine.contextSize());
        lastAscii = endsWithAsciiLetter(candidate.text);
        composition.acceptCandidate(candidate.text, candidate.consumed, explicit, repaired, spelling);
        return true;
    }

    // ---------------------------------------------------------------- english mode

    /** English types straight into the editor, so the mode lives in settings and survives restarts. */
    private boolean english() { return ImeSettings.englishMode(ime); }

    private void toggleLanguage() {
        if (!composition.isEmpty() && !commitRawSpelling()) return;
        finishEnglishWord();
        ImeSettings.setEnglishMode(ime, !english());
        for (LetterKey letter : letterKeys) letter.refresh();
        refreshBottomPunctuation();
        if (candidates != null) {
            candidates.setEnglish(english());
            candidates.clear();
        }
        for (QuickEditButton slot : slots) {
            if (slot == null) continue;
            QuickAction action = ImeSettings.kbSlot(ime, slotIndexOf(slot));
            if (action == QuickAction.LANGUAGE) slot.configure(action);
        }
        updateTopRow();
    }

    private int slotIndexOf(QuickEditButton key) {
        for (int i = 0; i < slots.length; i++) if (slots[i] == key) return i;
        return -1;
    }

    /** A letter in English mode is typed immediately and also fed to the completion strip. */
    private void englishLetter(char letter) {
        if (!commit(String.valueOf(letter), this)) return;
        englishWord.append(letter);
        lastAscii = true;
        refreshEnglish();
    }

    private void refreshEnglish() {
        if (candidates == null) return;
        if (englishWord.length() == 0) {
            englishPicks = java.util.Collections.emptyList();
            candidates.clear();
        } else {
            String prefix = englishWord.toString();
            englishPicks = composition.englishCompletions(prefix, 8);
            candidates.fillEnglish(prefix, englishPicks);
        }
        updateTopRow();
    }

    /**
     * The strip the user is looking at, kept so the space key can take over the same word a tap
     * would. A plain space is left to the editor when nothing improves on what was typed.
     */
    /** Picking a completion closes the word with a space and teaches its on-screen spelling. */
    private void replaceEnglishWord(String word) {
        String prefix = englishWord.toString();
        if (prefix.isEmpty()) return;
        // Where the letters already on screen are the completion's own letters, case aside, only the
        // tail is committed: a host that stages its buffer erases imprecisely, and a word that needs
        // no deletion cannot be erased wrongly. Any other editor rewrites the word in its spelling.
        boolean append = sharesHead(prefix, word) && (word.startsWith(prefix) || ime.staging());
        String spelled = append ? spelled(prefix, word) : word;
        boolean accepted = append
                ? commit(word.substring(prefix.length()) + " ", this)
                : ime.replaceBefore(display, prefix, spelled + " ");
        if (!accepted) return;
        /* 不在这里 learnEnglish(spelled)。
           旧实现把「键盘自己替换出来的词」也当成用户学过的词写进 sime_english 与个人词典，
           于是形成自我强化：打 cd 按空格 → 采用 cdc → 学习 cdc → 下次还是 cdc。
           用户从词典里删掉 cdc 也没用，下一次按空格又学回来。
           只有用户自己打出来的字母（finishEnglishWord）才算学习证据。 */
        clearEnglishWord();
        lastAscii = false;
    }

    /** Whether a completion keeps the letters already typed, ignoring case. */
    static boolean sharesHead(String prefix, String word) {
        return word.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    /** What a completion spells when its head is kept: the typed letters plus its tail. */
    static String spelled(String prefix, String word) {
        return sharesHead(prefix, word) ? prefix + word.substring(prefix.length()) : word;
    }

    private void finishEnglishWord() {
        composition.learnEnglish(englishWord.toString());
        clearEnglishWord();
    }

    private void clearEnglishWord() {
        englishWord.setLength(0);
        englishPicks = java.util.Collections.emptyList();
        candidates.clear();
        updateTopRow();
    }

    private boolean commitRawSpelling() {
        String raw = composition.text();
        if (!commit(raw, this)) return false;
        composition.clear();
        lastAscii = endsWithAsciiLetter(raw);
        return true;
    }

    /** Commits the first candidate covering the complete spelling. */
    private boolean commitComposition() {
        if (composition.isEmpty()) return false;
        String raw = composition.text();
        if (current != null) {
            for (SimeEngine.Candidate candidate : current.candidates) {
                if (candidate.consumed == raw.length()) return acceptCandidate(candidate, false);
            }
        }
        return commitRawSpelling();
    }

    /** The arrow asked for a wider net: decode again with more alternatives and switch to the grid. */
    private void showAllCandidates(boolean previewRepair) {
        if (composition.isEmpty()) return;
        Composition.Snapshot snapshot = current;
        if (snapshot != null && snapshot.needsInlineRepair() && !previewRepair) {
            candidates.showMore(snapshot.candidates);
            return;
        }
        candidates.showMore(composition.expandedCandidates(
                previewRepair, triedRepairSpellings, cachedRepairs));
    }

    private static boolean endsWithAsciiLetter(String text) {
        if (text == null || text.isEmpty()) return false;
        int last = text.codePointAt(text.codePointCount(0, text.length()) - 1);
        return (last >= 'a' && last <= 'z') || (last >= 'A' && last <= 'Z');
    }

    /** A raw character from the picker bubble: finish the composed word first, then type it. */
    private void commitChar(String text) {
        if (english() && englishWord.length() > 0 && text.length() == 1
                && (Character.isDigit(text.charAt(0)) || "-".equals(text) || "'".equals(text))) {
            englishLetter(text.charAt(0));
            return;
        }
        /* 与标点键同一套语义：先把拼音按首选候选提交，再输入这个字符。
           原来这里是 commitRawSpelling()，从气泡里选一个符号会得到 "nihao「" 这种拼音原文。 */
        if (!composition.isEmpty()) commitComposition();
        if (englishWord.length() > 0) finishEnglishWord();
        String closing = closesAsPair(text);
        if (closing != null) {
            if (!commit(text, this)) return;
            // Committing the closing mark with cursor position 0 leaves the caret inside the pair.
            if (!commitClosing(closing)) return;
            lastAscii = false;
            return;
        }
        if (!commit(text, this)) return;
        lastAscii = endsWithAsciiLetter(text);
    }

    /** The CJK quotes the letter keys offer come as a pair; anything else returns null. */
    private static String closesAsPair(String text) {
        if ("\u201c".equals(text)) return "\u201d";
        if ("\u2018".equals(text)) return "\u2019";
        return null;
    }

    /** Types the closing quote with the cursor left before it, so the user can keep typing inside. */
    private boolean commitClosing(String closing) {
        if (!ime.activeOn(display)) return false;
        InputConnection connection = ime.getCurrentInputConnection();
        if (connection == null) return false;
        try {
            return connection.commitText(closing, 0);
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- API used by the IME host

    /**
     * Settings changed a slot: repaint the control row.
     *
     * This always rebuilds rather than reconfiguring keys in place: the microphone used to be a
     * single view, so the cheap path had to ask "did the mic move" and skip the rebuild when it
     * had not. With a row that can hold any number of microphones, the set is what matters and
     * ten buttons cost less than tracking it.
     */
    void reload() {
        if (numeric || voiceMode) return;
        buildControlRow();
        paintSpaceBadge();
        updateTopRow();
    }

    /** The settings page changed the personal dictionary; re-read it on the next decode. */
    void reloadDictionary() { composition.reloadDictionary(); }

    /** The strength slot prints the current level; the microphone itself never shows polish dots. */
    void polishState(int level) { reload(); }

    void voicePreview(CharSequence text) {
        if (previewBody == null) return;
        previewBody.setText(text == null ? "" : text);
        previewBody.setVisibility(text == null || text.length() == 0 ? GONE : VISIBLE);
        voiceScroll.post(() -> {
            if (voiceMode) voiceScroll.scrollTo(0, previewBody.getHeight());
        });
    }

    void voiceLive() {
        if (previewBody == null) return;
        previewBody.setText("…");
        previewBody.setVisibility(VISIBLE);
    }

    void voiceVolume(float level) { }

    void voicePhase(VoicePreviewOverlay.Phase next, float value) {
        cancelPreview(next == VoicePreviewOverlay.Phase.CANCEL);
    }

    /**
     * Mirrors the floating panel's cancel phase: the whole transcript surface turns blood red and the
     * title says releasing cancels, so the gesture is visible before the finger lifts.
     */
    private void cancelPreview(boolean armed) {
        if (cancelArmed == armed) return;
        cancelArmed = armed;
        if (cancelDot != null) cancelDot.active(armed);
        if (voiceSurface == null) return;
        voiceSurface.setBackgroundColor(armed ? 0xF2231015 : 0xFF102320);
        if (previewTitle != null) {
            previewTitle.setTextColor(armed ? 0xFFFFB4BC : 0xFF8FF0D0);
            previewTitle.setText(armed ? "松手取消" : "语音输入");
        }
        if (previewBody != null) previewBody.setTextColor(armed ? 0xFFFFB4BC : 0xFFF4FBF8);
    }

    void hideVoicePreview() {
        if (previewBody == null) return;
        previewBody.setText("");
        previewBody.setVisibility(GONE);
    }

    void reset() {
        shift = false;
        numeric = false;
        sheet = false;
        closePicker();
        removeCallbacks(inlineRepairTick);
        composition.clear();
        composition.resetContext();
        clearEnglishWord();
        if (candidates != null) {
            candidates.setEnglish(english());
        }
        current = null;
        lastAscii = false;
        letterKeys.clear();
        rebuildBody();
        for (QuickEditButton slot : slots) if (slot != null) slot.cancelTouch();
        setVoiceMode(false);
        for (Button key : mics) if (key instanceof VoiceMicKey) ((VoiceMicKey) key).forget();
    }

    // ---------------------------------------------------------------- embedded voice surface

    /** The transcript overlays the key rows and leaves the recording button in the same slot. */
    private void buildVoiceSurface(android.widget.FrameLayout keyArea) {
        voiceSurface = new LinearLayout(ime);
        voiceSurface.setOrientation(VERTICAL);
        voiceSurface.setPadding(dp(14), dp(10), dp(14), dp(10));
        voiceSurface.setBackgroundColor(0xFF102320);
        voiceSurface.setClickable(true);
        LinearLayout header = new LinearLayout(ime);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        previewTitle = new TextView(ime);
        Ui.text(previewTitle, Math.max(9f, ImeSettings.kbVoiceFontSize(ime) * 0.72f), 0xFF8FF0D0, 1f);
        Ui.medium(previewTitle);
        previewTitle.setText("语音输入");
        previewTitle.setSingleLine(true);
        header.addView(previewTitle, new LayoutParams(0, -2, 1));
        polishRing = new PolishRing(ime);
        LinearLayout.LayoutParams ringParams = new LinearLayout.LayoutParams(dp(15), dp(15));
        ringParams.setMargins(dp(8), 0, dp(8), 0);
        ringParams.gravity = android.view.Gravity.CENTER_VERTICAL;
        header.addView(polishRing, ringParams);
        cancelDot = new VoiceCancelDot(ime);
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dp(26), dp(26));
        dotParams.setMarginStart(dp(8));
        cancelDot.setClickable(true);
        cancelDot.setContentDescription("取消语音输入");
        // During recognition or polishing the ring is the only visible way out.
        cancelDot.setOnClickListener(view -> {
            ime.cancelVoice();
            hideVoicePreview();
            setVoiceMode(false);
        });
        header.addView(cancelDot, dotParams);
        cancelPolish = new Button(ime);
        cancelPolish.setText("取消润色，直接上屏");
        cancelPolish.setAllCaps(false);
        Ui.text(cancelPolish, 12, 0xFF8FF0D0, 1f);
        cancelPolish.setBackgroundResource(0);
        cancelPolish.setStateListAnimator(null);
        cancelPolish.setPadding(dp(10), 0, dp(10), 0);
        cancelPolish.setOnClickListener(view -> ime.cancelPolishAndCommit());
        cancelPolish.setVisibility(GONE);
        header.addView(cancelPolish, new LayoutParams(-2, dp(40)));
        voiceSurface.addView(header, new LayoutParams(-1, -2));
        previewBody = new TextView(ime);
        Ui.text(previewBody, ImeSettings.kbVoiceFontSize(ime), 0xFFF4FBF8, 1.2f);
        previewBody.setVisibility(GONE);
        voiceScroll = new android.widget.ScrollView(ime);
        voiceScroll.addView(previewBody, new android.widget.ScrollView.LayoutParams(-1, -2));
        voiceSurface.addView(voiceScroll, new LayoutParams(-1, 0, 1));
        voiceSurface.setVisibility(INVISIBLE);
        keyArea.addView(voiceSurface, new android.widget.FrameLayout.LayoutParams(-1, -1));
    }

    /** The row-0 microphone opens or closes the embedded surface; no accessibility overlay is involved. */
    private void setVoiceMode(boolean on) {
        voiceMode = on;
        if (on) candidates.collapse();
        else cancelPreview(false);
        for (Button key : mics) styleMic(key, on);
        if (!on) {
            hideVoicePreview();
            polishing(false);
        }
        updateTopRow();
    }

    /** A finished or failed take closes the surface on its own, even when the cap fired by itself. */
    void busy(boolean value) {
        if (!value && voiceMode) setVoiceMode(false);
    }

    /**
     * Polishing rewrites the committed text seconds after the recording ended; the ring keeps that
     * invisible work visible instead of leaving a silent keyboard behind the text.
     */
    void polishing(boolean value) {
        if (previewTitle == null) return;
        previewTitle.setText(value ? "正在润色…" : "语音输入");
        if (cancelPolish != null) cancelPolish.setVisibility(value ? VISIBLE : GONE);
        if (cancelDot != null) cancelDot.setVisibility(value ? GONE : VISIBLE);
        if (polishRing == null) return;        if (value && voiceMode == false) return;
        if (value) polishRing.start();
        else polishRing.stop();
    }

    // ---------------------------------------------------------------- candidate picker bubble

    private static final int PICKER_H_DP = 44;
    private final Paint pickerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private GradientDrawable pickerBg;
    private String[] pickerCand;
    private int pickerSel, pickerX, pickerY, pickerW;
    private boolean pickerShown;

    /** Shows UPPERCASE-symbol-lowercase above the anchored key; nothing is typed until release. */
    private void openPicker(View anchor, String[] choices) {
        pickerCand = choices;
        pickerSel = KeyChoices.defaultIndex(choices);
        int[] location = new int[2];
        anchor.getLocationOnScreen(location);
        int[] origin = new int[2];
        getLocationOnScreen(origin);
        int gap = gapPx;
        pickerW = Math.min(getWidth() - dp(PAD_DP) * 2,
                Math.max(dp(38) * choices.length, anchor.getWidth() - 2 * gap));
        float center = location[0] - origin[0] + anchor.getWidth() / 2f;
        pickerX = Math.round(Math.max(dp(PAD_DP),
                Math.min(center - pickerW / 2f, getWidth() - pickerW - dp(PAD_DP))));
        int top = location[1] - origin[1];
        pickerY = top + gap - dp(PICKER_H_DP) - dp(6);
        if (pickerY < dp(2)) pickerY = top + anchor.getHeight() - gap + dp(6);
        pickerBg = Ui.round(ime, 0xF50E2621, 10, 0xFF8FF0D0, 1);
        pickerShown = true;
        invalidate();
    }

    private void selectPicker(int index) {
        if (index != pickerSel) {
            pickerSel = index;
            invalidate();
        }
    }

    private String selectedPicker() {
        return pickerCand == null || pickerSel < 0 || pickerSel >= pickerCand.length ? "" : pickerCand[pickerSel];
    }

    private void closePicker() {
        if (pickerCand == null) return;
        pickerCand = null;
        if (pickerShown) {
            pickerShown = false;
            invalidate();
        }
    }

    /** Painted last so the bubble floats over every key for as long as the press is held. */
    @Override protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (!pickerShown || pickerCand == null) return;
        int height = dp(PICKER_H_DP);
        pickerBg.setBounds(pickerX, pickerY, pickerX + pickerW, pickerY + height);
        pickerBg.draw(canvas);
        float zone = pickerW / Math.max(1, pickerCand.length);
        pickerPaint.setTextAlign(Paint.Align.CENTER);
        for (int i = 0; i < pickerCand.length; i++) {
            boolean selected = i == pickerSel;
            pickerPaint.setColor(selected ? 0xFF8FF0D0 : 0xB0F2FBF8);
            pickerPaint.setTextSize(dp(selected ? 19 : 13));
            float cx = pickerX + zone * (i + 0.5f);
            float baseline = pickerY + height / 2f + (selected ? dp(7) : dp(5));
            canvas.drawText(pickerCand[i], cx, baseline, pickerPaint);
        }
    }

    private LinearLayout voiceSurface;
    private android.widget.ScrollView voiceScroll;
    private TextView previewTitle, previewBody;
    private Button cancelPolish;
    private VoiceCancelDot cancelDot;
    private PolishRing polishRing;
    private boolean voiceMode, cancelArmed;

    // ---------------------------------------------------------------- rows

    private void buildControlRow() {
        java.util.Arrays.fill(slots, null);
        for (Button key : mics) if (key instanceof VoiceMicKey) ((VoiceMicKey) key).forget();
        mics.clear();
        if (controlRow != null) topRow.removeView(controlRow);
        LinearLayout row = row();
        if (numeric) {
            // The digit layer moves the number strip up here; the control slots hide for the trip.
            for (String digit : DIG1) row.addView(digitKey(digit), cellParams(2f));
        } else if (shift) {
            // Caps lock is a punctuation layer: the ten configured slots (including the mic) give
            // their row to full-width punctuation until Shift is pressed again.
            for (String mark : KeyChoices.shiftPunctuation()) {
                row.addView(quickKey(QuickAction.symbol(mark)), cellParams(2f));
            }
        } else {
            for (int slot = 0; slot < KB_SLOTS; slot++) {
                QuickAction action = ImeSettings.kbSlot(ime, slot);
                if (action == QuickAction.MICROPHONE) {
                    Button key = micKey();
                    mics.add(key);
                    row.addView(key, cellParams(1f));
                    continue;
                }
                QuickEditButton key = new QuickEditButton(ime, display);
                Ui.panelKey(key);
                styleKey(key, false);
                key.setTextSize(fontSp - 3);
                key.configure(action);
                key.setTextSize(key.getText().length() >= 3 ? fontSp - 6 : fontSp - 3);
                key.setInterceptor(this::interceptAction);
                slots[slot] = key;
                row.addView(key, cellParams(1f));
            }
        }
        controlRow = row;
        topRow.addView(controlRow, 0, new android.widget.FrameLayout.LayoutParams(-1, -1));
        /* 新行默认可见，而 candidateSlot 可能仍是可见的 —— 两者都铺满 topRow，
           不立刻同步显隐就会叠在一起。真机现象：打着拼音按 Shift，候选栏上压了一排标点。
           updateTopRow 是这两层显隐的唯一决定点，重建之后必须走它一次。 */
        updateTopRow();
    }

    private Button digitKey(String digit) {
        Button key = new Button(ime);
        Ui.panelKey(key);
        styleKey(key, false);
        key.setTextSize(fontSp - 2);
        key.setText(digit);
        key.setOnClickListener(view -> {
            KeyFeedback.press(view);
            commitChar(digit);
        });
        return key;
    }

    private Button micKey() {
        VoiceMicKey key = new VoiceMicKey();
        key.setContentDescription("语音输入：点按开始，再点写入；长按说话，松手提交；上滑取消；横滑借用文字键盘");
        styleMic(key, false);
        return key;
    }

    /**
     * The single microphone of keyboard mode: tap starts a take, a second tap writes it, holding
     * records while pressed and writes on release, an upward swipe cancels and a sideways swipe
     * borrows the configured text keyboard. No polish dots: the strength slot owns that state.
     */
    private final class VoiceMicKey extends Button {
        private static final long PUSH_MS = 250;
        private final Runnable holdStart = this::beginHold;
        private final int slop = ViewConfiguration.get(ime).getScaledTouchSlop();
        private final int swipe = ImeSettings.dp(ime, 56);
        private final int cancelDistance = ImeSettings.dp(ime, 64);
        private final android.graphics.drawable.Drawable micIcon;
        private float startX, startY;
        private float pressX, pressY;
        private boolean tracked, consumed, holdRecording;

        VoiceMicKey() {
            super(ime);
            Ui.panelKey(this);
            micIcon = ime.getDrawable(R.drawable.ic_mic);
            if (micIcon != null) micIcon.setTint(0xFFE9FFF7);
        }

        /** Painted here instead of as a compound drawable, so the icon sits in the exact button centre. */
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (micIcon == null) return;
            int size = Math.min(dp(22), Math.min(getWidth(), getHeight()) - 2 * gapPx - dp(10));
            if (size <= 0) return;
            int left = (getWidth() - size) / 2, top = (getHeight() - size) / 2;
            micIcon.setBounds(left, top, left + size, top + size);
            micIcon.draw(canvas);
        }

        void forget() {
            removeCallbacks(holdStart);
            tracked = consumed = holdRecording = false;
            setPressed(false);
        }

        private void beginHold() {
            if (!tracked || consumed) return;
            if (ime.startVoiceFromOverlay(display, true)) {
                holdRecording = true;
                setVoiceMode(true);
            }
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    removeCallbacks(holdStart);
                    tracked = true;
                    consumed = false;
                    holdRecording = false;
                    startX = event.getRawX();
                    startY = event.getRawY();
                    setPressed(true);
                    postDelayed(holdStart, PUSH_MS);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!tracked || consumed) return true;
                    float dx = Math.abs(event.getRawX() - startX);
                    float up = startY - event.getRawY();
                    if (dx >= swipe && dx > Math.abs(up) * 1.5f) {
                        consumed = true;
                        removeCallbacks(holdStart);
                        release();
                        if (ime.voiceActive()) ime.cancelVoice();
                        setVoiceMode(false);
                        ime.borrowFromOverlay(display);
                        return true;
                    }
                    if (up >= cancelDistance && up > dx * 1.5f) {
                        cancelPreview(true);
                        return true;
                    }
                    cancelPreview(false);
                    return true;
                case MotionEvent.ACTION_UP:
                    boolean tap = tracked && !consumed;
                    boolean held = holdRecording;
                    boolean cancelled = cancelArmed;
                    holdRecording = false;
                    tracked = false;
                    removeCallbacks(holdStart);
                    setPressed(false);
                    cancelPreview(false);
                    if (cancelled) {
                        if (ime.voiceActive()) ime.cancelVoice();
                        hideVoicePreview();
                        setVoiceMode(false);
                    } else if (held) finishTake();
                    else if (tap) tap();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                case MotionEvent.ACTION_POINTER_DOWN:
                    removeCallbacks(holdStart);
                    cancelPreview(false);
                    if (holdRecording && ime.voiceActive()) ime.cancelVoice();
                    forget();
                    setVoiceMode(false);
                    return true;
                default:
                    return true;
            }
        }

        private void release() {
            holdRecording = false;
            tracked = false;
            removeCallbacks(holdStart);
            setPressed(false);
        }

        /** The toolbar keeps showing the transcript until recognition or polishing completes. */
        private void finishTake() {
            if (ime.stopVoice()) previewTitle.setText("正在识别…");
            else setVoiceMode(false);
        }

        private void tap() {
            if (ime.voiceActive()) finishTake();
            else if (ime.startVoiceFromOverlay(display, true)) setVoiceMode(true);
        }
    }

    private void styleMic(Button key, boolean open) {
        GradientDrawable body = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0x472FD6A8, 0x1A2FD6A8});
        body.setCornerRadius(dp(12));
        body.setStroke(dp(1), open ? 0xFF8FF0D0 : 0x4D8FF0D0);
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(dp(12));
        mask.setColor(Color.WHITE);
        setKeyBackground(key, new RippleDrawable(ColorStateList.valueOf(0x40B9FBE4), body, mask));
    }

    /**
     * Rows 1-3 for the active layer, laid out on a 20-unit half-key grid so consecutive rows
     * stagger by half a key and the third row's letters sit exactly under the second row's
     * middle seven. Shift and backspace take 1.5 units each.
     */
    private void buildLetterRows() {
        letters.removeAllViews();
        letterKeys.clear();
        if (sheet) {
            buildSheetRows();
            return;
        }
        if (!numeric && split) {
            buildSplitRows();
            return;
        }
        if (numeric) {
            // Position correspondence: each symbol sits where its letter used to be.
            letters.addView(tenKeyRow(KeyChoices.labels(ROW1)));
            letters.addView(nineKeyRow(KeyChoices.labels(ROW2)));
            letters.addView(symbolBottomRow(KeyChoices.labels(ROW3)));
        } else {
            letters.addView(tenKeyRow(ROW1));
            letters.addView(nineKeyRow(ROW2));
            letters.addView(shiftRow(ROW3));
        }
    }

    /** The extended sheet: currency, math and shape glyphs on the same half-key grid. */
    private void buildSheetRows() {
        LinearLayout first = row();
        for (String sym : SHEET1) first.addView(sheetKey(sym), cellParams(2f));
        letters.addView(first, new LayoutParams(-1, -2));
        LinearLayout second = row();
        second.addView(spacer(), cellParams(1f, false));
        for (String sym : SHEET2) second.addView(sheetKey(sym), cellParams(2f));
        second.addView(spacer(), cellParams(1f, false));
        letters.addView(second, new LayoutParams(-1, -2));
        LinearLayout third = row();
        Button close = new Button(ime);
        Ui.panelKey(close);
        styleKey(close, false);
        close.setTextSize(fontSp - 4);
        close.setText("✕");
        close.setContentDescription("收起扩展符号");
        close.setOnClickListener(view -> {
            sheet = false;
            rebuildBody();
        });
        third.addView(close, cellParams(3f));
        for (String sym : SHEET3) third.addView(sheetKey(sym), cellParams(2f));
        backspace = backspaceKey();
        third.addView(backspace, cellParams(3f));
        letters.addView(third, new LayoutParams(-1, -2));
    }

    private Button sheetKey(String sym) {
        Button key = new Button(ime);
        Ui.panelKey(key);
        styleKey(key, false);
        key.setTextSize(fontSp - 3);
        key.setText(sym);
        key.setOnClickListener(view -> {
            KeyFeedback.press(view);
            commitChar(sym);
            sheet = false;
            rebuildBody();
        });
        return key;
    }

    /** Digit-layer bottom row: the Shift spot reappears and opens the extended symbol sheet. */
    private LinearLayout symbolBottomRow(String[] keys) {
        LinearLayout row = row();
        Button openSheet = new Button(ime);
        Ui.panelKey(openSheet);
        styleKey(openSheet, false);
        openSheet.setTextSize(fontSp - 2);
        openSheet.setText("⇧");
        openSheet.setContentDescription("打开扩展符号表");
        openSheet.setOnClickListener(view -> {
            sheet = true;
            rebuildBody();
        });
        row.addView(openSheet, cellParams(3f));
        for (String key : keys) row.addView(letterKey(key), cellParams(2f));
        backspace = backspaceKey();
        row.addView(backspace, cellParams(3f));
        return row;
    }

    /** Ten keys of 2 units: they span the whole width on even half-grid positions. */
    private LinearLayout tenKeyRow(String[] keys) {
        LinearLayout row = row();
        for (String key : keys) row.addView(letterKey(key), cellParams(2f));
        return row;
    }

    /** Nine keys of 2 units centered between 1-unit spacers: half a key off the row above. */
    private LinearLayout nineKeyRow(String[] keys) {
        LinearLayout row = row();
        row.addView(spacer(), cellParams(1f, false));
        for (String key : keys) row.addView(letterKey(key), cellParams(2f));
        row.addView(spacer(), cellParams(1f, false));
        return row;
    }

    /** Shift, seven keys, backspace: shift and backspace take 3 units so the row spans Q to P. */
    private LinearLayout shiftRow(String[] keys) {
        LinearLayout row = row();
        shiftKey = shiftKey();
        row.addView(shiftKey, cellParams(3f));
        for (String key : keys) row.addView(letterKey(key), cellParams(2f));
        backspace = backspaceKey();
        row.addView(backspace, cellParams(3f));
        return row;
    }

    private LetterKey letterKey(String key) {
        LetterKey view = new LetterKey(key);
        letterKeys.add(view);
        return view;
    }

    private Button shiftKey() {
        Button key = new Button(ime);
        Ui.panelKey(key);
        styleKey(key, false);
        key.setTextSize(fontSp - 2);
        key.setText("⇧");
        key.setContentDescription("Shift 大小写");
        key.setOnClickListener(view -> {
            shift = !shift;
            renderShift(key);
            for (LetterKey letter : letterKeys) letter.refreshCase(shift);
            buildControlRow();
        });
        renderShift(key);
        return key;
    }

    private void renderShift(Button key) {
        styleKey(key, shift);
        key.setTextColor(shift ? 0xFF8FF0D0 : 0xFFF2FBF8);
    }

    private Button backspaceKey() {
        BackspaceKey key = new BackspaceKey(ime, display, this::deleteOneChar, fontSp - 2);
        styleKey(key, false);
        return key;
    }

    /** A visible key frame: faint fill plus a hairline border; the ripple only paints feedback. */
    private void styleKey(Button key, boolean active) {
        GradientDrawable body = new GradientDrawable();
        body.setColor(active ? 0x472FD6A8 : keyColor);
        body.setCornerRadius(dp(10));
        if (keyBorder) body.setStroke(dp(1), active ? 0xFF8FF0D0 : 0x2EFFFFFF);
        GradientDrawable mask = new GradientDrawable();
        mask.setCornerRadius(dp(10));
        mask.setColor(Color.WHITE);
        setKeyBackground(key, new RippleDrawable(
                ColorStateList.valueOf(active ? 0x558FF0D0 : 0x40FFFFFF), body, mask));
        key.setGravity(android.view.Gravity.CENTER);
    }

    private void setKeyBackground(Button key, RippleDrawable keycap) {
        int gap = gapPx;
        key.setBackground(new InsetDrawable(keycap, gap));
        key.setPadding(gap, gap, gap, gap);
    }

    /**
     * The bottom row mirrors the letter geometry: 123 spans the shift zone, the comma sits under
     * Z, the space covers exactly the XCVBN stretch, the period sits under M and the enter
     * spans the backspace zone. 3 + 2 + 10 + 2 + 3 = 20 units.
     */
    private void buildPunctuationRow() {
        LinearLayout row = row();
        layerKey = new Button(ime);
        Ui.panelKey(layerKey);
        styleKey(layerKey, false);
        layerKey.setTextSize(16);
        layerKey.setText(numeric ? "ABC" : "123");
        layerKey.setOnClickListener(view -> {
            if (!composition.isEmpty() && !commitRawSpelling()) return;
            numeric = !numeric;
            shift = false;
            sheet = false;
            closePicker();
            rebuildBody();
        });
        row.addView(layerKey, cellParams(3f));
        punctuationComma = quickKey(QuickAction.symbol(KeyChoices.comma(bottomLatin())));
        row.addView(punctuationComma, cellParams(2f));
        row.addView(spaceKey(), cellParams(10f));
        punctuationPeriod = quickKey(QuickAction.symbol(KeyChoices.period(bottomLatin())));
        row.addView(punctuationPeriod, cellParams(2f));
        enterKey = quickKey(QuickAction.ENTER);
        updateEnterFace();
        row.addView(enterKey, cellParams(3f));
        keyRows.addView(row, new LayoutParams(-1, -2));
    }

    private QuickEditButton enterKey;
    /** 空格键（带长按说话角标），rebuildBody 会把它重建，所以留着引用。 */
    private QuickEditButton space;

    /** The two bottom marks, so a language switch can repaint them without rebuilding the row. */
    private QuickEditButton punctuationComma, punctuationPeriod;

    /** Half-width punctuation belongs to English and to the digit layer; Chinese keeps its own pair. */
    private boolean bottomLatin() { return numeric || english(); }

    private void refreshBottomPunctuation() {
        if (punctuationComma != null) {
            punctuationComma.configure(QuickAction.symbol(KeyChoices.comma(bottomLatin())));
        }
        if (punctuationPeriod != null) {
            punctuationPeriod.configure(QuickAction.symbol(KeyChoices.period(bottomLatin())));
        }
    }

    /** A search field shows 搜索 and a chat box 发送; multi-line editors keep a plain ↵. */
    void updateEnterFace() {
        if (enterKey == null) return;
        String label = ime.enterLabel();
        enterKey.face(label, label.equals("↵") ? "回车" : label);
    }

    private QuickEditButton quickKey(QuickAction action) {
        QuickEditButton key = new QuickEditButton(ime, display);
        Ui.panelKey(key);
        styleKey(key, false);
        key.setTextSize(fontSp - 2);
        key.configure(action);
        key.setInterceptor(this::interceptAction);
        return key;
    }

    /**
     * 空格键：轻点仍然是空格（选词逻辑不变），长按取决于「长按空格说话」开关。
     * 开关关时完全交给 {@link QuickEditButton} 原来的连发，与历史手感一致；
     * 开时长按不再发空格，改为开始录音，松手写入识别结果。
     */
    private QuickEditButton spaceKey() {
        QuickEditButton key = quickKey(QuickAction.SPACE);
        key.setHoldAction(() -> ImeSettings.spaceHoldVoice(ime),
                this::spaceHold, this::spaceRelease, this::spaceCancel, this::spaceArm);
        space = key;
        paintSpaceBadge();
        return key;
    }

    /** 开关开着时，空格键右上角挂一个麦克风角标，让「长按能说话」在键面上看得见。 */
    private void paintSpaceBadge() {
        if (space == null) return;
        space.setBadge(ImeSettings.spaceHoldVoice(ime) ? ime.getDrawable(R.drawable.ic_mic) : null);
    }

    private void spaceHold() {
        if (ime.voiceActive()) return;
        if (!ime.startVoiceFromOverlay(display, true)) return;
        setVoiceMode(true);
        previewTitle.setText("正在识别 · 松手输入");
        /* 手指还按在空格上，看不到预览面板；用一次长振动告诉用户「已经在听了」。 */
        KeyFeedback.notice(ime, 45, 255);
    }

    private void spaceRelease() {
        if (!voiceMode) return;
        if (ime.stopVoice()) previewTitle.setText("正在识别…");
        else setVoiceMode(false);
        KeyFeedback.notice(ime, 18, 180);
    }

    /** 上滑过取消点松手：整段作废，不写入任何文字。 */
    private void spaceCancel() {
        ime.cancelVoice();
        setVoiceMode(false);
        KeyFeedback.notice(ime, 30, 255);
    }

    /** 上滑进入 / 滑回取消态：红色预览跟着变，并在进入时给一次短振。 */
    private void spaceArm(boolean armed) {
        cancelPreview(armed);
        if (armed) KeyFeedback.notice(ime, 15, 200);
    }

    /** Handles composition keys before the editor receives the normal key action. */
    private boolean interceptAction(QuickAction action) {
        if (action == QuickAction.SELECT) {
            // Finish the pending word first, then let the key grow the selection around the caret.
            if (!composition.isEmpty()) commitRawSpelling();
            return false;
        }
        if (action == QuickAction.LANGUAGE) {
            toggleLanguage();
            return true;
        }
        if (english()) {
            if (action == QuickAction.DELETE) return deleteOneChar();
            /* 空格只输入一个空格，不采用候选。
               旧实现是「空格采用候选条第一个补全」，于是打 cd 按空格变成 cdot、打 c 变成 cab：
               用户已经打出来的字母被静默替换，无法输入一个单独的英文词。
               补全仍然可用：点候选条上那个词，走 CandidateBar 的点击路径。 */
            if (action == QuickAction.SPACE) {
                finishEnglishWord();
                return false;
            }
            if (action.text != null || action == QuickAction.ENTER) finishEnglishWord();
            return false;
        }
        if (composition.isEmpty()) return false;
        if (action == QuickAction.DELETE) {
            composition.backspace();
            return true;
        }
        if (action == QuickAction.SPACE) {
            // English words need a separator; a Chinese candidate does not.
            if (commitComposition() && lastAscii) commit(" ", this);
            return true;
        }
        if (action == QuickAction.ENTER) {
            commitRawSpelling();
            return true;
        }
        /* 标点键：与空格同一套语义 —— 先把拼音按首选候选提交，再输出标点。
           旧实现对任何带文字的键都调 commitRawSpelling()，于是打 nihao 按逗号会输出
           "nihao，"（拼音原文），用户必须记得先按空格再按逗号。中文输入法里逗号句号
           是最常按的两个键，这个顺序不该让用户记。 */
        if (action.text != null) {
            commitComposition();
            return false;
        }
        return false;
    }

    /** One character back: the composed word first, then a pending English prefix, then the editor. */
    private boolean deleteOneChar() {
        if (!composition.isEmpty()) {
            composition.backspace();
            return true;
        }
        if (englishWord.length() > 0) {
            englishWord.setLength(englishWord.length() - 1);
            boolean ok = ime.quickEdit(display, QuickAction.DELETE, -1);
            refreshEnglish();
            return ok;
        }
        return ime.quickEdit(display, QuickAction.DELETE, -1);
    }

    // ---------------------------------------------------------------- key views

    /** One letter (or digit): tap types it; a hold or an upward swipe floats the picker, release commits the choice. */
    private final class LetterKey extends Button {
        private final String lower, upper, digit;
        private final int slop = ViewConfiguration.get(ime).getScaledTouchSlop();
        private final Paint symbolPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint digitPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Runnable maybePick = this::openCandidatePicker;
        private float startX, startY;
        private float pressX, pressY;
        private boolean tracked, moved, picked;
        /** Corner glyphs and picker entries for the language in effect; refreshed on toggle. */
        private String[] symbols = new String[0];

        LetterKey(String key) {
            super(ime);
            this.lower = key.toLowerCase(java.util.Locale.ROOT);
            this.upper = key.toUpperCase(java.util.Locale.ROOT);
            this.digit = KeyChoices.digitFor(key);
            Ui.panelKey(this);
            styleKey(this, false);
            setTextSize(fontSp);
            setText(lower);
            symbolPaint.setTextSize(ImeSettings.dp(ime, 10));
            symbolPaint.setColor(0xCCA9C6BC);
            symbolPaint.setTextAlign(Paint.Align.RIGHT);
            digitPaint.setTextSize(ImeSettings.dp(ime, 11));
            digitPaint.setColor(0xFFB9EFE0);
            digitPaint.setTextAlign(Paint.Align.LEFT);
            refresh();
        }

        void refreshCase(boolean shifted) {
            setText(shifted ? upper : lower);
            refresh();
        }

        /** Re-reads what this key offers for the current language, then repaints. */
        void refresh() {
            String[] next = symbolsNow();
            if (java.util.Arrays.equals(next, symbols)) return;
            symbols = next;
            invalidate();
        }

        /** A user override replaces the built-in Chinese set; English always keeps its ASCII mark. */
        private String[] symbolsNow() {
            if (!english()) {
                String custom = ImeSettings.keySymbols(ime, upper);
                if (custom != null) return KeyChoices.split(custom);
            }
            return KeyChoices.symbolsFor(upper, english());
        }

        /**
         * The corner prints the picker's first two candidates, right-aligned and shrunk so it still
         * clears the digit on a top-row key; the rest stay reachable only by sliding.
         */
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float baseline = getPaddingTop() + dp(16);
            float used = getPaddingLeft() + getPaddingRight() + dp(6);
            if (digit != null) {
                canvas.drawText(digit, getPaddingLeft() + dp(7), baseline, digitPaint);
                used += digitPaint.measureText(digit) + dp(4);
            }
            if (symbols.length == 0) return;
            String corner = symbols.length == 1 ? symbols[0] : symbols[0] + "\u2009" + symbols[1];
            float full = ImeSettings.dp(ime, 10);
            symbolPaint.setTextSize(full);
            float room = getWidth() - used;
            float width = symbolPaint.measureText(corner);
            if (room > dp(6) && width > room) symbolPaint.setTextSize(Math.max(dp(6), full * room / width));
            canvas.drawText(corner, getWidth() - getPaddingRight() - dp(4), baseline, symbolPaint);
        }

        private void openCandidatePicker() {
            if (!tracked || picked) return;
            if (symbols.length == 0 && digit == null) return;
            picked = true;
            openPicker(this, KeyChoices.choices(upper, digit, symbols, lower));
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    tracked = true;
                    moved = picked = false;
                    startX = event.getRawX();
                    startY = event.getRawY();
                    // Where the finger landed inside this key, in key units: the repair generator
                    // uses it to promote the neighbour the finger was actually closer to.
                    pressX = getWidth() > 0 ? (event.getX() - getWidth() / 2f) / getWidth() : 0f;
                    pressY = getHeight() > 0 ? (event.getY() - getHeight() / 2f) / getHeight() : 0f;
                    setPressed(true);
                    postDelayed(maybePick, HOLD_MS);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    if (!tracked) return true;
                    float dx = event.getRawX() - startX;
                    float up = startY - event.getRawY();
                    if (Math.abs(dx) > slop || Math.abs(up) > slop) moved = true;
                    if (!picked && (digit != null || symbols.length > 0)
                            && up > slop * 1.5 && Math.abs(dx) <= slop * 2.5)
                        openCandidatePicker();
                    if (picked) {
                        int count = pickerCand == null ? 1 : pickerCand.length;
                        float zone = Math.max(dp(10), pickerW / (float) Math.max(1, count));
                        selectPicker(KeyChoices.pickerIndex(dx, zone, count));
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    removeCallbacks(maybePick);
                    setPressed(false);
                    if (picked) {
                        commitChar(selectedPicker());
                        closePicker();
                    } else if (tracked && !moved) tap();
                    tracked = false;
                    return true;
                case MotionEvent.ACTION_CANCEL:
                case MotionEvent.ACTION_POINTER_DOWN:
                    removeCallbacks(maybePick);
                    if (picked) closePicker();
                    tracked = picked = false;
                    setPressed(false);
                    return true;
                default:
                    return true;
            }
        }

        /** Caps lock stays lit until Shift is pressed again; a tap never clears it by itself. */
        private void tap() {
            KeyFeedback.press(this);
            if (numeric) {
                commitChar(lower);
            } else if (english()) {
                englishLetter((shift ? upper : lower).charAt(0));
            } else if (shift) {
                // Caps lock types literal capitals instead of composing pinyin.
                commit(upper, this);
                lastAscii = true;
            } else {
                composition.append(lower.charAt(0), pressX, pressY);
            }
        }
    }

    /** Short press deletes one character; holding deletes continuously while the editor stays put. */
    private static final class BackspaceKey extends Button {
        private final LazyIme ime;
        private final Display display;
        private final java.util.function.BooleanSupplier step;
        private final QuickRepeat repeat = new QuickRepeat();
        private final Runnable tick = this::tick;
        private long editor = -1;

        BackspaceKey(LazyIme ime, Display display, java.util.function.BooleanSupplier step, int fontSize) {
            super(ime);
            this.ime = ime;
            this.display = display;
            this.step = step;
            Ui.panelKey(this);
            setTextSize(fontSize);
            setText("⌫");
            setContentDescription("退格，长按连续删除");
        }

        /** The keyboard decides what one backspace step means: pinyin, English prefix or editor text. */
        private boolean deleteOnce() {
            KeyFeedback.press(this);
            return step.getAsBoolean();
        }

        private void tick() {
            if (!sameEditor() || !isShown() || !repeat.tick()) { cancel(); return; }
            if (deleteOnce()) postDelayed(tick, QuickRepeat.INTERVAL_MS);
            else cancel();
        }

        private boolean sameEditor() {
            return editor >= 0 && ime.activeOn(display) && ime.editorGeneration(display) == editor;
        }

        private void cancel() {
            repeat.cancel();
            editor = -1;
            setPressed(false);
            removeCallbacks(tick);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    cancel();
                    if (!ime.activeOn(display)) return true;
                    editor = ime.editorGeneration(display);
                    if (editor < 0) return true;
                    repeat.start();
                    setPressed(true);
                    postDelayed(tick, QuickRepeat.INITIAL_MS);
                    return true;
                case MotionEvent.ACTION_UP:
                    long held = editor;
                    boolean tap = sameEditor() && repeat.release();
                    cancel();
                    if (tap) deleteOnce();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                case MotionEvent.ACTION_POINTER_DOWN:
                    cancel();
                    return true;
                default:
                    return true;
            }
        }
    }

    // ---------------------------------------------------------------- layout helpers

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(ime);
        column.setOrientation(VERTICAL);
        return column;
    }

    /** Wide keyboard: two thumb halves separated by the configured gap, G and V repeated on both. */
    private void buildSplitRows() {
        LinearLayout band = new LinearLayout(ime);
        band.setOrientation(HORIZONTAL);
        LinearLayout left = column();
        LinearLayout right = column();
        fillSplit(left, true);
        fillSplit(right, false);
        band.addView(left, new LayoutParams(0, -2, 1f));
        band.addView(spacer(), new LayoutParams(splitGapPx, 3 * keyHeightPx + 6 * gapPx));
        band.addView(right, new LayoutParams(0, -2, 1f));
        letters.addView(band, new LayoutParams(-1, -2));
    }

    private void fillSplit(LinearLayout column, boolean leftSide) {
        for (int index = 1; index <= 3; index++) {
            LinearLayout row = row();
            if (index == 3 && leftSide) {
                shiftKey = shiftKey();
                row.addView(shiftKey, cellParams(3f));
            }
            for (String key : KeyboardLayout.row(index, true, !leftSide)) {
                row.addView(letterKey(key), cellParams(2f));
            }
            if (index == 3 && !leftSide) {
                backspace = backspaceKey();
                row.addView(backspace, cellParams(3f));
            }
            column.addView(row, new LayoutParams(-1, -2));
        }
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(ime);
        row.setOrientation(HORIZONTAL);
        return row;
    }

    private LayoutParams cellParams(float weight) {
        return cellParams(weight, true);
    }

    /** Keep the old weighted widths by reserving the visual insets before distributing space. */
    private LayoutParams cellParams(float weight, boolean key) {
        int insets = key ? 2 * gapPx : 0;
        return new LayoutParams(insets, keyHeightPx + insets, weight);
    }

    private View spacer() {
        return new View(ime);
    }

    private int dp(int value) { return ImeSettings.dp(ime, value); }

    private boolean commit(String text, View source) {
        if (!ime.activeOn(display)) return false;
        InputConnection connection = ime.getCurrentInputConnection();
        if (connection == null) return false;
        try {
            return connection.commitText(text, 1);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** A tiny self-driving ring: a bright 110° arc circling a dim track, ~1 turn per second. */
    private final class PolishRing extends View {
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint head = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF oval = new RectF();
        private final Runnable spin = new Runnable() {
            @Override public void run() {
                sweep = (sweep + 12f) % 360f;
                invalidate();
                postDelayed(this, 33);
            }
        };
        private float sweep;

        PolishRing(android.content.Context context) {
            super(context);
            float stroke = ImeSettings.dp(ime, 2);
            track.setStyle(Paint.Style.STROKE);
            track.setStrokeWidth(stroke);
            track.setColor(0x33FFFFFF);
            head.setStyle(Paint.Style.STROKE);
            head.setStrokeCap(Paint.Cap.ROUND);
            head.setStrokeWidth(stroke);
            head.setColor(0xFF8FF0D0);
            setVisibility(GONE);
        }

        void start() {
            setVisibility(VISIBLE);
            removeCallbacks(spin);
            post(spin);
        }

        void stop() {
            removeCallbacks(spin);
            setVisibility(GONE);
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            float pad = head.getStrokeWidth();
            oval.set(pad, pad, w - pad, h - pad);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.drawArc(oval, 0, 360, false, track);
            canvas.drawArc(oval, sweep, 110, false, head);
        }
    }
}