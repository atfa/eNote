package dev.xduo.enote;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONObject;

import io.github.atfa.lazytype.VoiceModel;

/**
 * 笔记设置「语音模型」卡的导入：系统选择器选中放好 model.int8.onnx + tokens.txt 的目录，
 * VoiceModel.importTree 校验 SHA 后存路径（指路式，不复制）。状态机与 {@link PaddleImport}
 * 同构：JS 轮询 stateJson 直到 done/failed/cancelled。
 */
final class VoiceImport {
    static final String TAG = "enote";

    private static String state = "idle";   // idle | picking | copying | done | failed | cancelled
    private static String error = "";
    private static String dir = "";

    private VoiceImport() {}

    static synchronized void pick(final Activity activity) {
        if ("picking".equals(state) || "copying".equals(state)) return;
        error = "";
        dir = "";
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
        i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents", "primary:Download"));
        try {
            activity.startActivityForResult(i, MainActivity.REQ_VOICE_MODEL_TREE);
        } catch (RuntimeException e) {
            Log.w(TAG, "voice model picker unavailable", e);
            error = "无法打开系统文件选择器，请稍后重试";
            state = "failed";
        }
    }

    static void cancel() {
        if ("picking".equals(state)) state = "cancelled";
    }

    /** 选择器返回后调用。校验（239 MB 两次 SHA-256）在后台线程，约一两秒。 */
    static void start(final Activity activity, final Uri treeUri) {
        if (treeUri == null || !DocumentsContract.isTreeUri(treeUri)) {
            error = "没有拿到目录授权，请进入模型子目录后确认";
            state = "failed";
            return;
        }
        if ("copying".equals(state)) return;
        state = "copying";
        final android.content.Context ctx = activity.getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                final boolean done = VoiceModel.importTree(ctx, treeUri, null);
                if (done) {
                    dir = VoiceModel.dir(ctx).getAbsolutePath();
                    state = "done";
                    Log.i(TAG, "voice model imported: " + dir);
                } else {
                    error = "目录里缺少模型文件或校验不符（需要固定 SHA 的 model.int8.onnx 与 tokens.txt）";
                    state = "failed";
                }
                if (activity != null && !activity.isFinishing()) {
                    activity.runOnUiThread(new Runnable() {
                        @Override public void run() {
                            Toast.makeText(activity,
                                    done ? "语音模型导入完成" : error, Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }
        }, "voice-import").start();
    }

    static String stateJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("state", state);
            o.put("error", error);
            o.put("dir", dir);
        } catch (Throwable ignored) { }
        return o.toString();
    }
}