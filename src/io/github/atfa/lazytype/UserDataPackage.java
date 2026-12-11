package io.github.atfa.lazytype;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One portable file holding everything this keyboard learned on this device.
 *
 * <p>Two reasons to have it. Moving to a new phone should not cost the user their dictionary and
 * habits, and a bug report about "it keeps suggesting the wrong thing" is far easier to answer from
 * the actual learned state than from a description. The format is plain JSON: readable by a person,
 * diffable, and analysable without running the app.
 *
 * <p>The payload is user-authored text by definition, so this file is only ever written where the
 * user picks and never leaves the device on its own.
 */
final class UserDataPackage {
    static final String FORMAT = "lazytype-user-data";
    static final int VERSION = 1;

    private UserDataPackage() {}

    /** Everything the package carries, already decoded. */
    static final class Data {
        long exportedAt;
        String dictionary = "";
        final Map<String, String> phrases = new LinkedHashMap<>();
        final Map<String, String> english = new LinkedHashMap<>();
        final Map<String, Integer> repairPairs = new LinkedHashMap<>();

        int entryCount() {
            return phrases.size() + english.size();
        }
    }

    static String build(long now, String dictionary, Map<String, String> phrases,
            Map<String, String> english, Map<String, Integer> repairPairs) {
        StringBuilder out = new StringBuilder();
        out.append("{\n");
        out.append("  \"format\": ").append(quote(FORMAT)).append(",\n");
        out.append("  \"version\": ").append(VERSION).append(",\n");
        out.append("  \"exported_at\": ").append(now).append(",\n");
        out.append("  \"dictionary\": ").append(quote(dictionary == null ? "" : dictionary)).append(",\n");
        appendStrings(out, "phrases", phrases);
        out.append(",\n");
        appendStrings(out, "english", english);
        out.append(",\n");
        appendCounts(out, "repair_pairs", repairPairs);
        out.append("\n}\n");
        return out.toString();
    }

    /**
     * Parses a package produced by {@link #build}.
     *
     * @throws IllegalArgumentException when the file is not ours; callers show the message to the
     *     user rather than replacing anything.
     */
    static Data parse(String json) {
        if (json == null) throw new IllegalArgumentException("空文件");
        Reader reader = new Reader(json);
        Map<String, Object> root = reader.object();
        Object format = root.get("format");
        if (!FORMAT.equals(format)) throw new IllegalArgumentException("不是 LazyType 用户数据文件");
        Data data = new Data();
        Object version = root.get("version");
        if (!(version instanceof Long) || ((Long) version) > VERSION) {
            throw new IllegalArgumentException("文件版本比本应用更新，请先升级");
        }
        data.exportedAt = root.get("exported_at") instanceof Long ? (Long) root.get("exported_at") : 0L;
        Object dictionary = root.get("dictionary");
        if (dictionary instanceof String) data.dictionary = (String) dictionary;
        readStrings(root.get("phrases"), data.phrases);
        readStrings(root.get("english"), data.english);
        readCounts(root.get("repair_pairs"), data.repairPairs);
        return data;
    }

    /** Union of two habit tables, keeping the larger count so an import never weakens a habit. */
    static void mergePairs(Map<String, Integer> into, Map<String, Integer> from) {
        for (Map.Entry<String, Integer> entry : from.entrySet()) {
            Integer current = into.get(entry.getKey());
            if (current == null || entry.getValue() > current) into.put(entry.getKey(), entry.getValue());
        }
    }

    private static void readStrings(Object value, Map<String, String> into) {
        if (!(value instanceof Map)) return;
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
            if (entry.getKey() instanceof String && entry.getValue() instanceof String) {
                into.put((String) entry.getKey(), (String) entry.getValue());
            }
        }
    }

    private static void readCounts(Object value, Map<String, Integer> into) {
        if (!(value instanceof Map)) return;
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
            if (entry.getKey() instanceof String && entry.getValue() instanceof Long) {
                long count = (Long) entry.getValue();
                if (count > 0 && count <= Integer.MAX_VALUE) into.put((String) entry.getKey(), (int) count);
            }
        }
    }

    private static void appendStrings(StringBuilder out, String name, Map<String, String> values) {
        out.append("  ").append(quote(name)).append(": {");
        boolean first = true;
        if (values != null) {
            for (Map.Entry<String, String> entry : values.entrySet()) {
                if (!first) out.append(", ");
                first = false;
                out.append(quote(entry.getKey())).append(": ").append(quote(entry.getValue()));
            }
        }
        out.append('}');
    }

    private static void appendCounts(StringBuilder out, String name, Map<String, Integer> values) {
        out.append("  ").append(quote(name)).append(": {");
        boolean first = true;
        if (values != null) {
            for (Map.Entry<String, Integer> entry : values.entrySet()) {
                if (!first) out.append(", ");
                first = false;
                out.append(quote(entry.getKey())).append(": ").append(entry.getValue());
            }
        }
        out.append('}');
    }

    private static String quote(String value) {
        StringBuilder out = new StringBuilder(value.length() + 2);
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                default:
                    if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
            }
        }
        return out.append('"').toString();
    }

    /**
     * Just enough JSON for our own shape: an object whose values are strings, integers or nested
     * objects of the same. Anything else is rejected rather than guessed at.
     */
    private static final class Reader {
        private final String text;
        private int at;

        Reader(String text) {
            this.text = text;
        }

        Map<String, Object> object() {
            Map<String, Object> out = new LinkedHashMap<>();
            skipSpace();
            expect('{');
            skipSpace();
            if (peek() == '}') {
                at++;
                return out;
            }
            while (true) {
                skipSpace();
                String key = string();
                skipSpace();
                expect(':');
                skipSpace();
                out.put(key, value());
                skipSpace();
                char next = peek();
                at++;
                if (next == '}') return out;
                if (next != ',') throw new IllegalArgumentException("JSON 结构无效");
            }
        }

        private Object value() {
            char next = peek();
            if (next == '{') return object();
            if (next == '"') return string();
            return number();
        }

        private String string() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (true) {
                if (at >= text.length()) throw new IllegalArgumentException("JSON 未结束");
                char c = text.charAt(at++);
                if (c == '"') return out.toString();
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                char escape = text.charAt(at++);
                switch (escape) {
                    case 'n': out.append('\n'); break;
                    case 'r': out.append('\r'); break;
                    case 't': out.append('\t'); break;
                    case 'u':
                        out.append((char) Integer.parseInt(text.substring(at, at + 4), 16));
                        at += 4;
                        break;
                    default: out.append(escape);
                }
            }
        }

        private Long number() {
            int start = at;
            if (peek() == '-') at++;
            while (at < text.length() && Character.isDigit(text.charAt(at))) at++;
            if (start == at) throw new IllegalArgumentException("JSON 值无效");
            return Long.parseLong(text.substring(start, at));
        }

        private void expect(char expected) {
            if (at >= text.length() || text.charAt(at) != expected) {
                throw new IllegalArgumentException("JSON 结构无效");
            }
            at++;
        }

        private char peek() {
            if (at >= text.length()) throw new IllegalArgumentException("JSON 未结束");
            return text.charAt(at);
        }

        private void skipSpace() {
            while (at < text.length() && Character.isWhitespace(text.charAt(at))) at++;
        }
    }}
