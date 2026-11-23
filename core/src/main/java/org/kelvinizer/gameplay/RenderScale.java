package org.kelvinizer.gameplay;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.utils.BufferUtils;
import com.badlogic.gdx.utils.Disposable;
import org.kelvinizer.ui.Ui;

import java.io.FileInputStream;
import java.nio.IntBuffer;

/**
 * 弱一点的手机上自动把游戏画面画小再放大：游玩时帧率持续低于 45，就把谱面（背景、场地、键、打击特效）先画到小一点的画面上，
 * 再拉伸铺满屏幕，少填很多像素；帧率回来了再一步步升回去。画小了也没变快（卡在 CPU 上）就升回来，过一阵再试
 * （一首歌里轻重段落不同，Kelvin 2026-11-22 「我要求即便发热也要达到至少45帧的水平」）；画面线程一直在忙、没在等显卡时不试。
 * 顶层的 HUD、暂停菜单照旧按屏幕原样画。
 *
 * <p>Dynamic resolution for the gameplay picture (Kelvin 2026-11-10 01:34 「想尽一切办法让弱一点的手机/平板也能正常游玩，
 * 可以去搜一下其他的3D动作游戏等是怎么处理这些地图渲染之类的」: the way 3D games keep a weak GPU at speed, Android's
 * own game-mode downscaling included). While the song plays, the frame rate is averaged over {@link #WINDOW_SEC}; under
 * {@link #LOW_FPS} the picture steps down ({@link #STEPS}): {@link #begin} draws it into a smaller frame buffer and
 * {@link #end} stretches that over the screen, before the touch marks and the HUD over the notes. A step down that
 * does not lift the rate by {@link #HELPS} (the phone waits on its CPU, not on filling pixels) is undone, and the
 * next one waits ({@link #RETRY_SEC}, twice as long each time: a song's parts differ, and so does what holds its
 * rate back); none is tried while the drawing thread works over {@link #BUSY} of the time, waiting on nothing. At
 * or over {@link #HIGH_FPS} for {@link #UP_WINDOWS} windows the picture steps back up, and a step up that brings
 * the rate under {@link #LOW_FPS} again is undone and not tried again in the run. The veils read the bound viewport
 * ({@code VeilRenderer}), so they work in the small picture as on the screen. The system property
 * {@code kk.renderScale} fixes the scale (tests: {@code 1} keeps every frame as before).
 */
final class RenderScale implements Disposable {
    /** The picture's sizes, a fraction of the screen's, from full size down. */
    static final float[] STEPS = {1f, 0.8f, 0.65f, 0.5f};
    /** Frame rate under which the picture steps down. */
    static final float LOW_FPS = 45f;
    /** Frame rate at or over which, for {@link #UP_WINDOWS} windows, the picture steps back up. */
    static final float HIGH_FPS = 57f;
    /** How much faster a step down must make the frames to be kept. */
    static final float HELPS = 1.08f;
    /** Seconds of play averaged per check. */
    static final float WINDOW_SEC = 1.5f;
    /** Windows in a row at or over {@link #HIGH_FPS} before a step up. */
    static final int UP_WINDOWS = 4;
    /** Seconds of play left out after the start, a pause or a step (hitches). */
    static final float SETTLE_SEC = 1f;
    /** The share of a window the drawing thread works for over which a smaller picture is not tried. */
    static final float BUSY = 0.88f;
    /** Seconds before the next step down after one that did not pay, and the most they double up to. */
    static final float RETRY_SEC = 8f, RETRY_MAX_SEC = 64f;
    /** Seconds in one of the system's clock ticks, which a thread's work is counted in (Linux, Android). */
    private static final float TICK_SEC = 0.01f;

    /** The scale fixed by {@code kk.renderScale} (0: automatic). */
    private static final float FIXED = fixed();

    private int step;
    /** True once a step up was undone: the picture is not made larger again in the run. */
    private boolean noUp;
    /** True once a step down was undone where the thread's work cannot be told: none is tried again in the run. */
    private boolean noDown;
    /** Seconds before the next step down may be tried, and the wait the next one undone brings. */
    private float hold, retry = RETRY_SEC;
    /** The drawing thread's clock ticks and the time when the window began (−1: not read, −2: cannot be read). */
    private long ticks = -1L, ticksAt;
    private final byte[] stat = new byte[512];
    /** +1 after a step down, −1 after a step up, until the next window says whether it is kept. */
    private int trying;
    private float before;
    private float settle = SETTLE_SEC;
    private float time;
    private int frames;
    private int fast;
    private FrameBuffer buffer;
    private final IntBuffer view = BufferUtils.newIntBuffer(16);
    private int vx, vy, vw, vh;

    private static float fixed() {
        try {
            String s = System.getProperty("kk.renderScale");
            return s == null ? 0f : Math.max(0.25f, Math.min(1f, Float.parseFloat(s)));
        } catch (RuntimeException e) {
            return 0f;
        }
    }

    /** @return the picture's size this frame, a fraction of the screen's */
    float scale() {
        return FIXED > 0f ? FIXED : STEPS[step];
    }

    /**
     * Counts a frame: {@code playing} while the song runs (a pause starts the settling again). Uses the real frame
     * time ({@code Gdx.graphics.getDeltaTime()}), not the clamped one the screen gets.
     */
    void update(boolean playing) {
        if (FIXED > 0f) return;
        if (!playing) {
            settle = SETTLE_SEC;
            time = 0f;
            frames = 0;
            return;
        }
        float dt = Gdx.graphics.getDeltaTime();
        if (!(dt > 0f)) return;
        if (hold > 0f) hold -= dt;
        if (settle > 0f) {
            settle -= dt;
            return;
        }
        if (frames == 0 && ticks != -2L) { // a window begins
            ticks = ticks();
            ticksAt = System.nanoTime();
        }
        time += dt;
        frames++;
        if (time < WINDOW_SEC) return;
        float fps = frames / time;
        float work = worked();
        time = 0f;
        frames = 0;
        if (trying > 0 && fps < before * HELPS) { // that step down did not pay: undo it, the next one later
            step--;
            trying = 0;
            noDown = work != work;
            hold = retry;
            retry = Math.min(2f * retry, RETRY_MAX_SEC);
            settle = SETTLE_SEC;
            return;
        }
        if (trying < 0 && fps < LOW_FPS) { // that step up was too much: undo it, and no other in this run
            step++;
            trying = 0;
            noUp = true;
            settle = SETTLE_SEC;
            return;
        }
        if (trying > 0) retry = RETRY_SEC;
        trying = 0;
        if (fps < LOW_FPS && step < STEPS.length - 1) {
            // at work all the time, the thread waits on nothing: a smaller picture would not be drawn sooner
            if (!noDown && !(hold > 0f) && !(work > BUSY)) move(1, fps);
        } else if (fps >= HIGH_FPS && step > 0 && !noUp) {
            if (++fast >= UP_WINDOWS) move(-1, fps);
        } else {
            fast = 0;
        }
    }

    /**
     * @return the share of the window now ending in which the calling thread was at work (on a processor, not
     *         waiting), NaN where it cannot be told
     */
    private float worked() {
        long was = ticks;
        if (was < 0L) return Float.NaN;
        long now = ticks();
        long ns = System.nanoTime() - ticksAt;
        return now < 0L || ns <= 0L ? Float.NaN : (now - was) * TICK_SEC * 1e9f / ns;
    }

    /** @return the clock ticks the calling thread has worked for (−2 where they cannot be read, from then on) */
    private long ticks() {
        try {
            int n = 0;
            FileInputStream in = new FileInputStream("/proc/thread-self/stat");
            try {
                for (int k; n < stat.length && (k = in.read(stat, n, stat.length - n)) > 0; ) n += k;
            } finally {
                in.close();
            }
            int i = n - 1;
            while (i >= 0 && stat[i] != ')') i--; // the thread's name may hold spaces and brackets
            if (i < 0) throw new IllegalStateException();
            long sum = 0L;
            // after the name: the state (3) … its time in user mode (14) and in the system (15)
            for (int field = 3; field <= 15; field++) {
                i++;
                while (i < n && stat[i] == ' ') i++;
                long v = 0L;
                boolean digits = false;
                for (; i < n && stat[i] != ' '; i++) {
                    digits = stat[i] >= '0' && stat[i] <= '9';
                    if (digits) v = v * 10L + (stat[i] - '0');
                }
                if (field >= 14) {
                    if (!digits) throw new IllegalStateException();
                    sum += v;
                }
            }
            return sum;
        } catch (Throwable t) {
            return ticks = -2L; // not here: a step is judged by the rate alone
        }
    }

    private void move(int d, float fps) {
        step += d;
        trying = d;
        before = fps;
        fast = 0;
        settle = SETTLE_SEC * 0.5f;
    }

    /**
     * Starts the picture in the smaller buffer when the scale is under 1 (call before the batch begins).
     *
     * @return false at full size: nothing changed
     */
    boolean begin() {
        float s = scale();
        if (s >= 1f) return false;
        view.clear();
        Gdx.gl.glGetIntegerv(GL20.GL_VIEWPORT, view);
        vx = view.get(0);
        vy = view.get(1);
        vw = view.get(2);
        vh = view.get(3);
        int w = Math.max(1, Math.round(vw * s));
        int h = Math.max(1, Math.round(vh * s));
        if (buffer == null || buffer.getWidth() != w || buffer.getHeight() != h) {
            if (buffer != null) buffer.dispose();
            buffer = new FrameBuffer(Pixmap.Format.RGBA8888, w, h, false);
            buffer.getColorBufferTexture().setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
        }
        buffer.bind();
        Gdx.gl.glViewport(0, 0, w, h);
        Gdx.gl.glClearColor(0f, 0f, 0f, 1f);
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
        return true;
    }

    /**
     * Ends {@link #begin} (the batch not drawing, its projection the screen camera's) and stretches the small picture
     * over the whole world view, opaque.
     */
    void end(SpriteBatch batch) {
        FrameBuffer.unbind();
        Gdx.gl.glViewport(vx, vy, vw, vh);
        float packed = batch.getPackedColor();
        batch.begin();
        batch.disableBlending();
        batch.setPackedColor(Color.WHITE_FLOAT_BITS);
        batch.draw(buffer.getColorBufferTexture(), Ui.left(), Ui.bottom(), Ui.worldW(), Ui.worldH(), 0f, 0f, 1f, 1f);
        batch.enableBlending();
        batch.end();
        batch.setPackedColor(packed);
    }

    @Override
    public void dispose() {
        if (buffer != null) buffer.dispose();
        buffer = null;
    }
}
