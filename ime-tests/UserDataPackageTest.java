package io.github.atfa.lazytype;

import java.util.LinkedHashMap;
import java.util.Map;

/** The portable user-data file: what goes in comes back, and bad files are rejected. */
public final class UserDataPackageTest {
    public static void main(String[] args) {
        Map<String, String> phrases = new LinkedHashMap<>();
        phrases.put("nihao", "你好");
        phrases.put("quote\"key", "value\\with\ttab\nand newline");
        Map<String, String> english = new LinkedHashMap<>();
        english.put("github", "GitHub");
        Map<String, Integer> pairs = new LinkedHashMap<>();
        pairs.put("n>l", 4);
        pairs.put("f>h", 2);
        String dictionary = "张三\tzhangsan\n";
        long now = 1_700_000_000_000L;

        String json = UserDataPackage.build(now, dictionary, phrases, english, pairs);
        UserDataPackage.Data data = UserDataPackage.parse(json);
        if (data.exportedAt != now) throw new AssertionError("timestamp must survive");
        if (!dictionary.equals(data.dictionary)) throw new AssertionError("dictionary must survive");
        if (!phrases.equals(data.phrases)) throw new AssertionError("phrases must round trip: " + data.phrases);
        if (!english.equals(data.english)) throw new AssertionError("english must round trip");
        if (!pairs.equals(data.repairPairs)) throw new AssertionError("pairs must round trip");

        // Escaping must not depend on the payload: any user text has to come back identical.
        Map<String, String> awkward = new LinkedHashMap<>();
        awkward.put("a\\b", "c\"d");
        awkward.put("中文键", "值 with spaces");
        UserDataPackage.Data escaped = UserDataPackage.parse(
                UserDataPackage.build(0L, "", awkward, new LinkedHashMap<>(), new LinkedHashMap<>()));
        if (!awkward.equals(escaped.phrases)) throw new AssertionError("escaping broke: " + escaped.phrases);

        // An empty package is legal: a fresh phone exports almost nothing.
        UserDataPackage.Data empty = UserDataPackage.parse(UserDataPackage.build(
                0L, "", new LinkedHashMap<>(), new LinkedHashMap<>(), new LinkedHashMap<>()));
        if (empty.entryCount() != 0 || !empty.repairPairs.isEmpty()) throw new AssertionError("empty package");

        // Files that are not ours are refused with a readable message, never half-applied.
        expectRejected(null);
        expectRejected("");
        expectRejected("{");
        expectRejected("{\"format\":\"other\",\"version\":1,\"exported_at\":0}");
        expectRejected("{\"format\":\"lazytype-user-data\",\"version\":99,\"exported_at\":0}");
        expectRejected("{\"format\":\"lazytype-user-data\",\"version\":1,");

        // Merging habits keeps the stronger count on both sides.
        Map<String, Integer> into = new LinkedHashMap<>();
        into.put("n>l", 5);
        Map<String, Integer> from = new LinkedHashMap<>();
        from.put("n>l", 2);
        from.put("f>h", 3);
        UserDataPackage.mergePairs(into, from);
        if (into.get("n>l") != 5) throw new AssertionError("an import must not weaken a habit");
        if (into.get("f>h") != 3) throw new AssertionError("new habits must be merged in");

        System.out.println("UserDataPackage tests passed");
    }

    private static void expectRejected(String json) {
        try {
            UserDataPackage.parse(json);
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("should have been rejected: " + json);
    }
}