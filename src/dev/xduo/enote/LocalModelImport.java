package dev.xduo.enote;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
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
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 通过系统文件选择器授权读取模型文件夹，无需共享存储权限。
 * 后台复制到应用私有目录后，设置页通知 Go 准备模型；测试或首次解析时加载。
 */
final class LocalModelImport {
    static final String TAG = "enote";

    /**
     * 引擎真正要读的文件：config.json 指名模型与权重，llm_config.json 是结构，权重文件是数字。
     * 导出附带的其它文件一律可选——0.8B 导出带 llm.mnn.json 和 tokenizer.txt，新导出
     * （Download/qwen-pocket）不带 llm.mnn.json、分词器只给二进制的 tokenizer.mtok，
     * 所以固定文件清单会静默拒掉一批完全可用的下载。
     */
    private static final String[] REQUIRED = {
            "config.json", "llm_config.json", "llm.mnn", "llm.mnn.weight"
    };
    /** 各导出不一样：有的给 tokenizer.txt，新导出只给 tokenizer.mtok（二进制 .mtok 格式）。 */
    private static final String[] TOKENIZERS = {"tokenizer.txt", "tokenizer.mtok"};
    /** 附属导出元数据：有就一起复制，缺了不影响加载。 */
    private static final String[] OPTIONAL = {"llm.mnn.json", "export_args.json"};

    /**
     * 半下载完成的门槛，不是某一个导出的大小：0.8B 4-bit 是 470 MB，而
     * qwen-pocket 这类新导出只有 171 MB，低于这个数基本就是没下完。
     */
    private static final long WEIGHT_MIN = 100_000_000L;

    /** 缺哪个就说哪个，而不是把整个文件夹归罪。 */
    static List<String> missing(Set<String> have) {
        List<String> lack = new ArrayList<String>();
        for (String name : REQUIRED) if (!have.contains(name)) lack.add(name);
        for (String name : TOKENIZERS) {
            if (have.contains(name)) return lack;
        }
        lack.add("tokenizer.txt 或 tokenizer.mtok");
        return lack;
    }

    private static String join(List<String> names) {
        StringBuilder b = new StringBuilder();
        for (String name : names) {
            if (b.length() > 0) b.append('、');
            b.append(name);
        }
        return b.toString();
    }

    // 进度字段全部 volatile：后台线程写，JS 轮询的 UI 线程读（和 SttHelper 的下载进度同款）。
    static volatile String state = "idle";   // idle | picking | copying | done | failed
    static volatile long done = 0;
    static volatile long total = 0;
    static volatile String error = "";
    /** 选定目录：能按路径直读时就是用户选的那个目录（不再复制第二份权重）。 */
    static volatile String dir = "";
    /** 是否跳过了复制——设置页据此说明「直接用了这份模型」。 */
    static volatile boolean inPlace = false;
    private LocalModelImport() {}

    // 同步公布 picking，再切到主线程；JS 轮询不会读到上一次的 done。
    static synchronized void pick(final Activity activity) {
        if ("picking".equals(state) || "copying".equals(state)) return;
        done = 0;
        total = 0;
        error = "";
        dir = "";
        inPlace = false;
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
                    // 用户已经把模型下在 Download 里了：能按路径读就直读，不再复制第二份权重。
                    // 没有全文件访问权限（或那个目录不在共享存储上）时才回到复制。
                    File direct = readableFolder(context.getContentResolver(), treeUri);
                    if (direct != null) {
                        dir = direct.getAbsolutePath();
                        inPlace = true;
                        File weight = new File(direct, "llm.mnn.weight");
                        done = weight.length();
                        total = done;
                        Log.i(TAG, "model import: 直接使用 " + dir);
                        state = "done";
                        return;
                    }
                    File parent = new File(new File(context.getFilesDir(), "enote"), "llm");
                    if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("无法创建模型存储目录");
                    File out = new File(parent, "saf-import");
                    copyAndPublish(context.getContentResolver(), treeUri, parent, out);
                    dir = out.getAbsolutePath();
                    inPlace = false;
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
            o.put("dir", dir);
            o.put("inPlace", inPlace);
        } catch (Throwable ignored) { }
        return o.toString();
    }

    // ------------------------------------------------------------ 直读 vs 复制

    /**
     * 把选择器给的 tree URI 还原成本地目录：能过门禁且每个文件都读得动时返回它，
     * 否则返回 null（调用方退回复制）。判据就是复制那套，所以「能直读」和
     * 「复制后能用」不会分岁。
     */
    private static File readableFolder(ContentResolver cr, Uri tree) {
        File folder = localPath(tree);
        if (folder == null || !folder.isDirectory() || !folder.canRead()) return null;
        String[] names = folder.list();
        if (names == null) return null;
        Set<String> have = new HashSet<String>(Arrays.asList(names));
        if (!missing(have).isEmpty()) return null;
        for (String name : names) {
            if (!new File(folder, name).canRead()) return null;
        }
        File weight = new File(folder, "llm.mnn.weight");
        return weight.length() >= WEIGHT_MIN ? folder : null;
    }

    /**
     * 外部存储的 tree documentId 形如 {@code primary:Download/qwen-pocket}，主卷根就是
     * Environment.getExternalStorageDirectory()。其它 provider（例如自己的文件管理器）给不出
     * 可直读的路径，返回 null 让调用方去复制。
     */
    private static File localPath(Uri tree) {
        String docId;
        try {
            docId = DocumentsContract.getTreeDocumentId(tree);
        } catch (RuntimeException e) {
            Log.w(TAG, "tree documentId unavailable", e);
            return null;
        }
        if (docId == null) return null;
        int colon = docId.indexOf(':');
        if (colon < 0) return null;
        String volume = docId.substring(0, colon);
        String rest = docId.substring(colon + 1);
        if (!"primary".equals(volume) || rest.isEmpty()) return null;
        File root = Environment.getExternalStorageDirectory();
        File folder = root == null ? null : new File(root, rest);
        return folder != null && folder.isDirectory() ? folder : null;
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
        List<String> lack = missing(byName.keySet());
        if (!lack.isEmpty()) {
            throw new IOException("模型文件夹缺少 " + join(lack)
                    + "：请选模型子目录本身（例如 Download/qwen-pocket）");
        }

        List<Item> wanted = new ArrayList<Item>();
        for (String name : REQUIRED) wanted.add(byName.get(name));
        for (String name : TOKENIZERS) {
            if (byName.containsKey(name)) { wanted.add(byName.get(name)); break; }
        }
        // 导出附带的元数据有就一起复制（不进必需清单，缺了不影响加载）。
        for (String name : OPTIONAL) {
            Item item = byName.get(name);
            if (item != null) wanted.add(item);
        }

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
        // 复制完再校一次大小：上面按 DocumentsContract 报的大小估算，真写入可能短一截。
        long weight = new File(out, "llm.mnn.weight").length();
        if (weight < WEIGHT_MIN) {
            throw new IOException("llm.mnn.weight 只有 " + (weight / (1024 * 1024)) + " MB，像是没下载完整");
        }
        Log.i(TAG, "model import: copied " + wanted.size() + " files, " + done + " bytes -> " + out);
    }
}
