package io.github.atfa.lazytype;

final class KeeperPolicy {
    enum Action { WAIT, RESTORE, REBIND }
    static final long BIND_GRACE = 25_000L;
    private long unreadySince = -1;
    private long readySince = -1;
    private long nextWrite;
    private int writes;

    Action next(boolean enabled, boolean ready, long now) {
        if (enabled && ready) {
            if (readySince < 0) readySince = now;
            if (now - readySince >= 60_000L) {
                writes = 0;
                nextWrite = 0;
            }
            unreadySince = -1;
            return Action.WAIT;
        }
        readySince = -1;
        if (unreadySince < 0) unreadySince = now;
        if (now < nextWrite || (enabled && now - unreadySince < BIND_GRACE)) return Action.WAIT;
        nextWrite = now + Math.min(300_000L, 10_000L << Math.min(writes, 5));
        if (writes < 5) writes++;
        unreadySince = now;
        return enabled ? Action.REBIND : Action.RESTORE;
    }

    // Normalize only our component; never reorder, reformat, or dedupe other entries.
    static boolean listed(String list, String own, String shortOwn) {
        for (String entry : list.split(":", -1)) {
            if (own.equals(entry.trim()) || shortOwn.equals(entry.trim())) return true;
        }
        return false;
    }

    static String update(String list, String own, String shortOwn, boolean enable) {
        if (enable) return listed(list, own, shortOwn) ? list : list.isEmpty() ? own : list + ':' + own;
        StringBuilder remaining = new StringBuilder();
        boolean first = true;
        for (String entry : list.split(":", -1)) {
            if (own.equals(entry.trim()) || shortOwn.equals(entry.trim())) continue;
            if (!first) remaining.append(':');
            remaining.append(entry);
            first = false;
        }
        return remaining.toString();
    }
}
