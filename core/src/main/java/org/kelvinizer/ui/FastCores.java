package org.kelvinizer.ui;

import com.badlogic.gdx.Gdx;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;

/**
 * 在有大小核的手机上把画面线程留在快的核上（Kelvin 2026-12-06 「先拿mate 9跑通」「所有情况下都要60帧」；
 * 从 3D 版的 FastCores 搬过来）。Mate 9 实测：画面线程 96% 的时间排在小核（cpu0-3）上。
 * 只在安卓上自动做：读每个核的最高频率，除了最慢的那一类都算快核，快核至少三个才动手；用系统自带的 taskset 设线程，
 * 做不到就照原样。应用退到后台再回来，系统会把线程放回所有的核，所以隔几秒看一眼，变了就再设一次；Mate 9 上水帘
 * 铺满屏幕时系统会一次又一次把它放回所有的核，所以刚设回去以后 0.2 秒就再看一眼。
 * 设一次要起一个进程，不能让画面线程自己等，所以由一条在旁边睡着的小线程（kk-cores）替它看着。
 * 读不到核的信息、没有 taskset、起进程失败、taskset 报错或者连续三次设了不生效（比如 iPad 上的 Andarium），这一局就不再管，
 * 只在日志里写一行，不会反复重试，也不会在画面线程上抛出异常。
 *
 * <p>Keeps the thread that draws on the fast cores of a phone that has slow ones too (ported from the 3D game's
 * FastCores; measured on a Mate 9: the drawing thread spent 96% of its time on the slow cores cpu0-3). By itself on
 * Android only: the cores but those of the slowest kind (by their highest clock) count as fast, and three of them
 * at least are wanted. The thread is set with the system's own {@code taskset}; where that cannot be done it stays
 * as it is. The system puts an app's threads back on every core when the app returns from the background, so the
 * thread is looked at again every few seconds, and 0.2 s after it was found moved and set back (on a Mate 9 the
 * system moves it again and again while a curtain covers the screen). Setting starts a process, which the drawing
 * thread must not wait for: a small daemon thread ({@code kk-cores}) that sleeps in between does the looking.
 * {@code -Dkk.pin=} a hex mask of cores sets the fast ones (0: none).
 * <p>Where the cores cannot be read, {@code taskset} is missing, starting it fails, it exits with an error or setting
 * does not take three times in a row (Andarium on an iPad, for one), it stops for the rest of the session with one
 * line in the log: no retrying, and nothing thrown on the drawing thread (Kelvin 2026-12-06).
 */
public final class FastCores {
    /** The fast cores, a bit each; 0: none are told apart, no thread is set. */
    private static final long MASK = mask();
    /**
     * How long after a look the next one is due, nanoseconds: right after the thread was found moved and set back,
     * and while it stays put (and to begin with).
     */
    private static final long QUICK = 200_000_000L, SOON = 2_000_000_000L;
    /** How long the watching thread sleeps between two calls of {@link #look}, milliseconds. */
    private static final long NAP = 100L;

    /** The drawing thread's, looked after by the watching thread (null: none). */
    private static volatile FastCores drawing;
    private static Thread watcher;
    /** Set once anything failed: nothing is looked at or set again this session. */
    private static volatile boolean stopped;

    private final byte[] text = new byte[4096];
    /** The cores to stay on. */
    private final long mask;
    /** The thread's status file and its id for the system. */
    private final String status;
    private final int tid;
    private long due, wait = SOON;
    private boolean begun, off;
    /** Sets in a row that did not take (the system may move the thread between setting and looking). */
    private int missed;
    /** That many in a row and this system does not let it: stop. */
    private static final int MISSES = 3;

    private FastCores(long mask, String status, int tid) {
        this.mask = mask;
        this.status = status;
        this.tid = tid;
    }

    /**
     * Keeps the calling thread (the one that draws) on the fast cores from now on; call it on that thread. Does
     * nothing where no thread is set or this one's id cannot be read. Calling it again (a new drawing thread)
     * looks after the new one instead.
     */
    public static synchronized void keepDrawing() {
        if (MASK == 0L || stopped) return;
        try {
            int id = Integer.parseInt(new File("/proc/thread-self").getCanonicalFile().getName());
            drawing = new FastCores(MASK, "/proc/self/task/" + id + "/status", id);
            if (watcher != null) return;
            Thread w = new Thread(new Runnable() {
                @Override
                public void run() {
                    watch();
                }
            }, "kk-cores");
            w.setDaemon(true);
            w.setPriority(Thread.MIN_PRIORITY);
            watcher = w;
            w.start();
        } catch (Throwable t) {
            stop("cannot read the drawing thread", t);
        }
    }

    /** Stops for the rest of the session (no more looks, nothing set again) with one line in the log. */
    private static void stop(String why, Throwable t) {
        if (stopped) return;
        stopped = true;
        drawing = null;
        try {
            String line = "off for this session: " + why + (t == null ? "" : " (" + t + ")");
            if (Gdx.app != null) Gdx.app.log("FastCores", line);
        } catch (Throwable ignored) {
            // logging must not fail the caller
        }
    }

    /** The watching thread's life: a look at the drawing thread, then a nap. */
    private static void watch() {
        while (!stopped) {
            FastCores c = drawing;
            if (c != null) c.look(System.nanoTime());
            try {
                Thread.sleep(NAP);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /**
     * Looks whether the thread this was made for is still kept to its cores, and sets it when not. Does nothing
     * until a look is due.
     *
     * @param now {@link System#nanoTime()}
     */
    private void look(long now) {
        if (off || begun && now - due < 0L) return;
        begun = true;
        try {
            long at = allowed();
            if (at == mask) {
                // staying put: less often, up to every SOON
                wait = Math.min(2L * wait, SOON);
            } else {
                set();
                if (allowed() != mask) {
                    // setting did not take three times in a row: this system does not let it, so stop rather than
                    // try again and again
                    if (++missed >= MISSES) {
                        off = true;
                        stop("taskset did not take", null);
                        return;
                    }
                    wait = SOON;
                } else {
                    // set back, but something moves it (Mate 9 does, again and again, under a curtain): soon again
                    missed = 0;
                    wait = QUICK;
                }
            }
        } catch (Throwable t) {
            // not this device (no status file, no taskset, it failed), or the thread is gone: as the system has it
            off = true;
            stop("cannot keep the drawing thread on the fast cores", t);
            return;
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
        Process p = new ProcessBuilder("taskset", "-p", Long.toHexString(mask), Integer.toString(tid))
            .redirectErrorStream(true).start();
        try {
            InputStream out = p.getInputStream();
            while (out.read(text) >= 0) {
                // what it prints is not needed
            }
            int code = p.waitFor();
            if (code != 0) throw new IllegalStateException("taskset exited with " + code);
        } finally {
            p.destroy();
        }
    }

    /** @return the fast cores (0: none) */
    private static long mask() {
        try {
            long[] top = new long[64];
            int n = 0;
            long low = Long.MAX_VALUE;
            String s = System.getProperty("kk.pin");
            String runtime = System.getProperty("java.runtime.name");
            if (s == null && (runtime == null || !runtime.contains("Android"))) return 0L;
            for (; n < 64; n++) {
                File cpu = new File("/sys/devices/system/cpu/cpu" + n);
                if (!cpu.isDirectory()) break;
                if (s != null) continue;
                top[n] = number(new File(cpu, "cpufreq/cpuinfo_max_freq"));
                low = Math.min(low, top[n]);
            }
            long m = 0L;
            if (s != null) {
                m = Long.parseLong(s.trim(), 16);
            } else {
                for (int i = 0; i < n; i++) {
                    if (top[i] > low) m |= 1L << i;
                }
                if (Long.bitCount(m) < 3) m = 0L;
            }
            return m;
        } catch (Throwable t) {
            return 0L; // cannot tell the cores apart: no thread is set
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
