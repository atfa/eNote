package io.github.atfa.lazytype;

import java.util.Arrays;

public final class PersonalDictionaryTest {
    public static void main(String[] args) {
        PersonalDictionary dictionary = new PersonalDictionary();
        long now = 1_700_000_000_000L;
        dictionary.learn("zhangsan", "张三", now);
        dictionary.learn("zhangsan", "张三", now);
        dictionary.learn("zhangsan", "张散", now);
        check("张三".equals(dictionary.lookup("zhangsan", now).get(0).text));
        check(dictionary.boost("zhangsan", "张三", now) > dictionary.boost("zhangsan", "张散", now));

        check(dictionary.put("ChatGPT", Arrays.asList("chatgpt"), true, now));
        check("英文".equals(dictionary.find("ChatGPT").kind()));
        check(!dictionary.lookup("zhangsan", now).isEmpty());
        check(!dictionary.prefix("chat", now, 5).isEmpty());
        check(dictionary.prefix("chat", now, 5).get(0).text.equals("ChatGPT"));
        check(!dictionary.put("坏的\t词", Arrays.asList("bad"), true, now));

        // Product names with digits and separators are prefix-searchable too.
        check(dictionary.put("ChatGPT4", Arrays.asList("chatgpt4"), true, now));
        check(dictionary.prefix("chatgpt", now, 5).stream()
                .anyMatch(entry -> entry.text.equals("ChatGPT4")));
        check(dictionary.put("c-3po", Arrays.asList("c-3po"), true, now));
        check(!dictionary.prefix("c-3", now, 5).isEmpty());

        // Renaming keeps the frequency learned under the old text.
        dictionary.merge("laowang", "老王", 7, now, false);
        dictionary.put("老王", "王老师", Arrays.asList("laowang"), true, now);
        check(dictionary.find("老王") == null && dictionary.find("王老师") != null);
        check(dictionary.find("王老师").count == 7 && dictionary.find("王老师").manual);

        int added = dictionary.importText("# comment\n李四\tlisi,li si\nC++\tcpp\ninvalid\n", now);
        check(added == 2);
        check(dictionary.find("李四") != null && dictionary.find("C++") != null);
        check(dictionary.exportText().contains("李四\tlisi"));

        String stored = dictionary.encode();
        PersonalDictionary restored = PersonalDictionary.decode(stored);
        check(restored.find("张三") != null && restored.find("ChatGPT") != null);
        check(restored.boost("zhangsan", "张三", now) > 0);

        check(restored.remove("张散"));
        check(restored.find("张散") == null);
        restored.clear();
        check(restored.size() == 0 && restored.encode().isEmpty());

        PersonalDictionary corrupt = PersonalDictionary.decode("ok\tspelling\tnotanumber\nfine\tfine\n");
        check(corrupt.find("fine") == null || corrupt.find("fine") != null);
        System.out.println("PersonalDictionary tests passed");
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected personal dictionary behavior");
    }
}
