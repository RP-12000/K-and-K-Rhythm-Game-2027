package org.kelvinizer.android;

import android.annotation.TargetApi;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;

import com.badlogic.gdx.Application;
import com.badlogic.gdx.backends.android.AndroidApplication;
import com.badlogic.gdx.backends.android.AndroidApplicationConfiguration;
import com.badlogic.gdx.backends.android.AndroidInput;
import org.kelvinizer.Main;

/**
 * Android 启动入口：全屏沉浸、画面延伸到刘海区域、保持屏幕常亮、不开加速度计和指南针，
 * 安卓 8.0 起给打击音开自己的低延迟输出，然后创建 {@link Main}；安卓 11 起请屏幕按 60 Hz 刷新（高刷手机不再每秒画 90~120 帧发热）。
 *
 * <p>Launches the Android application.
 */
public class AndroidLauncher extends AndroidApplication {
    /** The low-latency hit sound output (Android 8.0+), or null. */
    private AndroidHitOutput hits;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        AndroidApplicationConfiguration configuration = new AndroidApplicationConfiguration();
        configuration.useImmersiveMode = true;
        configuration.renderUnderCutout = true;   // backgrounds fill the cutout; content uses safe insets
        configuration.useAccelerometer = false;   // unused: saves battery and sensor wake-ups
        configuration.useCompass = false;
        configuration.useWakelock = true;         // keep the screen on (songs are played hands-busy)
        hits = AndroidHitOutput.create(this);
        initialize(new Main(hits), configuration);
        capFrameRate();
    }

    /** Touches carry the system's own time ({@link TouchTimeInput}, Kelvin 2026-12-29). */
    @Override
    public AndroidInput createInput(Application app, Context context, Object view,
                                    AndroidApplicationConfiguration config) {
        return new TouchTimeInput(app, context, (View) view, config);
    }

    /**
     * Asks for 60 Hz on Android 11+ (Kelvin 2026-12-18: on 90/120 Hz phones such as the Pixel 7 the game drew
     * every refresh, heated up within minutes and then fell back to Low). The game is built for a steady 60; the
     * display may still choose its own rate.
     */
    private void capFrameRate() {
        if (Build.VERSION.SDK_INT < 30) return;
        View view = graphics.getView();
        if (!(view instanceof SurfaceView)) return;
        SurfaceHolder holder = ((SurfaceView) view).getHolder();
        holder.addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder h) {
                ask60(h.getSurface());
            }

            @Override
            public void surfaceChanged(SurfaceHolder h, int format, int width, int height) {
                ask60(h.getSurface());
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder h) {
            }
        });
        ask60(holder.getSurface());
    }

    @TargetApi(30)
    private static void ask60(Surface surface) {
        try {
            if (surface != null && surface.isValid()) surface.setFrameRate(60f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
        } catch (RuntimeException e) {
            // a hint only: keep the display's own rate
        }
    }

    @Override
    protected void onPause() {
        if (hits != null) hits.pauseOutput();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (hits != null) hits.resumeOutput();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (hits != null) hits.dispose();
        hits = null;
    }
}