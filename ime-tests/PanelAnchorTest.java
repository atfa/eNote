package io.github.atfa.lazytype;

public final class PanelAnchorTest {
    public static void main(String[] args) {
        near(PanelAnchor.DEFAULT, .70f);
        near(PanelAnchor.clamp(.70f, 2000, 300, 60), .70f);
        near(PanelAnchor.clamp(0f, 2000, 300, 60), (150f + 60f) / 2000f);
        near(PanelAnchor.clamp(1f, 2000, 300, 60), 1f - (150f + 60f) / 2000f);
        near(PanelAnchor.clamp(.5f, 0, 300, 60), PanelAnchor.DEFAULT);
        check(PanelAnchor.panelTop(.5f, 2000, 300) == 850);
        check(PanelAnchor.dotTop(.5f, 2000, 96) == 952);
        // A fraction at either bound still keeps a 300px panel fully on screen.
        int top = PanelAnchor.panelTop(PanelAnchor.clamp(0f, 2000, 300, 60), 2000, 300);
        check(top == 60);
        check(PanelAnchor.panelTop(PanelAnchor.clamp(1f, 2000, 300, 60), 2000, 300) == 2000 - 60 - 300);
        System.out.println("PanelAnchor tests passed");
    }

    private static void near(float actual, float expected) {
        check(Math.abs(actual - expected) < 1e-5f);
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected panel anchor");
    }
}
