package dev.xduo.enote;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;

/**
 * 离线 OCR 的唯一入口：业务代码一律调这里，不直接抓 PaddleOcr。vivo 内置引擎已删
 * （2026-12-12），{@code ocrEngine} 键留给老配置文件读取兼容，不再影响行为。
 *
 * <p>为什么读文件而不是等 Java 推送：Go 那侧才是 settings.json 的主人（写盘、规范化都在
 * 它那里），Java 只要读得到就行——Theme.loadMode 早就这么干了。这里再叠一层
 * 「mtime+size 没变就用上次结果」的缓存：一张图片一次 OCR，没必要每张都解析 JSON。
 */
final class OcrRouter {
    static final String TAG = "enote-ocr";

    /** 与 OcrHelper.Out 同构的返回值：paddle 那侧多出来的 det/rec 耗时不进这里。 */
    public static class Out {
        public String text = "";
        public long ms;
        public int lines;
        public String error = "";
        /** 实际干活的引擎，页面/日志用。 */
        public String engine = "";
    }

    private OcrRouter() {}

    /** 设置页选了 paddle 时用哪一个引擎：导入目录优先，否则用 APK 内置的那套。 */
    private static PaddleOcr pick(Context c) {
        String dir = modelDir(c);
        File d = dir == null || dir.isEmpty() ? null : new File(dir);
        return d != null && d.isDirectory()
                ? PaddleOcr.forDir(c, d)
                : PaddleOcr.get(c, PaddleOcr.defaultVariant());
    }

    /** 导入的模型目录（空 = 用 APK 内置 assets/paddle/&lt;variant&gt;）。 */
    /** 设置页里的模型目录（对包外可见：日志/自检 hook 要用同一个来源）。 */
    public static synchronized String modelDir(Context c) {
        return settings(c).optString("ocrModelDir", "");
    }

    /** 设置页导入模型之后调：丢掉缓存，下一次 OCR 重新读 settings.json。 */
    static void invalidate(Context c) { cached = null; cachedMtime = -1; cachedSize = -1; }

    private static long cachedKey = Long.MIN_VALUE;
    private static long cachedMtime = -1;
    private static long cachedSize = -1;
    private static JSONObject cached;

    private static synchronized JSONObject settings(Context c) {
        File f = new File(c.getFilesDir(), "enote/settings.json");
        long mtime = f.lastModified();
        long size = f.length();
        if (cached != null && mtime == cachedMtime && size == cachedSize) return cached;
        JSONObject o = new JSONObject();
        try (java.io.InputStream in = new java.io.FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int n = 0;
            while (n < b.length) {
                int k = in.read(b, n, b.length - n);
                if (k <= 0) break;
                n += k;
            }
            o = new org.json.JSONObject(new String(b, 0, n, "UTF-8"));
        } catch (Throwable t) {
            Log.w(TAG, "settings.json 读不出来，按内置模型跑: " + t);
        }
        cached = o;
        cachedMtime = mtime;
        cachedSize = size;
        return o;
    }

    /**
     * 阻塞式识别一个文件，只能在非主线程调（PaddleOcr 内部是单线程 executor）。
     */
    /**
     * 开机预热：把引擎先拉起来（引擎信息也在这时上报给 Go）。
     */
    public static void warmUp(final Context c) {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    pick(c).preload();
                } catch (Throwable t) {
                    Log.w(TAG, "ocr 预热失败: " + t);
                }
            }
        }, "ocr-warmup").start();
    }

    public static Out recognizeFile(Context c, String path) {
        PaddleOcr p = pick(c);
        PaddleOcr.Out po = p.recognizeFile(path);
        Out o = new Out();
        o.text = po.text;
        o.ms = po.ms;
        o.lines = po.lines;
        o.error = po.error;
        o.engine = "paddle/" + p.variantName();
        return o;
    }
}
