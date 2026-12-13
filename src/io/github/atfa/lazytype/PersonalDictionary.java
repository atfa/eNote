package io.github.atfa.lazytype;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Local personal dictionary. One entry owns a display text (a Chinese name, an English product
 * name or any free-form token) and the spellings that should surface it. Explicit picks raise a
 * decayed count used only to break ties against the engine; the text itself is never retyped by a
 * language model. Entries are local, capped and imported/exported as tab-separated lines.
 */
final class PersonalDictionary {
    static final int MAX_ENTRIES = 800, MAX_SPELLINGS = 6;
    static final double HALF_LIFE_MS = 30d * 24 * 60 * 60 * 1000;
    static final double WEIGHT = 2.5;
    static final String PREFS = "sime_dictionary", KEY = "entries";

    static final class Entry {
        String text;
        final List<String> spellings = new ArrayList<>();
        int count;
        long last;
        boolean manual;

        Entry(String text) { this.text = text; }

        String kind() {
            boolean han = !text.isEmpty(), latin = true;
            for (int i = 0; i < text.length(); ) {
                int cp = text.codePointAt(i);
                han &= Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN;
                latin &= (cp < 128 && (Character.isLetterOrDigit(cp) || cp == '\'' || cp == '-' || cp == '_'));
                i += Character.charCount(cp);
            }
            if (han) return "中文";
            if (latin && !text.isEmpty() && Character.isLetter(text.codePointAt(0))) return "英文";
            return "其他";
        }
    }

    private final List<Entry> entries = new ArrayList<>();
    private final Map<String, List<Entry>> index = new HashMap<>();

    void learn(String spelling, String text, long now) {
        String key = normalize(spelling);
        if (key.isEmpty() || text == null || text.isEmpty()) return;
        Entry entry = find(text);
        if (entry == null) {
            entry = new Entry(text);
            entries.add(entry);
        }
        if (entry.spellings.size() < MAX_SPELLINGS && !entry.spellings.contains(key)) {
            entry.spellings.add(key);
            index.computeIfAbsent(key, ignored -> new ArrayList<>()).add(entry);
        }
        entry.count = Math.min(1000, entry.count + 1);
        entry.last = now;
        trim(now);
    }

    /** Migration seed: keeps the legacy count/recency instead of resetting it to one use. */
    void merge(String spelling, String text, int count, long last, boolean manual) {
        String key = normalize(spelling);
        if (key.isEmpty() || text == null || text.isEmpty()) return;
        Entry entry = find(text);
        if (entry == null) {
            entry = new Entry(text);
            entries.add(entry);
        }
        if (entry.spellings.size() < MAX_SPELLINGS && !entry.spellings.contains(key)) {
            entry.spellings.add(key);
            index.computeIfAbsent(key, ignored -> new ArrayList<>()).add(entry);
        }
        entry.count = Math.max(entry.count, Math.min(1000, count));
        entry.last = Math.max(entry.last, last);
        entry.manual |= manual;
        trim(System.currentTimeMillis());
    }

    /** Adds or edits a manual entry. Existing text keeps its frequency and gains the new spellings. */
    boolean put(String text, List<String> spellings, boolean manual, long now) {
        return put(null, text, spellings, manual, now);
    }

    /** Edits an existing text in place, so renaming a word keeps its learned count and recency. */
    boolean put(String previousText, String text, List<String> spellings, boolean manual, long now) {
        String trimmed = text == null ? "" : text.trim();
        if (trimmed.isEmpty() || trimmed.indexOf('\t') >= 0 || trimmed.indexOf('\n') >= 0) return false;
        List<String> keys = new ArrayList<>();
        for (String spelling : spellings) {
            String key = normalize(spelling);
            if (!key.isEmpty() && !keys.contains(key)) keys.add(key);
        }
        if (keys.isEmpty()) return false;
        Entry entry = previousText == null ? find(trimmed) : find(previousText);
        if (entry == null) {
            entry = new Entry(trimmed);
            entries.add(entry);
        }
        entry.text = trimmed;
        for (String spelling : entry.spellings) {
            List<Entry> group = index.get(spelling);
            if (group != null) group.remove(entry);
        }
        entry.spellings.clear();
        for (String key : keys) {
            if (entry.spellings.size() >= MAX_SPELLINGS) break;
            entry.spellings.add(key);
            index.computeIfAbsent(key, ignored -> new ArrayList<>()).add(entry);
        }
        entry.manual |= manual;
        entry.last = now;
        trim(now);
        return true;
    }

    boolean remove(String text) {
        Entry entry = find(text);
        if (entry == null) return false;
        entries.remove(entry);
        for (String spelling : entry.spellings) {
            List<Entry> group = index.get(spelling);
            if (group != null) group.remove(entry);
        }
        return true;
    }

    void clear() {
        entries.clear();
        index.clear();
    }

    List<Entry> entries() { return new ArrayList<>(entries); }

    /** 供设置页与桥读取的稳定快照，按最近使用与次数排序。 */
    List<Entry> list() {
        List<Entry> out = new ArrayList<>(entries);
        out.sort((a, b) -> a.last != b.last ? Long.compare(b.last, a.last) : Integer.compare(b.count, a.count));
        return out;
    }

    /** 删除一条词条；给设置页的显式删除用。返回被删条目的拼写，调用方据此清理旧学习表。 */
    List<String> forget(String text) {
        Entry entry = find(text);
        if (entry == null) return java.util.Collections.emptyList();
        List<String> spellings = new ArrayList<>(entry.spellings);
        remove(text);
        return spellings;
    }

    int size() { return entries.size(); }

    /** Exact-spelling entries, most useful first; this is what injects a name the engine lacks. */
    List<Entry> lookup(String spelling, long now) {
        String key = normalize(spelling);
        List<Entry> group = index.get(key);
        if (group == null) return new ArrayList<>();
        List<Entry> out = new ArrayList<>(group);
        out.sort((left, right) -> Double.compare(boost(right, now), boost(left, now)));
        return out;
    }

    /** Prefix matches for English completions, ordered by frequency instead of alphabet. */
    List<Entry> prefix(String prefix, long now, int limit) {
        String key = normalize(prefix);
        if (key.isEmpty()) return new ArrayList<>();
        List<Entry> out = new ArrayList<>();
        for (Map.Entry<String, List<Entry>> group : index.entrySet()) {
            if (group.getKey().startsWith(key) && isLatinKey(group.getKey())) {
                for (Entry entry : group.getValue()) if (!out.contains(entry)) out.add(entry);
            }
        }
        out.sort((left, right) -> Double.compare(boost(right, now), boost(left, now)));
        return out.subList(0, Math.min(limit, out.size()));
    }

    double boost(String spelling, String text, long now) {
        Entry entry = find(text);
        if (entry == null || entry.count <= 0) return 0;
        if (!entry.spellings.isEmpty() && spelling != null
                && !entry.spellings.contains(normalize(spelling))) return 0;
        double age = Math.max(0, now - entry.last);
        return Math.log1p(entry.count) * Math.pow(0.5, age / HALF_LIFE_MS);
    }

    private static double boost(Entry entry, long now) {
        if (entry.count <= 0) return 0;
        return Math.log1p(entry.count) * Math.pow(0.5, Math.max(0, now - entry.last) / HALF_LIFE_MS);
    }

    Entry find(String text) {
        for (Entry entry : entries) if (entry.text.equals(text)) return entry;
        return null;
    }

    private boolean has(String text) { return find(text) != null; }

    static String normalize(String spelling) {
        if (spelling == null) return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < spelling.length(); i++) {
            char c = Character.toLowerCase(spelling.charAt(i));
            if (c >= 'a' && c <= 'z') out.append(c);
            else if (c == ' ' || c == '\'' || c == '\t') continue;
            else if (isLatinText(c)) out.append(c);
        }
        return out.toString();
    }

    private static boolean isLatinText(char c) { return Character.isLetterOrDigit(c) || c == '-' || c == '_'; }

    /** Latin keys may carry digits and separators so product names such as chatgpt4 or c-3po match. */
    private static boolean isLatinKey(String key) {
        boolean letter = false;
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c >= 'a' && c <= 'z') letter = true;
            else if ((c < '0' || c > '9') && c != '-' && c != '_') return false;
        }
        return letter;
    }

    /** Drops the least useful entries when the dictionary grows past its cap. */
    private void trim(long now) {
        if (entries.size() <= MAX_ENTRIES) return;
        Set<Entry> drop = new HashSet<>();
        List<Entry> ranked = new ArrayList<>(entries);
        ranked.sort((left, right) -> Double.compare(boost(right, now), boost(left, now)));
        for (int i = MAX_ENTRIES; i < ranked.size(); i++) if (!ranked.get(i).manual) drop.add(ranked.get(i));
        for (int i = ranked.size() - 1; i >= MAX_ENTRIES && entries.size() > MAX_ENTRIES; i--) {
            remove(ranked.get(i).text);
        }
    }

    String encode() {
        StringBuilder out = new StringBuilder();
        for (Entry entry : entries) {
            if (out.length() > 0) out.append('\n');
            out.append(entry.text).append('\t').append(String.join(",", entry.spellings))
                    .append('\t').append(entry.count).append('\t').append(entry.last)
                    .append('\t').append(entry.manual ? 1 : 0);
        }
        return out.toString();
    }

    static PersonalDictionary decode(String stored) {
        PersonalDictionary dictionary = new PersonalDictionary();
        if (stored == null || stored.isEmpty()) return dictionary;
        for (String line : stored.split("\n")) {
            String[] parts = line.split("\t", -1);
            if (parts.length < 2 || parts[0].isEmpty()) continue;
            try {
                Entry entry = new Entry(parts[0]);
                for (String spelling : parts[1].split(",")) {
                    String key = normalize(spelling);
                    if (!key.isEmpty() && entry.spellings.size() < MAX_SPELLINGS) entry.spellings.add(key);
                }
                if (entry.spellings.isEmpty()) continue;
                entry.count = parts.length > 2 ? Math.max(0, Integer.parseInt(parts[2])) : 0;
                entry.last = parts.length > 3 ? Long.parseLong(parts[3]) : 0;
                entry.manual = parts.length > 4 && "1".equals(parts[4]);
                dictionary.entries.add(entry);
                for (String spelling : entry.spellings) {
                    dictionary.index.computeIfAbsent(spelling, ignored -> new ArrayList<>()).add(entry);
                }
            } catch (NumberFormatException ignored) {
                // Skip one corrupt line, keep the rest of the dictionary.
            }
        }
        return dictionary;
    }

    /**
     * Import lines of {@code 词<TAB>拼写1,拼写2}. A line without a tab is rejected because a Chinese
     * name has no derivable spelling; the caller reports how many lines were added.
     */
    int importText(String text, long now) {
        if (text == null) return 0;
        int added = 0;
        for (String line : text.split("\n")) {
            if (line.trim().isEmpty() || line.startsWith("#")) continue;
            String[] parts = line.split("\t", 2);
            if (parts.length != 2) continue;
            if (put(parts[0].trim(), Arrays.asList(parts[1].split("[,，;；\\s]+")), true, now)) added++;
        }
        return added;
    }

    String exportText() {
        StringBuilder out = new StringBuilder();
        for (Entry entry : entries) {
            if (out.length() > 0) out.append('\n');
            out.append(entry.text).append('\t').append(String.join(",", entry.spellings));
        }
        return out.toString();
    }

    static String displaySpellings(Entry entry) {
        return String.join(" ", entry.spellings).toUpperCase(Locale.ROOT);
    }
}
