package dev.xduo.enote;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 通过系统文件选择器授权读取模型文件夹，无需共享存储权限。
 * 后台复制到应用私有目录后，设置页通知 Go 准备模型；测试或首次解析时加载。
 */
final class LocalModelImport {
    static final String TAG = "enote";

    /** 引擎运行时必须一起出现的文件；tokenizer 两份二选一。 */
    private static final String[] REQUIRED = {
            "config.json", "llm_config.json", "llm.mnn", "llm.mnn.json", "llm.mnn.weight"
    };
    private static final String[] TOKENIZERS = {"tokenizer.txt", "tokenizer.mtok"};

    // 进度字段全部 volatile：后台线程写，JS 轮询的 UI 线程读（和 SttHelper 的下载进度同款）。
    static volatile String state = "idle";   // idle | picking | cancelled | copying | done | failed
    static volatile long done = 0;
    static volatile long total = 0;
    static volatile String error = "";
    private LocalModelImport() {}

    // 同步公布 picking，再切到主线程；JS 轮询不会读到上一次的 done。
    static synchronized void pick(final Activity activity) {
        if ("picking".equals(state) || "copying".equals(state)) return;
        done = 0;
        total = 0;
        error = "";
        if (activity == null) {
            error = "请回到 eNote 设置页重新选择模型文件夹";
            state = "failed";
            return;
        }
        state = "picking";
        activity.runOnUiThread(new Runnable() {
            @Override public void run() { openPicker(activity); }
        });
    }

    private static void openPicker(Activity activity) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            error = "请回到 eNote 设置页重新选择模型文件夹";
            state = "failed";
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        // Download 可以浏览但 Android 11+ 不允许授权其根目录，必须进入模型子目录。
        intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents", "primary:Download"));
        try {
            activity.startActivityForResult(intent, MainActivity.REQ_MODEL_TREE);
        } catch (RuntimeException e) {
            Log.w(TAG, "model folder picker unavailable", e);
            error = "无法打开系统文件选择器，请稍后重试";
            state = "failed";
        }
    }

    static void cancel() {
        if ("picking".equals(state)) state = "cancelled";
    }

    /** 选择器返回后调用：treeUri 为用户选中的目录。 */
    static void start(final Activity activity, final Uri treeUri) {
        if (treeUri == null || !DocumentsContract.isTreeUri(treeUri)) {
            error = "没有拿到文件夹授权，请进入 Download 内的模型子目录后确认";
            state = "failed";
            return;
        }
        if ("copying".equals(state)) return;
        state = "copying";
        final Context context = activity.getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    File parent = new File(new File(context.getFilesDir(), "enote"), "llm");
                    if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("无法创建模型存储目录");
                    File out = new File(parent, "saf-import");
                    copyAndPublish(context.getContentResolver(), treeUri, parent, out);
                    state = "done";
                } catch (Throwable t) {
                    Log.w(TAG, "model import failed", t);
                    error = String.valueOf(t.getMessage() == null ? t : t.getMessage());
                    state = "failed";
                }
            }
        }, "model-import").start();
    }

    static String stateJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("state", state);
            o.put("done", done);
            o.put("total", total);
            o.put("error", error);
        } catch (Throwable ignored) { }
        return o.toString();
    }

    // ---------------------------------------------------------------- 复制

    /** 一个目录项：显示名 + 内容 URI + 大小。 */
    private static final class Item {
        String name;
        String mime;
        Uri uri;
        long size;
    }

    private static Map<String, Item> list(ContentResolver cr, Uri tree) throws IOException {
        Map<String, Item> items = new HashMap<String, Item>();
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(
                tree, DocumentsContract.getTreeDocumentId(tree));
        try (Cursor c = cr.query(children, new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE}, null, null, null)) {
            if (c == null) throw new IOException("无法读取所选目录，请重新选择模型文件夹");
            while (c.moveToNext()) {
                Item item = new Item();
                String id = c.getString(0);
                item.name = c.getString(1);
                item.size = c.isNull(3) ? -1 : c.getLong(3);
                item.uri = DocumentsContract.buildDocumentUriUsingTree(tree, id);
                item.mime = c.getString(2);
                if (!DocumentsContract.Document.MIME_TYPE_DIR.equals(item.mime)) items.put(item.name, item);
            }
        }
        return items;
    }

    private static String folderName(ContentResolver cr, Uri tree) {
        Uri folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        try (Cursor c = cr.query(folder, new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
        } catch (RuntimeException e) {
            Log.w(TAG, "could not read model folder name", e);
        }
        return "已导入";
    }

    // 复制到临时目录；取消、空间不足或文件损坏都不截断上一次已导入的权重。
    private static void copyAndPublish(ContentResolver cr, Uri picked, File parent, File out) throws Exception {
        File staging = Files.createTempDirectory(parent.toPath(), ".saf-copy-").toFile();
        File previous = new File(parent, ".saf-previous");
        try {
            copyAll(cr, picked, staging);
            Files.write(new File(staging, ".model-name").toPath(), folderName(cr, picked).getBytes(StandardCharsets.UTF_8));
            if (previous.exists() && !out.exists() && !previous.renameTo(out)) {
                throw new IOException("无法恢复上一次导入的模型");
            }
            clear(previous);
            if (out.exists() && !out.renameTo(previous)) throw new IOException("无法替换已导入的模型");
            if (!staging.renameTo(out)) {
                if (previous.exists()) previous.renameTo(out);
                throw new IOException("无法保存已复制的模型");
            }
            clear(previous);
        } finally {
            clear(staging);
        }
    }

    private static void clear(File folder) {
        File[] files = folder.listFiles();
        if (files != null) for (File file : files) file.delete();
        folder.delete();
    }

    private static void copyAll(ContentResolver cr, Uri picked, File out) throws Exception {
        Map<String, Item> byName = list(cr, picked);
        if (!byName.containsKey("llm_config.json")) {
            throw new IOException("找不到 llm_config.json：请选模型子目录本身（例如 Download/lazytype-polish）");
        }

        List<Item> wanted = new ArrayList<Item>();
        for (String name : REQUIRED) {
            Item item = byName.get(name);
            if (item == null) throw new IllegalStateException("模型文件夹缺少 " + name);
            wanted.add(item);
        }
        Item tokenizer = null;
        for (String name : TOKENIZERS) {
            if (byName.containsKey(name)) { tokenizer = byName.get(name); break; }
        }
        if (tokenizer == null) throw new IllegalStateException("模型文件夹缺少 tokenizer.txt / tokenizer.mtok");
        wanted.add(tokenizer);

        long sum = 0;
        for (Item item : wanted) if (item.size > 0) sum += item.size;
        total = sum;

        if (sum > out.getUsableSpace()) throw new IOException("应用存储空间不足，无法复制模型");

        done = 0;
        byte[] buf = new byte[1 << 20];
        for (Item item : wanted) {
            long count = 0;
            try (InputStream in = cr.openInputStream(item.uri)) {
                if (in == null) throw new IOException("打不开 " + item.name);
                try (FileOutputStream os = new FileOutputStream(new File(out, item.name))) {
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        os.write(buf, 0, n);
                        done += n;
                        count += n;
                    }
                }
            }
            if (count == 0 || (item.size >= 0 && item.size != count)) {
                throw new IOException(item.name + " 为空或复制不完整，请检查原文件和可用空间");
            }
        }
        Log.i(TAG, "model import: copied " + wanted.size() + " files, " + done + " bytes -> " + out);
    }
}
