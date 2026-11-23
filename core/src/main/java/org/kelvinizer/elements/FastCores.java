package org.kelvinizer.elements;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;

/**
 * 在有大小核的手机上把一条线程留在快的核上（Kelvin 2026-11-22 「我要求即便发热也要达到至少45帧的水平」）。
 * 帮手大半时间在睡，系统就把它排到小核、频率也压得低，一轮活做完它还没干多少（Mate 9 实测：三个帮手合起来只做了两成的块，
 * 留在大核上以后四条线程基本均分）。只在安卓上自动做：读每个核的最高频率，除了最慢的那一类都算快核，快核至少三个才动手；
 * 用系统自带的 taskset 设线程，做不到就照原样。应用退到后台再回来，系统会把线程放回所有的核，
 * 所以线程空闲时隔几秒看一眼，变了就再设一次。快核只够每个核一条线程：多出来的帮手留在其余的核上；
 * 叫帮手干活的那条线程（画面线程）也留在快核上，由一个帮手替它看着（设一次要起一个进程，不能让画面线程自己等）。
 *
 * <p>Keeps a thread on the fast cores of a phone that has slow ones too. A thread that sleeps most of the time, as
 * a helper does, is put on a slow core at a low clock, where it gets little done before a round is over (measured
 * on a Mate 9: three helpers did a fifth of the blocks between them; kept to the fast cores, the four threads
 * shared them about evenly). By itself on Android only: the cores but those of the slowest kind (by their highest
 * clock) count as fast, and three of them at least are wanted. The thread is set with the system's own
 * {@code taskset}; where that cannot be done it stays as it is. The system puts an app's threads back on every core
 * when the app returns from the background, so the thread is looked at again every few seconds while there is
 * nothing to do. The fast cores take a thread each: the helpers beyond that keep to the other cores. The thread the
 * helpers work for (the one that draws) keeps to the fast cores too, looked after by a helper (setting starts a
 * process, which that thread must not wait for). {@code -Dkk.pin=} a hex mask of cores sets the fast ones (0: none).
 */
final class FastCores {
    /** The fast cores and the others, a bit each; 0: none are told apart, no thread is set. */
    private static final long MASK, REST;
    /** How many threads the fast cores take, one each (0: no thread is set). */
    static final int FAST;
    /** How long after a look the next one is due, nanoseconds: to begin with, and at most while setting fails. */
    private static final long SOON = 2_000_000_000L, LATE = 64_000_000_000L;

    static {
        long[] m = masks();
        MASK = m[0];
        REST = m[1];
        FAST = Long.bitCount(MASK);
    }

    private final byte[] text = new byte[4096];
    /** The cores to stay on; 0: wherever the system puts the thread. */
    private final long mask;
    /** The thread's status file; its id for the system, 0 while not asked for. */
    private final String status;
    private int tid;
    private long due, wait = SOON;
    /** The cores the thread was found allowed on at the last look (−1: none yet). */
    private long found = -1L;
    private boolean begun, off;

    /** For the thread that calls {@link #look}: kept to the fast cores, or with {@code rest} to the others. */
    FastCores(boolean rest) {
        this(rest ? REST : MASK, "/proc/thread-self/status", 0);
    }

    private FastCores(long mask, String status, int tid) {
        this.mask = mask;
        this.status = status;
        this.tid = tid;
        off = mask == 0L;
    }

    /**
     * @return the calling thread's, kept to the fast cores, for another thread to call {@link #look} on (always the
     *         same one); null where no thread is set or this one's id cannot be read
     */
    static FastCores caller() {
        if (MASK == 0L) return null;
        try {
            int id = Integer.parseInt(new File("/proc/thread-self").getCanonicalFile().getName());
            return new FastCores(MASK, "/proc/self/task/" + id + "/status", id);
        } catch (Throwable t) {
            return null; // not this device
        }
    }

    /**
     * Looks whether the thread this was made for is still kept to its cores, and sets it when not; for a moment
     * when the calling thread has nothing to do. Does nothing until a look is due.
     *
     * @param now {@link System#nanoTime()}
     */
    void look(long now) {
        if (off || begun && now - due < 0L) return;
        begun = true;
        try {
            long at = allowed();
            if (at == mask) {
                wait = SOON;
            } else {
                // the same cores as last time: setting did not take then, so less often from now on
                wait = at == found ? Math.min(2L * wait, LATE) : SOON;
                set();
            }
            found = at;
        } catch (Throwable t) {
            off = true; // not this device: as the system has it
        }
        due = now + wait;
    }

    /** @return the cores the thread may run on, a bit each */
    private long allowed() throws Exception {
        int n = 0;
        InputStream in = new FileInputStream(status);
        try {
            for (int k; n < text.length && (k = in.read(text, n, text.length - n)) > 0; ) n += k;
        } finally {
            in.close();
        }
        final String key = "Cpus_allowed:";
        for (int i = 0; i + key.length() < n; i++) {
            int j = 0;
            while (j < key.length() && text[i + j] == key.charAt(j)) j++;
            if (j < key.length()) continue;
            long v = 0L;
            for (i += j; i < n && text[i] != '\n'; i++) {
                int d = Character.digit((char) text[i], 16);
                if (d >= 0) v = v << 4 | d; // commas between groups of eight digits
            }
            return v;
        }
        throw new IllegalStateException("no Cpus_allowed");
    }

    private void set() throws Exception {
        if (tid == 0) tid = Integer.parseInt(new File("/proc/thread-self").getCanonicalFile().getName());
        Process p = new ProcessBuilder("taskset", "-p", Long.toHexString(mask), Integer.toString(tid))
            .redirectErrorStream(true).start();
        try {
            InputStream out = p.getInputStream();
            while (out.read(text) >= 0) {
                // what it prints is not needed
            }
            p.waitFor();
        } finally {
            p.destroy();
        }
    }

    /** @return the fast cores and the others */
    private static long[] masks() {
        long[] none = new long[2];
        try {
            long[] top = new long[64];
            int n = 0;
            long low = Long.MAX_VALUE;
            String s = System.getProperty("kk.pin");
            String runtime = System.getProperty("java.runtime.name");
            if (s == null && (runtime == null || !runtime.contains("Android"))) return none;
            for (; n < 64; n++) {
                File cpu = new File("/sys/devices/system/cpu/cpu" + n);
                if (!cpu.isDirectory()) break;
                if (s != null) continue;
                top[n] = number(new File(cpu, "cpufreq/cpuinfo_max_freq"));
                low = Math.min(low, top[n]);
            }
            long all = n >= 64 ? -1L : (1L << n) - 1L, m = 0L;
            if (s != null) {
                m = Long.parseLong(s.trim(), 16);
            } else {
                for (int i = 0; i < n; i++) {
                    if (top[i] > low) m |= 1L << i;
                }
                if (Long.bitCount(m) < 3) m = 0L;
            }
            return m == 0L ? none : new long[] {m, all & ~m};
        } catch (Throwable t) {
            return none; // cannot tell the cores apart: no thread is set
        }
    }

    private static long number(File f) throws Exception {
        byte[] b = new byte[32];
        InputStream in = new FileInputStream(f);
        try {
            int n = in.read(b);
            return Long.parseLong(new String(b, 0, Math.max(0, n), "US-ASCII").trim());
        } finally {
            in.close();
        }
    }
}
