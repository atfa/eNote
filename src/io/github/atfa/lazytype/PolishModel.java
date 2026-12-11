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
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Installs the text-only wet-run model from a folder the user picked in the system file picker.
 * Files are copied into internal storage because the engine needs real filesystem paths, and the
 * transformer config is rewritten to drop the vision tower the text-only export does not ship.
 */
final class PolishModel {
    interface Progress { void update(String message, float fraction); }

    /** Browser path: the user downloads the folder, then imports it here. */
    static final String LINK = "https://huggingface.co/acautomaton/Qwen3.5-0.8B-MNN-Text-Only";

    /** Clipboard payload; the app only imports what the user already downloaded. */
    static String linkText() {
        return "懒得敲 · 润色模型（Qwen3.5-0.8B MNN 纯文本 4-bit，约 483 MB）\n"
                + LINK + "\n"
                + "下载 config.json、llm_config.json、llm.mnn、llm.mnn.weight 与分词器（tokenizer.txt 或 tokenizer.mtok），"
                + "放在同一文件夹后，回到设置页点「从本地导入」。"
                + "（llm.mnn.json、export_args.json 等附属文件有就一起下，没有也不影响导入。）";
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
    /** Optional export metadata: copied when present, never required. The vision tower's files are never copied. */
    private static final String[] OPTIONAL = {"llm.mnn.json", "export_args.json"};
    /**
     * A floor against half-finished downloads, not the size of one export: the 0.8B 4-bit build is ~470 MB
     * while the smaller text-only exports land near 170 MB. Anything under this is a truncated copy.
     */
    private static final long WEIGHT_MIN = 100_000_000L;
    private static final String MARK = ".imported";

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
     * The folder the engine reads from. Last explicit import wins (private copy); otherwise the
     * keyboard shares the note side's local LLM folder — on this device the two products
     * shipped the same Qwen3.5 export (llm.mnn / llm.mnn.weight are byte-identical), so one
     * copy of the weights serves both. Falls back to the (possibly empty) private dir so the
     * import page can still report what is missing.
     */
    static File dir(Context context) {
        File priv = new File(context.getFilesDir(), "polish");
        if (complete(priv)) return priv;
        File shared = noteModelDir(context);
        return shared != null ? shared : priv;
    }

    /** files/enote/settings.json → localModelDir, when it holds everything the engine needs. */
    private static File noteModelDir(Context c) {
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

    /** True when the engine reads the shared note-side folder instead of the private import. */
    static boolean usingShared(Context context) {
        File priv = new File(context.getFilesDir(), "polish");
        return !complete(priv) && noteModelDir(context) != null;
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

    /** Appends the config keys the polish engine relies on; kept here so the model stays a plain HF download. */
    static void remove(Context context) {
        // Shared mode: the private copy is only a leftover duplicate — delete just that.
        File dir = usingShared(context) ? new File(context.getFilesDir(), "polish") : dir(context);
        clear(dir);
        dir.delete();
    }

    /** Copies the picked folder into the private directory; {@code null} means success, else the reason. */
    static String importTree(Context context, Uri tree, Progress progress) {
        DocumentFolder folder = DocumentFolder.of(context, tree);
        Map<String, Uri> files;
        try {
            files = folder.files();
        } catch (IOException | RuntimeException e) {
            return "读不到所选目录，请重新授权后再试";
        }
        List<String> lack = missing(files.keySet());
        if (!lack.isEmpty()) return "目录里缺少 " + String.join("、", lack);
        String tokenizerName = null;
        for (String candidate : TOKENIZERS) if (files.containsKey(candidate)) tokenizerName = candidate;
        Map<String, Uri> sources = new HashMap<>();
        for (String name : REQUIRED) sources.put(name, files.get(name));
        sources.put(tokenizerName, files.get(tokenizerName));
        // Extra export metadata is harmless and keeps the copy comparable with the download folder.
        for (String name : OPTIONAL) if (files.containsKey(name)) sources.put(name, files.get(name));
        File dir = dir(context);
        dir.mkdirs();
        // Start clean: a second import must not leave the previous export's tokenizer or stale weights behind.
        clear(dir);
        long total = 0;
        for (Map.Entry<String, Uri> entry : sources.entrySet()) {
            if (!folder.copy(entry.getValue(), new File(dir, entry.getKey()), (name, copied) -> {
                if (progress != null) progress.update(name, 0f);
            })) return "写入 " + entry.getKey() + " 失败，可能空间不足";
            total += new File(dir, entry.getKey()).length();
        }
        if (total < WEIGHT_MIN) {
            return "llm.mnn.weight 只有 " + (total / (1024 * 1024)) + " MB，像是没下载完整";
        }
        if (!patchModelConfig(dir)) return "llm_config.json 不是可用的模型配置";
        try {
            new File(dir, MARK).createNewFile();
        } catch (IOException e) {
            return "写不进应用私有目录";
        }
        return installed(context) ? null : "复制完成后校验失败";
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

    private static void clear(File dir) {
        File[] files = dir.listFiles();
        if (files != null) for (File file : files) file.delete();
    }

    private PolishModel() {}
}
