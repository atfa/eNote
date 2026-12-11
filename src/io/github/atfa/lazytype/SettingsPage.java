package io.github.atfa.lazytype;

import android.view.View;
import android.widget.LinearLayout;

/**
 * One screen of the settings hierarchy: a scrollable body plus an optional custom header.
 * The host activity keeps a stack of pages, so deep settings (voice model, polish model,
 * accessibility recovery) each live on their own short page instead of stretching one
 * endless scroll. {@link #refresh()} is broadcast by the host whenever the page becomes
 * visible again, the window regains focus, or the return-service state changes.
 */
abstract class SettingsPage {
    final SettingsActivity host;
    private LinearLayout body;
    private View root;

    SettingsPage(SettingsActivity host) {
        this.host = host;
    }

    /** Fills the scrollable body with cards and rows. Called once, lazily. */
    abstract void build(LinearLayout body);

    /** Custom header (the brand hero on the home page); null shows the default back bar. */
    View header() { return null; }

    /** Bar title for subpages; ignored when {@link #header()} supplies one. */
    String title() { return ""; }

    /** Re-read live state (installed models, service status, current target, permission). */
    void refresh() {}

    /** Pinned below the scroll area; the keyboard look page keeps its live preview here. */
    View footer() { return null; }

    /** Return-service state machine updates; only the pages that show status override this. */
    void stateChanged(A11yLifecycle.State state, int retries) {}

    View view() {
        if (root == null) {
            root = new LinearLayout(host);
            ((LinearLayout) root).setOrientation(LinearLayout.VERTICAL);
            root.setBackgroundResource(R.drawable.app_bg);
            body = new LinearLayout(host);
            body.setOrientation(LinearLayout.VERTICAL);
            body.setFocusableInTouchMode(true);
            body.setPadding(SettingsUi.dp(host, 18), dp(2), SettingsUi.dp(host, 18), dp(20));
            android.widget.ScrollView scroll = new android.widget.ScrollView(host);
            scroll.addView(body, new LinearLayout.LayoutParams(-1, -2));
            ((LinearLayout) root).addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
            build(body);
            View footer = footer();
            if (footer != null) ((LinearLayout) root).addView(footer, new LinearLayout.LayoutParams(-1, -2));
        }
        return root;
    }

    private int dp(int value) { return SettingsUi.dp(host, value); }
}