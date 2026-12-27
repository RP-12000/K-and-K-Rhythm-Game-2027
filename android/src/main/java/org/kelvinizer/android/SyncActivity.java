package org.kelvinizer.android;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;

import org.kelvinizer.Main;
import org.kelvinizer.library.SongImporter;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;

/**
 * 接收制谱器「同步到游戏」送来的一首歌：和「导入谱面」一样放进 {@code KandKGame/Charts}，然后关掉，不显示画面。只理制谱器。
 *
 * <p>Takes one song (a zip) from the Charter's 同步到游戏 and puts it where 导入谱面 does (Kelvin 2026-12-23, §8.109). It
 * draws nothing, answers {@code RESULT_OK} or an {@code error} text and closes; a game in the background reads its
 * library again when it comes back.
 */
public class SyncActivity extends Activity {
    private static final String CHARTER = "org.kelvinizer.charter", ERROR = "error";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final Uri zip = getIntent().getData();
        if (!CHARTER.equals(getCallingPackage()) || zip == null) {
            finish();
            return;
        }
        String title = getIntent().getStringExtra(Intent.EXTRA_TITLE);
        final String name = title != null ? title : "song.zip";
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String error = take(zip, name);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        setResult(error == null ? RESULT_OK : RESULT_CANCELED, new Intent().putExtra(ERROR, error));
                        finish();
                    }
                });
            }
        }, "sync-song").start();
    }

    /** @return null, or what went wrong */
    private String take(Uri zip, String name) {
        // the folder Main.importFolder names: libGDX's external files on Android, else its local ones
        File base = getExternalFilesDir(null);
        try {
            InputStream in = getContentResolver().openInputStream(zip);
            if (in == null) return "读不了谱面";
            SongImporter.importZip(in, name, new File(base != null ? base : getFilesDir(), "KandKGame/Charts"));
            Main.songsArrived();
            return null;
        } catch (IOException | RuntimeException e) {
            Log.e("SyncActivity", "cannot take " + name, e);
            return e instanceof SongImporter.NoChartsException ? "里面没有谱面" : String.valueOf(e.getMessage());
        }
    }
}
