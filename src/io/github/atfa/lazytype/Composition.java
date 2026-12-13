package io.github.atfa.lazytype;

import android.content.Context;
import android.os.Trace;
import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * The typing buffer that sits between the letter keys and the engine.
 *
 * Keys append to {@link #buffer}; every change re-decodes and publishes candidates. Nothing is
 * committed to the editor until the user picks a candidate, presses space/enter or types
 * punctuation, so a half-typed pinyin word never leaks into the app.
 */
final class Composition {
    /** Result of one decode: what to show in the candidate bar. */
    static final class Snapshot {
        final String buffer;
        final List<SimeEngine.Candidate> candidates;
        final int[] context;
        final boolean offerRepair;
        final int repairMask;

        Snapshot(String buffer, List<SimeEngine.Candidate> candidates, int[] context) {
            this(buffer, candidates, context, false, 0);
        }

        Snapshot(String buffer, List<SimeEngine.Candidate> candidates, int[] context, boolean offerRepair) {
            this(buffer, candidates, context, offerRepair,
                    offerRepair ? PinyinRepair.EDIT_ALL : 0);
        }

        Snapshot(String buffer, List<SimeEngine.Candidate> candidates, int[] context,
                boolean offerRepair, int repairMask) {
            this.buffer = buffer;
            this.candidates = candidates;
            this.context = context;
            this.offerRepair = offerRepair;
            this.repairMask = repairMask;
        }

        String top() {
            return candidates.isEmpty() ? buffer : candidates.get(0).text;
        }

        boolean needsInlineRepair() { return offerRepair && onlyLiteral(buffer, candidates); }
    }

    interface Listener { void onChanged(Snapshot snapshot); }

    private static final String TAG = KeyboardReturnService.TAG;
    private static final int MAX_LEARNED_SPELLING = 64;
    private static boolean warming;

    private final LazyIme ime;
    private final android.content.SharedPreferences learnedPhrases;
    private final android.content.SharedPreferences learnedEnglish;
    private final android.content.SharedPreferences repairPrefs;
    private RepairMemory repairMemory;
    private final android.content.SharedPreferences personalStore;
    private PersonalDictionary dictionary;
    private boolean dictionaryLoaded;
    private int dictionaryRevision = -1;
    private static final java.util.regex.Pattern ENGLISH_WORD =
            java.util.regex.Pattern.compile("[A-Za-z][A-Za-z0-9]*(?:['-][A-Za-z0-9]+)*");
    private final StringBuilder buffer = new StringBuilder();
    private final StringBuilder pickedSpelling = new StringBuilder();
    private final StringBuilder pickedText = new StringBuilder();
    private boolean learnable = true;

    Composition(LazyIme ime) {
        this.ime = ime;
        learnedPhrases = ime.getSharedPreferences("sime_phrases", Context.MODE_PRIVATE);
        learnedEnglish = ime.getSharedPreferences("sime_english", Context.MODE_PRIVATE);
        repairPrefs = ime.getSharedPreferences(RepairMemory.PREFS, Context.MODE_PRIVATE);
        personalStore = ime.getSharedPreferences(PersonalDictionary.PREFS, Context.MODE_PRIVATE);
    }

    /** Loaded once per IME process; edits from the settings page call {@link #reloadDictionary()}. */
    synchronized PersonalDictionary dictionary() {
        if (!dictionaryLoaded || dictionaryRevision != PersonalDictionaryStore.revision()) {
            dictionary = PersonalDictionary.decode(personalStore.getString(PersonalDictionary.KEY, ""));
            dictionaryLoaded = true;
            dictionaryRevision = PersonalDictionaryStore.revision();
        }
        return dictionary;
    }

    /** The settings page writes the same preference; drop the in-memory copy so the next decode sees it. */
    synchronized void reloadDictionary() {
        dictionaryLoaded = false;
        dictionary();
    }

    /** The spelling that produced the next {@code chars} letters of the buffer, for learning. */
    String consumedSpelling(int chars) {
        return chars <= 0 || chars > buffer.length() ? "" : buffer.substring(0, chars);
    }

    /** Explicit picks only: a space-accepted default must not reinforce itself. */
    void learnWord(String spelling, String text) {
        if (spelling == null || text == null || !learningAllowed()) return;
        PersonalDictionary words = dictionary();
        words.learn(spelling, text, System.currentTimeMillis());
        PersonalDictionaryStore.save(ime, words);
        dictionaryRevision = PersonalDictionaryStore.revision();
    }

    /**
     * 删除词条时同步清掉旧学习表。
     *
     * 学习路径同时写了两处：learnedPhrases/learnedEnglish（旧）与 PersonalDictionary（新）。
     * 候选则两处都读（mixed 读 learnedPhrases，englishCompletions 读 learnedEnglish）。
     * 只删新表的话，旧表那一条还在，输入时照样出现——设置页删了、键盘上还在。
     * 删除必须两处一起删，否则两套存储会长期不一致。
     */
    static void forgetWord(android.content.Context context, String text, List<String> spellings) {
        if (text == null) return;
        if (spellings != null) {
            android.content.SharedPreferences.Editor phrases =
                    context.getSharedPreferences("sime_phrases", android.content.Context.MODE_PRIVATE).edit();
            android.content.SharedPreferences.Editor english =
                    context.getSharedPreferences("sime_english", android.content.Context.MODE_PRIVATE).edit();
            boolean touchedPhrases = false, touchedEnglish = false;
            String lower = text.toLowerCase(java.util.Locale.ROOT);
            for (String spelling : spellings) {
                String key = PersonalDictionary.normalize(spelling);
                if (key.isEmpty()) continue;
                String stored = context.getSharedPreferences("sime_phrases",
                        android.content.Context.MODE_PRIVATE).getString(key, null);
                if (stored != null && stored.equals(text)) { phrases.remove(key); touchedPhrases = true; }
            }
            String storedEnglish = context.getSharedPreferences("sime_english",
                    android.content.Context.MODE_PRIVATE).getString(lower, null);
            if (lower.equals(storedEnglish)) { english.remove(lower); touchedEnglish = true; }
            if (touchedPhrases) phrases.apply();
            if (touchedEnglish) english.apply();
        }
        PersonalDictionaryStore.touch();
    }

    /**
     * Learns which letters this user substitutes for which, from a correction they just accepted.
     * Only single-letter substitutions are attributed: anything longer could be a different word
     * entirely, and a wrong attribution would teach the generator a habit the user does not have.
     */
    private void rememberRepair(String canonical) {
        if (!learningAllowed() || canonical == null) return;
        String raw = buffer.toString();
        if (canonical.length() != raw.length()) return;
        for (int i = 0; i < raw.length(); i++) {
            char typed = raw.charAt(i);
            char intended = canonical.charAt(i);
            if (typed == intended) continue;
            learnPair(typed, intended);
        }
    }

    /** One observation of "this letter was meant to be that one", persisted immediately. */
    private void learnPair(char typed, char intended) {
        if (!learningAllowed()) return;
        memory().observe(typed, intended);
        repairPrefs.edit().putString(RepairMemory.KEY, memory().encode()).apply();
    }

    private RepairMemory memory() {
        if (repairMemory == null) {
            repairMemory = RepairMemory.decode(repairPrefs.getString(RepairMemory.KEY, ""));
        }
        return repairMemory;
    }

    RepairMemory repairMemory() {
        return learningAllowed() ? memory() : null;
    }

    private double personalBoost(String spelling, SimeEngine.Candidate candidate) {
        if (candidate.consumed != spelling.length() || !hasHan(candidate.text)) return 0;
        String key = candidate.repairedSpelling != null ? candidate.repairedSpelling : spelling;
        return dictionary().boost(key, candidate.text, System.currentTimeMillis());
    }

    /** True when this exact spelling should surface the text as a user-created word. */
    boolean isPersonal(String spelling, String text) {
        PersonalDictionary.Entry entry = dictionary().find(text);
        return entry != null && entry.spellings.contains(PersonalDictionary.normalize(spelling));
    }

    private static SimeEngine.Candidate markPersonal(SimeEngine.Candidate candidate) {
        if (candidate.personal) return candidate;
        return new SimeEngine.Candidate(candidate.text, candidate.units, candidate.consumed,
                candidate.tokens, candidate.repairedSpelling, candidate.score, true);
    }

    /** Reorders full-coverage Chinese candidates by decayed personal frequency, keeping ties stable. */
    private void rankPersonal(List<SimeEngine.Candidate> candidates, int from, String spelling) {
        if (!learningAllowed() || from >= candidates.size()) return;
        List<SimeEngine.Candidate> slice = candidates.subList(Math.max(0, from), candidates.size());
        slice.sort((left, right) -> {
            double l = left.score + PersonalDictionary.WEIGHT * personalBoost(spelling, left);
            double r = right.score + PersonalDictionary.WEIGHT * personalBoost(spelling, right);
            return Double.compare(r, l);
        });
    }
    private final java.util.ArrayDeque<Integer> context = new java.util.ArrayDeque<>();
    private final TouchEvidence touch = new TouchEvidence();
    private final RetypeTracker retype = new RetypeTracker();
    private Listener listener;

    /** Loads the engine off the UI thread: the first run also unpacks ~55 MB of model data. */
    static void warmUp(Context context) {
        synchronized (Composition.class) {
            if (warming || SimeEngine.ready()) return;
            warming = true;
        }
        Context app = context.getApplicationContext();
        Thread thread = new Thread(() -> {
            loadRepair(app);
            boolean ready = SimeEngine.prepare(app);
            Log.i(TAG, "sime-warm ready=" + ready);
            if (ready) {
                List<SimeEngine.Candidate> probe = SimeEngine.decode("nihao", 0);
                Log.i(TAG, "sime-probe nihao -> " + (probe.isEmpty() ? "(none)" : probe.get(0).text));
            }
        }, "sime-warm");
        thread.setDaemon(true);
        thread.start();
    }

    void attach(Listener listener) { this.listener = listener; }

    boolean isEmpty() { return buffer.length() == 0; }

    String text() { return buffer.toString(); }

    void append(char letter) {
        char lower = Character.toLowerCase(letter);
        char replaced = retype.onType(buffer.length(), lower);
        if (replaced != 0) learnPair(replaced, lower);
        buffer.append(lower);
        publish();
    }

    /** Appends a letter together with where the finger actually landed, in key units. */
    void append(char letter, float deltaX, float deltaY) {
        touch.record(buffer.length(), deltaX, deltaY);
        append(letter);
    }

    TouchEvidence touchEvidence() { return touch.isEmpty() ? null : touch; }

    void backspace() {
        if (buffer.length() == 0) return;
        if (buffer.length() == 1) {
            // Deleting the last character empties the input: the user abandoned the word rather
            // than correcting a letter, so nothing about it should be learned.
            retype.onWipe();
            clear();
            return;
        }
        int index = buffer.length() - 1;
        retype.onDelete(index, buffer.charAt(index));
        buffer.setLength(index);
        touch.truncate(index);
        publish();
    }

    /**
     * The user picked a candidate that only covers part of what was typed: drop that prefix and keep
     * the remainder as pending pinyin (xie|xin, pick 谢, continue with 心).
     */
    void acceptCandidate(String text, int chars, boolean explicit, boolean repaired, String canonical) {
        if (repaired) {
            // Teach the repaired spelling, never the typo that produced it, and remember which
            // letters were wrong so the same habit can be repaired next time.
            if (explicit && chars == buffer.length() && canonical != null) learnWord(canonical, text);
            if (explicit) rememberRepair(canonical);
            clear();
            return;
        }
        if (explicit && pickedSpelling.length() == 0 && (chars == 0 || chars == buffer.length())) {
            learnEnglish(text);
        }
        if (chars <= 0 || chars > buffer.length()) { clear(); return; }
        boolean hadPicks = pickedSpelling.length() > 0;
        learnable &= learningAllowed() && (explicit || hadPicks)
                && pickedSpelling.length() + chars <= MAX_LEARNED_SPELLING
                && text.codePoints().allMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN);
        if (learnable) {
            pickedSpelling.append(buffer, 0, chars);
            pickedText.append(text);
        }
        if (chars == buffer.length()) {
            if (learnable) {
                learnedPhrases.edit().putString(pickedSpelling.toString(), pickedText.toString()).apply();
                // One explicit pick or a character-by-character name both map the full spelling
                // to the full text; a partial chain must not also learn "spelling -> last char".
                learnWord(pickedSpelling.toString(), pickedText.toString());
            }
            clear();
            return;
        }
        buffer.delete(0, chars);
        touch.dropFront(chars);
        // Recorded slots are absolute indices; a prefix commit moves all of them.
        retype.reset();
        publish();
    }

    void learnEnglish(String word) {
        if (word.isEmpty() || word.length() > MAX_LEARNED_SPELLING || !ENGLISH_WORD.matcher(word).matches()
                || !learningAllowed()) return;
        learnedEnglish.edit().putString(word.toLowerCase(java.util.Locale.ROOT), word).apply();
        learnWord(word, word);
    }

    /**
     * Reads the words the user taught whatever the editor's privacy flag says: that flag governs
     * teaching, not spending what is already known. Model completions join behind them.
     */
    List<SimeEngine.Candidate> englishCompletions(String prefix, int limit) {
        String query = prefix.toLowerCase(java.util.Locale.ROOT);
        List<SimeEngine.Candidate> owned = new java.util.ArrayList<>();
        for (Map.Entry<String, ?> entry : learnedEnglish.getAll().entrySet()) {
            if (!entry.getKey().startsWith(query)) continue;
            owned.add(new SimeEngine.Candidate((String) entry.getValue(), query, prefix.length(),
                    new int[0], null, 0f, true));
        }
        for (PersonalDictionary.Entry entry : dictionary().prefix(query, System.currentTimeMillis(),
                limit * 2)) {
            String key = entry.text.toLowerCase(java.util.Locale.ROOT);
            if (!key.startsWith(query) || containsText(owned, entry.text)) continue;
            owned.add(new SimeEngine.Candidate(entry.text, query, prefix.length(),
                    new int[0], null, 0f, true));
        }
        return rankEnglish(prefix, owned, SimeEngine.completions(query, limit, true), limit);
    }

    /**
     * Completion order: a word that stays close to the typed prefix beats a longer one, a word the
     * user taught beats anything the shared model produced, and a tie falls back to A-Z. Duplicates
     * collapse to the first occurrence, so a taught word keeps its place over a model word.
     */
    static List<SimeEngine.Candidate> rankEnglish(String prefix, List<SimeEngine.Candidate> owned,
            List<SimeEngine.Candidate> model, int limit) {
        List<SimeEngine.Candidate> merged = new java.util.ArrayList<>(owned);
        merged.addAll(model);
        merged.sort((left, right) -> {
            int l = left.text.length() - prefix.length(), r = right.text.length() - prefix.length();
            if (l != r) return Integer.compare(l, r);
            if (left.personal != right.personal) return left.personal ? -1 : 1;
            return left.text.compareToIgnoreCase(right.text);
        });
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        List<SimeEngine.Candidate> out = new java.util.ArrayList<>();
        for (SimeEngine.Candidate candidate : merged) {
            if (out.size() >= limit) break;
            // A completion the typed prefix cannot reach is noise, whatever source produced it.
            if (!candidate.text.regionMatches(true, 0, prefix, 0, prefix.length())) continue;
            if (seen.add(candidate.text.toLowerCase(java.util.Locale.ROOT))) out.add(candidate);
        }
        return out;
    }

    /** Whether this field may keep words: a field that hides its text, or one that explicitly opted
     *  out of personalisation, stays quiet. A visible password shows every letter it holds. */
    static boolean learns(int inputType, boolean noPersonalized) {
        if (noPersonalized) return false;
        int variation = inputType & android.text.InputType.TYPE_MASK_VARIATION;
        return variation != android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                && variation != android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                && variation != android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD;
    }

    private boolean learningAllowed() {
        android.view.inputmethod.EditorInfo editor = ime.getCurrentInputEditorInfo();
        return editor != null && learns(editor.inputType,
                (editor.imeOptions & android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0);
    }

    /** Clears the buffer without touching the editor; the next keystroke starts fresh. */
    void clear() {
        pickedSpelling.setLength(0);
        pickedText.setLength(0);
        learnable = true;
        // Evidence is positional: it must never outlive the buffer it was recorded against, even
        // when the buffer is already empty and the rest of clear() short-circuits.
        touch.clear();
        retype.reset();
        if (buffer.length() == 0) return;
        buffer.setLength(0);
        publish();
    }

    private static final long REPAIR_BUDGET_NS = 30_000_000L;

    static long repairDeadline() { return System.nanoTime() + REPAIR_BUDGET_NS; }
    private static volatile PinyinRepair repair;

    private static void loadRepair(Context context) {
        ArrayList<String> syllables = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                context.getAssets().open("pinyin/syllables.txt"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("#")) continue;
                Collections.addAll(syllables, line.trim().split("\\s+"));
            }
            repair = new PinyinRepair(syllables);
        } catch (IOException error) {
            Log.w(TAG, "pinyin repair unavailable", error);
        }
    }

    List<SimeEngine.Candidate> expandedCandidates(boolean previewRepair,
            java.util.Set<String> triedSpellings, List<SimeEngine.Candidate> cachedRepairs) {
        String raw = text();
        List<SimeEngine.Candidate> original = mixed(raw, 17, 72);
        int mask = ImeSettings.repairMask(ime);
        if (!previewRepair || mask == 0 || !canOfferRepair(raw)) return original;
        boolean fallback = onlyLiteral(raw, original);
        Snapshot request = new Snapshot(raw, original, contextIds(), true, mask);
        mergeRepairs(cachedRepairs,
                repairCandidates(request, fallback, repairDeadline(), triedSpellings, touchEvidence(),
                        repairMemory()));
        List<SimeEngine.Candidate> visible = new ArrayList<>(cachedRepairs);
        visible.removeIf(candidate -> containsText(original, candidate.text));
        return withRepairs(raw, original, visible, fallback);
    }

    static void mergeRepairs(List<SimeEngine.Candidate> cached, List<SimeEngine.Candidate> incoming) {
        for (SimeEngine.Candidate candidate : incoming) {
            if (!containsText(cached, candidate.text)) cached.add(candidate);
        }
    }

    private static boolean containsText(List<SimeEngine.Candidate> candidates, String text) {
        for (SimeEngine.Candidate candidate : candidates) {
            if (candidate.text.equals(text)) return true;
        }
        return false;
    }

    /**
     * Whether the candidate strip may keep the scroll offset the user swiped to.
     *
     * True only while the new buffer extends the shown one in one direction or the other, i.e. the
     * same word being typed or trimmed. A commit breaks that relation — the remaining pinyin after a
     * partial pick is a suffix, not a prefix — and so does an empty buffer, which is the fresh word
     * that follows any choice; in both cases the strip has to start over.
     */
    static boolean continuesBuffer(String shown, String next) {
        if (shown == null || shown.isEmpty() || next == null || next.isEmpty()) return false;
        return next.startsWith(shown) || shown.startsWith(next);
    }

    static boolean onlyLiteral(String raw, List<SimeEngine.Candidate> original) {
        for (SimeEngine.Candidate candidate : original) {
            if (!raw.equals(candidate.text)) return false;
        }
        return !raw.isEmpty();
    }

    static List<SimeEngine.Candidate> withRepairs(String raw, List<SimeEngine.Candidate> original,
            List<SimeEngine.Candidate> repairs, boolean fallback) {
        if (repairs.isEmpty()) return original;
        List<SimeEngine.Candidate> combined = new ArrayList<>(original);
        float head = original.isEmpty() ? Float.NEGATIVE_INFINITY : original.get(0).score;
        float best = Float.NEGATIVE_INFINITY;
        for (SimeEngine.Candidate repair : repairs) best = Math.max(best, repair.score);
        PinyinRepair rules = repair;
        combined.addAll(PinyinRepair.repairSlot(original.size(), head, best, fallback,
                rules != null && !rules.parsesCleanly(raw)), repairs);
        return combined;
    }

    static List<SimeEngine.Candidate> repairCandidates(Snapshot request, boolean fallback,
            long deadline, java.util.Set<String> triedSpellings) {
        return repairCandidates(request, fallback, deadline, triedSpellings, null);
    }

    static List<SimeEngine.Candidate> repairCandidates(Snapshot request, boolean fallback,
            long deadline, java.util.Set<String> triedSpellings, TouchEvidence touch) {
        return repairCandidates(request, fallback, deadline, triedSpellings, touch, null);
    }

    static List<SimeEngine.Candidate> repairCandidates(Snapshot request, boolean fallback,
            long deadline, java.util.Set<String> triedSpellings, TouchEvidence touch,
            PinyinRepair.LearnedPairs learned) {
        PinyinRepair rules = repair;
        List<SimeEngine.Candidate> alternatives = new ArrayList<>();
        if (rules == null || System.nanoTime() >= deadline) return alternatives;
        String raw = request.buffer;
        java.util.HashSet<String> fullText = new java.util.HashSet<>();
        for (SimeEngine.Candidate candidate : request.candidates) {
            if (candidate.consumed == raw.length()) fullText.add(candidate.text);
        }
        List<PinyinRepair.Proposal> proposals = rules.proposeDetailed(raw,
                PinyinRepair.MAX_RETAINED, fallback, anchorUnits(request), request.repairMask, touch,
                learned);
        proposals.removeIf(proposal -> triedSpellings.contains(proposal.spelling));
        PinyinRepair.rankWindows(proposals, PinyinRepair.DECODE_ATTEMPTS,
                window -> windowScore(window, request.context, deadline));
        int attempt = 0;
        for (PinyinRepair.Proposal proposal : proposals) {
            if (attempt >= PinyinRepair.DECODE_ATTEMPTS) break;
            String spelling = proposal.spelling;
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0 || (attempt > 0 && remaining < REPAIR_BUDGET_NS / 2)) break;
            if (!triedSpellings.add(spelling)) continue;
            attempt++;
            List<SimeEngine.Candidate> decoded = SimeEngine.decodeBefore(spelling, request.context, 1, deadline);
            if (System.nanoTime() >= deadline) {
                triedSpellings.remove(spelling);
                break;
            }
            for (SimeEngine.Candidate candidate : decoded) {
                if (candidate.consumed != spelling.length()
                        || !candidate.text.codePoints().allMatch(cp ->
                                Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN)
                        || !fullText.add(candidate.text)) continue;
                alternatives.add(new SimeEngine.Candidate(candidate.text, candidate.units,
                        raw.length(), candidate.tokens, spelling, candidate.score));
            }
        }
        // Two spellings can both look plausible from letters alone (nahao / nihao). The engine
        // already scored each one as a sentence in the same context, so let that score decide
        // instead of our hand prior. The sort is stable, so equal scores keep generation order.
        alternatives.sort((left, right) -> Float.compare(right.score, left.score));
        return new ArrayList<>(alternatives.subList(0, Math.min(PinyinRepair.MAX_RESULTS, alternatives.size())));
    }

    private static float windowScore(String window, int[] context, long deadline) {
        if (System.nanoTime() >= deadline) return Float.NEGATIVE_INFINITY;
        List<SimeEngine.Candidate> decoded = SimeEngine.decodeBefore(window, context, 0, deadline);
        float best = Float.NEGATIVE_INFINITY;
        for (SimeEngine.Candidate candidate : decoded) {
            if (candidate.consumed == window.length()
                    && candidate.text.codePoints().allMatch(cp ->
                            Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN)) {
                best = Math.max(best, candidate.score);
            }
        }
        return best;
    }

    static List<SimeEngine.Candidate> previewRepairs(Snapshot request, List<SimeEngine.Candidate> repairs) {
        PinyinRepair rules = repair;
        // A raw input that cannot be cut into syllables cleanly has no literal reading worth
        // protecting: the decoder's head is a reading it had to force. Clean inputs always parse,
        // so skipping the gate here cannot displace one (measured: 0 of 250 clean fixtures).
        if (rules != null && !rules.parsesCleanly(request.buffer)) return repairs;
        SimeEngine.Candidate original = null;
        for (SimeEngine.Candidate candidate : request.candidates) {
            if (candidate.consumed == request.buffer.length() && hasHan(candidate.text)
                    && (original == null || candidate.score > original.score)) original = candidate;
        }
        if (original == null) return repairs;
        List<SimeEngine.Candidate> visible = new ArrayList<>();
        for (SimeEngine.Candidate repair : repairs) {
            if (PinyinRepair.strongEnoughForPreview(repair.text, repair.score, original.text, original.score)) {
                visible.add(repair);
            }
        }
        return visible;
    }

    private static boolean hasHan(String text) {
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN) return true;
            i += Character.charCount(cp);
        }
        return false;
    }

    private static String anchorUnits(Snapshot request) {
        for (SimeEngine.Candidate candidate : request.candidates) {
            if (candidate.consumed == request.buffer.length() && candidate.units != null
                    && candidate.units.replace("'", "").equals(request.buffer)) return candidate.units;
        }
        return null;
    }

    private boolean canOfferRepair(String raw) {
        return repair != null && SimeEngine.ready() && PinyinRepair.eligible(raw) && learningAllowed();
    }

    private Snapshot snapshot() {
        String raw = text();
        if (raw.isEmpty()) return new Snapshot("", Collections.emptyList(), contextIds());
        int mask = ImeSettings.repairMask(ime);
        return new Snapshot(raw, mixed(raw, 4, 18), contextIds(), mask != 0 && canOfferRepair(raw), mask);
    }

    /**
     * The decoder ranks a spelled word by the language model, so "women" comes back as 我们. The same
     * letters also spell an English word, and the user should not have to switch modes to see it:
     * append the English prefix completions that the decoder did not surface.
     */
    private List<SimeEngine.Candidate> mixed(String buffer, int extra, int limit) {
        List<SimeEngine.Candidate> out = new java.util.ArrayList<>();
        String learned = learningAllowed() ? learnedPhrases.getString(buffer, null) : null;
        if (learned != null) out.add(new SimeEngine.Candidate(learned, buffer, buffer.length(), new int[0]));
        for (SimeEngine.Candidate candidate : SimeEngine.decode(buffer, contextIds(), extra)) {
            if (out.size() >= limit - 3) break;
            if (learned != null && learned.equals(candidate.text) && candidate.consumed == buffer.length()) {
                out.set(0, candidate);
            } else {
                out.add(candidate);
            }
        }
        // A personal name may not be in the engine's dictionary at all; surface it from ours.
        java.util.HashSet<String> known = new java.util.HashSet<>();
        for (SimeEngine.Candidate candidate : out) known.add(candidate.text);
        for (PersonalDictionary.Entry entry : dictionary().lookup(buffer, System.currentTimeMillis())) {
            if (known.add(entry.text) && hasHan(entry.text)) {
                out.add(new SimeEngine.Candidate(entry.text, buffer, buffer.length(), new int[0],
                        null, -24f, true));
            }
        }
        for (int i = 0; i < out.size(); i++) {
            SimeEngine.Candidate candidate = out.get(i);
            if (!candidate.personal && isPersonal(buffer, candidate.text)) out.set(i, markPersonal(candidate));
        }
        rankPersonal(out, learned != null ? 1 : 0, buffer);
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        for (SimeEngine.Candidate candidate : out) seen.add(candidate.text);
        int position = !out.isEmpty() && out.get(0).consumed == buffer.length() ? 1 : 0;
        if (ENGLISH_WORD.matcher(buffer).matches()) {
            if (seen.add(buffer)) {
                out.add(position++, new SimeEngine.Candidate(buffer, buffer, buffer.length(), new int[0]));
            } else if (position == 1 && !buffer.equals(out.get(0).text)) {
                for (int i = 1; i < out.size(); i++) {
                    if (buffer.equals(out.get(i).text) && out.get(i).consumed == buffer.length()) {
                        out.add(position++, out.remove(i));
                        break;
                    }
                }
            }
        }
        for (SimeEngine.Candidate candidate : englishCompletions(buffer, 6)) {
            if (out.size() >= limit) break;
            if (ENGLISH_WORD.matcher(candidate.text).matches() && seen.add(candidate.text)) {
                out.add(position++, new SimeEngine.Candidate(candidate.text, candidate.units,
                        buffer.length(), candidate.tokens));
            }
        }
        return out;
    }

    int[] contextIds() {
        int[] ids = new int[context.size()];
        int i = 0;
        for (int id : context) ids[i++] = id;
        return ids;
    }

    /** Remembers the tokens of what was just committed so the next decode has context. */
    void pushContext(int[] tokens, int max) {
        if (tokens == null) return;
        for (int token : tokens) context.addLast(token);
        while (context.size() > Math.max(1, max)) context.removeFirst();
    }

    void resetContext() { context.clear(); }

    private void publish() {
        if (listener == null) return;
        Trace.beginSection("lazytype.composeDecode");
        try {
            listener.onChanged(snapshot());
        } finally {
            Trace.endSection();
        }
    }
}
