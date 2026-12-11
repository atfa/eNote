package io.github.atfa.lazytype;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;

/** Bounded spelling proposals for the explicitly opened candidate grid. */
final class PinyinRepair {
    static final int EDIT_TRANSPOSE = 1;
    static final int EDIT_DELETE = 2;
    static final int EDIT_SUBSTITUTE = 4;
    static final int EDIT_INSERT = 8;
    static final int EDIT_COMBINED = 16;
    static final int EDIT_ALL = EDIT_TRANSPOSE | EDIT_DELETE | EDIT_SUBSTITUTE
            | EDIT_INSERT | EDIT_COMBINED;

    private static final int MAX_LENGTH = 18;
    private static final int INF = 1_000;
    private static final int MAX_GENERATED = 640;
    static final int MAX_RETAINED = 16;
    static final int DECODE_ATTEMPTS = 2;
    static final int MAX_RESULTS = 4;
    private static final int MAX_WINDOW_CHECKS = 6;
    private static final float PREVIEW_MARGIN = 2f;
    /**
     * Extra average likelihood per character a shorter repair must clear over the literal reading.
     * Zero on purpose: the absolute PREVIEW_MARGIN already pays for the safety, and the offline
     * sweep (tools/pinyin-corrector/policy_sweep.py --curve) shows a positive value here only costs
     * recall — 35.8% vs 37.0% typos-first at an identical clean-set cost.
     */
    private static final float PER_CHARACTER_MARGIN = 0f;

    // Neighbours come from the real keyboard rows, so diagonals such as U/H and I/O count.
    // The table is symmetric: the offline study's directed table missed reverse pairs.
    private static final String[] NEIGHBOURS = layoutNeighbours();

    private static String[] layoutNeighbours() {
        String[][] rows = {KeyboardLayout.ROW1, KeyboardLayout.ROW2, KeyboardLayout.ROW3};
        double[] offset = {0.0, 0.5, 1.5};
        String[] table = new String[26];
        for (int r = 0; r < rows.length; r++) {
            for (int c = 0; c < rows[r].length; c++) {
                StringBuilder near = new StringBuilder();
                if (c > 0) near.append(lower(rows[r][c - 1]));
                if (c + 1 < rows[r].length) near.append(lower(rows[r][c + 1]));
                double x = c + offset[r];
                for (int other = 0; other < rows.length; other++) {
                    if (Math.abs(other - r) != 1) continue;
                    for (int k = 0; k < rows[other].length; k++) {
                        if (Math.abs(k + offset[other] - x) <= 0.6) near.append(lower(rows[other][k]));
                    }
                }
                table[lower(rows[r][c]) - 'a'] = near.toString();
            }
        }
        return table;
    }

    private static char lower(String key) { return Character.toLowerCase(key.charAt(0)); }

    /** One row of the shipped neighbour table, so offline fixtures use the same keyboard model. */
    static String neighbourRow(int key) {
        return key >= 0 && key < NEIGHBOURS.length ? NEIGHBOURS[key] : "";
    }

    static final class Op {
        static final int SAME = 1, ADDED = 2, REMOVED = 3;
        final int kind;
        final char text;

        Op(int kind, char text) { this.kind = kind; this.text = text; }

        @Override public String toString() {
            return (kind == SAME ? "=" : kind == ADDED ? "+" : "-") + text;
        }
    }

    /**
     * Character alignment between what the user typed and the repaired spelling. ADDED letters
     * were missed, REMOVED letters were typed extra, and a REMOVED/ADDED pair at the same spot is
     * the neighbour substitution the user sees as "wrong key".
     */
    static List<Op> alignment(String raw, String repaired) {
        List<Op> ops = new ArrayList<>();
        if (raw == null || repaired == null) return ops;
        int n = raw.length(), m = repaired.length();
        int[][] lcs = new int[n + 1][m + 1];
        for (int i = n - 1; i >= 0; i--) {
            for (int j = m - 1; j >= 0; j--) {
                lcs[i][j] = raw.charAt(i) == repaired.charAt(j)
                        ? lcs[i + 1][j + 1] + 1
                        : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
            }
        }
        int i = 0, j = 0;
        while (i < n && j < m) {
            if (raw.charAt(i) == repaired.charAt(j)) {
                ops.add(new Op(Op.SAME, raw.charAt(i)));
                i++;
                j++;
            } else if (lcs[i + 1][j] >= lcs[i][j + 1]) {
                ops.add(new Op(Op.REMOVED, raw.charAt(i++)));
            } else {
                ops.add(new Op(Op.ADDED, repaired.charAt(j++)));
            }
        }
        while (i < n) ops.add(new Op(Op.REMOVED, raw.charAt(i++)));
        while (j < m) ops.add(new Op(Op.ADDED, repaired.charAt(j++)));
        return ops;
    }

    static final class Proposal {
        final String spelling;
        final int edit;
        final int position;
        final int cost;
        final int order;
        /** Two syllables around a slot substitution; decoded first to test whether it is a word. */
        final String window;
        /** Negative when the touch offset promoted this proposal; zero without evidence. */
        final int touchBonus;

        Proposal(String spelling, int edit, int position, int cost, int order) {
            this(spelling, edit, position, cost, order, null);
        }

        Proposal(String spelling, int edit, int position, int cost, int order, String window) {
            this(spelling, edit, position, cost, order, window, 0);
        }

        Proposal(String spelling, int edit, int position, int cost, int order, String window,
                int touchBonus) {
            this.spelling = spelling;
            this.edit = edit;
            this.position = position;
            this.cost = cost;
            this.order = order;
            this.window = window;
            this.touchBonus = touchBonus;
        }

        @Override public String toString() {
            return spelling + "{edit=" + edit + ",position=" + position + ",cost=" + cost + '}';
        }
    }

    private static final class Node {
        final Node[] next = new Node[26];
        boolean syllable;
    }
    private final Node root = new Node();

    /** Fragments longer than this cannot be a single syllable. */
    /** Penalty for changing two syllables instead of one, so single fixes stay ahead on ties. */
    private static final int DOUBLE_EDIT_PRIOR = 2;
    /** Bound on the best-first search, so a pathological input cannot stall a keystroke. */
    private static final int MAX_SEARCH_STEPS = 400;
    /** A fast typist produces a couple of wrong letters; beyond this the guess is worthless. */
    private static final int MAX_TOTAL_EDITS = 5;
    /** How many nearest valid spellings to propose. */
    private static final int MAX_NEAREST = 8;
    /** Ceiling on the prior the nearest-spelling search can add, so it stays comparable. */
    private static final int MAX_NEAREST_PRIOR = 9;

    private final List<String> known = new ArrayList<>();

    PinyinRepair(Iterable<String> syllables) {
        for (String syllable : syllables) {
            if (!syllable.matches("[a-z]{1,7}")) continue;
            known.add(syllable);
            Node node = root;
            for (int i = 0; i < syllable.length(); i++) {
                int key = syllable.charAt(i) - 'a';
                if (node.next[key] == null) node.next[key] = new Node();
                node = node.next[key];
            }
            node.syllable = true;
        }
    }

    /**
     * Evidence about where the finger landed, per buffer position. A negative cost promotes the
     * substitution, so this can only add confidence to a neighbour, never remove it from the typed
     * letter.
     */
    interface TouchPrior {
        int cost(int position, char from, char to);
    }

    /**
     * Substitutions this user has taught us: pairs the keyboard geometry cannot justify (n for l,
     * f for h) but that the user keeps correcting. Learned from picks, never from a table.
     */
    interface LearnedPairs {
        int prior(char from, char to);

        String alternatives(char from);
    }

    /** Neighbours ordered by touch evidence (cheapest first); the table order when absent. */
    private static String orderedNeighbours(String near, int position, char from, TouchPrior touch) {
        if (touch == null || near.length() < 2) return near;
        char[] letters = near.toCharArray();
        int[] costs = new int[letters.length];
        for (int i = 0; i < letters.length; i++) costs[i] = touch.cost(position, from, letters[i]);
        for (int i = 1; i < letters.length; i++) {
            char letter = letters[i];
            int cost = costs[i];
            int j = i - 1;
            while (j >= 0 && costs[j] > cost) {
                letters[j + 1] = letters[j];
                costs[j + 1] = costs[j];
                j--;
            }
            letters[j + 1] = letter;
            costs[j + 1] = cost;
        }
        return new String(letters);
    }

    private static int touchCost(TouchPrior touch, int position, char from, char to) {
        return touch == null ? 0 : touch.cost(position, from, to);
    }

    static boolean eligible(String raw) {
        if (raw.length() < 3 || raw.length() > MAX_LENGTH) return false;
        for (int i = 0; i < raw.length(); i++) {
            if (raw.charAt(i) < 'a' || raw.charAt(i) > 'z') return false;
        }
        return true;
    }

    /** True when the whole input cuts into real syllables without a single-letter fragment. */
    boolean parsesCleanly(String raw) {
        return cleanCost(raw) < INF;
    }

    /**
     * Where the repair block belongs in the literal candidate list.
     *
     * <p>The preview gate already decided a repair is worth showing when it beats the best literal
     * reading by a margin, so burying it behind that same reading throws the verdict away. A repair
     * whose best score beats the list head takes the head; everything else keeps the old slot right
     * after it, so a personal word or a learned phrase that outranks the repair stays in front.
     *
     * <p>When the decoder only echoed the input there is nothing worth keeping, so the repairs lead.
     * The same goes for a forced literal: if the raw letters cannot be cut into syllables cleanly,
     * the decoder's head is a reading it had to force, and the gated repair is the better answer.
     */
    static int repairSlot(int literalCount, float headScore, float bestRepairScore, boolean fallback,
            boolean forcedLiteral) {
        if (fallback || literalCount == 0) return 0;
        return forcedLiteral || bestRepairScore > headScore ? 0 : Math.min(1, literalCount);
    }

    List<String> propose(String raw, int limit) { return propose(raw, limit, false, null); }

    List<String> propose(String raw, int limit, boolean preferCombined) {
        return propose(raw, limit, preferCombined, null);
    }

    List<String> propose(String raw, int limit, boolean preferCombined, String units) {
        return propose(raw, limit, preferCombined, units, EDIT_ALL);
    }

    List<String> propose(String raw, int limit, boolean preferCombined, String units, int mask) {
        List<String> out = new ArrayList<>();
        for (Proposal proposal : proposeDetailed(raw, limit, preferCombined, units, mask)) {
            out.add(proposal.spelling);
        }
        return out;
    }

    List<Proposal> proposeDetailed(String raw, int limit, boolean preferCombined, String units) {
        return proposeDetailed(raw, limit, preferCombined, units, EDIT_ALL);
    }

    List<Proposal> proposeDetailed(String raw, int limit, boolean preferCombined, String units, int mask) {
        return proposeDetailed(raw, limit, preferCombined, units, mask, null);
    }

    List<Proposal> proposeDetailed(String raw, int limit, boolean preferCombined, String units, int mask,
            TouchPrior touch) {
        return proposeDetailed(raw, limit, preferCombined, units, mask, touch, null);
    }

    List<Proposal> proposeDetailed(String raw, int limit, boolean preferCombined, String units, int mask,
            TouchPrior touch, LearnedPairs learned) {
        if (limit <= 0 || mask == 0 || !eligible(raw)) return new ArrayList<>();
        Map<String, Proposal> best = new HashMap<>();
        boolean[] boundary = anchors(raw, units);
        // A trailing single letter is common in the buffer ("nhao", "henha"). Treat such a
        // pseudo-parse as incomplete so missed letters are not down-ranked as "already valid".
        int unchanged = cleanCost(raw);
        // A lone syllable carries no word context to check a repair against, and single-letter
        // guesses are exactly where a wrong repair would look plausible. Leave those alone.
        if (unchanged < INF && syllableCount(raw) < 2) return new ArrayList<>();
        int generated = 0;
        int order = 0;

        for (int i = 0; i < raw.length() && generated < MAX_GENERATED; i++) {
            char key = raw.charAt(i);
            if ((mask & EDIT_TRANSPOSE) != 0 && i + 1 < raw.length() && key != raw.charAt(i + 1)) {
                generated++;
                String spelling = raw.substring(0, i) + raw.charAt(i + 1) + key + raw.substring(i + 2);
                offer(best, spelling, 2, EDIT_TRANSPOSE, i, order++);
            }
            if ((mask & EDIT_DELETE) != 0) {
                boolean repeat = i > 0 && key == raw.charAt(i - 1);
                int deletePrior = repeat ? 0 : (isolated(boundary, i) ? 0 : 9);
                generated++;
                offer(best, raw.substring(0, i) + raw.substring(i + 1), deletePrior,
                        EDIT_DELETE, i, order++);
            }

            // Neighbour substitution when the original has no complete parse.
            if ((mask & EDIT_SUBSTITUTE) != 0 && unchanged >= INF) {
                String near = orderedNeighbours(NEIGHBOURS[key - 'a'], i, key, touch);
                for (int j = 0; j < near.length() && generated < MAX_GENERATED; j++) {
                    generated++;
                    String spelling = raw.substring(0, i) + near.charAt(j) + raw.substring(i + 1);
                    offer(best, spelling, 6 + touchCost(touch, i, key, near.charAt(j)),
                            EDIT_SUBSTITUTE, i, order++, null, touchCost(touch, i, key, near.charAt(j)));
                }
                if (learned != null) {
                    String alternatives = learned.alternatives(key);
                    for (int j = 0; j < alternatives.length() && generated < MAX_GENERATED; j++) {
                        char alt = alternatives.charAt(j);
                        generated++;
                        String spelling = raw.substring(0, i) + alt + raw.substring(i + 1);
                        offer(best, spelling, learned.prior(key, alt), EDIT_SUBSTITUTE, i, order++);
                    }
                }
            }
        }

        // A neighbour typo can leave a fully legal spelling: "bu|hai|yi|si" for "bu|hao|yi|si".
        // Segment with our own syllable trie instead of waiting for the engine's top candidate,
        // so the repair still exists when that candidate covers only part of the input. Each
        // proposal carries the two-syllable window that will be decoded to test it as a word.
        if ((mask & EDIT_SUBSTITUTE) != 0 && unchanged < INF) {
            List<int[]> spans = spans(raw);
            if (spans != null && spans.size() >= 2) {
                for (int s = 0; s < spans.size(); s++) {
                    int from = spans.get(s)[0], to = spans.get(s)[1];
                    String syllable = raw.substring(from, to);
                    String next = s + 1 < spans.size()
                            ? raw.substring(spans.get(s + 1)[0], spans.get(s + 1)[1]) : null;
                    String previous = s > 0
                            ? raw.substring(spans.get(s - 1)[0], spans.get(s - 1)[1]) : null;
                    for (int p = 0; p < syllable.length() && generated < MAX_GENERATED; p++) {
                        String near = orderedNeighbours(NEIGHBOURS[syllable.charAt(p) - 'a'],
                                from + p, syllable.charAt(p), touch);
                        for (int j = 0; j < near.length() && generated < MAX_GENERATED; j++) {
                            char alt = near.charAt(j);
                            if (alt == syllable.charAt(p)) continue;
                            String slot = syllable.substring(0, p) + alt + syllable.substring(p + 1);
                            if (!isSyllable(slot)) continue;
                            generated++;
                            String spelling = raw.substring(0, from + p) + alt + raw.substring(from + p + 1);
                            // Test the change against the neighbour that usually forms the word:
                            // the previous syllable for a non-initial syllable ("bu|hao"), the
                            // next one for the first syllable ("jin|tian").
                            String window = previous != null ? previous + slot
                                    : next != null ? slot + next : null;
                            boolean coda = p == syllable.length() - 1;
                            boolean vowelSwap = isVowel(syllable.charAt(p)) && isVowel(alt);
                            int prior = (coda ? 1 : vowelSwap ? 3 : 5)
                                    + touchCost(touch, from + p, syllable.charAt(p), alt);
                            Proposal proposal = new Proposal(spelling, EDIT_SUBSTITUTE, from + p,
                                    segmentationCost(spelling) + prior, order++, window,
                                    touchCost(touch, from + p, syllable.charAt(p), alt));
                            Proposal bestSoFar = best.get(spelling);
                            if (bestSoFar == null || proposal.cost < bestSoFar.cost
                                    || (proposal.cost == bestSoFar.cost && proposal.order < bestSoFar.order)) {
                                best.put(spelling, proposal);
                            }
                            
                        }
                    }
                }
            }
        }

        // A neighbour typo that leaves a legal spelling can still hide the gold one: the cheapest
        // parse of the typo may cut the syllables somewhere else, so the slot pass above never
        // visits the position that was actually mistyped. Sweep every position once more and keep
        // the proposals that parse; each carries the same two-syllable word window so the window
        // ranker can still order them. Cheaper slot proposals win the duplicate, so this only
        // adds coverage.
        if ((mask & EDIT_SUBSTITUTE) != 0 && unchanged < INF) {
            for (int i = 0; i < raw.length() && generated < MAX_GENERATED; i++) {
                char key = raw.charAt(i);
                String near = orderedNeighbours(NEIGHBOURS[key - 'a'], i, key, touch);
                for (int j = 0; j < near.length() && generated < MAX_GENERATED; j++) {
                    if (near.charAt(j) == key) continue;
                    generated++;
                    String spelling = raw.substring(0, i) + near.charAt(j) + raw.substring(i + 1);
                    offer(best, spelling, 6 + touchCost(touch, i, key, near.charAt(j)),
                            EDIT_SUBSTITUTE, i, order++, windowFor(spelling, i),
                            touchCost(touch, i, key, near.charAt(j)));
                }
                if (learned != null) {
                    String alternatives = learned.alternatives(key);
                    for (int j = 0; j < alternatives.length() && generated < MAX_GENERATED; j++) {
                        char alt = alternatives.charAt(j);
                        generated++;
                        String spelling = raw.substring(0, i) + alt + raw.substring(i + 1);
                        offer(best, spelling, learned.prior(key, alt), EDIT_SUBSTITUTE, i, order++,
                                windowFor(spelling, i));
                    }
                }
            }
        }

        // Two errors at once are outside every letter-level operation above: the correct spelling
        // is two edits away, so it was never proposed at all (measured: double typos reached the
        // candidate list 0.7% of the time, triple typos 0%). Search for the nearest *valid pinyin
        // string* instead, which covers any mix of a few errors at once.
        // Only when the letter-level passes found nothing at all. Otherwise their cheaper
        // single-edit proposals already cover the input, and adding equally cheap multi-edit
        // guesses would displace them on tie-breaks (measured: "niho" lost its "nihao").
        if ((mask & EDIT_SUBSTITUTE) != 0 && best.isEmpty()) {
            for (Nearest nearest : nearestSpellings(raw)) {
                if (generated >= MAX_GENERATED) break;
                generated++;
                offer(best, nearest.spelling, nearest.prior(), EDIT_COMBINED, nearest.at,
                        order++, windowFor(nearest.spelling, nearest.at));
            }
        }

        // A missing letter can still leave a legal spelling. Offer insertions on request,
        // cheaper at syllable boundaries taken from an original full-cover decode. Appending at
        // the very end keeps every earlier syllable intact, so it does not pay the valid penalty.
        for (int i = 0; (mask & EDIT_INSERT) != 0 && i <= raw.length() && generated < MAX_GENERATED; i++) {
            int validPenalty = unchanged < INF && i < raw.length() ? 4 : 0;
            int boundaryBonus = boundary[i] ? 2 : 0;
            for (int k = 0; k < 26 && generated < MAX_GENERATED; k++) {
                char key = (char) ('a' + k);
                generated++;
                int prior = validPenalty + ("aeiouv".indexOf(key) >= 0 ? 3 : 5) - boundaryBonus;
                offer(best, raw.substring(0, i) + key + raw.substring(i), prior, EDIT_INSERT, i, order++);
            }
        }

        List<Proposal> sorted = new ArrayList<>(best.values());
        // On a tie, an edit further to the right keeps more of the prefix the user just saw.
        // That is what separates "nihao" from "anhao" for the input "nhao".
        sorted.sort(Comparator.comparingInt((Proposal p) -> p.cost)
                .thenComparingInt(p -> (p.edit == EDIT_INSERT || p.edit == EDIT_DELETE)
                        ? -p.position : p.position)
                .thenComparingInt(p -> p.order)
                .thenComparing(p -> p.spelling));

        // One unambiguous later onset repair may join the literal-only fallback's single decode.
        // It must use the best single proposal, not whichever neighbour happens to be first lexically.
        if ((mask & EDIT_COMBINED) != 0 && (mask & EDIT_SUBSTITUTE) != 0
                && (preferCombined || limit > 1) && !sorted.isEmpty()) {
            Proposal first = sorted.get(0);
            if (first.edit == EDIT_SUBSTITUTE) {
                String second = repairLaterOnset(first.spelling, first.position);
                if (second != null && !second.equals(first.spelling)) {
                    sorted.removeIf(p -> p.spelling.equals(second));
                    sorted.add(preferCombined ? 0 : Math.min(1, sorted.size()),
                            new Proposal(second, EDIT_COMBINED, first.position, first.cost + 6, order++));
                }
            }
        }
        return new ArrayList<>(sorted.subList(0, Math.min(limit, sorted.size())));
    }

    /** Use word scores to reorder slot substitutions while preserving other edits' decode slots. */
    /** Proposals with a scored window, optionally only the ones the touch offset promoted. */
    private static List<Proposal> collect(List<Proposal> proposals, Map<String, Double> scores,
            ToDoubleFunction<String> score, boolean touchedOnly) {
        List<Proposal> ranked = new ArrayList<>();
        for (Proposal proposal : proposals) {
            if (proposal.window == null) continue;
            if (touchedOnly && proposal.touchBonus >= 0) continue;
            if (!scores.containsKey(proposal.window)) {
                if (scores.size() >= MAX_WINDOW_CHECKS) continue;
                scores.put(proposal.window, score.applyAsDouble(proposal.window));
            }
            if (scores.get(proposal.window) != Double.NEGATIVE_INFINITY) ranked.add(proposal);
        }
        return ranked;
    }

    static void rankWindows(List<Proposal> proposals, int attempts, ToDoubleFunction<String> score) {
        if (proposals.isEmpty() || attempts <= 0) return;
        // Word evidence outranks edit cost for the decode slots. The budget still caps how many
        // windows are decoded, but it is now spent on the cheapest proposals that carry one, not
        // on whichever proposals happen to sit first — a repeated-key deletion or a transposition
        // usually beats them on cost while telling us nothing about whether the result is a word.
        // Touch evidence narrows the pool: when the press offset already points at a specific
        // substitution, the window budget is better spent on spellings that agree with it than on
        // the whole neighbourhood. Without evidence (or when none of the promoted proposals carries
        // a window) this is exactly the previous behaviour.
        boolean anyBonus = false;
        for (Proposal proposal : proposals) {
            if (proposal.touchBonus < 0) {
                anyBonus = true;
                break;
            }
        }
        Map<String, Double> scores = new HashMap<>();
        List<Proposal> ranked = collect(proposals, scores, score, anyBonus);
        if (ranked.isEmpty() && anyBonus) {
            scores.clear();
            ranked = collect(proposals, scores, score, false);
        }
        if (ranked.isEmpty()) return;
        ranked.sort(Comparator
                .comparingDouble((Proposal p) -> scores.getOrDefault(p.window, Double.NEGATIVE_INFINITY))
                .reversed()
                .thenComparingInt(p -> p.cost)
                .thenComparingInt(p -> p.order));
        // Promote the winners into the leading slots without dropping anyone: the decode budget is
        // small, so the previous behaviour (shuffle inside the same positions) could leave the best
        // word evidence outside the slots that actually get decoded.
        for (int i = 0; i < ranked.size() && i < attempts; i++) {
            Proposal winner = ranked.get(i);
            int at = proposals.indexOf(winner);
            if (at <= i) continue;
            // A structurally cheaper edit keeps its slot: appending the missing final letter must
            // not lose the decode to a substitution that merely looks word-like. Substitution
            // against substitution is free to reorder on evidence.
            Proposal current = proposals.get(i);
            boolean structural = current.edit == EDIT_INSERT || current.edit == EDIT_DELETE;
            if (structural && current.cost < winner.cost) continue;
            proposals.remove(at);
            proposals.add(i, winner);
        }
    }

    static boolean strongEnoughForPreview(String text, float score, String original, float originalScore) {
        if (original == null) return true;
        int length = text.codePointCount(0, text.length());
        int originalLength = original.codePointCount(0, original.length());
        if (length == 0) return false;
        // A result at least as long as the original competes on the absolute margin.
        if (length >= originalLength) return score >= originalScore + PREVIEW_MARGIN;
        // A shorter result has dropped characters the decoder had already recovered, so it needs
        // stronger evidence than "a bit better". Average per-character likelihood is the separation
        // that keeps a genuine repair (nihal: 你好 -5.4/char against the junk reading 阻害了 -7.4/char)
        // from a fragment that only wins because the sentence score likes short outputs
        // (nhao: 号 -7.7/char against the real word 你好 -7.4/char).
        return score / length >= originalScore / originalLength + PER_CHARACTER_MARGIN;
    }

    private String repairLaterOnset(String first, int edited) {
        int[] previous = new int[first.length() + 1];
        if (segmentationCost(first, previous) >= INF) return null;
        String only = null;
        for (int end = first.length(); end > 0; end = previous[end]) {
            int start = previous[end];
            if (start <= edited || end - start < 2) break;
            String near = NEIGHBOURS[first.charAt(start) - 'a'];
            for (int i = 0; i < near.length(); i++) {
                Node node = root.next[near.charAt(i) - 'a'];
                for (int pos = start + 1; node != null && pos < end; pos++) {
                    node = node.next[first.charAt(pos) - 'a'];
                }
                if (node == null || !node.syllable) continue;
                String candidate = first.substring(0, start) + near.charAt(i) + first.substring(start + 1);
                if (only != null && !only.equals(candidate)) return null;
                only = candidate;
            }
        }
        return only;
    }

    private static boolean[] anchors(String raw, String units) {
        boolean[] result = new boolean[raw.length() + 1];
        if (units == null || units.isEmpty()) return result;
        String stripped = units.replace("'", "");
        if (!stripped.equals(raw)) return result;
        int offset = 0;
        for (String syllable : units.split("'")) {
            int end = offset + syllable.length();
            if (offset < result.length) result[offset] = true;
            if (end < result.length) result[end] = true;
            offset = end;
        }
        return result;
    }

    private static boolean isolated(boolean[] boundary, int position) {
        return boundary[position] && position + 1 < boundary.length && boundary[position + 1];
    }

    /** A spelling the user may have meant: the valid pinyin string closest to what they typed. */
    private static final class Nearest {
        final String spelling;
        final int cost;
        final int at;

        Nearest(String spelling, int cost, int at) {
            this.spelling = spelling;
            this.cost = cost;
            this.at = at;
        }

        int prior() {
            return Math.min(cost * 3, MAX_NEAREST_PRIOR);
        }
    }

    /**
     * The most likely valid pinyin strings near the typed one.
     *
     * <p>Every letter-level operation above changes one letter. A fast typist produces two wrong
     * letters, and then no single edit lands on a real syllable — the repair never existed. So
     * align the whole input against the syllable table instead: a shortest-path pass where each
     * step consumes a fragment and pays the edit cost to turn it into a real syllable. Any mix of a
     * few errors is reachable, and the result is a valid spelling by construction.
     *
     * <p>Returns the best path plus one variant per fragment (that fragment taking its second-best
     * syllable), which is enough to hedge against a cheap-but-wrong reading without exploding the
     * proposal count.
     */
    /**
     * Edit cost between a typed fragment and a real syllable: a neighbour substitution, a
     * transposition, or one letter added or dropped each cost one; a non-neighbour substitution
     * costs two so it needs another signal to win. Anything above two is not worth proposing.
     */
    private int spanCost(String from, String to) {
        int n = from.length(), m = to.length();
        if (Math.abs(n - m) > 2) return 3;
        int[][] cost = new int[n + 1][m + 1];
        for (int i = 0; i <= n; i++) cost[i][0] = Math.min(i, 3);
        for (int j = 0; j <= m; j++) cost[0][j] = Math.min(j, 3);
        for (int i = 1; i <= n; i++) {
            for (int j = 1; j <= m; j++) {
                char a = from.charAt(i - 1), b = to.charAt(j - 1);
                int best = cost[i - 1][j - 1] + (a == b ? 0 : substitutionCost(a, b));
                best = Math.min(best, cost[i - 1][j] + 1);
                best = Math.min(best, cost[i][j - 1] + 1);
                if (i > 1 && j > 1 && from.charAt(i - 1) == to.charAt(j - 2)
                        && from.charAt(i - 2) == to.charAt(j - 1)) {
                    best = Math.min(best, cost[i - 2][j - 2] + 1);
                }
                cost[i][j] = Math.min(best, 3);
            }
        }
        return cost[n][m];
    }

    /** A neighbour key is one edit; anything else costs two, so it needs another signal to win. */
    private int substitutionCost(char from, char to) {
        if (from < 'a' || from > 'z' || to < 'a' || to > 'z') return 2;
        return NEIGHBOURS[from - 'a'].indexOf(to) >= 0 ? 1 : 2;
    }

    private List<Nearest> nearestSpellings(String raw) {
        int n = raw.length();
        List<List<Edge>> edges = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            List<Edge> list = new ArrayList<>();
            for (String syllable : known) {
                int length = syllable.length();
                int low = Math.max(1, length - 2), high = Math.min(n - i, length + 2);
                for (int consumed = low; consumed <= high; consumed++) {
                    int cost = spanCost(raw.substring(i, i + consumed), syllable);
                    if (cost <= 2) list.add(new Edge(consumed, cost, syllable));
                }
            }
            edges.add(list);
        }
        // Best-first over (cost, position). Several segmentations can tie — "hoafe" is both
        // ha|de and hao|de — and only the decoder's word score can say which was meant, so the
        // search returns them all (bounded) instead of betting on one.
        List<Nearest> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        java.util.PriorityQueue<Partial> queue = new java.util.PriorityQueue<>();
        queue.add(new Partial(0, 0, ""));
        int steps = 0;
        while (!queue.isEmpty() && out.size() < MAX_NEAREST && steps++ < MAX_SEARCH_STEPS) {
            Partial partial = queue.poll();
            if (partial.position == n) {
                if (partial.cost == 0 || !seen.add(partial.text)) continue;
                out.add(new Nearest(partial.text, partial.cost, firstChange(raw, partial.text)));
                continue;
            }
            for (Edge edge : edges.get(partial.position)) {
                int total = partial.cost + edge.cost;
                if (total > MAX_TOTAL_EDITS) continue;
                queue.add(new Partial(total, partial.position + edge.consumed,
                        partial.text + edge.syllable));
            }
        }
        return out;
    }

    /** Offset of the first letter that differs between the typed input and the proposed spelling. */
    private static int firstChange(String raw, String spelling) {
        int limit = Math.min(raw.length(), spelling.length());
        for (int i = 0; i < limit; i++) {
            if (raw.charAt(i) != spelling.charAt(i)) return i;
        }
        return limit == 0 ? 0 : Math.min(limit, Math.max(0, raw.length() - 1));
    }

    /** One step of a partial parse: consume {@code consumed} letters and emit {@code syllable}. */
    private static final class Edge {
        final int consumed, cost;
        final String syllable;

        Edge(int consumed, int cost, String syllable) {
            this.consumed = consumed;
            this.cost = cost;
            this.syllable = syllable;
        }
    }

    private static final class Partial implements Comparable<Partial> {
        final int cost, position;
        final String text;

        Partial(int cost, int position, String text) {
            this.cost = cost;
            this.position = position;
            this.text = text;
        }

        @Override public int compareTo(Partial other) {
            if (cost != other.cost) return Integer.compare(cost, other.cost);
            if (position != other.position) return Integer.compare(other.position, position);
            return text.compareTo(other.text);
        }
    }

    private String fragmentSyllable(String raw, int[] fragment) {
        String text = raw.substring(fragment[0], fragment[1]);
        if (isSyllable(text)) return text;
        String best = text;
        int bestCost = INF;
        for (String syllable : known) {
            if (Math.abs(syllable.length() - text.length()) > 2) continue;
            int cost = spanCost(text, syllable);
            if (cost < bestCost) {
                bestCost = cost;
                best = syllable;
            }
        }
        return best;
    }

    private void offer(Map<String, Proposal> best, String spelling, int prior,
            int edit, int position, int order) {
        offer(best, spelling, prior, edit, position, order, null);
    }

    /**
     * The two-syllable window that contains {@code position} in the given spelling, or null when the
     * spelling has no parse of at least two syllables. Mirrors the slot pass: the previous syllable
     * for a non-initial one, the next syllable for the first, because that is the pair that usually
     * forms the word.
     */
    private String windowFor(String spelling, int position) {
        if (position < 0 || position >= spelling.length()) return null;
        List<int[]> spans = spans(spelling);
        if (spans == null || spans.size() < 2) return null;
        for (int s = 0; s < spans.size(); s++) {
            int[] span = spans.get(s);
            if (position < span[0] || position >= span[1]) continue;
            if (s > 0) return spelling.substring(spans.get(s - 1)[0], span[1]);
            return s + 1 < spans.size() ? spelling.substring(span[0], spans.get(s + 1)[1]) : null;
        }
        return null;
    }

    private void offer(Map<String, Proposal> best, String spelling, int prior,
            int edit, int position, int order, String window, int touchBonus) {
        int score = segmentationCost(spelling);
        if (score >= INF) return;
        // Boundary evidence is already folded into the caller's prior; charge it exactly once.
        score += prior;
        Proposal previous = best.get(spelling);
        if (previous == null || score < previous.cost || (score == previous.cost && order < previous.order)) {
            best.put(spelling, new Proposal(spelling, edit, position, score, order, window, touchBonus));
        }
    }

    private void offer(Map<String, Proposal> best, String spelling, int prior,
            int edit, int position, int order, String window) {
        offer(best, spelling, prior, edit, position, order, window, 0);
    }

    private int segmentationCost(String spelling) { return segmentationCost(spelling, null); }

    private static boolean isVowel(char c) { return c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u' || c == 'v'; }

    /** Fewest syllables needed for a complete parse; used to reject lone-syllable repairs. */
    private int syllableCount(String spelling) {
        int[] pieces = new int[spelling.length() + 1];
        Arrays.fill(pieces, INF);
        pieces[0] = 0;
        for (int start = 0; start < spelling.length(); start++) {
            if (pieces[start] >= INF) continue;
            Node node = root;
            for (int end = start; end < spelling.length(); end++) {
                node = node.next[spelling.charAt(end) - 'a'];
                if (node == null) break;
                if (node.syllable) pieces[end + 1] = Math.min(pieces[end + 1], pieces[start] + 1);
            }
        }
        return pieces[spelling.length()];
    }

    /** Syllable spans of the cheapest complete parse, or null when the input cannot be parsed. */
    private List<int[]> spans(String spelling) {
        int[] previous = new int[spelling.length() + 1];
        if (segmentationCost(spelling, previous) >= INF) return null;
        List<int[]> spans = new ArrayList<>();
        int end = spelling.length();
        while (end > 0) {
            int start = previous[end];
            if (start < 0 || start >= end) return null;
            spans.add(0, new int[]{start, end});
            end = start;
        }
        return spans;
    }

    private boolean isSyllable(String text) {
        Node node = root;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 'a' || c > 'z' || node == null) return false;
            node = node.next[c - 'a'];
        }
        return node != null && node.syllable;
    }

    private int cleanCost(String spelling) {
        int[] cost = new int[spelling.length() + 1];
        Arrays.fill(cost, INF);
        cost[0] = 0;
        for (int start = 0; start < spelling.length(); start++) {
            if (cost[start] == INF) continue;
            Node node = root;
            for (int end = start; end < spelling.length(); end++) {
                node = node.next[spelling.charAt(end) - 'a'];
                if (node == null) break;
                if (node.syllable && end > start) cost[end + 1] = Math.min(cost[end + 1], cost[start] + 3);
            }
        }
        return cost[spelling.length()];
    }

    private int segmentationCost(String spelling, int[] previous) {
        int[] cost = new int[spelling.length() + 1];
        Arrays.fill(cost, INF);
        cost[0] = 0;
        for (int start = 0; start < spelling.length(); start++) {
            if (cost[start] == INF) continue;
            Node node = root;
            for (int end = start; end < spelling.length(); end++) {
                node = node.next[spelling.charAt(end) - 'a'];
                if (node == null) break;
                if (node.syllable) {
                    int penalty = end == start ? 9 : 3;
                    if (cost[start] + penalty < cost[end + 1]) {
                        cost[end + 1] = cost[start] + penalty;
                        if (previous != null) previous[end + 1] = start;
                    }
                }
            }
        }
        return cost[spelling.length()];
    }
}
