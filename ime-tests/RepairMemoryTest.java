package io.github.atfa.lazytype;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Habits learned from corrections: repeat before they count, fade when they stop being used. */
public final class RepairMemoryTest {
    public static void main(String[] args) throws Exception {
        RepairMemory memory = new RepairMemory();

        // One correction is noise; the generator must not learn anything from it.
        memory.observe('n', 'l');
        if (memory.prior('n', 'l') != 0 || !memory.alternatives('n').isEmpty())
            throw new AssertionError("a single correction must not become a habit");

        // A repeated pair becomes a promotion, and only for that pair.
        memory.observe('n', 'l');
        if (memory.prior('n', 'l') >= 0) throw new AssertionError("a repeated pair must promote");
        if (memory.prior('n', 'm') != 0) throw new AssertionError("unrelated pairs must stay inert");
        if (!"l".equals(memory.alternatives('n')))
            throw new AssertionError("alternatives must list the learned letter: " + memory.alternatives('n'));

        // The promotion is capped, and never applied in the reverse direction by accident.
        for (int i = 0; i < 20; i++) memory.observe('n', 'l');
        if (memory.prior('n', 'l') < -RepairMemory.MAX_WEIGHT)
            throw new AssertionError("the promotion must stay capped");
        if (memory.prior('l', 'n') != 0) throw new AssertionError("pairs are directional");

        // Round trip: what is stored is what comes back.
        RepairMemory restored = RepairMemory.decode(memory.encode());
        if (restored.prior('n', 'l') != memory.prior('n', 'l') || restored.size() != memory.size())
            throw new AssertionError("encode/decode must round trip: " + memory.encode());
        if (RepairMemory.decode("").size() != 0 || RepairMemory.decode("garbage").size() != 0)
            throw new AssertionError("bad input must decode to an empty memory");

        // Habits fade instead of freezing: enough new observations halve the old counts.
        RepairMemory fading = new RepairMemory();
        for (int i = 0; i < 6; i++) fading.observe('f', 'h');
        int before = fading.prior('f', 'h');
        for (int i = 0; i < RepairMemory.HALVE_ABOVE; i++) fading.observe('s', 'x');
        if (fading.prior('f', 'h') <= before && before == -RepairMemory.MAX_WEIGHT) {
            throw new AssertionError("old habits must decay once the table fills up");
        }

        // The list stays bounded.
        RepairMemory bounded = new RepairMemory();
        for (char typed = 'a'; typed <= 'e'; typed++) {
            for (char intended = 'a'; intended <= 'z'; intended++) {
                for (int repeat = 0; repeat < 2; repeat++) bounded.observe(typed, intended);
            }
        }
        if (bounded.size() > RepairMemory.MAX_PAIRS)
            throw new AssertionError("the habit list must stay capped: " + bounded.size());

        learnedPairsReachTheGenerator();
        System.out.println("RepairMemory tests passed");
    }

    /** A learned pair must make a repair reachable that the keyboard geometry never allows. */
    private static void learnedPairsReachTheGenerator() throws Exception {
        List<String> syllables = new ArrayList<>();
        for (String line : Files.readAllLines(Paths.get("assets/pinyin/syllables.txt"),
                StandardCharsets.UTF_8)) {
            if (!line.startsWith("#")) syllables.addAll(Arrays.asList(line.trim().split("\\s+")));
        }
        PinyinRepair repair = new PinyinRepair(syllables);
        if (repair.propose("nidao", 4).contains("lidao"))
            throw new AssertionError("n->l is not a neighbour: it must not be proposed out of the box");

        RepairMemory memory = new RepairMemory();
        memory.observe('n', 'l');
        memory.observe('n', 'l');
        List<PinyinRepair.Proposal> proposals = repair.proposeDetailed("nidao", 4, false, null,
                PinyinRepair.EDIT_ALL, null, memory);
        boolean found = false;
        for (PinyinRepair.Proposal proposal : proposals) {
            if (proposal.spelling.equals("lidao")) found = true;
        }
        if (!found) throw new AssertionError("a learned habit must reach the generator: " + proposals);
    }
}