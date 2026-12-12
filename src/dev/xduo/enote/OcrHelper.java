package dev.xduo.enote;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.util.Log;

import java.io.File;

/**
 * OCR 的公共工具层。vivo 那套内置引擎（OcrEngine ＋ libocr_general ＋ libvcap_*）在 2026-12-12
 * 删除：PaddleOCR 认字更多、模型可导入，两套引擎的切换收益不抵 4 MB 库和一份 engine 分发的成本。
 * 剩下的都是与引擎无关的共享件——图片解码（降采样＋EXIF 转正）与收件箱目录。
 */
final class OcrHelper {
    static final int MAX_DIM = 2400;

    static final String TAG_ = "enote-ocr";

    private OcrHelper() {}

    /** Decode with downscaling (recognition cost grows quadratically in pixels) + EXIF rotation. */
    static Bitmap decode(String path) {
        try {
            BitmapFactory.Options bo = new BitmapFactory.Options();
            bo.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, bo);
            int w = bo.outWidth, h = bo.outHeight;
            int sample = sampleFor(w, h);
            Bitmap b = BitmapFactory.decodeFile(path, sampleOpts(sample));
            if (b == null) return null;
            int rot = exifRotation(path);
            b = rotated(b, rot);
            Log.i(TAG_, "decoded " + w + "x" + h + " sample=" + sample
                    + " rot=" + rot + " -> " + b.getWidth() + "x" + b.getHeight());
            return b;
        } catch (Throwable t) {
            Log.e(TAG_, "decode " + path, t);
            return null;
        }
    }

    /** 长边控制在 MAX_DIM 以内所需的倍数（1, 2, 4, 8 …）。 */
    private static int sampleFor(int w, int h) {
        int sample = 1;
        while (Math.max(w, h) / sample > MAX_DIM) sample *= 2;
        return sample;
    }

    private static BitmapFactory.Options sampleOpts(int sample) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        o.inPreferredConfig = Bitmap.Config.ARGB_8888;
        return o;
    }

    /** 按 EXIF 转正；转出来的新图才回收原图（createBitmap 可能原图返回）。 */
    private static Bitmap rotated(Bitmap b, int rot) {
        if (rot == 0) return b;
        Matrix m = new Matrix();
        m.postRotate(rot);
        Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        if (r != b) b.recycle();
        return r;
    }

    static int exifRotation(String path) {
        try {
            ExifInterface e = new ExifInterface(path);
            int ori = e.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
            if (ori == 3) return 180;
            if (ori == 6) return 90;
            if (ori == 8) return 270;
        } catch (Throwable ignored) {
        }
        return 0;
    }

    static File inboxDir(Context c) {
        File d = new File(c.getFilesDir(), "enote/inbox");
        if (!d.exists()) d.mkdirs();
        return d;
    }
}