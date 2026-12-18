package org.kelvinizer.android;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.Map;

/**
 * 同设备同步制谱器（Kelvin 2026-12-17：「制谱器的改动同步到游戏，单曲里能玩，新导入的曲子默认在单曲」）：开游戏时把同一台设备上
 * 制谱器改过、导入或新建的歌复制到游戏自己的 CharterSongs 文件夹（只复制变了的文件，制谱器不再给的歌删掉），曲库优先用这里的。
 * Before the library loads, copies the songs the Charter on this device changed, imported or made (its songs
 * provider, which answers only an app signed with the same key) into the game's own {@code CharterSongs/}: only
 * files that changed since the last time, and songs the Charter no longer offers are removed. The folder is handed
 * to the library through {@code kk.charterSongs}; without the Charter the songs copied before stay.
 */
final class CharterSync {
    private static final String AUTHORITY = "org.kelvinizer.charter.songs", INDEX = ".index";
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private CharterSync() {
    }

    static void run(Context c) {
        File home = c.getExternalFilesDir(null);
        if (home == null) home = c.getFilesDir();
        File dst = new File(home, "CharterSongs");
        try {
            sync(c, dst);
        } catch (IOException | RuntimeException e) {
            Log.w("KK", "Charter songs not synced: " + e);
        }
        if (dst.isDirectory()) System.setProperty("kk.charterSongs", dst.getAbsolutePath());
    }

    private static void sync(Context c, File dst) throws IOException {
        Uri list = new Uri.Builder().scheme("content").authority(AUTHORITY).appendPath("files").build();
        Map<String, String> had = readIndex(new File(dst, INDEX)), now = new HashMap<>();
        try (Cursor q = c.getContentResolver().query(list, null, null, null, null)) {
            if (q == null) return;                                  // no Charter on this device
            while (q.moveToNext()) {
                String path = q.getString(0), stamp = q.getLong(1) + ":" + q.getLong(2);
                if (path == null || path.contains("..") || path.startsWith("/")) continue;
                now.put(path, stamp);
                File f = new File(dst, path);
                if (f.isFile() && stamp.equals(had.get(path))) continue;
                copy(c, path, f);
            }
        }
        prune(dst, "", now);
        writeIndex(new File(dst, INDEX), now);
    }

    private static void copy(Context c, String path, File f) throws IOException {
        Uri.Builder b = new Uri.Builder().scheme("content").authority(AUTHORITY).appendPath("file");
        for (String s : path.split("/")) b.appendPath(s);
        File parent = f.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("cannot make " + parent);
        File part = new File(f.getPath() + ".part");
        try (InputStream in = c.getContentResolver().openInputStream(b.build());
             OutputStream out = new FileOutputStream(part)) {
            if (in == null) throw new IOException("cannot read " + path);
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        }
        if (f.exists() && !f.delete()) throw new IOException("cannot replace " + f);
        if (!part.renameTo(f)) throw new IOException("cannot move " + part);
    }

    /** Deletes what the Charter no longer offers (files, then the folders left empty). */
    private static void prune(File dir, String rel, Map<String, String> keep) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            String p = rel.isEmpty() ? f.getName() : rel + "/" + f.getName();
            if (f.isDirectory()) {
                prune(f, p, keep);
                String[] left = f.list();
                if (left != null && left.length == 0 && !f.delete()) Log.w("KK", "cannot remove " + f);
            } else if (!rel.isEmpty() && !keep.containsKey(p) && !f.delete()) {
                Log.w("KK", "cannot remove " + f);
            }
        }
    }

    private static Map<String, String> readIndex(File f) {
        Map<String, String> out = new HashMap<>();
        if (!f.isFile()) return out;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), UTF8))) {
            for (String line; (line = r.readLine()) != null; ) {
                int t = line.lastIndexOf('\t');
                if (t > 0) out.put(line.substring(0, t), line.substring(t + 1));
            }
        } catch (IOException e) {
            out.clear();
        }
        return out;
    }

    private static void writeIndex(File f, Map<String, String> index) throws IOException {
        File parent = f.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) return;
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f), UTF8)) {
            for (Map.Entry<String, String> e : index.entrySet()) w.write(e.getKey() + "\t" + e.getValue() + "\n");
        }
    }
}
