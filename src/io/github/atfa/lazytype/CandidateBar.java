package io.github.atfa.lazytype;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.os.Trace;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * The candidate strip that sits directly above the keys while a word is being composed.
 *
 * Collapsed it shows the composing letters and up to eight candidates; the trailing arrow turns it
 * into a six-column grid so every alternative the decoder returned stays one tap away. Nothing here
 * knows about the editor: a pick is reported to the host, which commits it.
 */
final class CandidateBar extends LinearLayout {
    interface Host {
        void pickCandidate(SimeEngine.Candidate candidate);

        /** The arrow was tapped: the host re-decodes with a wider net and calls {@link #fill}. */
        void requestMoreCandidates();
    }

    private static final int ROW_H_DP = 40, CHIP_H_DP = 28, MAX_ROW = 8, COLUMNS = 6;

    private final Context context;
    private final View keyRows;
    private final Host host;
    private final TextView preedit;
    private final LinearLayout row;
    private final HorizontalScrollView scroll;
    private final GridLayout grid;
    private final android.widget.ScrollView expandedPanel;
    private final TextView expand;
    private final List<SimeEngine.Candidate> gridCandidates = new ArrayList<>();
    private String buffer = "";
    private String shownBuffer = "";
    private boolean expanded, english;
    private final int candidateSp;

    CandidateBar(Context context, View keyRows, Host host) {
        super(context);
        this.context = context;
        this.keyRows = keyRows;
        this.host = host;
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setBackground(background(0x14000000, 0));

        LinearLayout head = new LinearLayout(context);
        head.setOrientation(HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(10), 0, dp(6), 0);

        candidateSp = ImeSettings.kbCandidateFontSize(context);
        preedit = new TextView(context);
        Ui.text(preedit, Math.max(10f, candidateSp - 2f), 0xFF8FF0D0, 1.1f);
        Ui.medium(preedit);
        preedit.setSingleLine(true);
        preedit.setMaxWidth(dp(110));
        preedit.setEllipsize(android.text.TextUtils.TruncateAt.START);
        head.addView(preedit, new LayoutParams(-2, -2));

        scroll = new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        row = new LinearLayout(context);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(6), 0, 0, 0);
        scroll.addView(row, new HorizontalScrollView.LayoutParams(-2, -1));
        head.addView(scroll, new LayoutParams(0, -1, 1));

        expand = new TextView(context);
        Ui.text(expand, 14, 0xFFA9C6BC, 1f);
        expand.setText("▾");
        expand.setGravity(Gravity.CENTER);
        expand.setContentDescription("展开候选");
        expand.setOnClickListener(view -> {
            if (expanded) collapse();
            else host.requestMoreCandidates();
        });
        head.addView(expand, new LayoutParams(dp(34), -1));

        addView(head, new LayoutParams(-1, dp(ROW_H_DP)));

        grid = new GridLayout(context);
        grid.setColumnCount(COLUMNS);
        // Bound-based rows keep every fixed-height chip on the same top edge; baseline alignment
        // made a two-line red repair cell sit lower than the one-line green first candidate.
        grid.setAlignmentMode(GridLayout.ALIGN_BOUNDS);
        grid.setPadding(dp(8), 0, dp(8), dp(4));
        expandedPanel = new android.widget.ScrollView(context);
        expandedPanel.setBackgroundColor(0xFF102320);
        expandedPanel.setClickable(true);
        expandedPanel.addView(grid, new android.widget.ScrollView.LayoutParams(-1, -2));
        expandedPanel.setVisibility(GONE);
    }

    /** English mode keeps the letters visible but drops the pinyin label colour. */
    void setEnglish(boolean value) { english = value; }

    View expandedPanel() { return expandedPanel; }

    boolean expanded() { return expanded; }

    /** Renders one decode: the composing letters plus the candidates the engine returned. */
    void fill(Composition.Snapshot snapshot) {
        Trace.beginSection("lazytype.candidateFill");
        try {
            fillStrip(snapshot, java.util.Collections.emptyList());
            if (expanded) replaceGrid(snapshot.candidates);
        } finally {
            Trace.endSection();
        }
    }

    void showRepairPreview(Composition.Snapshot snapshot, List<SimeEngine.Candidate> inline,
            List<SimeEngine.Candidate> repairs) {
        if (!inline.isEmpty()) fillStrip(snapshot, inline);
        if (expanded) {
            int previousSize = gridCandidates.size();
            Composition.mergeRepairs(gridCandidates, repairs);
            appendGridCells(previousSize);
        }
    }

    private void fillStrip(Composition.Snapshot snapshot, List<SimeEngine.Candidate> inlineRepairs) {
        List<SimeEngine.Candidate> candidates = Composition.withRepairs(snapshot.buffer,
                snapshot.candidates, inlineRepairs,
                Composition.onlyLiteral(snapshot.buffer, snapshot.candidates));
        buffer = snapshot.buffer;
        preedit.setText(snapshot.buffer);
        preedit.setTextColor(english ? 0xFFA9C6BC : 0xFF8FF0D0);
        row.removeAllViews();
        int shown = Math.min(candidates.size(), MAX_ROW);
        int first = firstFullCover(candidates, snapshot.buffer);
        for (int i = 0; i < shown; i++) {
            final SimeEngine.Candidate candidate = candidates.get(i);
            row.addView(candidateChip(candidate, i == first));
        }
        // A swiped-away strip has to come back to the first candidate whenever this is a different
        // word rather than the same one being typed further. Before this, picking a candidate left
        // the offset in place: the next decode rendered its chips under a stale scroll position.
        if (!inlineRepairs.isEmpty() || !Composition.continuesBuffer(shownBuffer, buffer)) {
            scroll.scrollTo(0, 0);
        }
        shownBuffer = buffer;
        // A typo may leave only the literal spelling. The repair preview still needs its entry.
        expand.setVisibility(candidates.size() > 1 || expanded || snapshot.offerRepair ? VISIBLE : INVISIBLE);
        setVisibility(VISIBLE);
    }

    /** The chip space would commit: the first non-repair candidate covering the whole buffer. */
    private int firstFullCover(List<SimeEngine.Candidate> candidates, String buffer) {
        for (int i = 0; i < candidates.size(); i++) {
            SimeEngine.Candidate candidate = candidates.get(i);
            if (candidate.repairedSpelling == null && candidate.consumed == buffer.length()) return i;
        }
        return 0;
    }

    /** English completion strip: the typed word on the left, whole-word completions on the right. */
    void fillEnglish(String prefix, List<SimeEngine.Candidate> words) {
        fill(new Composition.Snapshot(prefix,
                words == null ? new ArrayList<>() : words, new int[0]));
        preedit.setTextColor(0xFFA9C6BC);
        expand.setVisibility(INVISIBLE);
    }

    /** Grid contents for the wider decode; the bar switches to it immediately. */
    void showMore(List<SimeEngine.Candidate> more) {
        expanded = true;
        expand.setText("▴");
        expand.setContentDescription("收起候选");
        replaceGrid(more);
        expandedPanel.setVisibility(VISIBLE);
        keyRows.setVisibility(INVISIBLE);
        expand.setVisibility(VISIBLE);
    }

    void collapse() {
        expanded = false;
        expand.setText("▾");
        expand.setContentDescription("展开候选");
        expandedPanel.setVisibility(GONE);
        keyRows.setVisibility(VISIBLE);
    }

    void clear() {
        gridCandidates.clear();
        preedit.setText("");
        row.removeAllViews();
        grid.removeAllViews();
        shownBuffer = "";
        scroll.scrollTo(0, 0);
        collapse();
        setVisibility(GONE);
    }

    private void replaceGrid(List<SimeEngine.Candidate> candidates) {
        gridCandidates.clear();
        gridCandidates.addAll(candidates);
        grid.removeAllViews();
        expandedPanel.scrollTo(0, 0);
        appendGridCells(0);
    }

    private void appendGridCells(int start) {
        int columns = grid.getColumnCount();
        for (int i = start; i < gridCandidates.size(); i++) {
            final SimeEngine.Candidate candidate = gridCandidates.get(i);
            TextView cell = candidateChip(candidate, i == 0);
            boolean repaired = candidate.repairedSpelling != null;
            if (!repaired) {
                cell.setText(candidate.text);
                cell.setSingleLine(false);
                cell.setMaxLines(2);
                cell.setEllipsize(android.text.TextUtils.TruncateAt.END);
                int maxSp = Math.min(18, candidateSp);
                cell.setTextSize(maxSp);
                if (maxSp > 10) cell.setAutoSizeTextTypeUniformWithConfiguration(
                        10, maxSp, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
            }
            // Every cell fills its 36dp slot: a fixed-height child left at the default cell
            // alignment sat lower than its green neighbours and looked shorter.
            cell.setPadding(dp(8), 0, dp(8), 0);
            cell.setGravity(Gravity.CENTER);
            cell.setIncludeFontPadding(false);
            GridLayout.LayoutParams params = new GridLayout.LayoutParams(
                    GridLayout.spec(i / columns), GridLayout.spec(i % columns, 1f));
            params.width = 0;
            params.height = dp(36);
            params.setGravity(Gravity.FILL);
            params.setMargins(dp(2), dp(2), dp(2), dp(2));
            grid.addView(cell, params);
        }
    }

    private TextView candidateChip(SimeEngine.Candidate candidate, boolean first) {
        boolean repaired = candidate.repairedSpelling != null;
        TextView cell = chip(candidate.text, first && !repaired, () -> host.pickCandidate(candidate));
        if (repaired) {
            cell.setBackground(background(0xFF9F2735, dp(9)));
            cell.setText(repairedLabel(candidate));
            cell.setSingleLine(false);
            cell.setMaxLines(2);
            cell.setEllipsize(android.text.TextUtils.TruncateAt.END);
            // Two compact lines inside the same chip height as every other candidate, so the
            // strip keeps one uniform height whether or not a repair is shown.
            cell.setTextSize(Math.max(9f, Math.min(12f, candidateSp - 3f)));
            cell.setLineSpacing(0f, 0.85f);
            cell.setContentDescription("纠错 " + candidate.text + "，" + candidate.repairedSpelling);
        } else if (candidate.personal) {
            // Blue marks a word the user created or explicitly taught, distinct from engine picks (green)
            // and automatic repairs (red).
            cell.setBackground(background(0xFF1E4D78, dp(9)));
            cell.setTextColor(0xFFEAF4FF);
            cell.setContentDescription("个人词 " + candidate.text);
        }
        return cell;
    }

    /**
     * The repaired pinyin with the edit marked: a missed letter is circled, an extra letter is
     * struck through, and a wrong key shows the old letter struck next to the new one.
     */
    private CharSequence repairedLabel(SimeEngine.Candidate candidate) {
        SpannableStringBuilder label = new SpannableStringBuilder(clip(candidate.text));
        label.append('\n');
        int markStart = label.length();
        label.append(markedSpelling(candidate.repairedSpelling));
        if (label.length() > markStart) {
            label.setSpan(new RelativeSizeSpan(0.72f), markStart, label.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return label;
    }

    private CharSequence markedSpelling(String repaired) {
        List<PinyinRepair.Op> ops = PinyinRepair.alignment(buffer, repaired);
        int firstChange = -1;
        for (int i = 0; i < ops.size(); i++) {
            if (ops.get(i).kind != PinyinRepair.Op.SAME) { firstChange = i; break; }
        }
        SpannableStringBuilder out = new SpannableStringBuilder();
        if (firstChange < 0 || ops.isEmpty()) {
            out.append(repaired == null ? "" : repaired);
            return out;
        }
        int start = Math.max(0, firstChange - 2);
        int end = Math.min(ops.size(), start + 9);
        start = Math.max(0, Math.min(start, firstChange));
        if (start > 0) out.append('…');
        for (int i = start; i < end; i++) {
            PinyinRepair.Op op = ops.get(i);
            int from = out.length();
            out.append(op.text);
            if (op.kind == PinyinRepair.Op.ADDED) {
                out.setSpan(new RingSpan(dp(1)), from, out.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                out.setSpan(new ForegroundColorSpan(0xFFFFFFFF), from, out.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                out.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), from, out.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (op.kind == PinyinRepair.Op.REMOVED) {
                out.setSpan(new ForegroundColorSpan(0xFFFFD54F), from, out.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                out.setSpan(new StrikethroughSpan(), from, out.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else {
                out.setSpan(new ForegroundColorSpan(0xFFFBD3D8), from, out.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        if (end < ops.size()) out.append('…');
        return out;
    }

    /** Draws a ring around one character so a missed letter is impossible to overlook. */
    private static final class RingSpan extends android.text.style.ReplacementSpan {
        private final float stroke;

        RingSpan(float stroke) { this.stroke = stroke; }

        @Override public int getSize(Paint paint, CharSequence text, int start, int end,
                Paint.FontMetricsInt metrics) {
            return Math.round(paint.measureText(text, start, end) + stroke * 3);
        }

        @Override public void draw(Canvas canvas, CharSequence text, int start, int end,
                float x, int top, int y, int bottom, Paint paint) {
            float width = paint.measureText(text, start, end);
            float cx = x + (width + stroke * 3) / 2f;
            float radius = Math.max(width, bottom - top) / 2f + stroke;
            Paint ring = new Paint(paint);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(stroke);
            ring.setColor(0xFFFFE082);
            canvas.drawCircle(cx, (top + bottom) / 2f, radius, ring);
            canvas.drawText(text, start, end, x + stroke * 1.5f, y, paint);
        }
    }

    private TextView chip(String text, boolean first, Runnable onPick) {
        TextView view = new TextView(context);
        Ui.text(view, candidateSp, first ? 0xFF0A1517 : 0xFFF2FBF8, 1f);
        view.setText(clip(text));
        view.setSingleLine(true);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(11), 0, dp(11), 0);
        view.setBackground(background(first ? 0xFF8FF0D0 : 0x24FFFFFF, dp(9)));
        view.setOnClickListener(v -> onPick.run());
        view.setContentDescription(text);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, dp(CHIP_H_DP));
        params.setMargins(dp(2), 0, dp(2), 0);
        view.setLayoutParams(params);
        return view;
    }

    /** Long sentence candidates would otherwise push every other choice off screen. */
    private static String clip(String text) {
        if (text == null) return "";
        return text.codePointCount(0, text.length()) <= 9 ? text : text.substring(0, 8) + "…";
    }

    private GradientDrawable background(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(radius);
        return shape;
    }

    private int dp(int value) { return ImeSettings.dp(context, value); }
}
