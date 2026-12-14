package io.github.atfa.lazytype;

import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.provider.Settings;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;

final class ImeSettings {
    static InputMethodManager manager(Context context) {
        return context.getSystemService(InputMethodManager.class);
    }

    static String ownId(Context context) {
        return new ComponentName(context, LazyIme.class).flattenToShortString();
    }

    static boolean enabled(Context context, String id) {
        for (InputMethodInfo ime : manager(context).getEnabledInputMethodList()) {
            if (ime.getId().equals(id)) return true;
        }
        return false;
    }

    static String selected(Context context) {
        if (Build.VERSION.SDK_INT >= 34) {
            InputMethodInfo info = manager(context).getCurrentInputMethodInfo();
            return info == null ? null : info.getId();
        }
        return Settings.Secure.getString(context.getContentResolver(),
                Settings.Secure.DEFAULT_INPUT_METHOD);
    }

    static String target(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getString("text_ime", "");
    }

    static void setTarget(Context context, String id) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putString("text_ime", id).apply();
    }

    static boolean floating(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("floating", false);
    }

    static void setFloating(Context context, boolean enabled) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean("floating", enabled).apply();
    }

    /**
     * Off: a mic tap types one space and speaking needs a hold. On: a tap starts a capture that outlives the finger
     * and the next tap writes it, so long dictation never needs a finger on the screen.
     * Read on every touch, so flipping it never needs the overlay rebuilt.
     */
    static boolean tapToTalk(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("tap_to_talk", false);
    }

    static void setTapToTalk(Context context, boolean enabled) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean("tap_to_talk", enabled).apply();
    }

    /**
     * 底部键盘的空格键：开时长按说话（松手写入识别结果），关时长按连续空格。
     * 默认关：空格键是打字时最常用的键，长按变录音属于改动既有手感的行为。
     */
    static boolean spaceHoldVoice(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("space_hold_voice", false);
    }

    static void setSpaceHoldVoice(Context context, boolean enabled) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean("space_hold_voice", enabled).apply();
    }

    /**
     * 0 off, 1 light (wording frozen), 2 medium (sentence rewording), 3 strong (whole-text restructure).
     * The off state is the zero level, so the switch and the strength have one authority.
     */
    static int polishLevel(Context context) {
        android.content.SharedPreferences prefs =
                context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        // Older builds stored a separate on/off boolean beside 1-3; fold it into the level once.
        if (prefs.contains("polish")) {
            int level = prefs.getBoolean("polish", false)
                    ? Math.max(1, Math.min(3, prefs.getInt("polish_level", 1))) : 0;
            prefs.edit().putInt("polish_level", level).remove("polish").apply();
            return level;
        }
        return Math.max(0, Math.min(3, prefs.getInt("polish_level", 0)));
    }

    static void setPolishLevel(Context context, int level) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putInt("polish_level", Math.max(0, Math.min(3, level)))
                .remove("polish").apply();
    }

    /**
     * A user's replacement for one level's system prompt, or "" when the shipped wording stands.
     * Stored per level so a rewritten 整理 prompt never leaks into 纠错; blank is the reset state.
     */
    static String polishRules(Context context, int level) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getString("polish_rules_" + level, "");
    }

    static void setPolishRules(Context context, int level, String rules) {
        String trimmed = rules == null ? "" : rules.trim();
        android.content.SharedPreferences.Editor editor =
                context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit();
        if (trimmed.isEmpty()) editor.remove("polish_rules_" + level);
        else editor.putString("polish_rules_" + level, trimmed);
        editor.apply();
    }

    static QuickAction quickAction(Context context, int slot) {
        String stored = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getString("panel_slot_" + slot, null);
        return QuickAction.forSlot(slot, stored);
    }

    static void setQuickAction(Context context, int slot, QuickAction action) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putString("panel_slot_" + slot, action.encode()).apply();
    }

    /** English mode types letters straight into the editor; Chinese mode composes pinyin first. */
    static boolean englishMode(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getBoolean("kb_english", false);
    }

    /**
     * The Chinese symbols one letter key offers, or null to use the built-in pair. The stored value
     * is the whole ordered set as plain text (e.g. "、*"), so a key can carry up to three marks.
     */
    static String keySymbols(Context context, String key) {
        if (key == null || key.length() != 1) return null;
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getString("kb_symbol_" + key.toUpperCase(java.util.Locale.ROOT), null);
    }

    /**
     * 写一个字母的符号集合。
     *
     * 三种状态必须能区分：
     *   symbols == null  → 删掉键值，恢复内置默认（「恢复这个字母的默认」走这条）
     *   symbols 为空串   → 显式存空集合，长按不出候选（用户把符号删光了走这条）
     *   其它             → 存这个串
     * 旧实现把空串也当成「恢复默认」，导致删掉最后一个符号后默认值又回来。
     */
    static void setKeySymbols(Context context, String key, String symbols) {
        if (key == null || key.length() != 1) return;
        String name = "kb_symbol_" + key.toUpperCase(java.util.Locale.ROOT);
        android.content.SharedPreferences.Editor edit =
                context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit();
        if (symbols == null) edit.remove(name);
        else edit.putString(name, symbols);
        edit.apply();
    }

    static void setEnglishMode(Context context, boolean enabled) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putBoolean("kb_english", enabled).apply();
    }

    /** Physical positions from left to right, including the formerly fixed middle microphone. */
    /** 该槽位是否被用户改过（与默认不同）。设置页用它标「已改」。 */
    static boolean kbSlotCustom(Context context, int slot) {
        if (slot < 0 || slot >= LetterKeyboard.KB_SLOTS) return false;
        android.content.SharedPreferences prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        if (!prefs.contains("kb_cell_" + slot)) return false;
        QuickAction stored = QuickAction.decode(prefs.getString("kb_cell_" + slot, null));
        return stored != null && stored != LetterKeyboard.KB_DEFAULTS[slot];
    }

    static QuickAction kbSlot(Context context, int slot) {
        if (slot < 0 || slot >= LetterKeyboard.KB_SLOTS) return QuickAction.HIDDEN;
        android.content.SharedPreferences prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        QuickAction stored = QuickAction.decode(prefs.getString("kb_cell_" + slot, null));
        if (stored != null) return stored;
        if (slot != LetterKeyboard.DEFAULT_MIC_SLOT) {
            int legacySlot = slot < LetterKeyboard.DEFAULT_MIC_SLOT ? slot : slot - 1;
            stored = QuickAction.decode(prefs.getString("kb_slot_" + legacySlot, null));
        }
        return stored != null ? stored : LetterKeyboard.KB_DEFAULTS[slot];
    }

    static void setKbSlot(Context context, int slot, QuickAction action) {
        if (slot < 0 || slot >= LetterKeyboard.KB_SLOTS) return;
        android.content.SharedPreferences.Editor edit = context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit();
        if (action == QuickAction.MICROPHONE) {
            int previous = kbMicSlot(context);
            if (previous >= 0 && previous != slot) {
                edit.putString("kb_cell_" + previous, kbSlot(context, slot).encode());
            }
        }
        edit.putString("kb_cell_" + slot, action.encode()).apply();
    }

    static int kbMicSlot(Context context) {
        for (int i = 0; i < LetterKeyboard.KB_SLOTS; i++) {
            if (kbSlot(context, i) == QuickAction.MICROPHONE) return i;
        }
        return -1;
    }

    /** 0 auto (wide screens split), 1 always single column, 2 always split. */
    static int kbSplitMode(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE).getInt("kb_split", 0);
    }

    static void setKbSplitMode(Context context, int mode) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putInt("kb_split", Math.max(0, Math.min(2, mode))).apply();
    }

    /** Share of the width left empty between the two halves, in percent. */
    /**
     * 键盘整体左右留白，屏幕宽度的百分比。
     *
     * 与 kbSplitPercent（分栏时间隙占屏幕宽度的百分比）是两件事：
     * 留白是键盘本身离屏幕左右边缘的距离，分栏模式下两半之间还要再空出 splitPercent。
     * 默认 5%。
     */
    static int kbSideMargin(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE).getInt("kb_side_margin", 5);
    }

    static void setKbSideMargin(Context context, int percent) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putInt("kb_side_margin", Math.max(0, Math.min(20, percent))).apply();
    }

    static int kbSplitPercent(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE).getInt("kb_split_percent", 33);
    }

    static void setKbSplitPercent(Context context, int percent) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putInt("kb_split_percent", Math.max(10, Math.min(50, percent))).apply();
    }

    /** Height of one key row in dp. */
    static int kbKeyHeight(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE).getInt("kb_key_height", 46);
    }

    static void setKbKeyHeight(Context context, int dp) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putInt("kb_key_height", Math.max(34, Math.min(64, dp))).apply();
    }

    /** Visual gap between neighbouring keys in dp; the touch cell still covers it. */
    static int kbKeyGap(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE).getInt("kb_key_gap", 3);
    }

    static void setKbKeyGap(Context context, int dp) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putInt("kb_key_gap", Math.max(0, Math.min(10, dp))).apply();
    }

    /** Key label size in sp; the other key types scale from it. */
    static int kbFontSize(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE).getInt("kb_font_sp", 20);
    }

    static void setKbFontSize(Context context, int sp) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putInt("kb_font_sp", Math.max(14, Math.min(28, sp))).apply();
    }

    static int kbCandidateFontSize(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE).getInt("kb_candidate_sp", 15);
    }

    static void setKbCandidateFontSize(Context context, int sp) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putInt("kb_candidate_sp", Math.max(12, Math.min(22, sp))).apply();
    }

    static int kbVoiceFontSize(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE).getInt("kb_voice_sp", 15);
    }

    static void setKbVoiceFontSize(Context context, int sp) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putInt("kb_voice_sp", Math.max(12, Math.min(22, sp))).apply();
    }

    static boolean kbKeyBorder(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("kb_key_border", true);
    }

    static void setKbKeyBorder(Context context, boolean on) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putBoolean("kb_key_border", on).apply();
    }

    /** Keycap fill colour (ARGB) shared by letters, controls and punctuation. */
    static int kbKeyColor(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE).getInt("kb_key_color", 0x24FFFFFF);
    }

    static void setKbKeyColor(Context context, int color) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putInt("kb_key_color", color).apply();
    }

    /** Key haptics and the optional click sound; vibration defaults on, sound defaults off. */
    static boolean keyVibration(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getBoolean("key_vibration", true);
    }

    static void setKeyVibration(Context context, boolean enabled) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putBoolean("key_vibration", enabled).apply();
        KeyFeedback.settingsChanged(context);
    }

    static boolean keySound(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getBoolean("key_sound", false);
    }

    static void setKeySound(Context context, boolean enabled) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putBoolean("key_sound", enabled).apply();
        KeyFeedback.settingsChanged(context);
    }

    private static boolean repairFlag(Context context, String key) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getBoolean(key, true);
    }

    private static void setRepairFlag(Context context, String key, boolean enabled) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putBoolean(key, enabled).apply();
    }

    static boolean repairTranspose(Context context) { return repairFlag(context, "repair_transpose"); }

    static void setRepairTranspose(Context context, boolean enabled) {
        setRepairFlag(context, "repair_transpose", enabled);
    }

    static boolean repairDelete(Context context) { return repairFlag(context, "repair_delete"); }

    static void setRepairDelete(Context context, boolean enabled) {
        setRepairFlag(context, "repair_delete", enabled);
    }

    static boolean repairInsert(Context context) { return repairFlag(context, "repair_insert"); }

    static void setRepairInsert(Context context, boolean enabled) {
        setRepairFlag(context, "repair_insert", enabled);
    }

    static boolean repairSubstitute(Context context) { return repairFlag(context, "repair_substitute"); }

    static void setRepairSubstitute(Context context, boolean enabled) {
        setRepairFlag(context, "repair_substitute", enabled);
    }

    static boolean repairCombined(Context context) { return repairFlag(context, "repair_combined"); }

    static void setRepairCombined(Context context, boolean enabled) {
        setRepairFlag(context, "repair_combined", enabled);
    }

    static int repairMask(Context context) {
        int mask = 0;
        if (repairTranspose(context)) mask |= PinyinRepair.EDIT_TRANSPOSE;
        if (repairDelete(context)) mask |= PinyinRepair.EDIT_DELETE;
        if (repairInsert(context)) mask |= PinyinRepair.EDIT_INSERT;
        if (repairSubstitute(context)) mask |= PinyinRepair.EDIT_SUBSTITUTE;
        if (repairCombined(context)) mask |= PinyinRepair.EDIT_COMBINED;
        return mask;
    }

    /**
     * Last real bottom inset (dp) for this orientation, learned from WindowInsets. Portrait and
     * landscape differ (the navigation bar can move to the side), so they are stored separately.
     */
    static int panelBottomDp(Context context, boolean landscape) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getInt(landscape ? "panel_bottom_landscape" : "panel_bottom_portrait", 24);
    }

    static void setPanelBottomDp(Context context, boolean landscape, int value) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putInt(landscape ? "panel_bottom_landscape" : "panel_bottom_portrait",
                        Math.max(0, Math.min(64, value))).apply();
    }

    /** Fraction of the screen height where the panel and dot are centred; user-draggable. */
    static float panelCenter(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .getFloat("panel_center", PanelAnchor.DEFAULT);
    }

    static void setPanelCenter(Context context, float value) {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putFloat("panel_center", Math.max(.05f, Math.min(.95f, value))).apply();
    }

    static int dp(Context context, int dp) {
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }

    private ImeSettings() {}
}
