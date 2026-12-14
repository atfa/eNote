package io.github.atfa.lazytype;

import android.content.Context;

/**
 * 键盘设置的桥接口：WebView 侧（go/ui/js/views/keyboard-*.js）通过 Bridge 调用的公开静态入口。
 * 界面全在 WebView，这里只做参数读写、状态查询与「把正在跑的键盘/悬浮窗推一下」。
 */
public final class KeyboardSettings {
    private KeyboardSettings() {}

    /* ---- 键盘外观与分栏：给 Bridge 用的公开静态入口 ---- */

    /** 外观参数一次读全，JSON。键名与 setLook 的白名单一致。 */
    public static String keyboardLook(Context context) {
        org.json.JSONObject o = new org.json.JSONObject();
        try {
            o.put("splitMode", ImeSettings.kbSplitMode(context));
            o.put("splitPercent", ImeSettings.kbSplitPercent(context));
            o.put("sideMargin", ImeSettings.kbSideMargin(context));
            o.put("keyHeight", ImeSettings.kbKeyHeight(context));
            o.put("keyGap", ImeSettings.kbKeyGap(context));
            o.put("fontSize", ImeSettings.kbFontSize(context));
            o.put("candidateFontSize", ImeSettings.kbCandidateFontSize(context));
            o.put("voiceFontSize", ImeSettings.kbVoiceFontSize(context));
            o.put("keyBorder", ImeSettings.kbKeyBorder(context));
            o.put("keyColor", ImeSettings.kbKeyColor(context));
        } catch (org.json.JSONException e) {
            return "{}";
        }
        return o.toString();
    }

    /**
     * 写一个外观参数，并让正在运行的键盘重建（字号与间距是视图的 final 字段，
     * 只 reload 槽位不够——旧页注释里记过这个坑）。
     * 白名单而不是反射：写错键名要变成无声失败而不是静默无操作。
     */
    public static void setKeyboardLook(Context context, String key, int value) {
        switch (key == null ? "" : key) {
            case "splitMode": ImeSettings.setKbSplitMode(context, value); break;
            case "splitPercent": ImeSettings.setKbSplitPercent(context, value); break;
            case "sideMargin": ImeSettings.setKbSideMargin(context, value); break;
            case "keyHeight": ImeSettings.setKbKeyHeight(context, value); break;
            case "keyGap": ImeSettings.setKbKeyGap(context, value); break;
            case "fontSize": ImeSettings.setKbFontSize(context, value); break;
            case "candidateFontSize": ImeSettings.setKbCandidateFontSize(context, value); break;
            case "voiceFontSize": ImeSettings.setKbVoiceFontSize(context, value); break;
            case "keyBorder": ImeSettings.setKbKeyBorder(context, value != 0); break;
            case "keyColor": ImeSettings.setKbKeyColor(context, value); break;
            default: return;
        }
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.rebuildKeyboard();
    }

    /** 可选底色盘（与旧页同一组 6 个），JSON 数组：[{value,label}]。 */
    public static String keyboardPalette() {
        org.json.JSONArray list = new org.json.JSONArray();
        int[] colors = {0x24FFFFFF, 0x1A8FF0D0, 0x1A8FC4FF, 0x1AFFC98F, 0x1AC9A6FF, 0x33FFFFFF};
        String[] labels = {"灰白", "玉绿", "天蓝", "暖橙", "淡紫", "浅白"};
        for (int i = 0; i < colors.length; i++) {
            org.json.JSONObject item = new org.json.JSONObject();
            try {
                item.put("value", colors[i]);
                item.put("label", labels[i]);
            } catch (org.json.JSONException e) { continue; }
            list.put(item);
        }
        return list.toString();
    }

    /* ---- 按键反馈 / 拼音纠错 / 语音 / 润色：给 Bridge 用的公开静态入口 ---- */

    /** 键盘设置页全部纯读写开关的当前值，JSON 对象。一次取回，省得每个开关一趟桥。 */
    public static String keyboardFlags(Context context) {
        org.json.JSONObject o = new org.json.JSONObject();
        try {
            o.put("vibration", ImeSettings.keyVibration(context));
            o.put("sound", ImeSettings.keySound(context));
            o.put("repairTranspose", ImeSettings.repairTranspose(context));
            o.put("repairDelete", ImeSettings.repairDelete(context));
            o.put("repairInsert", ImeSettings.repairInsert(context));
            o.put("repairSubstitute", ImeSettings.repairSubstitute(context));
            o.put("repairCombined", ImeSettings.repairCombined(context));
            o.put("tapToTalk", ImeSettings.tapToTalk(context));
            o.put("spaceHoldVoice", ImeSettings.spaceHoldVoice(context));
            o.put("polishLevel", ImeSettings.polishLevel(context));
        } catch (org.json.JSONException e) {
            return "{}";
        }
        return o.toString();
    }

    /**
     * 写一个开关。key 是 keyboardFlags 里的字段名，value 是布尔或整数（润色档位）。
     * 白名单而不是反射：反射会让「JS 传个错名字」变成静默无操作。
     */
    public static void setKeyboardFlag(Context context, String key, int value) {
        boolean on = value != 0;
        switch (key == null ? "" : key) {
            case "vibration": ImeSettings.setKeyVibration(context, on); break;
            case "sound": ImeSettings.setKeySound(context, on); break;
            case "repairTranspose": ImeSettings.setRepairTranspose(context, on); break;
            case "repairDelete": ImeSettings.setRepairDelete(context, on); break;
            case "repairInsert": ImeSettings.setRepairInsert(context, on); break;
            case "repairSubstitute": ImeSettings.setRepairSubstitute(context, on); break;
            case "repairCombined": ImeSettings.setRepairCombined(context, on); break;
            case "tapToTalk": ImeSettings.setTapToTalk(context, on); break;
            case "spaceHoldVoice": {
                ImeSettings.setSpaceHoldVoice(context, on);
                /* 键面那个麦克风角标跟着开关变，不能等下次重建键盘。 */
                LazyIme ime = LazyIme.current();
                if (ime != null) ime.reloadPanel();
                break;
            }
            case "polishLevel": {
                ImeSettings.setPolishLevel(context, value);
                /* 档位改了要推给正在跑的键盘与悬浮窗，键面那个「强度切换」显示的是当前档。 */
                LazyIme ime = LazyIme.current();
                if (ime != null) ime.refreshPolishState();
                break;
            }
            default: break;
        }
    }

    /** 某一档润色提示词：返回 {rules: 当前生效文本, edited: 用户是否改过}。 */
    public static String polishPrompt(Context context, int level) {
        org.json.JSONObject o = new org.json.JSONObject();
        try {
            String edited = ImeSettings.polishRules(context, level);
            o.put("level", level);
            o.put("edited", edited);
            o.put("shipped", PolishEngine.rules(level));
            o.put("effective", PolishEngine.rules(edited, level));
        } catch (org.json.JSONException e) {
            return "{}";
        }
        return o.toString();
    }

    /** 写某一档提示词；空串表示恢复内置措辞。 */
    public static void setPolishPrompt(Context context, int level, String rules) {
        if (level < 1 || level > PolishEngine.MAX) return;
        ImeSettings.setPolishRules(context, level, rules);
    }

    /** 三档全部恢复内置措辞。 */
    public static void resetPolishPrompts(Context context) {
        for (int level = 1; level <= PolishEngine.MAX; level++) {
            ImeSettings.setPolishRules(context, level, "");
        }
    }

    /* ---- 悬浮面板：给 Bridge 用的公开静态入口 ---- */

    /** 是否使用悬浮面板（true）还是底部面板（false）。 */
    public static boolean floatingPanel(Context context) {
        return ImeSettings.floating(context);
    }

    /**
     * 设置悬浮/底部面板，并把改动推给两个消费方：
     *   LazyIme.refreshMode()          换掉输入视图（底部键盘 ↔ 悬浮形态）
     *   KeyboardReturnService.updateOverlay()  重画悬浮窗本体（那个圆点与展开面板）
     *
     * 第二个不能省：悬浮面板的窗口由回切服务持有，不归 IME 管。只调 refreshMode 的话，
     * 设置里读到的已经是 true，但屏幕上既不会出现圆点、切到输入框也还是底部键盘
     * ——真机验收时就是这个现象。
     */
    public static void setFloatingPanel(Context context, boolean floating) {
        ImeSettings.setFloating(context, floating);
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.refreshMode();
        KeyboardReturnService service = A11yLifecycle.get(context).readyService();
        if (service != null) service.updateOverlay();
    }

    /**
     * 悬浮面板 12 个槽位的当前动作，JSON 数组：[{slot,id,glyph,label}]。
     * glyph 是键面显示的字符，label 是选择器里的可读名；id 用于写回。
     */
    public static String quickSlots(Context context) {
        org.json.JSONArray list = new org.json.JSONArray();
        for (int i = 0; i < QuickAction.COUNT; i++) {
            QuickAction action = ImeSettings.quickAction(context, i);
            org.json.JSONObject item = new org.json.JSONObject();
            try {
                item.put("slot", i);
                item.put("id", action.id);
                item.put("glyph", action.glyph);
                item.put("label", action.labelFor(true));
                item.put("row", i < QuickAction.TOP_COUNT ? 0 : 1);
                item.put("custom", action.custom());
            } catch (org.json.JSONException e) { continue; }
            list.put(item);
        }
        return list.toString();
    }

    /** 可选动作清单（含隐藏与自定义符号入口），JSON 数组。 */
    public static String quickChoices(Context context) {
        org.json.JSONArray list = new org.json.JSONArray();
        for (QuickAction action : QuickAction.functions()) {
            org.json.JSONObject item = new org.json.JSONObject();
            try {
                item.put("id", action.id);
                item.put("glyph", action.glyph);
                item.put("label", action.labelFor(true));
            } catch (org.json.JSONException e) { continue; }
            list.put(item);
        }
        return list.toString();
    }

    /** 给某个槽位设动作，并推给正在运行的悬浮窗与键盘。 */
    public static void setQuickSlot(Context context, int slot, String id) {
        if (slot < 0 || slot >= QuickAction.COUNT) return;
        QuickAction action = QuickAction.decode(id);
        if (action == null) return;
        ImeSettings.setQuickAction(context, slot, action);
        KeyboardReturnService service = A11yLifecycle.get(context).readyService();
        if (service != null) service.reloadOverlayQuickActions();
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.reloadPanel();
    }

    /** 把某个槽位恢复成出厂默认。 */
    public static void resetQuickSlot(Context context, int slot) {
        if (slot < 0 || slot >= QuickAction.COUNT) return;
        ImeSettings.setQuickAction(context, slot, QuickAction.forSlot(slot, null));
        KeyboardReturnService service = A11yLifecycle.get(context).readyService();
        if (service != null) service.reloadOverlayQuickActions();
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.reloadPanel();
    }

    /** 全部槽位恢复默认。 */
    public static void resetAllQuickSlots(Context context) {
        for (int i = 0; i < QuickAction.COUNT; i++) {
            ImeSettings.setQuickAction(context, i, QuickAction.forSlot(i, null));
        }
        KeyboardReturnService service = A11yLifecycle.get(context).readyService();
        if (service != null) service.reloadOverlayQuickActions();
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.reloadPanel();
    }

    /* ---- 个人词典：给 Bridge 用的公开静态入口 ---- */

    /** 词典词条列表，JSON 数组：[{text,kind,count,spellings,manual}]，按最近使用排序。 */
    public static String dictionaryEntries(Context context) {
        io.github.atfa.lazytype.PersonalDictionary dict =
                io.github.atfa.lazytype.PersonalDictionaryStore.load(context);
        org.json.JSONArray list = new org.json.JSONArray();
        for (io.github.atfa.lazytype.PersonalDictionary.Entry entry : dict.list()) {
            org.json.JSONObject o = new org.json.JSONObject();
            try {
                o.put("text", entry.text);
                o.put("kind", entry.kind());
                o.put("count", entry.count);
                o.put("manual", entry.manual);
                o.put("spellings", new org.json.JSONArray(entry.spellings));
            } catch (org.json.JSONException e) { continue; }
            list.put(o);
        }
        return list.toString();
    }

    /** 新增或改写一条词条（text 为显示文字，spellings 为空格分隔的拼音/拼写）。 */
    public static void dictionaryPut(Context context, String text, String spellings) {
        if (text == null || text.trim().isEmpty()) return;
        io.github.atfa.lazytype.PersonalDictionary dict =
                io.github.atfa.lazytype.PersonalDictionaryStore.load(context);
        long now = System.currentTimeMillis();
        String clean = text.trim();
        dict.remove(clean);
        String[] parts = spellings == null ? new String[0] : spellings.trim().split("\\s+");
        boolean any = false;
        for (String part : parts) {
            if (part.isEmpty()) continue;
            dict.learn(part, clean, now);
            any = true;
        }
        if (!any) dict.learn(clean, clean, now);
        io.github.atfa.lazytype.PersonalDictionaryStore.save(context, dict);
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.rebuildKeyboard();
    }

    /** 删除一条词条。 */
    public static void dictionaryDelete(Context context, String text) {
        if (text == null) return;
        io.github.atfa.lazytype.PersonalDictionary dict =
                io.github.atfa.lazytype.PersonalDictionaryStore.load(context);
        /* 先取拼写再删：学习路径同时写了旧表（sime_phrases / sime_english），
           只删新表的话旧表那条还在，输入时照样出现。 */
        java.util.List<String> spellings = dict.forget(text);
        android.util.Log.i("enote", "dictionaryDelete text=" + text
                + " spellings=" + spellings + " size=" + dict.size());
        io.github.atfa.lazytype.PersonalDictionaryStore.save(context, dict);
        io.github.atfa.lazytype.Composition.forgetWord(context, text, spellings);
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.rebuildKeyboard();
    }

    /** 清空全部词条。 */
    public static void dictionaryClear(Context context) {
        /* 旧学习表是另一套存储，清空词典时必须一起清，否则候选里还会冒出来。 */
        context.getSharedPreferences("sime_phrases", Context.MODE_PRIVATE).edit().clear().apply();
        context.getSharedPreferences("sime_english", Context.MODE_PRIVATE).edit().clear().apply();
        io.github.atfa.lazytype.PersonalDictionaryStore.save(context,
                new io.github.atfa.lazytype.PersonalDictionary());
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.rebuildKeyboard();
    }

    /** 清除全部英文学习记录（sime_english）与中文学习记录（sime_phrases），保留个人词典。 */
    public static void clearLearnedWords(Context context) {
        context.getSharedPreferences("sime_english", Context.MODE_PRIVATE).edit().clear().apply();
        context.getSharedPreferences("sime_phrases", Context.MODE_PRIVATE).edit().clear().apply();
        io.github.atfa.lazytype.PersonalDictionaryStore.touch();
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.rebuildKeyboard();
    }

    /** 润色模型当前是否用的是笔记侧那份（共用时不允许删除）。 */
    public static boolean polishModelShared(Context context) {
        return io.github.atfa.lazytype.PolishModel.usingShared(context);
    }

    /** 润色模型占用字节数。 */
    public static long polishModelBytes(Context context) {
        return io.github.atfa.lazytype.PolishModel.bytes(context);
    }

    /** 删除应用内的润色模型私有副本；共用笔记侧那份时不动。 */
    public static boolean removePolishModel(Context context) {
        if (io.github.atfa.lazytype.PolishModel.usingShared(context)) return false;
        io.github.atfa.lazytype.PolishModel.remove(context);
        return true;
    }

    /* ---- 第零排与字母键符号：给 Bridge 用的公开静态入口 ---- */

    /** 第零排 10 个槽位，JSON：[{slot,glyph,label,id,custom}]。 */
    public static String keyboardRow0(Context context) {
        org.json.JSONArray list = new org.json.JSONArray();
        for (int slot = 0; slot < LetterKeyboard.KB_SLOTS; slot++) {
            QuickAction action = ImeSettings.kbSlot(context, slot);
            org.json.JSONObject o = new org.json.JSONObject();
            try {
                o.put("slot", slot);
                o.put("id", action.encode());
                o.put("glyph", action.glyph);
                o.put("label", action.labelFor(false));
                o.put("custom", ImeSettings.kbSlotCustom(context, slot));
            } catch (org.json.JSONException e) { continue; }
            list.put(o);
        }
        return list.toString();
    }

    /** 第零排可换的动作清单，JSON：[{id,glyph,label}]。 */
    public static String keyboardRow0Choices(Context context) {
        org.json.JSONArray list = new org.json.JSONArray();
        for (QuickAction action : QuickAction.keyboardFunctions()) {
            org.json.JSONObject o = new org.json.JSONObject();
            try {
                o.put("id", action.encode());
                o.put("glyph", action.glyph);
                o.put("label", action.labelFor(false));
            } catch (org.json.JSONException e) { continue; }
            list.put(o);
        }
        return list.toString();
    }

    /** 把某一格换成指定动作。 */
    public static void setKeyboardRow0(Context context, int slot, String id) {
        QuickAction action = QuickAction.decode(id);
        ImeSettings.setKbSlot(context, slot, action);
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.rebuildKeyboard();
    }

    /** 恢复某一格的默认。 */
    public static void resetKeyboardRow0(Context context, int slot) {
        if (slot < 0 || slot >= LetterKeyboard.KB_SLOTS) return;
        ImeSettings.setKbSlot(context, slot, LetterKeyboard.KB_DEFAULTS[slot]);
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.rebuildKeyboard();
    }

    /** 26 个字母各自的符号，JSON：[{letter,symbols:[...]}]。 */
    public static String keySymbols(Context context) {
        org.json.JSONArray list = new org.json.JSONArray();
        for (String letter : "QWERTYUIOPASDFGHJKLZXCVBNM".split("")) {
            org.json.JSONObject o = new org.json.JSONObject();
            try {
                o.put("letter", letter);
                /* 用户覆盖优先：ImeSettings.keySymbols 存的是自定义串，null 表示用内置。
                   之前这里只读 KeyChoices.symbolsFor（内置表），改完设置读回来还是旧值，
                   表现为「改了不生效」。与 LetterKeyboard.symbolsNow 的取值顺序保持一致。 */
                String custom = ImeSettings.keySymbols(context, letter);
                String[] symbols = custom != null
                        ? KeyChoices.split(custom) : KeyChoices.symbolsFor(letter, false);
                o.put("symbols", new org.json.JSONArray(symbols));
                /* custom == null 才算「没设过」。存了空串是「用户删光了」，也算自定义。 */
                o.put("custom", custom != null);
            } catch (org.json.JSONException e) { continue; }
            list.put(o);
        }
        return list.toString();
    }

    /** 某一字母可选的符号清单（与旧页 SymbolPicker 同一套候选）。 */
    public static String symbolChoices(Context context, String letter) {
        org.json.JSONArray list = new org.json.JSONArray();
        for (String s : KeyChoices.symbolCandidates(letter)) {
            list.put(s);
        }
        return list.toString();
    }

    /**
     * 存某个字母的完整符号集合（空格分隔，按顺序取前两个绘制）。
     *
     * 不再用 KeyChoices.withPrimary 合并内置符号：那个语义会把内置的两个总补回来，
     * 用户无法删除它们。这里存什么就是什么，删光等于没有符号。
     */
    public static void setKeySymbols(Context context, String letter, String symbols) {
        if (letter == null || letter.isEmpty()) return;
        /* null 表示「恢复默认」（删键值），空串表示「一个符号都不留」（显式存空）。
           两者不能合并，否则删掉最后一个符号后默认值又回来。 */
        if (symbols == null) {
            ImeSettings.setKeySymbols(context, letter, null);
        } else {
            StringBuilder out = new StringBuilder();
            for (String part : symbols.trim().split("\\s+")) {
                if (part.isEmpty()) continue;
                if (out.length() > 0) out.append(' ');
                out.append(part);
            }
            ImeSettings.setKeySymbols(context, letter, out.toString());
        }
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.rebuildKeyboard();
    }

    /** 某个字母当前生效的符号（自定义优先，否则内置），JSON 数组。 */
    public static String currentKeySymbols(Context context, String letter) {
        org.json.JSONArray list = new org.json.JSONArray();
        String custom = ImeSettings.keySymbols(context, letter);
        /* custom == null 才是「没设过，用内置」；custom 为空串是「用户删光了」。 */
        String[] symbols = custom != null
                ? KeyChoices.split(custom) : KeyChoices.symbolsFor(letter, false);
        for (String s : symbols) list.put(s);
        return list.toString();
    }

    /** 恢复某个字母的默认符号。 */
    public static void resetKeySymbols(Context context, String letter) {
        if (letter == null || letter.isEmpty()) return;
        ImeSettings.setKeySymbols(context, letter, null);
        LazyIme ime = LazyIme.current();
        if (ime != null) ime.rebuildKeyboard();
    }

    /* ---- 回切服务：给 Bridge 用的公开静态入口 ---- */

    /** 回切服务（无障碍）当前状态机的一句话描述。 */
    public static String returnStateText(Context context) {
        return stateText(A11yLifecycle.get(context).currentState());
    }

    private static String stateText(A11yLifecycle.State state) {
        switch (state) {
            case OFF: return "系统已关闭；请到无障碍设置开启";
            case WAIT_SYSTEM: return "系统已开启，等待系统连接";
            case UNBOUND: return "系统已开启但未连接；可在系统设置中手动关闭再打开";
            case INITIALIZING: return "服务已连接，正在初始化";
            case RETRY: return "服务初始化异常，等待本地恢复";
            case FAILED: return "本地恢复已停止；可在系统设置中手动关闭再打开";
            case READY: return "服务已连接，可自动回切";
            case UNSUPPORTED: return "此系统版本不支持";
            default: return "暂时无法确认系统授权";
        }
    }

    /** 回切服务状态码（0=不可用，1=可用），供前端开关的开关态使用。 */
    public static boolean returnReady(Context context) {
        return A11yLifecycle.get(context).currentState() == A11yLifecycle.State.READY;
    }

    /** 用户按开关：立即重置退避并重新拉起回切服务。 */
    public static void reviveReturn(Context context) {
        A11yLifecycle.get(context).revive();
    }

    /** 打开系统无障碍设置页（用户要手动授权时）。 */
    public static android.content.Intent accessibilitySettingsIntent() {
        return new android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS);
    }

    /* 两个公开静态入口给 dev.xduo.enote.Bridge 用：ImeSettings 是包私有类，Bridge 在另一个包，
       直接调不到。这里只做转发，不改变存储语义（仍是 ImeSettings.target / setTarget）。 */
    public static String readTarget(Context context) {
        return ImeSettings.target(context);
    }

    public static void writeTarget(Context context, String id) {
        ImeSettings.setTarget(context, id == null ? "" : id);
    }

    /** 自动恢复（强保活）状态的一句话描述。 */
    public static String keeperStatus(Context context) {
        return !StrongKeeperService.wanted(context) ? "已关闭"
                : !StrongKeeperService.granted(context) ? "待授权"
                : StrongKeeperService.running() ? "已开启" : "已授权，等待服务启动";
    }

    /** 从前端触发「自动恢复无障碍」的交互流程（对话框在原生侧，因为要接 Shizuku 授权回调）。 */
    public static void manageRecoveryFrom(Context context) {
        context.startActivity(new android.content.Intent(context, SettingsActivity.class)
                .putExtra(SettingsActivity.EXTRA_RECOVERY, true)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
    }
    /** 打开 app 里的键盘设置（WebView）：键盘上的「设置」键与系统输入法设置里的齿轮都走这里。 */
    public static void open(Context context) {
        context.startActivity(new android.content.Intent(context, dev.xduo.enote.MainActivity.class)
                .putExtra("openKeyboard", "1")
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                        | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP));
    }

    /** 打开「引擎与模型 → 语音模型」：语音模型缺失时输入法的引导走这里。 */
    public static void openEngine(Context context) {
        context.startActivity(new android.content.Intent(context, dev.xduo.enote.MainActivity.class)
                .putExtra("openEngine", "1")
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                        | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP));
    }
}
