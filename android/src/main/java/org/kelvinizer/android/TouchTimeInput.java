package org.kelvinizer.android;

import android.content.Context;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import com.badlogic.gdx.Application;
import com.badlogic.gdx.backends.android.AndroidApplicationConfiguration;
import com.badlogic.gdx.backends.android.DefaultAndroidInput;

/**
 * 安卓触摸输入：每次触摸报系统记下的触摸时间，不报程序收到它的时间；系统转交慢或程序正忙时，点击不会因此算晚。
 *
 * <p>Android touch input whose {@link #getCurrentEventTime()} is the time the system gave the touch. libGDX stamps a
 * touch when its listener runs, so whatever kept the UI thread busy (or the system passing the touch on) made the press
 * later (Kelvin 2026-12-29: hits in fast parts were judged late on an iPad emulator). Only the time changes; key events
 * keep libGDX's.
 */
final class TouchTimeInput extends DefaultAndroidInput {
    /** Touches remembered between two frames (a power of two); an older one keeps libGDX's time. */
    private static final int SIZE = 256;
    /** A touch reported longer ago than this keeps libGDX's time: the system's cannot be right (ms). */
    private static final long MAX_LAG_MS = 250L;

    /** For touch k: when its listener began and ended ({@link System#nanoTime()}) and how long before that it was made. */
    private final long[] from = new long[SIZE], to = new long[SIZE], lag = new long[SIZE];
    /** Touches so far; the newest is at {@code (count − 1) % SIZE}. All of these are guarded by {@link #from}. */
    private int count;

    TouchTimeInput(Application app, Context context, View view, AndroidApplicationConfiguration config) {
        super(app, context, view, config);
    }

    @Override
    public boolean onTouch(View view, MotionEvent event) {
        int k;
        synchronized (from) {
            k = count++ & (SIZE - 1);
            // both on the system's uptime clock, so the base of nanoTime does not matter
            long ms = SystemClock.uptimeMillis() - event.getEventTime();
            lag[k] = ms > 0L && ms <= MAX_LAG_MS ? ms * 1_000_000L : 0L;
            from[k] = System.nanoTime();
            to[k] = Long.MAX_VALUE; // the game thread may process the touch before this method returns
        }
        boolean used = super.onTouch(view, event);
        synchronized (from) {
            to[k] = System.nanoTime();
        }
        return used;
    }

    /** @return when the event being processed was made ({@link System#nanoTime()} base) */
    @Override
    public long getCurrentEventTime() {
        long t = super.getCurrentEventTime();
        synchronized (from) {
            for (int i = 1; i <= Math.min(count, SIZE); i++) {
                int k = (count - i) & (SIZE - 1);
                if (t < from[k]) continue;
                return t <= to[k] ? t - lag[k] : t; // after the newest touch before it: a key event
            }
        }
        return t;
    }
}
