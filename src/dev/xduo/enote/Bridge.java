package dev.xduo.enote;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.JsResult;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The only Java/Go seam.
 *
 * Java -> Go: the static native methods (symbol names are
 * Java_dev_xduo_enote_Bridge_&lt;method&gt; in libenote.so).
 * Go -> Java: the WebView's window.Android object, i.e. the @JavascriptInterface methods
 * below. Go never calls back into the JVM: the UI polls the Go HTTP API instead, which
 * keeps the JNI surface tiny (no global refs, no AttachCurrentThread).
 */
public class Bridge {
    static final String TAG = "enote";
    static WeakReference<MainActivity> current = new WeakReference<MainActivity>(null);
    static volatile boolean loaded;
    static volatile String initResult = "not initialised";
    static volatile String serverUrl = "";
    static volatile String loadError = "";

    static native String nativeInit(String filesDir, int tzOffsetSec, String tzId);
    /**
     * 本机模型引擎的预加载结果（P20 试验）：Java 用 System.loadLibrary 把它装进进程，
     * 因为系统加载器才保证 classloader namespace 里含 nativeLibraryDir；Go 侧只负责
     * dlopen 同一个 soname（已加载时直接复用）。成功/失败都以 JSON 转给 Go 显示。
     */
    static native String nativeLocalEngineState(String stateJson);
    static native String nativeStartServer();
    static native String nativeOpenAISession();
    static native boolean nativeOpenAILoginPending();
    static native String nativeClipAdd(String payloadJson);
    static native String nativeShotAdd(String payloadJson);
    static native int nativeClipCount();
    static native String nativeEnqueue(String payloadJson);
    static native String nativeStatus();
    static native String nativeReminders();
    static native String nativeSelfTest(String json);
    static native String nativeAttachment(String id);
    static native String nativeAppendAttachments(String payload);
    static native String nativeNoteImage(String id);
    static native String nativeNoteAudio(String id);
    static native void nativeSetOcr(boolean ready, String info);
    static native void nativeSetStt(boolean ready, String info);

    /** Java -> Go: structured download state (JSON of SttEngine.Dl) for the settings page. */
    static native void nativeSetSttProgress(String json);

    @JavascriptInterface
    public void openAttachment(String id) {
        MainActivity activity = current.get();
        if (activity != null) {
            activity.runOnUiThread(new Runnable() {
                @Override public void run() { AttachmentProvider.open(activity, id); }
            });
        }
    }

    /** Go->Java->JS: push a JS snippet to the WebView (STT partial results, ...). */
    static void pushJs(String js) {
        MainActivity a = current.get();
        if (a != null) a.runJs(js);
    }

    /** window.Android.askMic(): request RECORD_AUDIO at runtime, result via window.micResult. */
    @JavascriptInterface
    public void askMic() {
        MainActivity a = current.get();
        Log.i(TAG, "js askMic");
        if (a != null) a.askMicPermission();
    }

    /** window.Android.micGranted(): is RECORD_AUDIO granted already? */
    @JavascriptInterface
    public boolean micGranted() {
        return MainActivity.micGranted(EnoteApp.app);
    }

    /* 设置 → 关于：装的是哪一版就显示哪一版。版本号写在 AndroidManifest.xml，
       Go/JS 读不到，所以从这里（PackageManager）桥过去。读失败返回空串，UI 退回构建信息。 */
    @JavascriptInterface
    public String appVersion() {
        try {
            return EnoteApp.app.getPackageManager()
                .getPackageInfo(EnoteApp.app.getPackageName(), 0).versionName;
        } catch (Throwable t) {
            Log.w(TAG, "appVersion failed", t);
            return "";
        }
    }

    @JavascriptInterface
    public int appVersionCode() {
        try {
            Context c = EnoteApp.app;
            android.content.pm.PackageInfo pi = c.getPackageManager()
                .getPackageInfo(c.getPackageName(), 0);
            return android.os.Build.VERSION.SDK_INT >= 28 ? (int) pi.getLongVersionCode() : pi.versionCode;
        } catch (Throwable t) {
            Log.w(TAG, "appVersionCode failed", t);
            return 0;
        }
    }

    /** window.Android.startVoice(): begin a live STT session (UI keeps the button pressed). */
    @JavascriptInterface
    public void startVoice() {
        Log.i(TAG, "js startVoice");
        if (!micGranted()) {
            Log.w(TAG, "startVoice without RECORD_AUDIO");
            return;
        }
        SttHelper.get(EnoteApp.app).startSession(null);
    }

    /** window.Android.stopVoice(): end the session; result via window.onSttEnd. */
    @JavascriptInterface
    public void stopVoice() {
        Log.i(TAG, "js stopVoice");
        SttHelper.get(EnoteApp.app).stopSession(null);
    }

    /** Discard the current recording and its transcript. */
    @JavascriptInterface
    public void cancelVoice() {
        SttHelper.get(EnoteApp.app).cancelSession();
    }

    /**
     * window.Android.sttDownload(): start (or retry) fetching the SenseVoice model. The
     * settings page's 「下载 / 重试」 button; safe to tap repeatedly — SttHelper ignores it
     * while a run is in flight and once the engine is ready.
     */
    @JavascriptInterface
    public void sttDownload() {
        SttHelper.get(EnoteApp.app).retry();
    }

    /**
     * window.Android.sttRedownload(): 删掉已下载的 SenseVoice 模型并重新下载。
     * 设置页「删除并重下」；录音中或已有任务在跑时静默忽略。
     */
    @JavascriptInterface
    public void sttRedownload() {
        SttHelper.get(EnoteApp.app).redownload();
    }

    /**
     * window.Android.sttCancel(): 停掉正在进行的下载（保留 .part，下次点下载续传）。
     * 设置页进度条旁的「停止」；没在下或正在录音时静默忽略。
     */
    @JavascriptInterface
    public void sttCancel() {
        SttHelper.get(EnoteApp.app).cancelDownload();
    }

    static volatile Context appCtx;  // set in init(), for the clipboard hint (no Activity needed)

    static synchronized void init(Context c) {
        if (loaded) return;
        appCtx = c.getApplicationContext();
        try {
            System.loadLibrary("enote");
            loaded = true;
        } catch (Throwable t) {
            loadError = String.valueOf(t);
            Log.e(TAG, "loadLibrary(enote) failed", t);
            return;
        }
        java.util.TimeZone tz = java.util.TimeZone.getDefault();
        int off = tz.getOffset(System.currentTimeMillis()) / 1000;
        // 本机模型引擎先由系统加载器装进来（必须在 nativeInit 之前：Go 那边的状态接口
        // 一起来就会读这份结果）。加载失败不算致命 —— 云端提供商照常可用。
        preloadLocalEngine();
        initResult = nativeInit(c.getFilesDir().getAbsolutePath(), off, tz.getID());
        Log.i(TAG, "nativeInit -> " + initResult + " tz=" + tz.getID() + " off=" + off);
    }

    /**
     * 本机模型引擎（localllm/）：只有系统加载器能保证在 classloader 的 namespace 里找到
     * nativeLibraryDir，所以先 System.loadLibrary，再把结果（含真实失败原因）交给 Go。
     * 失败不影响 app：云端提供商照常，设置页会显示原因。
     */
    private static void preloadLocalEngine() {
        String state;
        try {
            System.loadLibrary("enote_llm");
            state = "{\"ok\":true}";
        } catch (Throwable t) {
            String message = String.valueOf(t);
            Log.e(TAG, "loadLibrary(enote_llm) failed", t);
            state = "{\"ok\":false,\"error\":" + JSONObject.quote(message) + "}";
        }
        try {
            nativeLocalEngineState(state);
        } catch (Throwable t) {
            Log.e(TAG, "nativeLocalEngineState failed", t);
        }
    }

    static String startServer() {
        if (!loaded) return "";
        if (serverUrl.isEmpty()) {
            serverUrl = nativeStartServer();
            Log.i(TAG, "server -> " + serverUrl);
        }
        return serverUrl;
    }

    // ---------------------------------------------------------------- text / image in

    static String enqueueText(String text, String subject, String source) {
        JSONObject o = new JSONObject();
        try {
            o.put("kind", "text");
            o.put("text", text == null ? "" : text);
            o.put("subject", subject == null ? "" : subject);
            o.put("source", source);
        } catch (Exception e) {
            return "{\"error\":\"" + e + "\"}";
        }
        return nativeEnqueue(o.toString());
    }

    static String enqueueImage(String id, String path, String name, String ocr,
                               long ocrMs, String ocrError, String source) {
        return enqueueImageInternal(id, path, name, ocr, ocrMs, ocrError, source, false);
    }

    /** 手动选图“先入队后 OCR”：占位入队（无 OCR 文本、不进 LLM 队列），
     *  卡片立刻显「排队中」；返回的 note id 交给调用方，OCR 完成后用它 reingest。 */
    static String enqueueImageDeferred(String path, String name, String source) {
        return enqueueImageInternal(null, path, name, "", 0, "", source, true);
    }

    private static String enqueueImageInternal(String id, String path, String name, String ocr,
                                               long ocrMs, String ocrError, String source, boolean defer) {
        JSONObject o = new JSONObject();
        try {
            o.put("kind", "image");
            if (id != null && !id.isEmpty()) o.put("id", id);
            o.put("path", path == null ? "" : path);
            o.put("name", name == null ? "" : name);
            o.put("ocr", ocr == null ? "" : ocr);
            o.put("ocrMs", ocrMs);
            o.put("ocrError", ocrError == null ? "" : ocrError);
            o.put("source", source);
            if (defer) o.put("defer", true);
        } catch (Exception e) {
            return "{\"error\":\"" + e + "\"}";
        }
        return nativeEnqueue(o.toString());
    }

    static String enqueueFile(String path, String name, String mime, String error, String source) {
        JSONObject o = new JSONObject();
        try {
            o.put("kind", "file");
            o.put("path", path == null ? "" : path);
            o.put("name", name == null ? "" : name);
            o.put("mime", mime == null ? "" : mime);
            o.put("fileError", error == null ? "" : error);
            o.put("source", source);
        } catch (Exception e) {
            return "{\"error\":\"" + e + "\"}";
        }
        return nativeEnqueue(o.toString());
    }

    // ---------------------------------------------------------------- 语音 (P18)

    /** 语音分享 / 重新识别语音：识别文本 + 原音频（可以多段，一段一个附件）。
     *  segsJson = [{text,path,name}]；一次分享多条音频 = 一条笔记挂多个音频。
     *  id 非空 = 「重新识别语音」：Go 侧走 reingestVoice，用 text 换掉旧文本、音频附件不动。 */
    static String enqueueVoice(String id, String segsJson, long stMs, String error, String source) {
        JSONObject o = new JSONObject();
        try {
            o.put("kind", "voice");
            if (id != null && !id.isEmpty()) o.put("id", id);
            JSONArray segs = new JSONArray(segsJson == null || segsJson.isEmpty() ? "[]" : segsJson);
            /* 正文只由 audios[].text 带过去：Go 的 fillVoice 会把 text 和每段 audios[].text
               都拼进正文，两处都给等于每段重复一遍（实测 zh.wav → 「…\n\n…」）。
               text 留空串只是为了 JSON 形状稳定。 */
            o.put("text", "");
            o.put("audios", segs);
            o.put("stMs", stMs);
            o.put("stError", error == null ? "" : error);
            o.put("source", source);
        } catch (Exception e) {
            return "{\"error\":\"" + e + "\"}";
        }
        return nativeEnqueue(o.toString());
    }

    // ---------------------------------------------------------------- 截图捕获 (P11)

    /** Java 扫到的新截图交给 Go 的暂存区；shotsJson 是 [{path,name,mime,size,dateAdded}]。 */
    static String shotAdd(String shotsJson) {
        if (!loaded) return "{\"ok\":false,\"error\":\"native 未加载\"}";
        try {
            JSONObject o = new JSONObject();
            o.put("shots", new org.json.JSONArray(shotsJson));
            String r = nativeShotAdd(o.toString());
            Log.i(TAG, "shotAdd -> " + (r == null ? "null"
                    : r.length() > 200 ? r.substring(0, 200) : r));
            return r;
        } catch (Throwable t) {
            Log.w(TAG, "shotAdd failed " + t);
            return "{\"ok\":false}";
        }
    }

    /** 首页横幅用的轻量状态（不扫媒体库，可以每帧调）。 */
    @JavascriptInterface
    public String shotFlags() {
        Context c = appCtx;
        return c == null ? "{}" : Shots.flagsJson(c);
    }

    /** 设置页 / 向导：{enabled,granted,folders:[{path,count,bytes,shot,missing}],watermark,total} */
    @JavascriptInterface
    public String shotState() {
        Context c = appCtx;
        return c == null ? "{}" : Shots.stateJson(c);
    }

    /** 向导：所有含图片的文件夹 [{path,count,bytes,shot}]（需要媒体权限）。 */
    @JavascriptInterface
    public String shotFolders() {
        Context c = appCtx;
        return c == null ? "[]" : Shots.foldersJson(c);
    }

    @JavascriptInterface
    public boolean shotGranted() {
        Context c = appCtx;
        return c != null && Shots.mediaGranted(c);
    }

    @JavascriptInterface
    public void askMedia() {
        MainActivity a = current.get();
        Log.i(TAG, "js askMedia");
        if (a != null) a.askMediaPermission();
    }

    /** 保存多选的监控文件夹（json 数组），同时把水位重置为现在。 */
    @JavascriptInterface
    public void setShotFolders(String json) {
        Context c = appCtx;
        if (c == null) return;
        Set<String> out = new LinkedHashSet<String>();
        try {
            org.json.JSONArray a = new org.json.JSONArray(json == null ? "[]" : json);
            for (int i = 0; i < a.length(); i++) out.add(a.optString(i));
        } catch (Throwable t) {
            Log.w(TAG, "setShotFolders: " + t);
        }
        Shots.setFolders(c, out);
    }

    @JavascriptInterface
    public void setShotEnabled(boolean on) {
        Context c = appCtx;
        if (c != null) Shots.setEnabled(c, on);
    }

    /** 立刻扫一次（后台线程），扫完回调 window.shotsScanned(n)。 */
    @JavascriptInterface
    public void scanShots(final boolean force) {
        final Context c = appCtx;
        if (c == null) return;
        new Thread(new Runnable() {
            public void run() {
                int n = Shots.scan(c, force, null, 0);
                MainActivity a = current.get();
                if (a != null) a.runJs("window.shotsScanned && shotsScanned(" + n + ")");
            }
        }, "shot-scan").start();
    }

    /** 导入暂存的截图（OCR + 入队），完成后回调 window.shotsImported(result)。 */
    @JavascriptInterface
    public void importShots(final String json) {
        final Context c = appCtx;
        if (c == null) return;
        Log.i(TAG, "js importShots");
        new Thread(new Runnable() {
            public void run() {
                final String res = Shots.importShots(c, json);
                MainActivity a = current.get();
                if (a != null) a.runJs("window.shotsImported && shotsImported(" + res + ")");
            }
        }, "shot-import").start();
    }

    /** 回捞最近 N 天的截图（忽略水位，仍走 sha1 去重），扫完回调 window.shotsScanned(n)。 */
    @JavascriptInterface
    public void rescanShots(final int days) {
        final Context c = appCtx;
        if (c == null) return;
        new Thread(new Runnable() {
            public void run() {
                int n = Shots.scan(c, true, null, days <= 0 ? 7 : days);
                MainActivity a = current.get();
                if (a != null) a.runJs("window.shotsScanned && shotsScanned(" + n + ")");
            }
        }, "shot-rescan").start();
    }

    /** 导入期间保持屏幕常亮：真的别黑屏，而不只是嘴上说。 */
    @JavascriptInterface
    public void keepScreenOn(final boolean on) {
        MainActivity a = current.get();
        Log.i(TAG, "js keepScreenOn " + on);
        if (a != null) a.keepScreenOn(on);
    }

    // ---------------------------------------------------------------- clipboard (R7/P6)

    /**
     * Holds one clipboard item back in Go. Returns true when it was actually added (a
     * duplicate of the last item or a burst does not count), for the notification badge.
     */
    static boolean clipAdd(String kind, String text, String path, String name, String mime, String app) {
        JSONObject o = new JSONObject();
        try {
            o.put("kind", kind == null ? "text" : kind);
            o.put("text", text == null ? "" : text);
            o.put("path", path == null ? "" : path);
            o.put("name", name == null ? "" : name);
            o.put("mime", mime == null ? "" : mime);
            o.put("app", app == null ? "" : app);
        } catch (Exception e) {
            return false;
        }
        String r = nativeClipAdd(o.toString());
        Log.i(TAG, "clipAdd resp=" + (r == null ? "null"
                : r.length() > 220 ? r.substring(0, 220) : r) + " 入参 text=" + text.length() + " app=" + app);
        boolean added = r != null && r.contains("\"ok\":true") && !r.contains("\"duplicate\":true");
        if (added && appCtx != null) {
            KeepAlive.markClipCaptured(appCtx);
            KeepAlive.updateNotification(appCtx);          // 常驻通知上的条数跟着变
            if (!MainActivity.foreground) KeepAlive.notifyClip(appCtx, clipCount());
        }
        return added;
    }

    static int clipCount() {
        try {
            return loaded ? nativeClipCount() : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 页面删完条目后叫一声，让常驻通知上的条数别撒谎。 */
    @JavascriptInterface
    public void clipSync() {
        Context c = appCtx;
        if (c != null) KeepAlive.updateNotification(c);
    }

    /** 剪贴板在后台变过、我们还没成功抓到 → 页面提示「点这里收进来」。 */
    @JavascriptInterface
    public String clipHint() {
        Context c = appCtx;
        return c != null && KeepAlive.clipHint(c) ? "1" : "0";
    }


    // ---------------------------------------------------------------- webview bridge

    /** Called from JS as window.Android.pickImage() - opens the system image picker. */
    @JavascriptInterface
    public void pickImage() {
        MainActivity a = current.get();
        Log.i(TAG, "js pickImage");
        if (a != null) a.pickImage();
    }

    /** window.Android.pickFile(): any document (ACTION_OPEN_DOCUMENT), for the 附件 page. */
    @JavascriptInterface
    public void pickFile() {
        MainActivity a = current.get();
        Log.i(TAG, "js pickFile");
        if (a != null) a.pickFile();
    }

    @JavascriptInterface
    public void pickDraftMedia(final String request, final boolean imageOnly) {
        final MainActivity a = current.get();
        if (a != null) {
            a.runOnUiThread(new Runnable() {
                @Override public void run() { a.pickDraftMedia(request, imageOnly); }
            });
        }
    }

    @JavascriptInterface
    public void pickNoteAttachments(String noteId) {
        MainActivity a = current.get();
        if (a != null) {
            a.runOnUiThread(new Runnable() {
                @Override public void run() { a.pickNoteAttachments(noteId); }
            });
        }
    }

    @JavascriptInterface
    public String openAISession() {
        return loaded ? nativeOpenAISession() : "";
    }

    @JavascriptInterface
    public boolean openOpenAILogin(String url) {
        MainActivity activity = current.get();
        if (activity == null || url == null) return false;
        Uri uri = Uri.parse(url);
        if (!"https".equals(uri.getScheme()) || !"auth.openai.com".equals(uri.getHost())
                || uri.getUserInfo() != null || (uri.getPort() != -1 && uri.getPort() != 443)
                || !"/api/accounts/authorize".equals(uri.getPath())) return false;
        Intent intent = new Intent(Intent.ACTION_VIEW, uri);
        intent.addCategory(Intent.CATEGORY_BROWSABLE);
        Intent callback = new Intent(activity, OpenAILoginService.class);
        try {
            activity.startForegroundService(callback);
            activity.startActivity(intent);
            return true;
        } catch (RuntimeException e) {
            activity.stopService(callback);
            Log.w(TAG, "Unable to start ChatGPT sign-in");
            return false;
        }
    }

    @JavascriptInterface
    public boolean openWorkBuddyLogin(String url) {
        MainActivity activity = current.get();
        if (activity == null || url == null) return false;
        Uri uri = Uri.parse(url);
        if (!"https".equals(uri.getScheme()) || !"copilot.tencent.com".equals(uri.getHost())
                || uri.getUserInfo() != null || (uri.getPort() != -1 && uri.getPort() != 443)
                || !"/login".equals(uri.getEncodedPath())) return false;
        Intent intent = new Intent(Intent.ACTION_VIEW, uri);
        intent.addCategory(Intent.CATEGORY_BROWSABLE);
        try {
            activity.startActivity(intent);
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "Unable to start WorkBuddy sign-in");
            return false;
        }
    }

    @JavascriptInterface
    public void backupRequest(String requestId, String action, String name) {
        MainActivity a = current.get();
        if (a != null) BackupFiles.request(a, requestId, action, name);
    }

    /** window.Android.modelImportState(): 本机模型文件夹导入的进度（JSON 字符串）。 */
    @JavascriptInterface
    public String modelImportState() {
        return LocalModelImport.stateJson();
    }

    /** window.Android.pickModelFolder(): 打开系统文件选择器挑一个 MNN 导出目录。 */
    @JavascriptInterface
    public void pickModelFolder() {
        LocalModelImport.pick(current.get());
    }

    /** window.Android.pickOcrModelFolder(): 挑一个 PP-OCR 模型目录（Download 里那种）。 */
    @JavascriptInterface
    public void pickOcrModelFolder() {
        PaddleImport.pick(current.get());
    }

    /** window.Android.ocrModelImportState(): PP-OCR 模型导入进度（JSON 字符串）。 */
    @JavascriptInterface
    public String ocrModelImportState() {
        return PaddleImport.stateJson();
    }

    @JavascriptInterface
    public void reloadOcrModel() {
        OcrRouter.invalidate(EnoteApp.app);
        nativeSetOcr(false, "正在初始化 OCR 模型");
        OcrRouter.warmUp(EnoteApp.app);
    }

    /** window.Android.pickVoiceModelFolder(): 挑一个放了 SenseVoice 两个文件的目录。 */
    @JavascriptInterface
    public void pickVoiceModelFolder() {
        VoiceImport.pick(current.get());
    }

    /** window.Android.voiceModelImportState(): 语音模型导入状态（JSON 字符串）。 */
    @JavascriptInterface
    public String voiceModelImportState() {
        return VoiceImport.stateJson();
    }

    @JavascriptInterface
    public void backupAccess() {
        MainActivity a = current.get();
        if (a != null) a.runOnUiThread(new Runnable() {
            @Override public void run() { BackupFiles.requestAccess(a); }
        });
    }

    /** window.Android.reocr(id): re-run the local OCR on a note's stored image. */
    @JavascriptInterface
    public void reocr(final String id) {
        Log.i(TAG, "js reocr " + id);
        new Thread(new Runnable() {
            public void run() {
                String path = loaded ? nativeNoteImage(id) : "";
                if (path == null || path.isEmpty()) {
                    Log.w(TAG, "reocr: no image for " + id);
                    return;
                }
                OcrRouter.Out out = OcrRouter.recognizeFile(EnoteApp.app, path);
                enqueueImage(id, path, nameOf(path), out.text, out.ms, out.error, "share-image");
            }
        }).start();
    }

    /** window.Android.revoice(id): re-run the local STT on a note's stored audio (P18).
     *  多段语音会有多个音频附件：逐段重跑，拼成一段文本回写（reingestVoice 只换文字，
     *  附件不动）。没有音频附件的笔记直接返回（按钮不该出现）。 */
    @JavascriptInterface
    public void revoice(final String id) {
        Log.i(TAG, "js revoice " + id);
        new Thread(new Runnable() {
            public void run() {
                JSONArray segs = new JSONArray();
                try {
                    String js = loaded ? nativeNoteAudio(id) : "";
                    if (js != null && !js.isEmpty()) segs = new JSONArray(js);
                } catch (Exception e) {
                    Log.w(TAG, "revoice: bad audio list " + e);
                }
                if (segs.length() == 0) {
                    Log.w(TAG, "revoice: no audio for " + id);
                    return;
                }
                long t0 = System.currentTimeMillis();
                String err = "";
                for (int i = 0; i < segs.length(); i++) {
                    try {
                        JSONObject s = segs.getJSONObject(i);
                        String txt = SttHelper.get(EnoteApp.app)
                                .recognizeFile(s.optString("path", ""));
                        s.put("text", txt == null ? "" : txt);
                    } catch (Throwable t) {
                        Log.e(TAG, "revoice segment", t);
                        err = "重新识别失败: " + t;
                    }
                }
                long ms = System.currentTimeMillis() - t0;
                String r = enqueueVoice(id, segs.toString(), ms, err, "share-voice");
                Log.i(TAG, "revoice -> " + r);
            }
        }).start();
    }

    @JavascriptInterface
    public void log(String msg) {
        Log.i(TAG, "web: " + msg);
    }

    /** 手动「从剪贴板导入」：页面上的 📋 按钮，读到就进暂存队列。 */
    @JavascriptInterface
    public void clipImport() {
        MainActivity a = current.get();
        Log.i(TAG, "js clipImport");
        if (a != null) a.clipImportNow();
    }

    /**
     * window.Android.dialogResult(id, ok): resolves a native alert/confirm that MainActivity
     * forwarded to the page's own dialog, so the user never sees the "http://127.0.0.1" bar.
     */
    @JavascriptInterface
    public void dialogResult(String id, boolean ok) {
        JsResult r = MainActivity.pendingJs;
        MainActivity.pendingJs = null;
        Log.i(TAG, "dialogResult " + id + " ok=" + ok + " pending=" + (r != null));
        if (r != null) {
            if (ok) r.confirm(); else r.cancel();
        }
    }

    /**
     * window.Android.syncReminders(json): rebuild the alarm set from the open todos.
     * json = [{"id":"noteId|todoId","text":"...","note":"笔记标题","dueMs":1795...}]
     * Returns the number of alarms now pending, so the UI can show 已提醒 N 条.
     */
    private static boolean askedNotify;

    @JavascriptInterface
    public int syncReminders(final String json) {
        int n = Reminders.sync(EnoteApp.app, json);
        // 有提醒要排但通知权限还没给：自动问一次（Android 13+），否则排了也弹不出来。
        if (n > 0 && !MainActivity.notifyGranted(EnoteApp.app) && !askedNotify) {
            askedNotify = true;
            final MainActivity a = current.get();
            if (a != null) a.runOnUiThread(new Runnable() {
                public void run() { a.askNotifyPermission(); }
            });
        }
        return n;
    }

    /**
     * The alarm list straight from Go's store. The foreground service calls this so it can
     * rebuild the timers with no WebView alive (restart, or alarms dropped while frozen).
     */
    static String remindersFromStore() {
        try {
            return loaded ? nativeReminders() : "[]";
        } catch (Throwable t) {
            Log.w(TAG, "remindersFromStore: " + t);
            return "[]";
        }
    }

    // ------------------------------------------------------- keep-alive (P6.5, standard APIs)

    /** window.Android.keepAlive(): is the 常驻后台 foreground service switched on? */
    @JavascriptInterface
    public boolean keepAlive() {
        return KeepAlive.enabled(EnoteApp.app);
    }

    /** window.Android.setKeepAlive(on): start/stop the foreground service. */
    @JavascriptInterface
    public void setKeepAlive(final boolean on) {
        Log.i(TAG, "js setKeepAlive " + on);
        new Thread(new Runnable() {
            public void run() {
                try { KeepAlive.setEnabled(EnoteApp.app, on); } catch (Throwable t) { Log.w(TAG, "setKeepAlive: " + t); }
            }
        }).start();
    }

    /** window.Android.batteryIgnoring(): already exempt from battery optimisation? */
    @JavascriptInterface
    public boolean batteryIgnoring() {
        return KeepAlive.ignoringBattery(EnoteApp.app);
    }

    // ------------------------------------------------------- ime (输入法子模块，原 lazytype)

    /** 自家键盘的系统 ID：dev.xduo.enote/io.github.atfa.lazytype.LazyIme。 */
    private static String imeOwnId() {
        return new android.content.ComponentName(EnoteApp.app, io.github.atfa.lazytype.LazyIme.class)
            .flattenToShortString();
    }

    /** window.Android.imeOn(): 系统已启用自家键盘？（开关的读端） */
    @JavascriptInterface
    public boolean imeOn() {
        try {
            String own = imeOwnId();
            android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager)
                    EnoteApp.app.getSystemService(Context.INPUT_METHOD_SERVICE);
            for (android.view.inputmethod.InputMethodInfo ime : imm.getEnabledInputMethodList()) {
                if (own.equals(ime.getId())) return true;
            }
        } catch (Throwable t) { Log.w(TAG, "imeOn: " + t); }
        return false;
    }

    /** window.Android.imeSelected(): 当前默认键盘是不是自家（二级页的状态行）。 */
    @JavascriptInterface
    public boolean imeSelected() {
        try {
            String cur = android.provider.Settings.Secure.getString(
                EnoteApp.app.getContentResolver(), android.provider.Settings.Secure.DEFAULT_INPUT_METHOD);
            return imeOwnId().equals(cur);
        } catch (Throwable t) { return false; }
    }

    /**
     * window.Android.setIme(on): 开 / 关自家键盘。写的是系统的两个 secure setting：
     * enabled_input_methods（列表里有没有它）与 default_input_method（开启时顺手设为默认）。
     * 需要 WRITE_SECURE_SETTINGS——本包是 debuggable（manifest），development 级权限装机即授；
     * 万一没授（SecurityException）日志会记下，UI 重读后开关会停在原状。
     */
    @JavascriptInterface
    public void setIme(final boolean on) {
        Log.i(TAG, "js setIme " + on);
        try {
            android.content.ContentResolver cr = EnoteApp.app.getContentResolver();
            String key = android.provider.Settings.Secure.ENABLED_INPUT_METHODS;
            String cur = android.provider.Settings.Secure.getString(cr, key);
            java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<>();
            if (cur != null) for (String s : cur.split(",")) if (!s.isEmpty()) ids.add(s.trim());
            String own = imeOwnId();
            if (on) ids.add(own); else ids.remove(own);
            StringBuilder joined = new StringBuilder();
            for (String id : ids) { if (joined.length() > 0) joined.append(','); joined.append(id); }
            android.provider.Settings.Secure.putString(cr, key, joined.toString());
            if (on) android.provider.Settings.Secure.putString(cr,
                android.provider.Settings.Secure.DEFAULT_INPUT_METHOD, own);
        } catch (Throwable t) { Log.w(TAG, "setIme: " + t); }
    }

    /** window.Android.openImePage(): 打开键盘自己的设置页（原 lazytype SettingsActivity）。 */
    @JavascriptInterface
    public void openImePage() {
        Log.i(TAG, "js openImePage");
        try {
            EnoteApp.app.startActivity(new Intent(EnoteApp.app, io.github.atfa.lazytype.SettingsActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable t) { Log.w(TAG, "openImePage: " + t); }
    }

    /** window.Android.openKeyboardLookPage(): 直达键盘设置里的「键盘外观与分栏」页。
        那一页的底部预览由 KeyboardPreview 按真实布局绘制，只能留在原生页。 */
    @JavascriptInterface
    public void openKeyboardLookPage() {
        Log.i(TAG, "js openKeyboardLookPage");
        try {
            EnoteApp.app.startActivity(new Intent(EnoteApp.app, io.github.atfa.lazytype.SettingsActivity.class)
                .putExtra("io.github.atfa.lazytype.LOOK_PAGE", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable t) { Log.w(TAG, "openKeyboardLookPage: " + t); }
    }

    /**
     * window.Android.imeSetDefault(): 只把自家键盘设为默认，不动启用列表。
     * 给二级页的「已开启但不是默认」中间态用：vivo 上写了 secure settings 之后
     * 当前焦点窗口往往不立刻换键盘，用户需要这一个显式的「设为默认」动作。
     */
    @JavascriptInterface
    public void imeSetDefault() {
        Log.i(TAG, "js imeSetDefault");
        try {
            android.provider.Settings.Secure.putString(EnoteApp.app.getContentResolver(),
                android.provider.Settings.Secure.DEFAULT_INPUT_METHOD, imeOwnId());
        } catch (Throwable t) { Log.w(TAG, "imeSetDefault: " + t); }
    }

    /** window.Android.openImeSystemSettings(): 系统「输入法」设置页（启用/禁用输入法在那里）。 */
    @JavascriptInterface
    public void openImeSystemSettings() {
        Log.i(TAG, "js openImeSystemSettings");
        try {
            EnoteApp.app.startActivity(new Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable t) { Log.w(TAG, "openImeSystemSettings: " + t); }
    }

    /** window.Android.showImePicker(): 系统输入法切换器（浮层，列出已启用的键盘）。 */
    @JavascriptInterface
    public void showImePicker() {
        Log.i(TAG, "js showImePicker");
        final MainActivity a = current.get();
        if (a == null) return;
        a.runOnUiThread(new Runnable() {
            public void run() {
                try {
                    android.view.inputmethod.InputMethodManager imm =
                        (android.view.inputmethod.InputMethodManager)
                            EnoteApp.app.getSystemService(Context.INPUT_METHOD_SERVICE);
                    imm.showInputMethodPicker();
                } catch (Throwable t) { Log.w(TAG, "showImePicker: " + t); }
            }
        });
    }

    /**
     * window.Android.imeTargets(): 可作为「回切目标」的文字键盘清单，JSON 数组。
     * 只列系统里已启用的键盘，并排除自家（回切是「从键盘借用文字键盘再回来」，
     * 目标不可能是自己）。当前选中项由 imeTarget() 单独给，免得前端做字符串比对。
     */
    @JavascriptInterface
    public String imeTargets() {
        try {
            android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager)
                    EnoteApp.app.getSystemService(Context.INPUT_METHOD_SERVICE);
            String own = imeOwnId();
            org.json.JSONArray list = new org.json.JSONArray();
            for (android.view.inputmethod.InputMethodInfo ime : imm.getEnabledInputMethodList()) {
                if (own.equals(ime.getId())) continue;
                org.json.JSONObject item = new org.json.JSONObject();
                item.put("id", ime.getId());
                item.put("label", ime.loadLabel(EnoteApp.app.getPackageManager()).toString());
                item.put("pkg", ime.getPackageName());
                list.put(item);
            }
            return list.toString();
        } catch (Throwable t) {
            Log.w(TAG, "imeTargets: " + t);
            return "[]";
        }
    }

    /** window.Android.imeTarget(): 当前回切目标（存的是键盘 id，空串表示没设过）。 */
    @JavascriptInterface
    public String imeTarget() {
        try {
            return io.github.atfa.lazytype.SettingsActivity.readTarget(EnoteApp.app);
        } catch (Throwable t) {
            Log.w(TAG, "imeTarget: " + t);
            return "";
        }
    }

    /** window.Android.setImeTarget(id): 写回切目标；空串表示清空。 */
    @JavascriptInterface
    public void setImeTarget(final String id) {
        Log.i(TAG, "js setImeTarget " + id);
        try {
            io.github.atfa.lazytype.SettingsActivity.writeTarget(EnoteApp.app, id);
        } catch (Throwable t) { Log.w(TAG, "setImeTarget: " + t); }
    }

    /* ---- 键盘外观与分栏 ---- */

    /** window.Android.keyboardLook(): 外观参数，JSON。 */
    @JavascriptInterface
    public String keyboardLook() {
        try { return io.github.atfa.lazytype.SettingsActivity.keyboardLook(EnoteApp.app); }
        catch (Throwable t) { Log.w(TAG, "keyboardLook: " + t); return "{}"; }
    }

    /** window.Android.setKeyboardLook(key, value): 写一个外观参数。 */
    @JavascriptInterface
    public void setKeyboardLook(final String key, final int value) {
        Log.i(TAG, "js setKeyboardLook " + key + "=" + value);
        try { io.github.atfa.lazytype.SettingsActivity.setKeyboardLook(EnoteApp.app, key, value); }
        catch (Throwable t) { Log.w(TAG, "setKeyboardLook: " + t); }
    }

    /** window.Android.keyboardPalette(): 可选底色盘，JSON 数组。 */
    @JavascriptInterface
    public String keyboardPalette() {
        try { return io.github.atfa.lazytype.SettingsActivity.keyboardPalette(); }
        catch (Throwable t) { Log.w(TAG, "keyboardPalette: " + t); return "[]"; }
    }

    /* ---- 润色模型 ---- */

    @JavascriptInterface
    public boolean polishModelShared() {
        try { return io.github.atfa.lazytype.SettingsActivity.polishModelShared(EnoteApp.app); }
        catch (Throwable t) { Log.w(TAG, "polishModelShared: " + t); return false; }
    }

    @JavascriptInterface
    public long polishModelBytes() {
        try { return io.github.atfa.lazytype.SettingsActivity.polishModelBytes(EnoteApp.app); }
        catch (Throwable t) { Log.w(TAG, "polishModelBytes: " + t); return 0; }
    }

    @JavascriptInterface
    public boolean removePolishModel() {
        Log.i(TAG, "js removePolishModel");
        try { return io.github.atfa.lazytype.SettingsActivity.removePolishModel(EnoteApp.app); }
        catch (Throwable t) { Log.w(TAG, "removePolishModel: " + t); return false; }
    }

    /* ---- 个人词典 ---- */

    @JavascriptInterface
    public String dictionaryEntries() {
        try { return io.github.atfa.lazytype.SettingsActivity.dictionaryEntries(EnoteApp.app); }
        catch (Throwable t) { Log.w(TAG, "dictionaryEntries: " + t); return "[]"; }
    }

    @JavascriptInterface
    public void dictionaryPut(final String text, final String spellings) {
        Log.i(TAG, "js dictionaryPut " + text);
        try { io.github.atfa.lazytype.SettingsActivity.dictionaryPut(EnoteApp.app, text, spellings); }
        catch (Throwable t) { Log.w(TAG, "dictionaryPut: " + t); }
    }

    @JavascriptInterface
    public void dictionaryDelete(final String text) {
        Log.i(TAG, "js dictionaryDelete [" + text + "]");
        try { io.github.atfa.lazytype.SettingsActivity.dictionaryDelete(EnoteApp.app, text); }
        catch (Throwable t) { Log.w(TAG, "dictionaryDelete: " + t); }
    }

    /** window.Android.clearLearnedWords(): 清掉英文/中文学习表，保留个人词典。 */
    @JavascriptInterface
    public void clearLearnedWords() {
        try { io.github.atfa.lazytype.SettingsActivity.clearLearnedWords(EnoteApp.app); }
        catch (Throwable t) { Log.w(TAG, "clearLearnedWords: " + t); }
    }

    @JavascriptInterface
    public void dictionaryClear() {
        try { io.github.atfa.lazytype.SettingsActivity.dictionaryClear(EnoteApp.app); }
        catch (Throwable t) { Log.w(TAG, "dictionaryClear: " + t); }
    }

    /* ---- 第零排与字母键符号 ---- */

    @JavascriptInterface
    public String keyboardRow0() {
        try { return io.github.atfa.lazytype.SettingsActivity.keyboardRow0(EnoteApp.app); }
        catch (Throwable t) { Log.w(TAG, "keyboardRow0: " + t); return "[]"; }
    }

    @JavascriptInterface
    public String keyboardRow0Choices() {
        try { return io.github.atfa.lazytype.SettingsActivity.keyboardRow0Choices(EnoteApp.app); }
        catch (Throwable t) { Log.w(TAG, "keyboardRow0Choices: " + t); return "[]"; }
    }

    @JavascriptInterface
    public void setKeyboardRow0(final int slot, final String id) {
        try { io.github.atfa.lazytype.SettingsActivity.setKeyboardRow0(EnoteApp.app, slot, id); }
        catch (Throwable t) { Log.w(TAG, "setKeyboardRow0: " + t); }
    }

    @JavascriptInterface
    public void resetKeyboardRow0(final int slot) {
        try { io.github.atfa.lazytype.SettingsActivity.resetKeyboardRow0(EnoteApp.app, slot); }
        catch (Throwable t) { Log.w(TAG, "resetKeyboardRow0: " + t); }
    }

    @JavascriptInterface
    public String keySymbols() {
        try { return io.github.atfa.lazytype.SettingsActivity.keySymbols(EnoteApp.app); }
        catch (Throwable t) { Log.w(TAG, "keySymbols: " + t); return "[]"; }
    }

    @JavascriptInterface
    public String symbolChoices(final String letter) {
        try { return io.github.atfa.lazytype.SettingsActivity.symbolChoices(EnoteApp.app, letter); }
        catch (Throwable t) { Log.w(TAG, "symbolChoices: " + t); return "[]"; }
    }

    @JavascriptInterface
    public void setKeySymbols(final String letter, final String symbols) {
        Log.i(TAG, "js setKeySymbols [" + letter + "] [" + symbols + "]");
        try { io.github.atfa.lazytype.SettingsActivity.setKeySymbols(EnoteApp.app, letter, symbols); }
        catch (Throwable t) { Log.w(TAG, "setKeySymbols: " + t); }
    }

    /** window.Android.currentKeySymbols(letter): 该字母当前生效的符号，JSON 数组。 */
    @JavascriptInterface
    public String currentKeySymbols(final String letter) {
        try { return io.github.atfa.lazytype.SettingsActivity.currentKeySymbols(EnoteApp.app, letter); }
        catch (Throwable t) { Log.w(TAG, "currentKeySymbols: " + t); return "[]"; }
    }

    @JavascriptInterface
    public void resetKeySymbols(final String letter) {
        try { io.github.atfa.lazytype.SettingsActivity.resetKeySymbols(EnoteApp.app, letter); }
        catch (Throwable t) { Log.w(TAG, "resetKeySymbols: " + t); }
    }

    /* ---- 回切与自动恢复 ---- */

    @JavascriptInterface
    public String keeperStatus() {
        try { return io.github.atfa.lazytype.SettingsActivity.keeperStatus(EnoteApp.app); }
        catch (Throwable t) { Log.w(TAG, "keeperStatus: " + t); return "未知"; }
    }

    @JavascriptInterface
    public void manageRecovery() {
        Log.i(TAG, "js manageRecovery");
        try { io.github.atfa.lazytype.SettingsActivity.manageRecoveryFrom(EnoteApp.app); }
        catch (Throwable t) { Log.w(TAG, "manageRecovery: " + t); }
    }

    /* ---- 权限总览：一次读全部授权状态 ---- */

    /**
     * window.Android.permissionsState(): 所有权限的当前状态，JSON 对象。
     * 键名即权限标识，值是 {granted:boolean, note:string}。设置页的「权限」一页只读这一次。
     */
    @JavascriptInterface
    public String permissionsState() {
        org.json.JSONObject out = new org.json.JSONObject();
        try {
            put(out, "imeOn", imeOn(), "系统输入法列表里有没有懒得记");
            put(out, "imeDefault", imeSelected(), "当前默认键盘是不是懒得记");
            put(out, "a11y", returnReady(), "回切服务的无障碍连接");
            put(out, "mic", micGranted(), "语音输入");
            put(out, "notify", notifyGranted(), "到期待办提醒");
            put(out, "exact", exactGranted(), "精确到点的提醒");
            put(out, "media", shotGranted(), "扫描相册里的新截图");
            put(out, "files", BackupFiles.canReadDirectory(EnoteApp.app), "导入导出与模型直读");
            put(out, "battery", batteryIgnoring(), "后台不被冻结");
        } catch (org.json.JSONException e) {
            Log.w(TAG, "permissionsState: " + e);
        }
        return out.toString();
    }

    private static void put(org.json.JSONObject o, String key, boolean granted, String note)
            throws org.json.JSONException {
        org.json.JSONObject item = new org.json.JSONObject();
        item.put("granted", granted);
        item.put("note", note);
        o.put(key, item);
    }

    /** window.Android.askFiles(): 申请「所有文件访问」（导入导出与模型直读要用）。 */
    @JavascriptInterface
    public void askFiles() {
        Log.i(TAG, "js askFiles");
        final MainActivity a = current.get();
        if (a != null) a.runOnUiThread(new Runnable() {
            public void run() { BackupFiles.requestAccess(a); }
        });
    }

    /* ---- 键盘设置：纯读写开关 ---- */

    /** window.Android.keyboardFlags(): 全部开关当前值，JSON 对象。 */
    @JavascriptInterface
    public String keyboardFlags() {
        try { return io.github.atfa.lazytype.SettingsActivity.keyboardFlags(EnoteApp.app); }
        catch (Throwable t) { Log.w(TAG, "keyboardFlags: " + t); return "{}"; }
    }

    /** window.Android.setKeyboardFlag(key, value): 写一个开关。 */
    @JavascriptInterface
    public void setKeyboardFlag(final String key, final int value) {
        Log.i(TAG, "js setKeyboardFlag " + key + "=" + value);
        try { io.github.atfa.lazytype.SettingsActivity.setKeyboardFlag(EnoteApp.app, key, value); }
        catch (Throwable t) { Log.w(TAG, "setKeyboardFlag: " + t); }
    }

    /** window.Android.polishPrompt(level): 某档提示词，JSON。 */
    @JavascriptInterface
    public String polishPrompt(final int level) {
        try { return io.github.atfa.lazytype.SettingsActivity.polishPrompt(EnoteApp.app, level); }
        catch (Throwable t) { Log.w(TAG, "polishPrompt: " + t); return "{}"; }
    }

    /** window.Android.setPolishPrompt(level, rules): 写某档提示词，空串恢复内置。 */
    @JavascriptInterface
    public void setPolishPrompt(final int level, final String rules) {
        Log.i(TAG, "js setPolishPrompt " + level + " len=" + (rules == null ? 0 : rules.length()));
        try { io.github.atfa.lazytype.SettingsActivity.setPolishPrompt(EnoteApp.app, level, rules); }
        catch (Throwable t) { Log.w(TAG, "setPolishPrompt: " + t); }
    }

    /** window.Android.resetPolishPrompts(): 三档全部恢复内置措辞。 */
    @JavascriptInterface
    public void resetPolishPrompts() {
        Log.i(TAG, "js resetPolishPrompts");
        try { io.github.atfa.lazytype.SettingsActivity.resetPolishPrompts(EnoteApp.app); }
        catch (Throwable t) { Log.w(TAG, "resetPolishPrompts: " + t); }
    }

    /* ---- 悬浮面板 ---- */

    /** window.Android.floatingPanel(): 当前是悬浮面板（true）还是底部面板（false）。 */
    @JavascriptInterface
    public boolean floatingPanel() {
        try { return io.github.atfa.lazytype.SettingsActivity.floatingPanel(EnoteApp.app); }
        catch (Throwable t) { Log.w(TAG, "floatingPanel: " + t); return false; }
    }

    /** window.Android.setFloatingPanel(on): 切换悬浮 / 底部面板。 */
    @JavascriptInterface
    public void setFloatingPanel(final boolean on) {
        Log.i(TAG, "js setFloatingPanel " + on);
        try { io.github.atfa.lazytype.SettingsActivity.setFloatingPanel(EnoteApp.app, on); }
        catch (Throwable t) { Log.w(TAG, "setFloatingPanel: " + t); }
    }

    /** window.Android.quickSlots(): 12 个槽位当前动作，JSON 数组。 */
    @JavascriptInterface
    public String quickSlots() {
        try { return io.github.atfa.lazytype.SettingsActivity.quickSlots(EnoteApp.app); }
        catch (Throwable t) { Log.w(TAG, "quickSlots: " + t); return "[]"; }
    }

    /** window.Android.quickChoices(): 可选动作清单，JSON 数组。 */
    @JavascriptInterface
    public String quickChoices() {
        try { return io.github.atfa.lazytype.SettingsActivity.quickChoices(EnoteApp.app); }
        catch (Throwable t) { Log.w(TAG, "quickChoices: " + t); return "[]"; }
    }

    /** window.Android.setQuickSlot(slot, id): 给槽位设动作。 */
    @JavascriptInterface
    public void setQuickSlot(final int slot, final String id) {
        Log.i(TAG, "js setQuickSlot " + slot + " " + id);
        try { io.github.atfa.lazytype.SettingsActivity.setQuickSlot(EnoteApp.app, slot, id); }
        catch (Throwable t) { Log.w(TAG, "setQuickSlot: " + t); }
    }

    /** window.Android.resetQuickSlot(slot): 单个槽位恢复默认。 */
    @JavascriptInterface
    public void resetQuickSlot(final int slot) {
        Log.i(TAG, "js resetQuickSlot " + slot);
        try { io.github.atfa.lazytype.SettingsActivity.resetQuickSlot(EnoteApp.app, slot); }
        catch (Throwable t) { Log.w(TAG, "resetQuickSlot: " + t); }
    }

    /** window.Android.resetAllQuickSlots(): 全部槽位恢复默认。 */
    @JavascriptInterface
    public void resetAllQuickSlots() {
        Log.i(TAG, "js resetAllQuickSlots");
        try { io.github.atfa.lazytype.SettingsActivity.resetAllQuickSlots(EnoteApp.app); }
        catch (Throwable t) { Log.w(TAG, "resetAllQuickSlots: " + t); }
    }

    /** window.Android.returnReady(): 回切服务（无障碍）当前是否可用。 */
    @JavascriptInterface
    public boolean returnReady() {
        try {
            return io.github.atfa.lazytype.SettingsActivity.returnReady(EnoteApp.app);
        } catch (Throwable t) { Log.w(TAG, "returnReady: " + t); return false; }
    }

    /** window.Android.returnStateText(): 回切服务状态的一句话描述。 */
    @JavascriptInterface
    public String returnStateText() {
        try {
            return io.github.atfa.lazytype.SettingsActivity.returnStateText(EnoteApp.app);
        } catch (Throwable t) { Log.w(TAG, "returnStateText: " + t); return "暂时无法确认"; }
    }

    /** window.Android.reviveReturn(): 立即重置退避并重新拉起回切服务。 */
    @JavascriptInterface
    public void reviveReturn() {
        Log.i(TAG, "js reviveReturn");
        try {
            io.github.atfa.lazytype.SettingsActivity.reviveReturn(EnoteApp.app);
        } catch (Throwable t) { Log.w(TAG, "reviveReturn: " + t); }
    }

    /** window.Android.openA11ySettings(): 系统无障碍设置页。 */
    @JavascriptInterface
    public void openA11ySettings() {
        Log.i(TAG, "js openA11ySettings");
        try {
            EnoteApp.app.startActivity(
                io.github.atfa.lazytype.SettingsActivity.accessibilitySettingsIntent()
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable t) { Log.w(TAG, "openA11ySettings: " + t); }
    }

    /** window.Android.askBattery(): open the standard battery-optimisation settings. */
    @JavascriptInterface
    public void askBattery() {
        final MainActivity a = current.get();
        Log.i(TAG, "js askBattery");
        if (a != null) a.runOnUiThread(new Runnable() {
            public void run() { KeepAlive.askIgnoreBattery(a); }
        });
    }

    /** window.Android.exactGranted(): true when exact alarms are allowed. */
    @JavascriptInterface
    public boolean exactGranted() {
        return Reminders.exactGranted(EnoteApp.app);
    }

    /** window.Android.askExact(): system page to allow precise reminders (API 31+). */
    @JavascriptInterface
    public void askExact() {
        Log.i(TAG, "js askExact");
        try { Reminders.askExact(EnoteApp.app); } catch (Throwable t) { Log.w(TAG, "askExact: " + t); }
    }

    /** window.Android.askNotify(): Android 13+ runtime permission for notifications. */
    @JavascriptInterface
    public void askNotify() {
        final MainActivity a = current.get();
        Log.i(TAG, "js askNotify");
        if (a != null) a.runOnUiThread(new Runnable() {
            public void run() { a.askNotifyPermission(); }
        });
    }

    /** window.Android.testNotify(): post one notification immediately (settings test button). */
    @JavascriptInterface
    public String testNotify() {
        try { return Reminders.testNotification(EnoteApp.app); }
        catch (Throwable t) { Log.w(TAG, "testNotify: " + t); return "{\"posted\":false}"; }
    }

    /** window.Android.testNotifyDelayed(ms): post after a delay (go home to see the banner). */
    @JavascriptInterface
    public String testNotifyDelayed(int delayMs) {
        try { return Reminders.testNotification(EnoteApp.app, Math.max(1000, delayMs)); }
        catch (Throwable t) { Log.w(TAG, "testNotifyDelayed: " + t); return "{\"posted\":false}"; }
    }

    /** window.Android.openNotifySettings(): vivo/Android app notification settings. */
    @JavascriptInterface
    public void openNotifySettings() {
        try { Reminders.openNotificationSettings(EnoteApp.app); }
        catch (Throwable t) { Log.w(TAG, "openNotifySettings: " + t); }
    }

    /** window.Android.notifyGranted(): true when notifications can be posted. */
    @JavascriptInterface
    public boolean notifyGranted() {
        return MainActivity.notifyGranted(EnoteApp.app);
    }

    /** window.Android.addToCalendar(title, dueMs): system calendar insert (R13-A). */
    @JavascriptInterface
    public void addToCalendar(final String title, final double dueMs) {
        final MainActivity a = current.get();
        Log.i(TAG, "js addToCalendar " + title + " " + dueMs);
        if (a != null) a.runOnUiThread(new Runnable() {
            public void run() { a.addToCalendar(title, (long) dueMs); }
        });
    }

    /** window.Android.setAlarm(dueMs, label): system alarm at the due time (R13-B). */
    @JavascriptInterface
    public void setAlarm(final double dueMs, final String label) {
        final MainActivity a = current.get();
        Log.i(TAG, "js setAlarm " + dueMs);
        if (a != null) a.runOnUiThread(new Runnable() {
            public void run() { a.setAlarm((long) dueMs, label); }
        });
    }

    /** window.Android.setTheme(mode): keeps the system bars in sync with the CSS theme. */
    @JavascriptInterface
    public void setTheme(final String mode) {
        final MainActivity a = current.get();
        Log.i(TAG, "js setTheme " + mode);
        if (a != null) a.runOnUiThread(new Runnable() {
            public void run() {
                Theme.apply(a, mode);
            }
        });
    }

    /** window.Android.themeMode(): resolved theme, so the WebView's first paint matches. */
    @JavascriptInterface
    public String themeMode() {
        return Theme.resolve();
    }

    /**
     * window.Android.isNight(): does the saved setting resolve to dark right now. "auto" is
     * answered from the system configuration, not from the activity theme — Chromium's
     * prefers-color-scheme follows the activity theme and reports light under a Light frame.
     */
    @JavascriptInterface
    public boolean isNight() {
        return "dark".equals(Theme.resolved(EnoteApp.app));
    }

    /**
     * window.Android.systemNight(): the system flag alone, ignoring the saved theme. The page asks
     * this when it resolves "auto"; asking isNight() would answer from the previously applied mode,
     * which is still the old choice for the instant right after the user picks 跟随系统.
     */
    @JavascriptInterface
    public boolean systemNight() {
        return Theme.systemNight(EnoteApp.app);
    }

    @JavascriptInterface
    public String status() {
        return statusStatic();
    }

    static String statusStatic() {
        return loaded ? nativeStatus() : "{\"error\":\"" + loadError + "\"}";
    }

    static String nameOf(String path) {
        int i = path.lastIndexOf('/');
        return i >= 0 ? path.substring(i + 1) : path;
    }
}
