package io.github.atfa.lazytype;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.LinkedHashMap;
import java.util.Map;

/** Reads the learned state out of storage and puts it back, for the portable user-data file. */
final class UserDataStore {
    private UserDataStore() {}

    /** Everything this device has learned, as one JSON document. */
    static String collect(Context context) {
        PersonalDictionary dictionary = PersonalDictionaryStore.load(context);
        return UserDataPackage.build(System.currentTimeMillis(), dictionary.exportText(),
                readPrefs(context, "sime_phrases"), readPrefs(context, "sime_english"),
                repairMemory(context).counts());
    }

    /**
     * Merges a package back in.
     *
     * <p>Restoring must never remove what this device already knows: the dictionary is imported on
     * top of the existing one, and habit counts keep the larger value on both sides.
     *
     * @return a short summary for the user, or null when the file could not be used
     */
    static String apply(Context context, String json) {
        UserDataPackage.Data data;
        try {
            data = UserDataPackage.parse(json);
        } catch (IllegalArgumentException error) {
            return null;
        }
        PersonalDictionary dictionary = PersonalDictionaryStore.load(context);
        int added = dictionary.importText(data.dictionary, System.currentTimeMillis());
        PersonalDictionaryStore.save(context, dictionary);
        writePrefs(context, "sime_phrases", data.phrases);
        writePrefs(context, "sime_english", data.english);
        RepairMemory memory = repairMemory(context);
        memory.mergeCounts(data.repairPairs);
        prefs(context, RepairMemory.PREFS).edit()
                .putString(RepairMemory.KEY, memory.encode()).apply();
        return "已恢复 " + Math.max(0, added) + " 条词条、"
                + data.phrases.size() + " 条短语、" + data.english.size() + " 个英文词、"
                + data.repairPairs.size() + " 组习惯";
    }

    private static RepairMemory repairMemory(Context context) {
        return RepairMemory.decode(prefs(context, RepairMemory.PREFS).getString(RepairMemory.KEY, ""));
    }

    private static SharedPreferences prefs(Context context, String name) {
        return context.getSharedPreferences(name, Context.MODE_PRIVATE);
    }

    private static Map<String, String> readPrefs(Context context, String name) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, ?> entry : prefs(context, name).getAll().entrySet()) {
            if (entry.getValue() instanceof String) out.put(entry.getKey(), (String) entry.getValue());
        }
        return out;
    }

    private static void writePrefs(Context context, String name, Map<String, String> values) {
        if (values.isEmpty()) return;
        SharedPreferences.Editor editor = prefs(context, name).edit();
        for (Map.Entry<String, String> entry : values.entrySet()) editor.putString(entry.getKey(), entry.getValue());
        editor.apply();
    }
}
