package io.github.atfa.lazytype;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Map;

/** Single read/write path so the settings page and a running keyboard see the same dictionary. */
final class PersonalDictionaryStore {
    private static final String MIGRATED = "legacy_migrated";
    private static int revision;

    private PersonalDictionaryStore() {}

    static PersonalDictionary load(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PersonalDictionary.PREFS, Context.MODE_PRIVATE);
        if (!prefs.getBoolean(MIGRATED, false)) {
            PersonalDictionary dictionary = PersonalDictionary.decode(
                    prefs.getString(PersonalDictionary.KEY, ""));
            if (dictionary.size() == 0) migrate(context, dictionary);
            prefs.edit().putBoolean(MIGRATED, true).putString(PersonalDictionary.KEY,
                    dictionary.encode()).apply();
            return dictionary;
        }
        return PersonalDictionary.decode(prefs.getString(PersonalDictionary.KEY, ""));
    }

    /** Existing users already taught phrases and English words before this dictionary existed. */
    private static void migrate(Context context, PersonalDictionary dictionary) {
        SharedPreferences phrases = context.getSharedPreferences("sime_phrases", Context.MODE_PRIVATE);
        for (Map.Entry<String, ?> entry : phrases.getAll().entrySet()) {
            if (entry.getValue() instanceof String) {
                dictionary.merge(entry.getKey(), (String) entry.getValue(), 1,
                        System.currentTimeMillis(), false);
            }
        }
        SharedPreferences english = context.getSharedPreferences("sime_english", Context.MODE_PRIVATE);
        for (Map.Entry<String, ?> entry : english.getAll().entrySet()) {
            if (entry.getValue() instanceof String) {
                dictionary.merge(entry.getKey(), (String) entry.getValue(), 1,
                        System.currentTimeMillis(), false);
            }
        }
        SharedPreferences words = context.getSharedPreferences("sime_words", Context.MODE_PRIVATE);
        String stored = words.getString("entries", "");
        if (!stored.isEmpty()) {
            for (String line : stored.split("\n")) {
                String[] parts = line.split("\t", -1);
                if (parts.length != 4) continue;
                try {
                    dictionary.merge(parts[0], parts[1], Integer.parseInt(parts[2]),
                            Long.parseLong(parts[3]), false);
                } catch (NumberFormatException ignored) {
                    // Skip one corrupt legacy row.
                }
            }
        }
    }

    static void save(Context context, PersonalDictionary dictionary) {
        context.getSharedPreferences(PersonalDictionary.PREFS, Context.MODE_PRIVATE).edit()
                .putString(PersonalDictionary.KEY, dictionary.encode())
                .putBoolean(MIGRATED, true)
                .apply();
        revision++;
    }

    /** 外部改了存储（如删除时清理旧学习表）后让运行中的键盘重读。 */
    static void touch() { revision++; }

    static int revision() { return revision; }
}
