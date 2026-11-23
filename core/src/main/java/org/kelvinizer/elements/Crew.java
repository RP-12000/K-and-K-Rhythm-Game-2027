package org.kelvinizer.elements;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

/**
 * 几条帮手线程，把「对下标 0 到 n−1 各做一遍」的活分成小块一起做（Kelvin 2026-11-21 「最多同时移动5000轨道，轨道上限15000」）。
 * 每一块只读写自己那些下标的数据，所以结果和一条线程从头做到尾逐位相同。调用的线程自己也领块，领走的块都做完才返回；
 * 醒得晚的帮手只是少做一点，调用的线程不等它。同一帧里的几轮活紧挨着来，所以帮手做完一轮先空等一小会儿，
 * 等不到下一轮才睡着（睡着的线程叫醒要几十到几百微秒，比一轮活还长）；有大小核的手机上调用的线程和帮手留在大核上，
 * 一个核一条，再多的帮手留在小核上（{@link FastCores}）。处理器少于三个核时没有帮手，活照原样在调用的线程上做。
 *
 * <p>A few helper threads that share a job done once for each index 0 … n−1, in blocks. A block may only read and
 * write what belongs to its own indices (and read what no block writes), so the outcome is bit for bit that of one
 * thread going through the indices in order. {@link #run} takes blocks itself and returns once every block taken is
 * done; a helper that wakes late finds less to do, the caller never waits for one asleep. The rounds of one frame
 * follow each other closely, so a helper lingers a moment after a round and parks only when no other comes (waking
 * a parked thread takes tens to hundreds of microseconds, longer than a round). On a phone with slow and fast cores
 * the caller and the helpers keep to the fast ones, a core each, and the helpers beyond that to the slow ones
 * ({@link FastCores}). With fewer than three processors there are no helpers and the job runs on the caller as it
 * is.
 */
public final class Crew {
    /** A job for a range of indices, done in blocks. */
    public interface Job {
        /**
         * @param from the block's first index
         * @param to   one past its last
         * @param hand the thread it runs on, 0 … {@link #HANDS} − 1 (0: the caller), for what each needs to itself
         */
        void run(int from, int to, int hand);
    }

    /**
     * The threads that can work at once, the caller and its helpers: the processors but one (the audio's and the
     * system's), four at most. {@code -Dkk.hands=n} sets it (1: no helpers).
     */
    public static final int HANDS = hands();

    private static final Crew SHARED = new Crew(HANDS - 1);

    /** How long an idle helper goes on looking for the next round before it parks, in nanoseconds. */
    private static final long LINGER = linger();
    /** How often it looks between two readings of the clock. */
    private static final int SPINS = 64;
    /** Whether the thread that calls {@link #run} is kept to the fast cores as well ({@code -Dkk.pinLead=false}). */
    private static final boolean LEAD = !"false".equals(System.getProperty("kk.pinLead"));
    /** Each calling thread's cores, made once (null: as they are). */
    private static final ThreadLocal<FastCores> CALLER = new ThreadLocal<FastCores>() {
        @Override
        protected FastCores initialValue() {
            return FastCores.caller();
        }
    };

    private final Thread[] helpers;
    private final AtomicInteger next = new AtomicInteger();
    /** The helpers inside a round: {@link #run} returns when none is. */
    private final AtomicInteger active = new AtomicInteger();
    private final AtomicBoolean busy = new AtomicBoolean();
    /** Bit h − 1 is set while helper h is parked or about to park: {@link #run} wakes those only. */
    private final AtomicInteger asleep = new AtomicInteger();
    /** Odd while a round is open (each round its own value), even while none is: its write publishes the job. */
    private volatile int phase;
    private volatile Throwable failed;
    private Job job;
    private int count, block;
    private boolean started;
    /** The thread {@link #run} was called on last, and its cores for helper 1 to look after (null: as they are). */
    private Thread lead;
    private volatile FastCores leadCores;

    private Crew(int n) {
        helpers = new Thread[Math.max(0, n)];
    }

    private static int hands() {
        int n = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() - 1));
        try {
            String s = System.getProperty("kk.hands");
            if (s != null) n = Math.max(1, Math.min(8, Integer.parseInt(s.trim())));
        } catch (RuntimeException ignored) {
            // not a number, or no access: as worked out
        }
        return n;
    }

    private static long linger() {
        long us = 250L;
        try {
            String s = System.getProperty("kk.linger");
            if (s != null) us = Math.max(0L, Math.min(5000L, Long.parseLong(s.trim())));
        } catch (RuntimeException ignored) {
            // not a number, or no access: as it is
        }
        return us * 1000L;
    }

    /** @return the game's crew */
    public static Crew shared() {
        return SHARED;
    }

    /**
     * Does job j for the indices 0 … n − 1, {@code blk} at a time, on this thread and the helpers; all of it is done
     * when this returns. On this thread alone (hand 0) without helpers, for one block or less, or while another
     * {@code run} is going on.
     */
    public void run(Job j, int n, int blk) {
        if (n <= 0) return;
        if (helpers.length == 0 || blk <= 0 || n <= blk || !busy.compareAndSet(false, true)) {
            j.run(0, n, 0);
            return;
        }
        try {
            if (!started) start();
            Thread t = Thread.currentThread();
            if (t != lead) {
                lead = t;
                leadCores = LEAD ? CALLER.get() : null;
            }
            job = j;
            count = n;
            block = blk;
            failed = null;
            next.set(0);
            int p = phase + 1;
            phase = p; // open
            // a helper sets its bit and then looks at the phase once more, so one of the two sees the other
            for (int m = asleep.get(), i = 0; m != 0; m >>>= 1, i++) {
                if ((m & 1) != 0) LockSupport.unpark(helpers[i]);
            }
            Throwable mine = null;
            try {
                work(0);
            } catch (Throwable e) {
                mine = e;
                next.set(n); // no more blocks
            }
            phase = p + 1; // closed: no helper starts on it now, those at work finish their block
            for (int spin = 0; active.get() != 0; spin++) {
                if (spin > 200) Thread.yield();
            }
            job = null;
            Throwable f = mine != null ? mine : failed;
            if (f instanceof RuntimeException) throw (RuntimeException) f;
            if (f instanceof Error) throw (Error) f;
        } finally {
            busy.set(false);
        }
    }

    private void start() {
        started = true;
        for (int i = 0; i < helpers.length; i++) {
            final int hand = i + 1;
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    serve(hand);
                }
            }, "kk-crew-" + hand);
            t.setDaemon(true);
            helpers[i] = t;
            t.start();
        }
    }

    private void mark(int bit, boolean on) {
        for (int m; !asleep.compareAndSet(m = asleep.get(), on ? m | bit : m & ~bit); ) {
            // another helper's bit changed in between: again
        }
    }

    /** Takes blocks of the open round until none is left. */
    private void work(int hand) {
        Job j = job;
        int n = count, b = block;
        for (int from; (from = next.getAndAdd(b)) < n; ) j.run(from, Math.min(from + b, n), hand);
    }

    /** A helper's life: joins each round it finds open, once, lingers after it and parks when no other comes. */
    private void serve(int hand) {
        final int bit = 1 << (hand - 1);
        // the fast cores take the caller and the first helpers, one each
        final FastCores cores = new FastCores(FastCores.FAST > 0 && hand >= FastCores.FAST);
        cores.look(System.nanoTime());
        int seen = 0; // an open round's phase is odd
        long until = 0L; // when to give up looking; 0: not set yet
        for (int idle = 0; ; ) {
            int p = phase;
            if ((p & 1) == 0 || p == seen) {
                if (++idle <= SPINS) continue;
                idle = 0;
                long now = System.nanoTime();
                if (until == 0L) until = now + LINGER;
                if (now - until < 0L) continue;
                cores.look(now);
                FastCores l = hand == 1 ? leadCores : null;
                if (l != null) l.look(now);
                mark(bit, true);
                p = phase;
                if ((p & 1) == 0 || p == seen) LockSupport.park(this);
                mark(bit, false);
                until = 0L;
                continue;
            }
            idle = 0;
            until = 0L;
            active.incrementAndGet();
            if (phase == p) { // still open: run() now waits for this helper
                seen = p;
                try {
                    work(hand);
                } catch (Throwable t) {
                    failed = t;
                    next.set(count);
                }
            }
            active.decrementAndGet();
        }
    }
}
