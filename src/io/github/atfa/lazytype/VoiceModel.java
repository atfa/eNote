package io.github.atfa.lazytype;

import android.content.Context;
import android.net.Uri;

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
final class VoiceModel {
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

    interface Progress { void update(String text); }

    /**
     * The one shared model folder for the whole APK: the note side (dev.xduo.enote.SttEngine)
     * resolves the same directory with the same pinned SHA-256 / sizes, so a download or import
     * here serves both the keyboard's microphone and the note voice memos — one engine,
     * one copy of the 229 MB weights. (It used to be sensevoice-v1, a second copy.)
     */
    static File dir(Context c) { return new File(c.getFilesDir(), "stt-sensevoice"); }

    static boolean installed(Context c) {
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
            File tmp = new File(app.getFilesDir(), "sensevoice-download");
            try {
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
                + "在浏览器下载两个文件、放在同一文件夹，回到设置页点「从本地导入语音模型」。";
    }

    /**
     * Copies the two files from the picked folder, verifies the pinned hashes, then swaps the model in.
     * Runs on a background thread; the class lock is only taken to flip the busy flag.
     */
    static boolean importTree(Context context, Uri tree, Progress progress) {
        synchronized (VoiceModel.class) {
            if (downloading || importing) return false;
            importing = true;
        }
        try {
            DocumentFolder folder = DocumentFolder.of(context, tree);
            Map<String, Uri> files;
            try {
                files = folder.files();
            } catch (IOException | RuntimeException e) {
                return false;
            }
            Uri model = files.get(MODEL), tokens = files.get(TOKENS);
            if (model == null || tokens == null) return false;
            File tmp = new File(context.getFilesDir(), "sensevoice-import");
            deleteTree(tmp);
            if (!tmp.mkdirs()) return false;
            if (!folder.copy(model, new File(tmp, MODEL), (name, copied) -> {
                if (progress != null) progress.update("正在复制 " + name + "（" + (copied / (1024 * 1024)) + " MB）");
            })) {
                deleteTree(tmp);
                return false;
            }
            if (!folder.copy(tokens, new File(tmp, TOKENS), (name, copied) -> {
                if (progress != null) progress.update("正在复制 " + name + "（" + (copied / (1024 * 1024)) + " MB）");
            })) {
                deleteTree(tmp);
                return false;
            }
            for (int i = 0; i < FILES.length; i++) {
                if (progress != null) progress.update("正在校验 " + FILES[i]);
                File file = new File(tmp, FILES[i]);
                if (file.length() != SIZES[i] || !HASHES[i].equals(hash(file))) {
                    deleteTree(tmp);
                    return false;
                }
            }
            File target = dir(context);
            if (target.exists()) {
                deleteTree(target);
                if (!target.delete()) { deleteTree(tmp); return false; }
            }
            if (!tmp.renameTo(target)) { deleteTree(tmp); return false; }
            if (progress != null) progress.update("语音模型已导入并通过校验");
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
