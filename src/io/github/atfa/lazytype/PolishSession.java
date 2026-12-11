package io.github.atfa.lazytype;

import java.util.HashSet;
import java.util.Set;

/**
 * One recording's incremental rewrite. While the user speaks, every finished unit is sent to the engine as
 * soon as the transcript makes it stable, so at stop only the fragment after the last pause is still raw.
 * Strength 3 restructures the whole text instead, because sentence order cannot be chosen one unit at a time.
 */
final class PolishSession {
    /** The unit at the end of the text, as recognized and, once it lands, as rewritten. */
    interface Tail { void upgraded(String raw, String polished); }

    private static final int TAIL_MIN = 8;

    private final PolishScheduler scheduler = new PolishScheduler();
    private final Set<String> inFlight = new HashSet<>();
    private final int level;
    /** Resolved once per recording: a user's edited prompt, or the shipped wording for this level. */
    private final String rules;
    private volatile String latest = "";

    PolishSession(int level, String rules) {
        this.level = level;
        this.rules = rules;
    }

    /** Feeds a partial transcript; the parts say which pieces are already rewritten so they can be coloured. */
    synchronized java.util.List<PolishScheduler.Merged> observePreview(String partial) {
        latest = partial == null ? "" : partial;
        if (level != PolishEngine.STRONG) {
            for (String unit : scheduler.missing(latest, false)) request(unit, latest, null);
        }
        return scheduler.merged(latest);
    }

    /** What to write at stop: rewritten units plus the fragment that is still being recognized. */
    synchronized String finishText(String text) {
        latest = text == null ? "" : text;
        return scheduler.merge(latest);
    }

    /**
     * Asks for what stop still needs. Light and medium only owe the trailing fragment, since the earlier units
     * were rewritten while the user was still speaking; strong rewrites the whole text and replaces it wholesale.
     */
    synchronized boolean finish(Tail tail) {
        if (latest.isEmpty()) return false;
        inFlight.clear();
        PolishEngine.get().cancel();
        if (level == PolishEngine.STRONG) {
            requestWhole(latest, tail);
            return true;
        }
        for (String unit : scheduler.missing(latest, true)) {
            if (!scheduler.ready(unit) && unit.codePointCount(0, unit.length()) < TAIL_MIN) continue;
            request(unit, latest, tail);
            return true; // Only the fragment at the end matters after stop; the rest is already written.
        }
        return false;
    }

    synchronized void reset() {
        scheduler.clear();
        inFlight.clear();
        latest = "";
        PolishEngine.get().cancel();
    }

    private void request(final String unit, final String text, final Tail tail) {
        if (!inFlight.add(unit)) return;
        String[] context = scheduler.context(text, unit);
        int limit = Math.min(96, Math.max(24, unit.codePointCount(0, unit.length()) * 2));
        PolishEngine.get().polish(unit, rules, context[0], context[1], limit, (result, stats) -> {
            synchronized (PolishSession.this) { inFlight.remove(unit); }
            String cleaned = PolishGuard.punctuate(PolishGuard.collapse(PolishGuard.clean(result)));
            boolean accepted = !result.isEmpty() && PolishGuard.acceptable(level, unit, cleaned);
            if (accepted) scheduler.keep(unit, cleaned);
            // Report even a rejection: the caller uses this to clear its "still working" indicator.
            if (tail != null) tail.upgraded(unit, accepted ? cleaned : unit);
        });
    }

    private void requestWhole(final String text, final Tail tail) {
        int limit = Math.min(512, Math.max(96, text.codePointCount(0, text.length()) * 3 / 2));
        PolishEngine.get().polish(text, rules, "", "", limit, (result, stats) -> {
            String cleaned = PolishGuard.clean(result);
            boolean accepted = !result.isEmpty() && PolishGuard.acceptable(level, text, cleaned);
            if (tail != null) tail.upgraded(text, accepted ? cleaned : text);
        });
    }
}
