package dev.xduo.enote;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.Log;

import com.paddle.ocr.EngineConfig;
import com.paddle.ocr.PaddleOCRConfig;
import com.paddle.ocr.engine.OCREngine;
import com.paddle.ocr.engine.OCREngineResult;
import com.paddle.ocr.model.OCRResult;
import com.paddle.ocr.util.OpenCVUtils;

import java.util.HashMap;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * The PaddleOCR side of the OCR comparison: same contract as {@link OcrHelper} (one file in,
 * text + timings out) but backed by ppocr-sdk (ONNX Runtime + OpenCV) instead of vivo's
 * native engine.
 *
 * Why this exists next to OcrHelper and not inside it: vivo stays the fast option and the
 * headless bench hook ({@code --es hook ocrbench}) runs the same image through both.
 *
 * 模型放在 assets/paddle/&lt;variant&gt;/{det,rec}/ 下，SDK 用 AssetManager 读，所以这里递下去
 * 的是 asset 路径而不是文件路径（导入的目录才走绝对路径，见 {@link #model}）。
 *
 * 换模型不需要改代码：SDK 只吃 det/rec 两个 onnx 加一个 yml，通道数 / 字典 / 输入尺寸
 * 全在模型自己的文件里。这里的 variant 只是「APK 自带哪一套」的打包标签。
 */
public class PaddleOcr {
    /**
     * APK 自带的模型集（assets/paddle/&lt;variant&gt;/ 必须同名存在）。只剩 small：32 张截图
     * 实测 tiny 认字更多一点，但用户拿真实截图比下来是 small 更准；tiny 那 5.45 MB 换不回
     * 一个不会用的开关，就删了。别的 PP-OCRv6 导出不必进这里——设置页导入目录即可。
     */
    public static final String[] VARIANTS = {"small"};

    public static class Out {
        public String text = "";
        public long ms;          // whole pipeline, as the SDK measures it
        public int lines;
        public long detMs;       // detection stage
        public long recMs;       // recognition stage
        public long coldMs;      // model load (first run only, 0 afterwards)
        public int detShapeW;
        public int detShapeH;
        public String error = "";
    }

    /**
     * 一个模型集一份引擎：每份持有两个 ORT session，不能共享。key 要么是 asset
     * variant（内置的 "small"），要么是 "dir:" + 导入目录的绝对路径。
     */
    private static final HashMap<String, PaddleOcr> ENGINES = new HashMap<String, PaddleOcr>();

    /** APK 内置模型：跟着安装包走，用户没导过东西时用它。 */
    public static String defaultVariant() { return VARIANTS[0]; }

    static synchronized PaddleOcr get(Context c, String variant) {
        return engineFor(c, variant, null);
    }

    /**
     * 设置页从 Download 导入的模型目录：SDK 已被打过补丁，路径以 / 开头就当文件读
     * （见 tools/paddle/build-sdk.sh），所以这里把绝对路径直接递下去。
     */
    static synchronized PaddleOcr forDir(Context c, java.io.File dir) {
        return engineFor(c, dir.getName(), dir);
    }

    private static synchronized PaddleOcr engineFor(Context c, String variant, java.io.File dir) {
        String key = dir == null ? variant : "dir:" + dir.getAbsolutePath();
        PaddleOcr e = ENGINES.get(key);
        if (e == null) {
            e = new PaddleOcr(c.getApplicationContext(), variant, dir);
            ENGINES.put(key, e);
        }
        return e;
    }

    private final Context ctx;
    private final String variant;
    /** 非空 = 读这个目录而不是 assets；设置页导入的模型目录走这条。 */
    private final java.io.File modelDir;
    private final ExecutorService ex = Executors.newSingleThreadExecutor();
    private volatile OCREngine engine;
    private volatile String info = "未初始化";
    private volatile long coldMs;

    private PaddleOcr(Context ctx, String variant, java.io.File modelDir) {
        this.ctx = ctx;
        this.variant = variant;
        this.modelDir = modelDir;
        // 未加载时也要说得出这是哪套模型：验收 hook 就是在这儿读的，
        // 只报「未初始化」的话切到 small 目录也看不出差别。
        this.info = "ppocr-" + variant + "，未加载";
    }

    /** modelDir 为空时返回 asset 相对路径，否则返回目录里的绝对路径。 */
    private String model(String rel) {
        if (modelDir == null) return assetDir(variant) + "/" + rel;
        return new java.io.File(modelDir, rel).getAbsolutePath();
    }

    static String assetDir(String variant) {
        return "paddle/" + variant;
    }

    public String getInfo() {
        return info;
    }

    /**
     * 这套模型叫什么（日志与设置页都用它）：内置模型显示 variant（small），
     * 导入目录显示目录名。forDir 本来就把目录名当 variant 传进来，所以这里不要再
     * 拼一次「@目录名」——那会长成 "small@small"。
     */
    public String variantName() {
        return variant;
    }

    /** 只把模型加载起来（不识别），开机预热用。 */
    public void preload() {
        try {
            ex.submit(new Callable<Object>() {
                public Object call() {
                    try {
                        OCREngine current = ensure();
                        Bridge.nativeSetOcr(true, info);
                        return current;
                    } catch (Exception e) {
                        Log.w("enote", "paddle preload: " + e);
                        Bridge.nativeSetOcr(false, "OCR 初始化失败：" + e.getMessage());
                        return null;
                    }
                }
            }).get();
        } catch (Throwable t) {
            Log.w("enote", "paddle preload 提交失败: " + t);
            Bridge.nativeSetOcr(false, "OCR 初始化失败：" + t.getMessage());
        }
    }

    public long getColdMs() {
        return coldMs;
    }

    /** Must run on the OCR executor (the engine holds two ORT sessions). */
    private synchronized OCREngine ensure() throws Exception {
        OCREngine e = engine;
        if (e != null) return e;
        // Kotlin `object OpenCVUtils`: from Java that is the INSTANCE field, not a static method.
        OpenCVUtils.INSTANCE.init(ctx);
        long t0 = System.currentTimeMillis();
        e = new OCREngine(
                ctx,
                new PaddleOCRConfig(),
                new EngineConfig(threads),
                model("det/inference.onnx"),
                model("rec/inference.onnx"),
                model("rec/inference.yml"));
        coldMs = System.currentTimeMillis() - t0;
        engine = e;
        info = "ppocr-" + variantName() + ", threads=" + threads;
        try {
            // 引擎信息要回到设置页那张卡（Go 的 ocrInfo），跟 vivo 引擎同一条上报路。
            Bridge.nativeSetOcr(true, info);
        } catch (Throwable ignored) {
        }
        return e;
    }

    private int threads = 4;

    void setThreads(int t) {
        this.threads = t > 0 ? t : 4;
    }

    /** Blocking OCR of a file; only call from a worker thread (or from the executor below). */
    public Out recognizeFile(final String path) {
        try {
            Future<Out> f = ex.submit(new Callable<Out>() {
                public Out call() {
                    return doFile(path);
                }
            });
            return f.get();
        } catch (Throwable t) {
            Out o = new Out();
            o.error = "识别异常: " + t;
            return o;
        }
    }

    private Out doFile(String path) {
        Out o = new Out();
        Bitmap bmp = OcrHelper.decode(path);   // same downscale + EXIF handling as vivo
        if (bmp == null) {
            o.error = "无法读取图片";
            return o;
        }
        try {
            OCREngine e = ensure();
            OCREngineResult r = e.run(bmp);
            o.ms = r.getTotalTimeMs();
            o.detMs = r.getDetectionTimeMs();
            o.recMs = r.getRecognitionTimeMs();
            o.lines = r.getLineCount();
            o.coldMs = coldMs;   // 引擎加载耗时，只有第一次非 0
            StringBuilder sb = new StringBuilder();
            for (OCRResult item : (List<OCRResult>) r.getResults()) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(item.getText());
            }
            o.text = sb.toString();
            List<Integer> shape = r.getDetInputShape();
            if (shape != null && shape.size() >= 3) {
                o.detShapeH = shape.get(shape.size() - 2);
                o.detShapeW = shape.get(shape.size() - 1);
            }
            if (o.text.trim().isEmpty()) o.error = "图片里没有识别到文字";
        } catch (Throwable t) {
            o.error = "识别失败: " + t;
        } finally {
            bmp.recycle();
        }
        return o;
    }
}