package dev.xduo.enote;

import android.app.Activity;
import android.content.res.Configuration;
import android.os.Build;
import android.view.View;
import android.view.Window;

/**
 * Keeps the system bars in sync with the WebView theme. The UI owns the palette (CSS
 * variables in go/ui/css/tokens.css); Java only paints the status/navigation bars to match, so the
 * status bar never shows a strip of the wrong colour when the theme changes.
 */
public class Theme {
    public static final int BG_LIGHT = 0xFFF5F7FB, BG_DARK = 0xFF0B0F14;
    static volatile String mode = "light";

    /** Resolves light | dark | auto against the system night mode. */
    public static boolean isNight(String mode) {
        if ("dark".equals(mode)) return true;
        if (!"auto".equals(mode)) return false;
        Activity a = Bridge.current.get();
        if (a == null) return false;
        return isNightFor(a);
    }

    /** System night flag of one context, without going through the static mode. */
    static boolean isNightFor(android.content.Context c) {
        if (c == null) return false;
        return (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    /** System night flag, preferring the live activity over the application context. */
    public static boolean systemNight(android.content.Context c) {
        Activity a = Bridge.current.get();
        return isNightFor(a != null ? a : c);
    }

    public static String resolve() {
        return isNight(mode) ? "dark" : "light";
    }

    /**
     * Resolves the saved mode against the system night setting, independent of the activity
     * whose Configuration can be stale. The WebView asks through Bridge.isNight(): with an
     * "auto" setting the page must follow the system, not what Chromium guesses from the
     * activity theme.
     */
    public static String resolved(android.content.Context c) {
        return resolvedFor(mode, c);
    }

    /** Same resolution with an explicit saved mode: the IME settings page reads settings.json itself. */
    public static String resolvedFor(String savedMode, android.content.Context c) {
        if ("dark".equals(savedMode)) return "dark";
        if ("light".equals(savedMode)) return "light";
        /* 自动：优先问当前 Activity。桌面/分屏模式下窗口可以有各自的 Configuration，
           应用上下文的 uiMode 可能落后于窗口实际生效的那个。 */
        android.app.Activity a = Bridge.current.get();
        android.content.Context source = a != null ? a : c;
        return isNightFor(source) ? "dark" : "light";
    }

    /** Reads the saved theme straight out of settings.json so the very first frame is right. */
    public static String loadMode(android.content.Context c) {
        try {
            java.io.File f = new java.io.File(c.getFilesDir(), "enote/settings.json");
            byte[] b = new byte[(int) f.length()];
            java.io.InputStream in = new java.io.FileInputStream(f);
            try {
                int n = 0;
                while (n < b.length) {
                    int k = in.read(b, n, b.length - n);
                    if (k <= 0) break;
                    n += k;
                }
            } finally {
                in.close();
            }
            String m = new org.json.JSONObject(new String(b, "UTF-8")).optString("theme", "light");
            return ("dark".equals(m) || "auto".equals(m)) ? m : "light";
        } catch (Throwable t) {
            return "light";
        }
    }

    /** Called from onCreate/onResume and from JS via Android.setTheme(mode). */
    @SuppressWarnings("deprecation")
    public static void apply(Activity a, String m) {
        if (a == null) return;
        if (m != null && m.length() > 0) mode = m;
        /* 用传进来的这个 Activity 自己解，不靠 Bridge.current：onCreate 时 current 还没设，
           那时候去问它会得到 null → 系统暗色下首帧却按亮色画系统栏。 */
        boolean night = "dark".equals(mode) || ("auto".equals(mode) && isNightFor(a));
        android.util.Log.i("enote", "theme apply mode=" + mode + " night=" + night);
        Window w = a.getWindow();
        w.setStatusBarColor(night ? BG_DARK : BG_LIGHT);
        w.setNavigationBarColor(night ? BG_DARK : 0xFFFFFFFF);
        int vis = w.getDecorView().getSystemUiVisibility();
        vis &= ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        if (!night) {
            // Dark icons need a light background behind them, which the status bar now has.
            vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 27) vis |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        w.getDecorView().setSystemUiVisibility(vis);
    }
}
