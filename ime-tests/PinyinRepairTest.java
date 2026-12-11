package io.github.atfa.lazytype;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

public final class PinyinRepairTest {
    public static void main(String[] args) throws Exception {
        List<String> syllables = new ArrayList<>();
        for (String line : Files.readAllLines(Paths.get("assets/pinyin/syllables.txt"),
                StandardCharsets.UTF_8)) {
            if (!line.startsWith("#")) syllables.addAll(Arrays.asList(line.trim().split("\\s+")));
        }
        PinyinRepair repair = new PinyinRepair(syllables);
        expect(repair, "nihoa", "nihao");   // adjacent transposition
        expect(repair, "niihao", "nihao");  // repeated key
        expect(repair, "niho", "nihao");    // missed key
        expect(repair, "vhang", "chang");  // neighbouring key substitution
        expect(repair, "vhangjiang", "changjiang");
        expect(repair, "vhangniang", "changjiang");
        // An isolated unit in the original decode is soft evidence: deleting it is cheaper
        // than substituting consonants, so the correct repair gets a decode slot.
        if (!repair.propose("nixhao", 2, false, "ni'x'hao").get(0).equals("nihao"))
            throw new AssertionError("Anchored deletion must rank nihao first: "
                    + repair.propose("nixhao", 2, false, "ni'x'hao"));
        if (!PinyinRepair.eligible("vhang") || !PinyinRepair.eligible("vhangniang"))
            throw new AssertionError("Literal-only pinyin should still be eligible for preview");
        // Merge position: the preview gate already judged the repair, so a repair that beats the
        // head of the literal list must take the head instead of being buried behind it.
        if (PinyinRepair.repairSlot(5, -18.29f, -8.35f, false, false) != 0)
            throw new AssertionError("A repair 10 nats ahead of the head must lead");
        if (PinyinRepair.repairSlot(5, -8.35f, -18.29f, false, false) != 1)
            throw new AssertionError("A weaker repair keeps the slot behind the head");
        if (PinyinRepair.repairSlot(5, -8.35f, -12.0f, true, false) != 0)
            throw new AssertionError("Literal-only fallback must lead with its repairs");
        if (PinyinRepair.repairSlot(0, Float.NEGATIVE_INFINITY, -12.0f, false, false) != 0)
            throw new AssertionError("An empty literal list leaves the repairs first");
        if (PinyinRepair.repairSlot(1, -8.35f, -18.29f, false, false) != 1)
            throw new AssertionError("The slot must stay inside the literal list");
        // A raw input that cannot be cut cleanly leaves a forced head reading, so the gated repair
        // takes the head even when the forced reading scores higher in absolute terms.
        if (PinyinRepair.repairSlot(5, -10.72f, -22.22f, false, true) != 0)
            throw new AssertionError("A forced literal head must yield to the gated repair");
        if (!repair.parsesCleanly("zhongguoren") || repair.parsesCleanly("nihal"))
            throw new AssertionError("Clean-parse detection must reject one-letter fragments");
        if (!repair.propose("vhangniang", 1).equals(Arrays.asList("changniang")))
            throw new AssertionError("Deterministic first proposal for regular expansion");
        if (!repair.propose("vhangniang", 1, true).equals(Arrays.asList("changjiang")))
            throw new AssertionError("Literal-only fallback must try both repairs in its only decode");
        if (!repair.propose("vhang", 1, true).equals(Arrays.asList("chang")))
            throw new AssertionError("Literal-only fallback must still handle one neighbour typo");
        for (String raw : Arrays.asList("", "ni", "ni'hao", "NiHao", "jintiantianqihenhaoma")) {
            if (!repair.propose(raw, 2).isEmpty()) throw new AssertionError(raw);
        }
        List<PinyinRepair.Proposal> proposals = repair.proposeDetailed("nixhao", 8, false, "ni'x'hao");
        if (proposals.size() > PinyinRepair.MAX_RETAINED || proposals.get(0).edit != PinyinRepair.EDIT_DELETE)
            throw new AssertionError("Bounded proposals should keep the anchored deletion first");

        if (!repair.propose("nihoa", 2, false, null, PinyinRepair.EDIT_TRANSPOSE).contains("nihao"))
            throw new AssertionError("Transposition switch");
        if (repair.propose("nihoa", 2, false, null, PinyinRepair.EDIT_DELETE).contains("nihao"))
            throw new AssertionError("Transposition must disappear when switched off");
        if (!repair.propose("niihao", 2, false, null, PinyinRepair.EDIT_DELETE).contains("nihao"))
            throw new AssertionError("Repeated-key deletion switch");
        if (!repair.propose("niho", 2, false, null, PinyinRepair.EDIT_INSERT).contains("nihao"))
            throw new AssertionError("Missing-letter switch");
        if (!repair.propose("vhang", 2, false, null, PinyinRepair.EDIT_SUBSTITUTE).contains("chang"))
            throw new AssertionError("Neighbour substitution switch");
        if (!repair.propose("vhangniang", 1, true, null,
                PinyinRepair.EDIT_SUBSTITUTE | PinyinRepair.EDIT_COMBINED)
                .equals(Arrays.asList("changjiang")))
            throw new AssertionError("Combined substitution requires both switches");
        if (!repair.propose("vhangniang", 1, true, null, PinyinRepair.EDIT_SUBSTITUTE)
                .equals(Arrays.asList("changniang")))
            throw new AssertionError("Combined substitution must disappear when switched off");

        checkOps(PinyinRepair.alignment("niihao", "nihao"), PinyinRepair.Op.REMOVED, 'i');
        checkOps(PinyinRepair.alignment("niho", "nihao"), PinyinRepair.Op.ADDED, 'a');
        checkOps(PinyinRepair.alignment("vhang", "chang"), PinyinRepair.Op.REMOVED, 'v');
        checkOps(PinyinRepair.alignment("vhang", "chang"), PinyinRepair.Op.ADDED, 'c');
        // The slot repair must carry a word window, with or without engine units.
        boolean sawWindow = false;
        for (PinyinRepair.Proposal proposal : repair.proposeDetailed("nintian", 8, false, null,
                PinyinRepair.EDIT_ALL)) {
            if (proposal.spelling.equals("jintian") && "jintian".equals(proposal.window)) sawWindow = true;
        }
        if (!sawWindow) throw new AssertionError("nintian must offer jintian with its word window");
        boolean sawBuhao = false;
        for (PinyinRepair.Proposal proposal : repair.proposeDetailed("buhaiyisi", 8, false, null,
                PinyinRepair.EDIT_ALL)) {
            if (proposal.spelling.equals("buhaoyisi") && "buhao".equals(proposal.window)) sawBuhao = true;
        }
        if (!sawBuhao) throw new AssertionError("buhaiyisi must offer buhaoyisi with window buhao");
        // A lone syllable has no word context; do not invent a repair for it.
        for (String lone : Arrays.asList("hao", "shi", "zhang", "ni")) {
            if (!repair.propose(lone, 2, false, null).isEmpty())
                throw new AssertionError("no repair for a single syllable: " + lone
                        + " -> " + repair.propose(lone, 2, false, null));
        }
        // A legal-looking spelling can still hide a neighbour typo in one syllable.
        if (!repair.propose("buhaiyisi", 2, false, "bu'hai'yi'si").contains("buhaoyisi"))
            throw new AssertionError("legal-to-legal slot substitution: "
                    + repair.propose("buhaiyisi", 2, false, "bu'hai'yi'si"));
        if (!repair.propose("bhhaoyisi", 2, false, null).contains("buhaoyisi"))
            throw new AssertionError("U/H diagonal neighbour: "
                    + repair.propose("bhhaoyisi", 2, false, null));
        checkWindowRanking(repair);
        checkPreviewGate();
        List<PinyinRepair.Op> same = PinyinRepair.alignment("nihao", "nihao");
        for (PinyinRepair.Op op : same) {
            if (op.kind != PinyinRepair.Op.SAME) throw new AssertionError("clean input must align cleanly");
        }
    }

    private static void checkWindowRanking(PinyinRepair repair) {
        List<PinyinRepair.Proposal> missing = repair.proposeDetailed("jintiantianqihenha",
                PinyinRepair.MAX_RETAINED, false, "jin'tian'tian'qi'hen'ha");
        List<String> scored = new ArrayList<>();
        PinyinRepair.rankWindows(missing, PinyinRepair.DECODE_ATTEMPTS, window -> {
            scored.add(window);
            return window.equals("henhao") ? 0 : -10;
        });
        if (scored.size() > 6 * PinyinRepair.DECODE_ATTEMPTS || scored.isEmpty()) {
            throw new AssertionError("Window decodes must stay bounded, got " + scored);
        }
        if (missing.stream().noneMatch(proposal -> proposal.spelling.equals("jintiantianqihenhao"))) {
            throw new AssertionError("The missing final letter must stay a proposal: " + missing);
        }

        // Equal cost: the better word window takes the leading slot.
        List<PinyinRepair.Proposal> tied = new ArrayList<>(Arrays.asList(
                new PinyinRepair.Proposal("worse", PinyinRepair.EDIT_SUBSTITUTE, 0, 3, 0, "worse"),
                new PinyinRepair.Proposal("better", PinyinRepair.EDIT_SUBSTITUTE, 0, 3, 1, "better")));
        PinyinRepair.rankWindows(tied, PinyinRepair.DECODE_ATTEMPTS,
                window -> "better".equals(window) ? -1 : -10);
        if (!tied.get(0).spelling.equals("better")) {
            throw new AssertionError("The better window must lead among equal-cost proposals: " + tied);
        }

        // A strictly cheaper edit keeps its slot even when the rival reads more like a word.
        List<PinyinRepair.Proposal> guarded = new ArrayList<>(Arrays.asList(
                new PinyinRepair.Proposal("cheap", PinyinRepair.EDIT_INSERT, 0, 1, 0),
                new PinyinRepair.Proposal("wordy", PinyinRepair.EDIT_SUBSTITUTE, 0, 5, 1, "wordy")));
        PinyinRepair.rankWindows(guarded, PinyinRepair.DECODE_ATTEMPTS, window -> -1);
        if (!guarded.get(0).spelling.equals("cheap")) {
            throw new AssertionError("A strictly cheaper edit must keep its decode slot: " + guarded);
        }
    }

    private static void checkPreviewGate() {
        if (PinyinRepair.strongEnoughForPreview("号", -7.708f, "你好", -14.723f))
            throw new AssertionError("nhao already covers 你好; a shorter result belongs in the grid");
        if (!PinyinRepair.strongEnoughForPreview("不好意思", -11.202f, "不还意思", -25.293f)
                || PinyinRepair.strongEnoughForPreview("不好以四", -26.491f, "不还意思", -25.293f)) {
            throw new AssertionError("Every preview must independently beat the original");
        }
        if (!PinyinRepair.strongEnoughForPreview("长", -9.074f, null, 0f))
            throw new AssertionError("A literal-only input can still show its Chinese repair");
    }

    private static void checkOps(List<PinyinRepair.Op> ops, int kind, char letter) {
        for (PinyinRepair.Op op : ops) {
            if (op.kind == kind && op.text == letter) return;
        }
        throw new AssertionError("missing " + kind + " " + letter + " in " + ops);
    }

    private static void expect(PinyinRepair repair, String raw, String expected) {
        List<String> result = repair.propose(raw, 2);
        if (!result.contains(expected) || result.contains(raw) || result.size() > 2
                || new HashSet<>(result).size() != result.size() || !result.equals(repair.propose(raw, 2)))
            throw new AssertionError(raw + " -> " + result + "; expected " + expected);
    }
}
