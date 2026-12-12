package io.github.atfa.lazytype;

import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Map;

/**
 * Explicit user download or local import only. Both paths verify the pinned SHA-256 and publish
 * the two files together with a directory rename, so a half-written model is never visible.
 */
public final class VoiceModel {
    private static final String REPO = "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17";
    private static final String REVISION = "2365baeacb507f821a0c8120fcee3d484dba7a07";
    static final String BASE = REPO + "/resolve/" + REVISION + "/";
    /** Folder page for the browser path; the copied text lists the two exact files. */
    static final String LINK = REPO + "/tree/" + REVISION;
    static final String MODEL = "model.int8.onnx", TOKENS = "tokens.txt";
    private static final String[] FILES = {MODEL, TOKENS};
    private static final long[] SIZES = {239233841L, 315894L};
    /** Identifies the layout the engine was built against, for recovering from a stale failure. */
    static final String MODEL_SIZES_KEY = SIZES[0] + "," + SIZES[1];
    private static final String[] HASHES = {"c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51", "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"};
    private static final String TAG = "voice-model";

    interface Progress { void update(String text); }

    /**
     * The one shared model folder for the whole APK: the note side (dev.xduo.enote.SttEngine)
     * and the keyboard resolve this same directory, so a download or import serves both the
     * keyboard's microphone and the note voice memos — one engine, one copy of the 229 MB weights.
     *
     * 解析顺序（2026-12-12 改指路式）：
     *   1. Download/使用/SenseVoice-Small —— 公共规范位置，导入/下载/手动摆放都落这里，
     *      文件管理器可见，与端侧大模型的 Download/使用 约定一致；
     *   2. files/stt-sensevoice —— 历史私有副本，完整则一次性迁入公共目录（迁失败时继续用它）。
     * 两个都不在时返回公共目录（下载直接落在那里，不经过私有目录）。
     */
    public static synchronized File dir(Context c) {
        Context app = c.getApplicationContext();
        File pref = prefDir(app);
        if (pref != null && complete(pref)) return pref;
        File pub = new File(new File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "使用"), "SenseVoice-Small");
        if (complete(pub)) return pub;
        File legacy = new File(app.getFilesDir(), "stt-sensevoice");
        if (!complete(legacy)) return pub;
        try {
            moveInto(pub, legacy);
            if (complete(pub)) {
                Log.i(TAG, "SenseVoice 已从私有目录迁入 " + pub);
                return pub;
            }
        } catch (Throwable t) {
            Log.w(TAG, "SenseVoice 迁移失败，继续用私有副本: " + t);
        }
        return legacy;
    }

    private static final String PREF_KEY = "voice_model_dir";

    private static File prefDir(Context c) {
        String p = c.getSharedPreferences("settings", Context.MODE_PRIVATE).getString(PREF_KEY, "");
        return p.isEmpty() ? null : new File(p);
    }

    private static void savePref(Context c, File dir) {
        c.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString(PREF_KEY, dir.getAbsolutePath()).apply();
    }

    private static boolean complete(File d) {
        return new File(d, MODEL).length() == SIZES[0] && new File(d, TOKENS).length() == SIZES[1];
    }

    /** 整目录搬迁：逐文件先试 rename，跨挂载点时退化为流拷贝；成功后删旧目录。 */
    private static void moveInto(File target, File src) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("mkdirs " + parent);
        if (!target.isDirectory() && !target.mkdirs()) throw new IOException("mkdirs " + target);
        for (String name : FILES) {
            File from = new File(src, name), to = new File(target, name);
            if (!from.renameTo(to)) {
                try (InputStream in = new FileInputStream(from); FileOutputStream out = new FileOutputStream(to)) {
                    byte[] buf = new byte[1 << 20];
                    int n;
                    while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                    out.getFD().sync();
                }
                if (from.length() == to.length() && !from.delete()) Log.w(TAG, "旧副本删不掉: " + from);
            }
        }
        File leftovers = new File(src, "model.int8.onnx");
        if (!leftovers.exists() && src.listFiles() != null && src.listFiles().length == 0) src.delete();
    }

    public static boolean installed(Context c) {
        File d = dir(c);
        return new File(d, MODEL).length() == SIZES[0] && new File(d, TOKENS).length() == SIZES[1];
    }

    private static boolean downloading, importing;

    static synchronized boolean download(Context context, Progress progress) {
        if (downloading || importing) return false;
        if (installed(context)) { progress.update("模型已安装"); return true; }
        downloading = true;
        Context app = context.getApplicationContext();
        new Thread(() -> {
            /* 暂存目录放在目标旁边：同目录 rename 原子，跨挂载点也不会半路断流。 */
            File target0 = dir(app);
            File tmp = new File(target0.getParentFile(), target0.getName() + "-down");
            try {
                deleteTree(tmp);
                if (!tmp.isDirectory() && !tmp.mkdirs()) throw new IOException("无法创建下载目录");
                for (int i = 0; i < FILES.length; i++) downloadFile(tmp, i, progress);
                File target = dir(app);
                if (target.exists()) {
                    for (String name : FILES) new File(target, name).delete();
                    if (!target.delete()) throw new IOException("无法替换旧模型");
                }
                if (!tmp.renameTo(target)) throw new IOException("无法发布模型");
                progress.update("模型已校验并安装");
            } catch (Exception e) {
                progress.update("下载失败，可重试：" + e.getMessage());
            } finally {
                synchronized (VoiceModel.class) { downloading = false; }
            }
        }, "voice-download").start();
        return true;
    }

    /** Clipboard payload: the two pinned file links plus what to do with them afterwards. */
    static String linkText() {
        return "懒得敲 · 语音识别模型（SenseVoice-Small int8，约 239 MB）\n"
                + BASE + MODEL + "\n"
                + BASE + TOKENS + "\n"
                + "在浏览器下载两个文件、放在同一文件夹，回到设置页点「从本地导入语音模型」；导入只告诉 app 模型在哪，不复制第二份。";
    }

    /**
     * 指路式导入（2026-12-12）：把选择器选中的目录换成真实路径，校验两个文件的尺寸与
     * 固定 SHA 后存路径，不复制。选择器给不出主存储路径时返回 false。
     */
    public static boolean importTree(Context context, Uri tree, Progress progress) {
        synchronized (VoiceModel.class) {
            if (downloading || importing) return false;
            importing = true;
        }
        try {
            File picked = DocumentFolder.of(context, tree).path();
            if (picked == null || !picked.isDirectory()) return false;
            for (int i = 0; i < FILES.length; i++) {
                File file = new File(picked, FILES[i]);
                if (progress != null) progress.update("正在校验 " + FILES[i]);
                if (file.length() != SIZES[i] || !HASHES[i].equals(hash(file))) return false;
            }
            savePref(context, picked);
            return true;
        } finally {
            synchronized (VoiceModel.class) { importing = false; }
        }
    }

    private static String hash(File file) {
        try (InputStream in = new FileInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[1 << 20];
            int read;
            while ((read = in.read(buffer)) > 0) digest.update(buffer, 0, read);
            StringBuilder hex = new StringBuilder();
            for (byte b : digest.digest()) hex.append(String.format(java.util.Locale.US, "%02x", b & 255));
            return hex.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static void deleteTree(File file) {
        if (file == null) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        file.delete();
    }

    private static void downloadFile(File dir, int index, Progress progress) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(BASE + FILES[index]).openConnection();
        c.setConnectTimeout(20000); c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(false);
        // Follow only HTTPS redirects (Hugging Face uses a CDN for large weights).
        for (int n = 0; ; n++) {
            int code = c.getResponseCode();
            if (code >= 300 && code < 400 && n < 8) {
                URL next = new URL(c.getURL(), c.getHeaderField("Location"));
                c.disconnect();
                if (!"https".equals(next.getProtocol())) throw new IOException("拒绝非 HTTPS 重定向");
                c = (HttpURLConnection) next.openConnection(); c.setConnectTimeout(20000); c.setReadTimeout(30000); c.setInstanceFollowRedirects(false);
                continue;
            }
            if (code != 200) throw new IOException("HTTP " + code);
            break;
        }
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            long count = 0, last = 0;
            try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(new File(dir, FILES[index]))) {
                byte[] buf = new byte[65536]; int n;
                while ((n = in.read(buf)) != -1) {
                    count += n; if (count > SIZES[index]) throw new IOException("文件过大");
                    hash.update(buf, 0, n); out.write(buf, 0, n);
                    long now = android.os.SystemClock.elapsedRealtime();
                    if (now - last > 500) { progress.update("下载 " + FILES[index] + " " + count * 100 / SIZES[index] + "%"); last = now; }
                }
                out.getFD().sync();
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : hash.digest()) hex.append(String.format(java.util.Locale.US, "%02x", b & 255));
            if (count != SIZES[index] || !HASHES[index].equals(hex.toString())) throw new IOException("文件校验失败");
        } finally { c.disconnect(); }
    }
}
