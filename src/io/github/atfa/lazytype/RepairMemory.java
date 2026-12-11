package io.github.atfa.lazytype;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Remembers which letter substitutions this user actually accepts.
 *
 * <p>The keyboard neighbour table knows the geometry, not the person. Someone who types "n" for "l"
 * (or "f" for "h") has a habit the geometry cannot explain — and because those pairs are not
 * adjacent keys, the repair generator never even proposes them. The only honest source for that
 * knowledge is the corrections the user already makes: when a repair candidate is picked, the
 * buffer and the repaired spelling differ exactly at the letters that were got wrong.
 *
 * <p>Nothing is uploaded and nothing is asked of the user: the pairs accumulate from normal use,
 * and a pair has to be seen {@link #MIN_COUNT} times before it changes any behaviour.
 */
final class RepairMemory implements PinyinRepair.LearnedPairs {
    static final String PREFS = "sime_repair_memory", KEY = "pairs";
    /** Kept small: this is a habit list, not a dictionary. */
    static final int MAX_PAIRS = 64;
    /** One-off corrections are noise; a habit has to repeat. */
    static final int MIN_COUNT = 2;
    /** Ceiling on the promotion a single pair can earn, in the generator's cost units. */
    static final int MAX_WEIGHT = 6;
    /** Before the counts double, halve them all so old habits fade instead of freezing. */
    static final int HALVE_ABOVE = 400;

    private final Map<String, Integer> counts = new LinkedHashMap<>();

    /** Records that {@code typed} was accepted as {@code intended} (both lower-case letters). */
    void observe(char typed, char intended) {
        if (typed == intended || !isLetter(typed) || !isLetter(intended)) return;
        String key = key(typed, intended);
        Integer previous = counts.get(key);
        counts.put(key, (previous == null ? 0 : previous) + 1);
        if (total() > HALVE_ABOVE) {
            for (Map.Entry<String, Integer> entry : counts.entrySet()) {
                entry.setValue(Math.max(1, entry.getValue() / 2));
            }
        }
        trim();
    }

    /** Promotion for substituting {@code from} with {@code to}; zero until the pair is a habit. */
    @Override public int prior(char from, char to) {
        Integer count = counts.get(key(from, to));
        if (count == null || count < MIN_COUNT) return 0;
        return -Math.min(count, MAX_WEIGHT);
    }

    /** Letters this user has substituted for {@code from}, strongest first. */
    @Override public String alternatives(char from) {
        StringBuilder out = new StringBuilder();
        for (int weight = MAX_WEIGHT; weight >= MIN_COUNT; weight--) {
            for (Map.Entry<String, Integer> entry : counts.entrySet()) {
                String[] parts = entry.getKey().split(">");
                if (parts.length != 2 || parts[0].charAt(0) != from) continue;
                if (Math.min(entry.getValue(), MAX_WEIGHT) != weight) continue;
                char letter = parts[1].charAt(0);
                if (out.indexOf(String.valueOf(letter)) < 0) out.append(letter);
            }
        }
        return out.toString();
    }

    /** Copy of the habit table, for export and for merging one device into another. */
    java.util.Map<String, Integer> counts() {
        return new LinkedHashMap<>(counts);
    }

    /** Union with another device's table, keeping the larger count so an import never weakens. */
    void mergeCounts(java.util.Map<String, Integer> other) {
        for (java.util.Map.Entry<String, Integer> entry : other.entrySet()) {
            Integer current = counts.get(entry.getKey());
            if (current == null || entry.getValue() > current) {
                counts.put(entry.getKey(), entry.getValue());
            }
        }
        trim();
    }

    int size() {
        return counts.size();
    }

    void clear() {
        counts.clear();
    }

    String encode() {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            if (out.length() > 0) out.append(';');
            out.append(entry.getKey()).append(':').append(entry.getValue());
        }
        return out.toString();
    }

    static RepairMemory decode(String stored) {
        RepairMemory memory = new RepairMemory();
        if (stored == null || stored.isEmpty()) return memory;
        for (String entry : stored.split(";")) {
            int colon = entry.indexOf(':');
            String[] parts = colon > 0 ? entry.substring(0, colon).split(">") : new String[0];
            if (parts.length != 2 || parts[0].length() != 1 || parts[1].length() != 1) continue;
            int count;
            try {
                count = Integer.parseInt(entry.substring(colon + 1));
            } catch (NumberFormatException error) {
                continue;
            }
            if (count <= 0) continue;
            memory.counts.put(entry.substring(0, colon), count);
        }
        memory.trim();
        return memory;
    }

    private void trim() {
        while (counts.size() > MAX_PAIRS) {
            String weakest = null;
            int weakestCount = Integer.MAX_VALUE;
            for (Map.Entry<String, Integer> entry : counts.entrySet()) {
                if (entry.getValue() < weakestCount) {
                    weakestCount = entry.getValue();
                    weakest = entry.getKey();
                }
            }
            counts.remove(weakest);
        }
    }

    private int total() {
        int sum = 0;
        for (int count : counts.values()) sum += count;
        return sum;
    }

    private static String key(char typed, char intended) {
        return new String(new char[] {typed, '>', intended});
    }

    private static boolean isLetter(char value) {
        return value >= 'a' && value <= 'z';
    }}
