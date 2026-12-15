package dev.xduo.enote;

import android.app.Activity;
import android.content.ContentValues;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;
import android.webkit.DownloadListener;
import android.webkit.WebView;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * WebView 的下载入口：邮件附件（以及将来其它附件）的字节由 Go 服务流式发出，
 * 这里把它落到系统 Download 目录，交给下载管理器之外的路径 —— 不需要额外权限，
 * 也不会在通知栏留下一条永远清不掉的下载项。
 *
 * 为什么不用 android.app.DownloadManager：它要求 URL 能被系统进程访问，
 * 而我们的服务只监听 127.0.0.1 的随机端口，且 WebView 请求带不上 X-eNote-Session。
 * 自己取一次更可控，也能在失败时把原因直接告诉页面。
 *
 * 落盘位置 Download/eNote-mail/：与笔记附件分开，邮件附件不属于任何笔记，
 * 混进 inbox/ 会让附件页出现用户没导入过的东西。
 */
final class WebDownloads implements DownloadListener {
    private static final String TAG = "enote";
    private static final String SUBDIR = "eNote-mail";

    private final Activity activity;
    private final WebView web;

    WebDownloads(Activity activity, WebView web) {
        this.activity = activity;
        this.web = web;
    }

    @Override
    public void onDownloadStart(String url, String userAgent, String contentDisposition,
                                String mimeType, long contentLength) {
        new Thread(() -> {
            String name = "";
            try {
                name = filenameOf(url, contentDisposition);
                HttpURLConnection connection = open(url);
                try {
                    int code = connection.getResponseCode();
                    if (code != 200) throw new java.io.IOException("HTTP " + code);
                    // 服务端给的是编码后的文件名，以它为准；拿不到才用 URL 里带的。
                    String fromHeader = filenameOfHeader(connection.getHeaderField("Content-Disposition"));
                    if (fromHeader != null && !fromHeader.isEmpty()) name = fromHeader;
                    String saved = save(name, connection.getInputStream());
                    notifyPage(true, saved);
                } finally {
                    connection.disconnect();
                }
            } catch (Throwable t) {
                Log.w(TAG, "download failed " + name + ": " + t);
                notifyPage(false, t.getMessage() == null ? "下载失败" : t.getMessage());
            }
        }, "enote-download").start();
    }

    private HttpURLConnection open(String url) throws Exception {
        // 只允许本机回环地址：邮件正文里的外链不能借这个通道被下载到本地。
        Uri target = Uri.parse(url);
        if (!"http".equals(target.getScheme()) || !"127.0.0.1".equals(target.getHost())) {
            throw new java.io.IOException("只支持本机下载地址");
        }
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(180000);
        // /api/mail/att 不在 requireOpenAISession 的保护范围内，不需要 X-eNote-Session；
        // 服务只监听 127.0.0.1，地址本身就是访问控制。
        return connection;
    }

    private String save(String name, InputStream input) throws Exception {
        String safe = sanitize(name);
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, safe);
            values.put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream");
            values.put(MediaStore.Downloads.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/" + SUBDIR);
            values.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            Uri entry = activity.getContentResolver().insert(collection, values);
            if (entry == null) throw new java.io.IOException("无法在 Download 创建文件");
            boolean finished = false;
            try {
                try (OutputStream out = activity.getContentResolver().openOutputStream(entry)) {
                    if (out == null) throw new java.io.IOException("无法写入下载文件");
                    copy(input, out);
                }
                values.clear();
                values.put(MediaStore.Downloads.IS_PENDING, 0);
                if (activity.getContentResolver().update(entry, values, null, null) != 1) {
                    throw new java.io.IOException("无法完成下载");
                }
                finished = true;
            } finally {
                if (!finished) activity.getContentResolver().delete(entry, null, null);
            }
            return SUBDIR + "/" + safe;
        }
        // API 29 以下没有 MediaStore.Downloads 的 RELATIVE_PATH，退回应用私有目录：
        // 需要 WRITE_EXTERNAL_STORAGE 才能直接写公共目录，为一个附件去要权限不划算。
        java.io.File dir = new java.io.File(activity.getExternalFilesDir(null), SUBDIR);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new java.io.IOException("无法创建下载目录");
        java.io.File out = new java.io.File(dir, safe);
        try (OutputStream os = new java.io.FileOutputStream(out)) {
            copy(input, os);
        }
        return out.getAbsolutePath();
    }

    private static void copy(InputStream input, OutputStream out) throws Exception {
        byte[] buf = new byte[65536];
        int n;
        while ((n = input.read(buf)) > 0) out.write(buf, 0, n);
        out.flush();
    }

    /** 把结果回给页面：成功给保存位置，失败给原因，都用同一条自绘 toast。 */
    private void notifyPage(boolean ok, String message) {
        final String text = ok ? "已保存到 Download/" + message : message;
        activity.runOnUiThread(() -> {
            try {
                String js = "window.__enoteMailDownload && window.__enoteMailDownload("
                        + (ok ? "true" : "false") + "," + quote(text) + ")";
                web.evaluateJavascript(js, null);
            } catch (Throwable t) {
                Log.w(TAG, "download notify: " + t);
            }
        });
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ") + "\"";
    }

    /** 从 URL 或 Content-Disposition 里取文件名。 */
    private static String filenameOf(String url, String disposition) {
        String fromHeader = filenameOfHeader(disposition);
        if (fromHeader != null && !fromHeader.isEmpty()) return fromHeader;
        try {
            String path = Uri.parse(url).getLastPathSegment();
            if (path != null && !path.isEmpty()) return URLDecoder.decode(path, "UTF-8");
        } catch (Throwable ignored) {
        }
        return "附件";
    }

    /** Content-Disposition 的 RFC 5987 形式（filename*=UTF-8''…）与普通 filename= 都认。 */
    private static String filenameOfHeader(String disposition) {
        if (disposition == null || disposition.isEmpty()) return null;
        for (String part : disposition.split(";")) {
            String p = part.trim();
            if (p.regionMatches(true, 0, "filename*=", 0, 10)) {
                String v = p.substring(10);
                int i = v.indexOf("''");
                if (i >= 0) v = v.substring(i + 2);
                try {
                    return URLDecoder.decode(v, StandardCharsets.UTF_8.name());
                } catch (Throwable ignored) {
                    return v;
                }
            }
            if (p.regionMatches(true, 0, "filename=", 0, 9)) {
                String v = p.substring(9).trim();
                if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
                    v = v.substring(1, v.length() - 1);
                }
                try {
                    return URLDecoder.decode(v, StandardCharsets.UTF_8.name());
                } catch (Throwable ignored) {
                    return v;
                }
            }
        }
        return null;
    }

    /** 文件名清洗：去掉路径分隔符与控制字符，避免写到目标目录之外。 */
    static String sanitize(String name) {
        String n = name == null ? "" : name.trim();
        n = n.replace('/', '_').replace('\\', '_');
        StringBuilder b = new StringBuilder(n.length());
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            if (c < 0x20 || c == 0x7f) continue;
            b.append(c);
        }
        n = b.toString().trim();
        if (n.isEmpty() || n.equals(".") || n.equals("..")) return "附件";
        if (n.length() > 120) n = n.substring(0, 120);
        return n;
    }
}
