package io.github.atfa.lazytype;

import android.content.Context;
import android.net.Uri;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * The text-only wet-run model the engine reads from a folder under the user's storage.
 * 2026-12-12 起导入是指路式的：选中目录 → 校验 → 存路径，不复制第二份权重
 * （app 持有 MANAGE_EXTERNAL_STORAGE，按路径直读 Download 里的文件）。
 * transformer 配置会被改写为纯文本（剥掉视觉塔键），写回用户目录，幂等。
 */
final class PolishModel {
    interface Progress { void update(String message, float fraction); }

    /** Browser path: the user downloads the folder, then imports it here. */
    static final String LINK = "https://huggingface.co/taobao-mnn/Qwen3.5-2B-MNN";

    /** Clipboard payload; the app only imports what the user already downloaded. */
    static String linkText() {
        return "懒得敲 · 端侧大语言模型（Qwen3.5-2B MNN 4-bit，约 1.4 GB，与笔记解析共用）\n"
                + LINK + "\n"
                + "下载 config.json、llm_config.json、llm.mnn、llm.mnn.weight 与分词器（tokenizer.txt 或 tokenizer.mtok），"
                + "放在同一文件夹后，回到设置页点「从本地导入」。"
                + "（llm.mnn.json、export_args.json、visual.mnn 等附属文件有就一起放着，导入只认必需的那几个。）";
    }

    /**
     * What the MNN engine actually reads: config.json names the model and the weight file, llm_config.json
     * carries the architecture, and the weight file holds the numbers. Everything else an export happens to
     * ship is optional — the 0.8B export adds llm.mnn.json and tokenizer.txt, newer exports carry only
     * tokenizer.mtok, so requiring a fixed file list silently rejects perfectly good downloads.
     */
    private static final String[] REQUIRED = {
        "config.json", "llm_config.json", "llm.mnn", "llm.mnn.weight"
    };
    /** Exports differ: some ship tokenizer.txt, the newest ones tokenizer.mtok. */
    private static final String[] TOKENIZERS = {"tokenizer.txt", "tokenizer.mtok", "tokenizer.json"};
    /**
     * A floor against half-finished downloads, not the size of one export: the 0.8B 4-bit build is ~470 MB
     * while the smaller text-only exports land near 170 MB. Anything under this is a truncated copy.
     */
    private static final long WEIGHT_MIN = 100_000_000L;

    /** What the folder still lacks; empty when it can be imported. Pure, so tests drive the real check. */
    static List<String> missing(Collection<String> names) {
        List<String> have = new ArrayList<>(names);
        List<String> lack = new ArrayList<>();
        for (String name : REQUIRED) if (!have.contains(name)) lack.add(name);
        boolean tokenizer = false;
        for (String candidate : TOKENIZERS) if (have.contains(candidate)) tokenizer = true;
        if (!tokenizer) lack.add("tokenizer.txt 或 tokenizer.mtok");
        return lack;
    }

    /**
     * The folder the engine reads from. 显式导入的路径优先（2026-12-12 指路式，存在 prefs 里）；
     * 其次是笔记侧的本机模型目录（localModelDir，同一份权重两边共用）；再次是历史私有副本
     * files/polish（旧复制式导入的遗留，完整则继续用）。全不在时回退到（可能为空的）私有目录，
     * 让导入页还能报告缺什么。
     */
    static File dir(Context context) {
        File pref = prefDir(context);
        if (pref != null && complete(pref)) return pref;
        File shared = noteModelDir(context);
        if (shared != null) return shared;
        File priv = new File(context.getFilesDir(), "polish");
        return complete(priv) ? priv : new File(context.getFilesDir(), "polish");
    }

    private static final String PREF_KEY = "polish_model_dir";

    private static File prefDir(Context c) {
        String p = c.getSharedPreferences("settings", Context.MODE_PRIVATE).getString(PREF_KEY, "");
        return p.isEmpty() ? null : new File(p);
    }

    private static void savePref(Context c, File dir) {
        c.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString(PREF_KEY, dir.getAbsolutePath()).apply();
    }

    /** files/enote/settings.json → localModelDir, when it holds everything the engine needs. */
    static File noteModelDir(Context c) {
        try {
            File cfg = new File(c.getFilesDir(), "enote/settings.json");
            if (!cfg.isFile()) return null;
            byte[] raw = new byte[(int) cfg.length()];
            try (java.io.FileInputStream in = new java.io.FileInputStream(cfg)) {
                int got = 0;
                while (got < raw.length) {
                    int n = in.read(raw, got, raw.length - got);
                    if (n < 0) break;
                    got += n;
                }
            }
            String p = new JSONObject(new String(raw, "UTF-8")).optString("localModelDir");
            if (p.isEmpty()) return null;
            File d = new File(p);
            return complete(d) ? d : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Everything the engine needs is present and the weights are not a half-finished download. */
    private static boolean complete(File dir) {
        for (String name : REQUIRED) if (!new File(dir, name).isFile()) return false;
        if (tokenizer(dir) == null) return false;
        return new File(dir, "llm.mnn.weight").length() >= WEIGHT_MIN;
    }

    /** True when the engine reads a folder other than the note side's local LLM folder. */
    static boolean usingShared(Context context) {
        File pref = prefDir(context);
        return !(pref != null && complete(pref)) && noteModelDir(context) != null;
    }

    static boolean installed(Context context) {
        return complete(dir(context));
    }

    private static File tokenizer(File dir) {
        for (String name : TOKENIZERS) {
            File file = new File(dir, name);
            if (file.isFile()) return file;
        }
        return null;
    }

    static long bytes(Context context) {
        File[] files = dir(context).listFiles();
        long total = 0;
        if (files != null) for (File file : files) total += file.length();
        return total;
    }

    /**
     * 指路式导入：把选择器选中的目录换成真实路径，校验后存路径，不复制文件。
     * {@code null} 表示成功，否则是失败原因。
     */
    static String importTree(Context context, Uri tree, Progress progress) {
        File picked = DocumentFolder.of(context, tree).path();
        if (picked == null || !picked.isDirectory()) {
            return "读不到所选目录；把模型文件夹放进 Download 再导入";
        }
        List<String> names = new ArrayList<>();
        File[] entries = picked.listFiles();
        if (entries != null) for (File e : entries) names.add(e.getName());
        List<String> lack = missing(names);
        if (!lack.isEmpty()) return "目录里缺少 " + String.join("、", lack);
        if (progress != null) progress.update("校验 " + picked.getName(), 0f);
        File weight = new File(picked, "llm.mnn.weight");
        if (weight.length() < WEIGHT_MIN) {
            return "llm.mnn.weight 只有 " + (weight.length() / (1024 * 1024)) + " MB，像是没下载完整";
        }
        if (!patchModelConfig(picked)) return "llm_config.json 不是可用的模型配置";
        savePref(context, picked);
        return installed(context) ? null : "校验失败，请确认模型文件完整";
    }

    /**
     * The text-only export keeps the vision tower's config verbatim, so the engine would build the multimodal
     * pipeline and ask for a visual.mnn that the export removed. Dropping those keys is the whole difference.
     */
    static boolean patchModelConfig(File dir) {
        File config = new File(dir, "llm_config.json");
        try {
            String text = new String(java.nio.file.Files.readAllBytes(config.toPath()), "UTF-8");
            JSONObject json = new JSONObject(text);
            json.put("is_visual", false);
            json.remove("has_deepstack");
            for (String key : new ArrayList<>(keys(json))) {
                if (key.startsWith("vision_") || key.startsWith("image_") || key.equals("visual_image_size")) {
                    json.remove(key);
                }
            }
            String patched = json.toString();
            // Idempotent: only write when the file would actually change, so the shared
            // note-side folder keeps its mtime across keyboard launches.
            if (!patched.equals(text)) {
                try (OutputStream out = new FileOutputStream(config)) {
                    out.write(patched.getBytes("UTF-8"));
                }
            }
            // Read it back: a config with no is_visual key at all (the smaller exports) must count as text-only,
            // otherwise the import rejects the very export that needs no vision stripping.
            return !new JSONObject(new String(java.nio.file.Files.readAllBytes(config.toPath()), "UTF-8"))
                    .optBoolean("is_visual", true);
        } catch (Exception e) {
            return false;
        }
    }

    private static List<String> keys(JSONObject json) {
        List<String> names = new ArrayList<>();
        java.util.Iterator<String> it = json.keys();
        while (it.hasNext()) names.add(it.next());
        return names;
    }

    /** 删除应用内的模型副本。共用目录（与笔记侧共享的那份）不动，只删私有副本。 */
    static void remove(Context context) {
        if (usingShared(context)) return;
        File dir = dir(context);
        File[] files = dir.listFiles();
        if (files != null) for (File file : files) file.delete();
        dir.delete();
    }

    private PolishModel() {}
}
