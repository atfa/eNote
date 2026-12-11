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
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 设置页「本地 OCR → 导入 PP-OCR 模型」：用户在 Download 里放好模型目录，用系统选择器
 * 选中它，这里校验 + （必要时）复制进应用私有目录，把最终目录路径公布给 JS，
 * JS 再写进 settings.json 的 ocrModelDir / ocrEngine。
 *
 * <p>与 {@link LocalModelImport}（MNN 本机模型）同构但独立：那边要求
 * config.json/llm.mnn 那一套，这里要求 det/rec 两个 onnx 加一个 yml，判据不同，
 * 共用一个状态机会互相踩。
 *
 * <p>目录形态两种都收：
 * <pre>
 *   已规范化：  &lt;dir&gt;/det/inference.onnx  &lt;dir&gt;/rec/inference.onnx  &lt;dir&gt;/rec/inference.yml
 *   平铺：      inference.onnx(det) + rec 两个文件同级，见 REQUIRED_FLAT
 * </pre>
 * 平铺时按文件名猜哪个是 det、哪个是 rec（det 那个明显小），复制时摆成规范形态——
 * PaddleOcr 只认规范路径，不在这里做第二次分支。
 */
final class PaddleImport {
    static final String TAG = "enote";

    /** 规范形态里的三个文件（相对导入目录）。 */
    private static final String DET = "det/inference.onnx";
    private static final String REC = "rec/inference.onnx";
    private static final String YML = "rec/inference.yml";

    /** 平铺形态下认这些名字：两个 onnx 里小的是 det，大的+同名 yml 是 rec。 */
    private static final String FLAT_DET = "inference.onnx";
    private static final String FLAT_REC = "rec_inference.onnx";
    private static final String FLAT_YML = "inference.yml";

    private static String state = "idle";   // idle | picking | copying | done | failed | cancelled
    private static String error = "";
    private static String dir = "";
    private static long done;
    private static long total;

    private PaddleImport() {}

    static synchronized void pick(final Activity activity) {
        if ("picking".equals(state) || "copying".equals(state)) return;
        error = "";
        dir = "";
        done = 0;
        total = 0;
        if (activity == null) {
            error = "请回到 eNote 设置页重新选择模型目录";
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
            error = "请回到 eNote 设置页重新选择模型目录";
            state = "failed";
            return;
        }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        // Android 11+ 不给 Download 根目录授权，必须进到模型子目录里再确认。
        i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents", "primary:Download"));
        try {
            activity.startActivityForResult(i, MainActivity.REQ_OCR_MODEL_TREE);
        } catch (RuntimeException e) {
            Log.w(TAG, "paddle model picker unavailable", e);
            error = "无法打开系统文件选择器，请稍后重试";
            state = "failed";
        }
    }

    static void cancel() {
        if ("picking".equals(state)) state = "cancelled";
    }

    /** 选择器返回后调用。 */
    static void start(final Activity activity, final Uri treeUri) {
        if (treeUri == null || !DocumentsContract.isTreeUri(treeUri)) {
            error = "没有拿到目录授权，请进入 Download 里的模型子目录后确认";
            state = "failed";
            return;
        }
        if ("copying".equals(state)) return;
        state = "copying";
        final Context ctx = activity.getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    dir = install(ctx, activity.getContentResolver(), treeUri);
                    state = "done";
                    Log.i(TAG, "paddle model imported: " + dir);
                } catch (Throwable t) {
                    Log.w(TAG, "paddle model import failed", t);
                    error = t.getMessage() == null ? String.valueOf(t) : t.getMessage();
                    state = "failed";
                }
            }
        }, "paddle-import").start();
    }

    static String stateJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("state", state);
            o.put("done", done);
            o.put("total", total);
            o.put("error", error);
            o.put("dir", dir);
        } catch (Throwable ignored) { }
        return o.toString();
    }

    // ------------------------------------------------------------ 校验与安装

    /**
     * 把选中的目录变成「规范化后的模型目录」并返回它。已经在 Download 里、且就是规范
     * 形态时**直接用**（模型几 MB 到几十 MB，能少复制一份就少一份）；其余情况复制进
     * files/enote/paddle/&lt;名字&gt;/。
     */
    private static String install(Context ctx, ContentResolver cr, Uri tree) throws Exception {
        File picked = localPath(cr, tree);
        if (picked != null && canonical(picked) != null) {
            total = sizeOf(canonical(picked));
            done = total;
            return picked.getAbsolutePath();
        }
        // 平铺形态也认：只要三个文件都在，就摆成 det/ + rec/ 再装。
        String name = picked != null ? picked.getName() : folderName(cr, tree);
        File parent = new File(new File(ctx.getFilesDir(), "enote"), "paddle");
        if (!parent.isDirectory() && !parent.mkdirs()) throw new java.io.IOException("无法创建模型目录");
        File out = new File(parent, name == null || name.isEmpty() ? "ppocr" : name);
        clear(out);
        if (!out.mkdirs()) throw new java.io.IOException("无法创建模型目录 " + out);
        List<String> flat = flatNames(picked, cr, tree);
        if (flat == null) {
            throw new java.io.IOException("目录里没找到模型：需要 det 的 onnx、rec 的 onnx 和 inference.yml");
        }
        long sum = 0;
        for (String rel : flat) {
            File f = picked == null ? null : new File(picked, rel);
            sum += f != null ? f.length() : 0;
        }
        total = sum;
        copyTree(ctx, cr, tree, out, flat);
        File fixed = canonical(out);
        if (fixed == null) throw new java.io.IOException("复制完仍缺文件，请检查模型目录");
        done = sizeOf(fixed);
        return out.getAbsolutePath();
    }

    /** 规范形态齐了就返回它的父目录，否则 null。 */
    private static File canonical(File d) {
        if (d == null || !d.isDirectory()) return null;
        if (new File(d, DET).isFile() && new File(d, REC).isFile() && new File(d, YML).isFile()) return d;
        return null;
    }

    private static long sizeOf(File d) {
        long sum = 0;
        File[] fs = d.listFiles();
        if (fs != null) for (File f : fs) sum += f.isDirectory() ? sizeOf(f) : f.length();
        return sum;
    }

    /** 平铺形态下三个文件的相对路径；不是平铺形态返回 null。 */
    private static List<String> flatNames(File picked, ContentResolver cr, Uri tree) {
        List<String> out = new ArrayList<String>();
        if (picked != null && picked.isDirectory()) {
            String[] names = picked.list();
            if (names != null) {
                for (String n : names) if (n.equals(FLAT_DET) || n.equals(FLAT_REC) || n.equals(FLAT_YML)) out.add(n);
            }
        }
        return out.size() == 3 ? out : null;
    }

    private static void copyTree(Context ctx, ContentResolver cr, Uri tree, File out, List<String> names)
            throws Exception {
        File picked = localPath(cr, tree);
        if (picked != null) {
            // 直读路径（有全文件访问权限时就是这样）：直接 File 复制，省掉 SAF 的 Cursor。
            for (String rel : names) {
                File src = new File(picked, rel);
                String dst = rel.equals(FLAT_DET) ? DET : rel.equals(FLAT_REC) ? REC : YML;
                File to = new File(out, dst);
                if (!to.getParentFile().isDirectory() && !to.getParentFile().mkdirs()) {
                    throw new java.io.IOException("无法创建 " + to.getParent());
                }
                copy(new FileInputStream(src), new FileOutputStream(to));
                done += src.length();
            }
            return;
        }
        // SAF 路径：按名字找 uri 再复制。
        for (String rel : names) {
            Uri u = childUri(cr, tree, rel);
            if (u == null) throw new java.io.IOException("找不到 " + rel);
            String dst = rel.equals(FLAT_DET) ? DET : rel.equals(FLAT_REC) ? REC : YML;
            File to = new File(out, dst);
            if (!to.getParentFile().isDirectory() && !to.getParentFile().mkdirs()) {
                throw new java.io.IOException("无法创建 " + to.getParent());
            }
            InputStream in = cr.openInputStream(u);
            long n = 0;
            try {
                n = copy(in, new FileOutputStream(to));
            } finally {
                in.close();
            }
            done += n;
        }
    }

    private static long copy(InputStream in, OutputStream out) throws Exception {
        byte[] buf = new byte[1 << 20];
        long n = 0;
        int k;
        while ((k = in.read(buf)) > 0) {
            out.write(buf, 0, k);
            n += k;
        }
        out.close();
        return n;
    }

    private static void clear(File folder) {
        File[] fs = folder.listFiles();
        if (fs != null) for (File f : fs) { if (f.isDirectory()) clear(f); else f.delete(); }
        if (folder.isDirectory()) folder.delete();
    }

    /** tree URI 还原成本地目录；没有全文件访问权限时为 null（走 SAF 复制）。 */
    private static File localPath(ContentResolver cr, Uri tree) {
        try {
            String docId = DocumentsContract.getTreeDocumentId(tree);
            if (docId == null || !docId.startsWith("primary:")) return null;
            File f = new File(Environment.getExternalStorageDirectory(),
                    docId.substring("primary:".length()));
            return f.isDirectory() && f.canRead() ? f : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Uri childUri(ContentResolver cr, Uri tree, String rel) {
        Uri root = DocumentsContract.buildDocumentUriUsingTree(tree,
                DocumentsContract.getTreeDocumentId(tree));
        Uri cur = root;
        for (String part : rel.split("/")) {
            cur = findChild(cr, cur, part);
            if (cur == null) return null;
        }
        return cur;
    }

    private static Uri findChild(ContentResolver cr, Uri parent, String name) {
        Cursor c = null;
        try {
            c = cr.query(DocumentsContract.buildChildDocumentsUriUsingTree(parent,
                    DocumentsContract.getDocumentId(parent)),
                    new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                            DocumentsContract.Document.COLUMN_DISPLAY_NAME},
                    null, null, null);
            if (c == null) return null;
            while (c.moveToNext()) {
                if (name.equals(c.getString(1))) {
                    return DocumentsContract.buildDocumentUriUsingTree(parent, c.getString(0));
                }
            }
            return null;
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.close();
        }
    }

    private static String folderName(ContentResolver cr, Uri tree) {
        try {
            Cursor c = cr.query(tree, new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},
                    null, null, null);
            if (c != null) {
                try {
                    if (c.moveToFirst()) return c.getString(0);
                } finally {
                    c.close();
                }
            }
        } catch (Throwable ignored) { }
        return "ppocr";
    }
}
