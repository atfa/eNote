package io.github.atfa.lazytype;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

/**
 * The import gate and the config rewrite are the two places where a new MNN export used to be rejected, so both
 * are pinned here: one test drives the 0.8B export the app shipped with, the other the smaller text-only export
 * that carries no llm.mnn.json and a tokenizer.mtok instead of tokenizer.txt.
 */
public final class PolishModelTest {
    public static void main(String[] args) throws Exception {
        // The export the app was built against: full file list, tokenizer.txt, is_visual in the config.
        check(PolishModel.missing(names("config.json", "llm_config.json", "llm.mnn", "llm.mnn.json",
                "llm.mnn.weight", "tokenizer.txt")).isEmpty());

        // The newer export: no llm.mnn.json, binary tokenizer. It must import on its own terms.
        check(PolishModel.missing(names("config.json", "llm_config.json", "llm.mnn", "llm.mnn.weight",
                "tokenizer.mtok")).isEmpty());

        // Anything still genuinely missing is named, in order, for the settings page to show.
        List<String> lack = PolishModel.missing(names("config.json", "llm_config.json", "llm.mnn"));
        check(lack.size() == 2 && lack.contains("llm.mnn.weight"));
        check(lack.contains("tokenizer.txt 或 tokenizer.mtok"));

        // The vision tower keys go, and the config still parses as text-only afterwards.
        File strip = dir("llm_config.json", "{\"model_type\":\"qwen3\",\"is_visual\":true,"
                + "\"has_deepstack\":true,\"vision_start\":1,\"image_token_id\":7,\"visual_image_size\":448,"
                + "\"hidden_size\":896}");
        check(PolishModel.patchModelConfig(strip));
        JSONObject stripped = new JSONObject(read(strip));
        check(!stripped.optBoolean("is_visual", true));
        check(!stripped.has("has_deepstack") && !stripped.has("vision_start") && !stripped.has("image_token_id"));
        check(!stripped.has("visual_image_size"));
        check(stripped.optInt("hidden_size") == 896);

        // An export that already ships a text-only config has nothing to strip and must still pass.
        File plain = dir("llm_config.json", "{\"model_type\":\"qwen3\",\"hidden_size\":896,\"tie_word_embeddings\":true}");
        check(PolishModel.patchModelConfig(plain));
        JSONObject kept = new JSONObject(read(plain));
        check(!kept.optBoolean("is_visual", true));
        check(kept.optInt("hidden_size") == 896);

        // Garbage is refused rather than silently accepted.
        File broken = dir("llm_config.json", "not json at all");
        check(!PolishModel.patchModelConfig(broken));

        System.out.println("PolishModel tests passed");
    }

    private static HashSet<String> names(String... values) { return new HashSet<>(Arrays.asList(values)); }

    private static File dir(String name, String body) throws Exception {
        File dir = Files.createTempDirectory("polish-model").toFile();
        File file = new File(dir, name);
        Files.write(file.toPath(), body.getBytes(StandardCharsets.UTF_8));
        dir.deleteOnExit();
        file.deleteOnExit();
        return dir;
    }

    private static String read(File dir) throws Exception {
        return new String(Files.readAllBytes(new File(dir, "llm_config.json").toPath()), StandardCharsets.UTF_8);
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected polish model import result");
    }
}