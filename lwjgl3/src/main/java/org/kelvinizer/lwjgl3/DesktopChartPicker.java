package org.kelvinizer.lwjgl3;

import org.kelvinizer.library.ChartPicker;
import org.kelvinizer.library.SongImporter;

import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.io.File;
import java.io.IOException;

/**
 * 电脑版「导入谱面」的文件窗口：可以选 zip，也可以选文件夹（一首歌的，或装着几首歌的）。
 *
 * <p>The desktop's chart pack picker: a Swing chooser on the AWT thread that takes a zip or a folder.
 */
final class DesktopChartPicker implements ChartPicker {
    private static File lastDir;
    /** A chooser is open (AWT thread). */
    private boolean open;

    @Override
    public void pick(Listener listener) {
        try {
            SwingUtilities.invokeLater(() -> choose(listener));
        } catch (RuntimeException | Error e) { // no AWT here
            listener.unavailable();
        }
    }

    private void choose(Listener listener) {
        if (open) return;
        open = true;
        JFrame owner = null;
        File f;
        try {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception ignored) {
                // the default look
            }
            owner = new JFrame();
            owner.setUndecorated(true);
            owner.setAlwaysOnTop(true); // in front of the game's window
            owner.setLocationRelativeTo(null);
            owner.setVisible(true);
            JFileChooser c = new JFileChooser(lastDir);
            c.setDialogTitle("导入谱面 IMPORT CHARTS · zip / 歌曲文件夹");
            c.setFileSelectionMode(JFileChooser.FILES_AND_DIRECTORIES);
            c.setFileFilter(new FileNameExtensionFilter("zip / 歌曲文件夹", "zip"));
            if (c.showOpenDialog(owner) != JFileChooser.APPROVE_OPTION || c.getSelectedFile() == null) return;
            f = c.getSelectedFile();
        } catch (RuntimeException | Error e) {
            listener.unavailable();
            return;
        } finally {
            open = false;
            if (owner != null) owner.dispose();
        }
        lastDir = f.getParentFile();
        listener.picked(new Pack() {
            @Override
            public String name() {
                return f.getName();
            }

            @Override
            public SongImporter.Result importTo(File charts) throws IOException {
                return SongImporter.importFile(f, charts);
            }
        });
    }
}
