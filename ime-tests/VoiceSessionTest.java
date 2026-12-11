package io.github.atfa.lazytype;

public final class VoiceSessionTest {
    private static void check(boolean value) { if (!value) throw new AssertionError(); }
    public static void main(String[] args) {
        VoiceSession s = new VoiceSession();
        long a = s.start();
        check(s.partial(a)); check(!s.finish(a));
        s.release(a); check(!s.partial(a)); check(s.finish(a)); check(!s.finish(a));
        long b = s.start(); s.release(b); s.cancel(); check(!s.finish(b));
        long c = s.start(), d = s.start(); s.release(c); check(!s.finish(c));
        s.release(d); check(s.finish(d));
        // A released take keeps its one result while the next take already records.
        long e = s.start(); s.release(e);
        check(s.settling(e)); check(!s.partial(e));
        long f = s.start();
        check(!s.settling(f)); check(!s.settling(e));
        check(s.finish(e)); check(!s.finish(e));
        // The next take settles in turn; only its own result is accepted.
        s.release(f); check(s.settling(f));
        long g = s.start();
        check(!s.settling(g)); check(s.finish(f)); check(!s.finish(f));
        s.release(g); check(s.finish(g));
        // Cancel still drops everything, including a take that was only transcribing.
        long i = s.start(); s.release(i);
        long j = s.start(); s.cancel();
        check(!s.finish(i)); check(!s.finish(j)); check(!s.partial(j));
        System.out.println("VoiceSession tests passed");
    }
}
