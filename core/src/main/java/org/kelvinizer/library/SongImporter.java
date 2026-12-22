package org.kelvinizer.library;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 导入谱面：把一个 zip 或文件夹里的歌曲文件夹（谱面、音乐、曲绘、song.json）复制进玩家的 {@code KandKGame/Charts}。
 * 凡是直接放着 Shallow/Medium/Deep/Abyss.json（或旧名 Surface.json）的文件夹都算一首歌，往下最多找 4 层；
 * 谱面直接放在最外层时，用 zip 或文件夹的名字当歌名。再导入同一首歌就是更新它，不会多出「名字 2」。
 *
 * <p>Copies the song folders of a zip or a folder into the player's imported songs (Kelvin 2026-12-18; the rules are
 * those of the Charter's own importer, and it reads the zips the Charter's 分享 makes). Importing a song again updates
 * it: files of the same name are overwritten, and music, jacket or charts under another name that the new ones replace
 * are removed. The songs are then read by {@link SongLibrary#setImports}. Plain Java, for a worker thread.
 */
public final class SongImporter {
    /** Largest file taken out of a zip (a guard against broken or hostile archives). */
    private static final long MAX_ENTRY = 512L << 20;
    /** How deep song folders are looked for below the top of a pack. */
    private static final int MAX_DEPTH = 4;

    /** The pack holds no chart file. */
    public static final class NoChartsException extends IOException {
        NoChartsException(String name) {
            super("no chart (Shallow / Medium / Deep / Abyss.json) in " + name);
        }
    }

    /** What an import did. */
    public static final class Result {
        /** Folder names of the imported songs. */
        public final List<String> songs = new ArrayList<>();
        /** Those of {@link #songs} without a music file. */
        public final List<String> noMusic = new ArrayList<>();
    }

    private SongImporter() {
    }

    /** Imports a zip or a folder. */
    public static Result importFile(File f, File charts) throws IOException {
        return f.isDirectory() ? importFolder(f, f.getName(), charts)
            : importZip(new FileInputStream(f), f.getName(), charts);
    }

    /**
     * Imports a zip read from {@code in} (closed here); it is unpacked into a temporary folder first.
     *
     * @param name the zip's file name, which names a song whose charts sit at the top
     */
    public static Result importZip(InputStream in, String name, File charts) throws IOException {
        File tmp = null, dir = null;
        try (InputStream src = in) {
            tmp = File.createTempFile("kk-import", ".zip");
            dir = new File(tmp.getPath() + ".d");
            copy(src, tmp);
            try {
                unzip(tmp, dir, null);
            } catch (IllegalArgumentException e) {
                // names that are not UTF-8: zips made by Windows' own "send to compressed folder" use GBK there
                deleteTree(dir);
                unzip(tmp, dir, Charset.forName("GBK"));
            }
            return importFolder(dir, stripZip(name), charts);
        } finally {
            if (dir != null) deleteTree(dir);
            if (tmp != null && !tmp.delete()) tmp.deleteOnExit();
        }
    }

    /**
     * Imports the song folders found in {@code src} (the folder itself when it holds charts).
     *
     * @param topName the song name for charts at the top of {@code src}
     */
    public static Result importFolder(File src, String topName, File charts) throws IOException {
        List<File> found = new ArrayList<>();
        findSongs(src, 0, found);
        if (found.isEmpty()) throw new NoChartsException(topName);
        if (inside(src, charts)) throw new IOException(src.getName() + " is already in the import folder");
        makeDir(charts);
        Result r = new Result();
        for (File song : found) {
            String id = clean(song.equals(src) ? topName : song.getName()), target = id;
            for (int n = 2; r.songs.contains(target); n++) target = id + " " + n; // two of one name in this pack
            if (importSong(song, new File(charts, target))) r.noMusic.add(target);
            r.songs.add(target);
        }
        return r;
    }

    /** Copies one song folder's files (not its subfolders); @return true when the song has no music then */
    private static boolean importSong(File song, File dest) throws IOException {
        makeDir(dest);
        List<File> files = new ArrayList<>();
        File[] all = song.listFiles();
        if (all == null) throw new IOException("cannot read " + song.getName());
        for (File f : all) if (f.isFile() && !f.getName().startsWith(".")) files.add(f);
        removeReplaced(files, dest);
        for (File f : files) {
            try (InputStream in = new FileInputStream(f)) {
                copy(in, new File(dest, f.getName()));
            }
        }
        for (String name : names(dest)) if (isMusic(name)) return false;
        return true;
    }

    /**
     * An update may bring its music or jacket under another name, or its charts in the other naming (the old
     * Surface.json one): the files they replace would otherwise still be found. Kinds the pack does not bring stay.
     */
    private static void removeReplaced(List<File> files, File dest) {
        boolean music = false, jacket = false, charts = false;
        List<String> names = new ArrayList<>();
        for (File f : files) {
            String n = f.getName();
            names.add(n);
            music |= isMusic(n);
            jacket |= isJacket(n);
            charts |= isChart(n);
        }
        List<String> old = names(dest);
        boolean renamed = charts && Difficulty.oldNames(names) != Difficulty.oldNames(old);
        for (String n : old) {
            if (music && isMusic(n) || jacket && isJacket(n) || renamed && isChart(n)) new File(dest, n).delete();
        }
    }

    // ------------------------------------------------------------------ helpers

    private static List<String> names(File dir) {
        String[] names = dir.list();
        return names == null ? new ArrayList<String>() : Arrays.asList(names);
    }

    private static boolean isChart(String name) {
        for (Difficulty d : Difficulty.values()) {
            if (name.equalsIgnoreCase(d.fileName()) || name.equalsIgnoreCase(d.oldFileName())) return true;
        }
        return false;
    }

    private static boolean isMusic(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return (n.endsWith(".mp3") || n.endsWith(".ogg") || n.endsWith(".wav")) && !n.startsWith("result.")
            && !n.startsWith("hit");
    }

    private static boolean isJacket(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.equals("jacket.png") || n.equals("jacket.jpg") || n.equals("jacket.jpeg");
    }

    private static void findSongs(File dir, int depth, List<File> out) {
        for (String n : names(dir)) {
            if (isChart(n)) {
                out.add(dir);
                return;
            }
        }
        if (depth >= MAX_DEPTH) return;
        File[] subs = dir.listFiles();
        if (subs == null) return;
        Arrays.sort(subs);
        for (File s : subs) {
            if (s.isDirectory() && !s.getName().startsWith(".") && !s.getName().equals("__MACOSX")) {
                findSongs(s, depth + 1, out);
            }
        }
    }

    /** Unpacks {@code zip} into {@code dir}; entries that would land outside it are skipped. */
    private static void unzip(File zip, File dir, Charset cs) throws IOException {
        makeDir(dir);
        String root = dir.getCanonicalPath() + File.separator;
        try (InputStream in = new BufferedInputStream(new FileInputStream(zip), 1 << 16);
             ZipInputStream z = cs == null ? new ZipInputStream(in) : new ZipInputStream(in, cs)) {
            byte[] buf = new byte[1 << 16];
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                // UTF-8 that does not decode comes back with U+FFFD on some systems: unpack again as GBK
                if (cs == null && e.getName().indexOf('\uFFFD') >= 0) throw new IllegalArgumentException("not UTF-8");
                File f = new File(dir, e.getName().replace('\\', '/'));
                if (!f.getCanonicalPath().startsWith(root)) continue;
                if (e.isDirectory()) {
                    f.mkdirs();
                    continue;
                }
                File parent = f.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) continue;
                long total = 0;
                try (OutputStream o = new FileOutputStream(f)) {
                    for (int n; (n = z.read(buf)) > 0; ) {
                        total += n;
                        if (total > MAX_ENTRY) throw new IOException(e.getName() + " is too large");
                        o.write(buf, 0, n);
                    }
                }
            }
        }
    }

    private static void copy(InputStream in, File to) throws IOException {
        try (OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        }
    }

    private static void makeDir(File dir) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot make " + dir);
    }

    /** @return true when {@code f} is {@code dir} or in it (copying a file onto itself would empty it) */
    private static boolean inside(File f, File dir) throws IOException {
        return (f.getCanonicalPath() + File.separator).startsWith(dir.getCanonicalPath() + File.separator);
    }

    /** Deletes a temporary tree made by this class (never anything in the imported songs). */
    private static void deleteTree(File f) {
        File[] subs = f.listFiles();
        if (subs != null) for (File s : subs) deleteTree(s);
        if (f.exists() && !f.delete()) f.deleteOnExit();
    }

    /** The zip's name without {@code .zip} and without the {@code (1)} a second download of it gets. */
    private static String stripZip(String name) {
        String n = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
        if (n.toLowerCase(Locale.ROOT).endsWith(".zip")) n = n.substring(0, n.length() - 4);
        return n.replaceAll("\\s*\\(\\d+\\)$", "");
    }

    /** A folder name every platform accepts. */
    private static String clean(String id) {
        String c = id.replaceAll("[\\\\/:*?\"<>|]", "").trim();
        while (c.endsWith(".")) c = c.substring(0, c.length() - 1).trim();
        return c.isEmpty() ? "Imported Song" : c;
    }
}
