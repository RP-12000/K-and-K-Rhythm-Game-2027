package org.kelvinizer.ui;

/**
 * 按钮音效：界面上任何按钮、开关、选项生效的那一刻响一声。控件只调用 {@link #play()}，声音由 {@code Main} 接到
 * {@code AudioService}；没有接上时（例如制谱器）不响。
 *
 * <p>The sound of every button (Kelvin 2026-12-24): {@link Pressable} plays it as its action fires, so a press that
 * turns into a scroll stays silent. {@code Main} connects it to the audio service; unconnected (the Charter, which
 * compiles these classes too) it is silent.
 */
public final class ClickSound {
    private static Runnable player;

    private ClickSound() { }

    /** Sets what plays the sound; null for none. */
    public static void setPlayer(Runnable r) {
        player = r;
    }

    /** Plays the button sound once. */
    public static void play() {
        if (player != null) player.run();
    }
}
