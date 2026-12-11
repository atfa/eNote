package dev.xduo.enote;

import android.app.Application;
import android.content.Context;
import android.util.Log;

/**
 * Process entry: loads libenote.so, hands the files dir to Go (config, store, worker,
 * HTTP server) and warms up the offline OCR engine.
 *
 * The share receiver can start the process without any Activity, so everything the app
 * needs must be initialised here, not in an Activity.
 */
public class EnoteApp extends Application {
    public static final String TAG = "enote";
    static Context app;

    @Override
    public void onCreate() {
        super.onCreate();
        app = getApplicationContext();
        try {
            Bridge.init(app);
        } catch (Throwable t) {
            Log.e(TAG, "Bridge.init failed", t);
        }
        // 只预热设置页选中的那个引擎：两个都是单线程 executor + 各自一套 session，
        // 同时热着白占内存（ORT 每个 session 都是百 MB 级）。引擎信息（ocrInfo）也由
        // 各自第一次识别时上报，设置卡上那条「初始化中」不会卡住。
        OcrRouter.warmUp(app);
        SttHelper.get(app).initAsync();
        Reminders.ensureChannel(app);
        // 常驻后台开关是用户自己开的，进程被回收后要恢复；首启或后台启动失败时会静默忽略。
        KeepAlive.resumeIfEnabled(app);
        // P11：监听相册变化，截完图 1~2 秒就进暂存区，不用等用户重进 app 才发现有新截图
        Shots.watch(this);
    }
}
