package org.kelvinizer.library;

import java.io.File;
import java.io.IOException;

/**
 * 「导入谱面」选文件的平台接口：电脑用系统的文件窗口（zip 或文件夹），安卓用系统的文件选择器（zip）。
 *
 * <p>Lets the player pick a chart pack to import (Kelvin 2026-12-18); each launcher brings its own.
 */
public interface ChartPicker {
    /** What was picked; nothing is read before {@link #importTo}. */
    interface Pack {
        /** @return the file or folder name, for messages */
        String name();

        /** Copies the pack's songs into {@code charts} ({@link SongImporter}). Slow: call it on a worker thread. */
        SongImporter.Result importTo(File charts) throws IOException;
    }

    /** Takes the pick. */
    interface Listener {
        /** A pack was picked (any thread). */
        void picked(Pack pack);

        /** The picker could not be opened (any thread). Cancelling calls nothing. */
        void unavailable();
    }

    /** Opens the picker and returns at once. */
    void pick(Listener listener);
}
