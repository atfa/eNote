package dev.xduo.enote;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Parcelable;
import android.provider.OpenableColumns;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The system share target: "分享 → 懒得记" from any app.
 *
 * text/plain  -> handed to Go as-is
 * image/*     -> copied into the app's files dir, read by the local OCR engine, and only
 *                the recognised text goes on to the LLM (the image never leaves the phone)
 * audio/*     -> decoded to 16 kHz mono WAV (AudioDecode), read by the local vivo ASR engine;
 *                the transcript becomes the note and the WAV stays as an attachment (P18)
 *
 * The process is started here, so Bridge.init (Go) happens in EnoteApp.onCreate first.
 */
public class ShareActivity extends Activity {
    TextView label;
    volatile boolean done;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(busyView());
        startHandle(getIntent());
    }

    /** 转图 + 一行状态文字：分享处理期间屏幕上只有这一层。 */
    private View busyView() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        col.setPadding(pad, pad, pad, pad);
        ProgressBar pb = new ProgressBar(this);
        label = new TextView(this);
        label.setText("正在处理分享内容…");
        label.setTextSize(15f);
        label.setGravity(Gravity.CENTER);
        col.addView(pb, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tp.topMargin = pad / 2;
        col.addView(label, tp);
        ScrollView sc = new ScrollView(this);
        sc.addView(col);
        return sc;
    }

    /** 处理放后台线程（OCR + 网络不能卡主线程），完事留 1.2 秒给用户看结果。 */
    private void startHandle(final Intent it) {
        new Thread(new Runnable() {
            public void run() {
                handle(it);
                finish(1200);
            }
        }).start();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        startHandle(getIntent());
    }

    void handle(Intent it) {
        note("handle action=" + it.getAction() + " type=" + it.getType()
                + " text=" + (it.getStringExtra(Intent.EXTRA_TEXT) == null ? "null" : "yes"));
        String action = it.getAction();
        String type = it.getType() == null ? "" : it.getType();
        try {
            if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
                shareMultiple(it);
                return;
            }
            String text = it.getStringExtra(Intent.EXTRA_TEXT);
            String subject = it.getStringExtra(Intent.EXTRA_SUBJECT);
            Uri stream = it.getParcelableExtra(Intent.EXTRA_STREAM);
            if (stream != null && (type.isEmpty() || "*/*".equals(type) || "application/octet-stream".equals(type))) {
                String reported = getContentResolver().getType(stream);
                if (reported != null) type = reported;
            }
            if (stream != null && type.startsWith("audio/")) {
                ArrayList<Uri> one = new ArrayList<Uri>();
                one.add(stream);
                processAudio(one);
                return;
            }
            if (stream != null && type.startsWith("image/")) {
                shareImageWithText(stream, text, subject);
                return;
            }
            if (stream != null) {
                processFile(stream, type);
            } else if (text != null && text.trim().length() > 0) {
                shareText(text, subject);
            } else {
                ui("没有可保存的内容");
            }
        } catch (Throwable t) {
            Log.e(TAG, "share failed", t);
            ui("处理失败: " + t);
        }
    }

    /** 一次分享多张图：逐张走图片链路；分享多段音频则合并成一条笔记（多段语音）。 */
    private void shareMultiple(Intent it) {
        List<Uri> uris = sharedUris(it);
        if (uris.isEmpty()) return;
        String type = it.getType() == null ? "" : it.getType();
        if (type.startsWith("audio/")) {
            processAudio(new ArrayList<Uri>(uris));
            return;
        }
        shareDraftFiles(uris, it.getStringExtra(Intent.EXTRA_TEXT),
                it.getStringExtra(Intent.EXTRA_SUBJECT));
    }

    /** am / 某些 App 发的是 Uri[]，不是 ArrayList；两种都要认，单 Uri 也算「多个」的特例。 */
    private List<Uri> sharedUris(Intent it) {
        List<Uri> out = new ArrayList<Uri>();
        ArrayList<Uri> list = it.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
        if (list != null) { out.addAll(list); return out; }
        Parcelable[] arr = it.getParcelableArrayExtra(Intent.EXTRA_STREAM);
        if (arr != null) {
            for (Parcelable p : arr) if (p instanceof Uri) out.add((Uri) p);
            return out;
        }
        String[] paths = it.getStringArrayExtra(Intent.EXTRA_STREAM);
        if (paths != null) {
            for (String path : paths) if (path != null) out.add(Uri.parse(path));
            return out;
        }
        Uri one = it.getParcelableExtra(Intent.EXTRA_STREAM);
        if (one != null) out.add(one);
        return out;
    }

    /** 多图 / 多文件不直接逐条入队，先收进「记一笔」草稿，让用户一次确认后再提交。 */
    private void shareDraftFiles(List<Uri> uris, String text, String subject) {
        JSONArray files = new JSONArray();
        int failed = 0;
        for (Uri uri : uris) {
            File copy = null;
            try {
                String mime = mimeFor(uri);
                copy = copyToDraftInbox(uri, extFor(mime));
                JSONObject media = new JSONObject()
                        .put("path", copy.getAbsolutePath())
                        .put("name", displayName(uri))
                        .put("mime", mime);
                if (mime.startsWith("image/")) {
                    OcrHelper.Out o = OcrHelper.get(this).recognizeFile(copy.getAbsolutePath());
                    if (o.text != null && !o.text.isEmpty()) {
                        media.put("ocr", o.text.length() > 12000 ? o.text.substring(0, 12000) : o.text);
                    }
                    if (o.error != null && !o.error.isEmpty()) media.put("ocrError", o.error);
                    ui("正在识别图片（本机 OCR）…");
                }
                files.put(media);
            } catch (Throwable t) {
                failed++;
                if (copy != null && !copy.delete()) Log.w(TAG, "Could not clean incomplete draft file");
                note("draft share file failed: " + t);
                Log.e(TAG, "draft share failed", t);
            }
        }
        note("draft share staged=" + files.length() + " failed=" + failed);
        if (files.length() == 0) {
            ui("没有可保存的文件");
            return;
        }
        try {
            JSONObject payload = new JSONObject().put("files", files);
            if (text != null && !text.trim().isEmpty()) payload.put("text", text.trim());
            if (subject != null && !subject.trim().isEmpty()) payload.put("subject", subject.trim());
            if (failed > 0) payload.put("error", failed + " 个文件读取失败");
            MainActivity.pendingDraftShare = payload.toString();
        } catch (Throwable t) {
            Log.e(TAG, "draft share payload failed", t);
            ui("处理失败: " + t);
            return;
        }
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        open.putExtra("draftShare", "1");
        startActivity(open);
        ui(files.length() + (failed > 0 ? " 个文件已收进草稿（" + failed + " 个失败）" : " 个文件已收进草稿，可在「记一笔」里确认"));
    }

    /** 分享进来的 mime 可能是通配符，以系统实际解析出的类型为准。 */
    private String mimeFor(Uri uri) {
        String mime = "";
        try {
            String reported = getContentResolver().getType(uri);
            if (reported != null) mime = reported;
        } catch (Throwable ignored) {
        }
        if (mime.isEmpty() || mime.contains("*") || "application/octet-stream".equals(mime)) {
            String declared = getIntent().getType();
            mime = declared == null ? "application/octet-stream" : declared;
        }
        if (mime.contains("*") || mime.isEmpty()) mime = "application/octet-stream";
        return mime;
    }

    /** Draft 文件必须以 draft- 开头，/api/draft 只接受 inbox 下这个前缀。 */
    File copyToDraftInbox(Uri uri, String defExt) throws Exception {
        String name = displayName(uri);
        String ext = defExt;
        int dot = name.lastIndexOf('.');
        if (dot > 0 && dot > name.length() - 7) ext = name.substring(dot);
        if (!ext.matches("\\.[A-Za-z0-9]{1,8}")) ext = defExt;
        File out = File.createTempFile("draft-", ext, OcrHelper.inboxDir(this));
        try (InputStream in = getContentResolver().openInputStream(uri);
             FileOutputStream output = new FileOutputStream(out)) {
            if (in == null) throw new IOException("Shared file has no stream");
            byte[] buf = new byte[65536];
            int count;
            while ((count = in.read(buf)) != -1) output.write(buf, 0, count);
        } catch (Exception e) {
            if (!out.delete()) Log.w(TAG, "Could not clean incomplete draft file");
            throw e;
        }
        return out;
    }

    /** 一张图 + 附带文字：图走图片链路，文字另存一条。 */
    private void shareImageWithText(Uri stream, String text, String subject) {
        processImage(stream);
        if (text != null && text.trim().length() > 0) {
            Bridge.enqueueText(text, subject, "share-text");
        }
    }

    /** 只有文字：直接入队，AI 解析在 Go 侧跑。 */
    private void shareText(String text, String subject) {
        String r = Bridge.enqueueText(text, subject, "share-text");
        note("enqueueText -> " + r);
        ui("已保存文字，AI 解析中…");
    }

    static final String TAG = "enote-share";

    void processImage(Uri uri) {
        ui("正在识别图片…");
        try {
            File f = copyToInbox(uri);
            ui("正在识别图片（本机 OCR）…");
            OcrHelper.Out o = OcrHelper.get(this).recognizeFile(f.getAbsolutePath());
            ui(o.error.isEmpty() ? "识别完成，AI 解析中…" : o.error);
            Bridge.enqueueImage(null, f.getAbsolutePath(), f.getName(),
                    o.text, o.ms, o.error, "share-image");
        } catch (Throwable t) {
            Log.e(TAG, "image failed", t);
            ui("图片处理失败: " + t);
            Bridge.enqueueImage(null, "", displayName(uri), "", 0,
                    "图片处理失败: " + t, "share-image");
        }
    }

    void processFile(Uri uri, String declaredMime) {
        ui("正在保存文件…");
        String mime = declaredMime.isEmpty() || declaredMime.contains("*")
                ? "application/octet-stream" : declaredMime;
        try {
            String m = getContentResolver().getType(uri);
            if (m != null && !m.isEmpty() && !m.contains("*") && !"application/octet-stream".equals(m)) mime = m;
        } catch (Throwable ignored) {
        }
        try {
            File f = copyToInbox(uri, extFor(mime));
            ui("已保存：" + f.getName());
            Bridge.enqueueFile(f.getAbsolutePath(), displayName(uri), mime, "", "share-file");
        } catch (Throwable t) {
            Log.e(TAG, "file failed", t);
            ui("文件处理失败: " + t);
            Bridge.enqueueFile("", displayName(uri), mime,
                    "文件处理失败: " + t, "share-file");
        }
    }

    /**
     * 分享进来的语音：解码成 16k 单声道 WAV → 本机离线引擎识别 → 文本 + 音频一起入队。
     * 多条音频 = 一条笔记（多段），每段音频各自挂附件（所以可以「重新识别语音」）。
     * 只留解码后的 16k WAV：引擎只吃这个格式（SttHelper.readWav），重识别才走得通。
     */
    void processAudio(List<Uri> uris) {
        ui(uris.size() > 1 ? "正在准备 " + uris.size() + " 段语音…" : "正在准备语音…");
        JSONArray segs = new JSONArray();
        String err = "";
        long t0 = System.currentTimeMillis();
        for (Uri u : uris) {
            try {
                File src = copyToInbox(u, extForAudio(u));
                ui("正在解码音频…");
                File wav = AudioDecode.toWav16k(this, src);
                if (!src.equals(wav)) src.delete();
                ui("正在识别语音（本机）…");
                String txt = SttHelper.get(this).recognizeFile(wav.getAbsolutePath());
                JSONObject s = new JSONObject();
                s.put("text", txt == null ? "" : txt);
                s.put("path", wav.getAbsolutePath());
                s.put("name", displayName(u));
                segs.put(s);
            } catch (Throwable t) {
                Log.e(TAG, "audio failed", t);
                err = "音频处理失败: " + t;
            }
        }
        long ms = System.currentTimeMillis() - t0;
        String r = Bridge.enqueueVoice(null, segs.toString(), ms, err, "share-voice");
        note("enqueueVoice segs=" + segs.length() + " ms=" + ms + " -> " + r);
        if (r.contains("\"error\"") && err.isEmpty()) {
            ui("没识别到文字");
        } else {
            ui(err.isEmpty() ? "已保存语音，AI 解析中…" : err);
        }
    }

    /** 复制进来时给的默认扩展名（解码器自己嗅探容器，扩展名只是看起来对劲）。 */
    static String extForAudio(Uri uri) {
        String t = uri == null ? null : uri.toString();
        if (t != null) {
            String s = t.toLowerCase();
            if (s.contains(".mp3")) return ".mp3";
            if (s.contains(".wav")) return ".wav";
            if (s.contains(".ogg") || s.contains(".opus")) return ".ogg";
            if (s.contains(".amr")) return ".amr";
            if (s.contains(".3gp")) return ".3gp";
        }
        return ".m4a";
    }

    static String extFor(String mime) {
        if (mime == null) return ".bin";
        if (mime.startsWith("image/")) return ".jpg";
        if (mime.contains("pdf")) return ".pdf";
        if (mime.startsWith("text/")) return ".txt";
        if (mime.contains("zip")) return ".zip";
        return ".bin";
    }

    File copyToInbox(Uri uri) throws Exception {
        return copyToInbox(uri, ".jpg");
    }

    File copyToInbox(Uri uri, String defExt) throws Exception {
        String name = displayName(uri);
        String ext = defExt;
        int dot = name.lastIndexOf('.');
        if (dot > 0 && dot > name.length() - 7) ext = name.substring(dot);
        if (!ext.matches("\\.[A-Za-z0-9]{1,8}")) ext = defExt;
        File out = File.createTempFile("shared-", ext, OcrHelper.inboxDir(this));
        try (InputStream in = getContentResolver().openInputStream(uri);
             FileOutputStream output = new FileOutputStream(out)) {
            if (in == null) throw new IOException("Shared file has no stream");
            byte[] buf = new byte[65536];
            int count;
            while ((count = in.read(buf)) != -1) output.write(buf, 0, count);
        } catch (Exception e) {
            if (!out.delete()) Log.w(TAG, "Could not clean incomplete shared file");
            throw e;
        }
        return out;
    }

    String displayName(Uri uri) {
        try {
            Cursor c = getContentResolver().query(uri,
                    new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null) {
                try {
                    if (c.moveToFirst()) {
                        String s = c.getString(0);
                        if (s != null && s.length() > 0) return s;
                    }
                } finally {
                    c.close();
                }
            }
        } catch (Throwable ignored) {
        }
        String last = uri.getLastPathSegment();
        return last == null ? "image.jpg" : last;
    }

    void note(String m) {
        Log.i(TAG, m);
        try (java.io.OutputStreamWriter w = new java.io.OutputStreamWriter(
                new java.io.FileOutputStream(new File(getFilesDir(), "testlog.txt"), true), "UTF-8")) {
            w.write(String.format(java.util.Locale.US, "%.3f share: %s\n",
                    System.currentTimeMillis() / 1000.0, m));
        } catch (Exception ignored) {
        }
    }

    void ui(final String s) {
        runOnUiThread(new Runnable() {
            public void run() {
                label.setText(s);
            }
        });
    }

    void finish(final int ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
        runOnUiThread(new Runnable() {
            public void run() {
                Intent i = new Intent(ShareActivity.this, MainActivity.class);
                i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    startActivity(i);
                } catch (Throwable t) {
                    Toast.makeText(ShareActivity.this, "已加入 懒得记", Toast.LENGTH_SHORT).show();
                }
                finish();
            }
        });
    }
}
