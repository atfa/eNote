package io.github.atfa.lazytype;

import static io.github.atfa.lazytype.KeeperPolicy.Action.*;

public final class KeeperPolicyTest {
    public static void main(String[] args) {
        KeeperPolicy p = new KeeperPolicy();
        eq(WAIT, p.next(true, false, 0));
        eq(WAIT, p.next(true, false, 24_999));
        eq(REBIND, p.next(true, false, 25_000));
        eq(WAIT, p.next(false, false, 34_999));
        eq(RESTORE, p.next(false, false, 35_000));
        eq(WAIT, p.next(false, false, 54_999));
        eq(RESTORE, p.next(false, false, 55_000));
        eq(WAIT, p.next(true, true, 55_500));
        eq(WAIT, p.next(true, true, 115_500));
        eq(RESTORE, p.next(false, false, 115_501));
        eq(WAIT, p.next(false, false, 125_500));
        eq(RESTORE, p.next(false, false, 125_501));

        String full = "p/p.Service", shortId = "p/.Service";
        eq("x/.A:y/.B", KeeperPolicy.update("x/.A:" + shortId + ":y/.B:" + full, full, shortId, false));
        eq("x/.A:y/.B:" + full, KeeperPolicy.update("x/.A:y/.B", full, shortId, true));
        eq("x/.A:" + shortId, KeeperPolicy.update("x/.A:" + shortId, full, shortId, true));
        eq("p/.Other", KeeperPolicy.update("p/.Other", full, shortId, false));
        eq("", KeeperPolicy.update(full, full, shortId, false));
        System.out.println("KeeperPolicy tests passed");
    }

    private static void eq(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError(expected + " != " + actual);
    }
}
