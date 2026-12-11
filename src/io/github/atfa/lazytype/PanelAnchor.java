package io.github.atfa.lazytype;

/**
 * Vertical anchor for the floating panel: one persisted fraction of the screen height, shared by the
 * collapsed dot and the expanded panel. Horizontal placement stays derived from the screen width.
 */
final class PanelAnchor {
    /** Both states centre here by default, matching the original 68% dot / 70% panel layout. */
    static final float DEFAULT = .70f;

    private PanelAnchor() {}

    /** Keeps the expanded panel and the dot inside the screen with a margin at each end. */
    static float clamp(float fraction, int screenHeight, int panelHeight, int margin) {
        if (screenHeight <= 0) return DEFAULT;
        float min = (panelHeight / 2f + margin) / screenHeight;
        float max = 1f - min;
        if (min >= max) return .5f;
        return Math.max(min, Math.min(max, fraction));
    }

    static int dotTop(float fraction, int screenHeight, int dot) {
        return Math.round(screenHeight * fraction - dot / 2f);
    }

    static int panelTop(float fraction, int screenHeight, int height) {
        return Math.round(screenHeight * fraction - height / 2f);
    }
}
