package org.kelvinizer.android;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import com.badlogic.gdx.backends.android.AndroidApplication;
import org.kelvinizer.library.ChartPicker;
import org.kelvinizer.library.SongImporter;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;

/**
 * 安卓「导入谱面」：打开系统的文件选择器选一个 zip，只读选中的那个文件，不需要存储权限。
 *
 * <p>Android's chart pack picker: the system's document picker ({@code ACTION_OPEN_DOCUMENT}), which grants reading
 * the picked zip only, so the game needs no storage permission.
 */
final class AndroidChartPicker implements ChartPicker {
    private static final int PICK = 0x4b49;

    private final AndroidApplication app;
    /** The open picker's listener (UI thread). */
    private Listener pending;

    AndroidChartPicker(AndroidApplication app) {
        this.app = app;
        app.addAndroidEventListener(this::picked);
    }

    @Override
    public void pick(Listener listener) {
        app.runOnUiThread(() -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*"); // providers label zips differently; a file that is none is reported after the pick
            pending = listener;
            try {
                app.startActivityForResult(i, PICK);
            } catch (RuntimeException e) {
                pending = null;
                listener.unavailable();
            }
        });
    }

    private void picked(int requestCode, int resultCode, Intent data) {
        if (requestCode != PICK) return;
        Listener listener = pending;
        pending = null;
        if (listener == null || resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        String name = nameOf(uri);
        listener.picked(new Pack() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public SongImporter.Result importTo(File charts) throws IOException {
                InputStream in;
                try {
                    in = app.getContentResolver().openInputStream(uri);
                } catch (RuntimeException e) { // a provider that takes its file back
                    throw new IOException("cannot read " + name, e);
                }
                if (in == null) throw new IOException("cannot read " + name);
                return SongImporter.importZip(in, name, charts);
            }
        });
    }

    private String nameOf(Uri uri) {
        try (Cursor c = app.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null,
            null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
        } catch (RuntimeException ignored) {
            // the address's last part names it
        }
        return uri.getLastPathSegment() != null ? uri.getLastPathSegment() : "charts.zip";
    }
}
