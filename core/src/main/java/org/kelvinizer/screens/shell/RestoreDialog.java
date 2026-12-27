package org.kelvinizer.screens.shell;

import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.utils.Align;
import org.kelvinizer.Main;
import org.kelvinizer.ui.Button;
import org.kelvinizer.ui.Fonts;
import org.kelvinizer.ui.Lang;
import org.kelvinizer.ui.Theme;

/**
 * 「一键恢复」的确认框（设置 → 其他）：说明会删掉什么、什么不受影响，点「恢复」才动手。
 *
 * <p>RESTORE CHARTS confirmation (Kelvin 2026-12-27): says what goes (the synced charts and every player's scores on
 * them) and what stays, then runs {@link Main#restoreCharts()}. CANCEL, BACK or a tap outside closes it without changes.
 */
public final class RestoreDialog extends Modal {
    private static final CharSequence TITLE = Lang.of("RESTORE CHARTS?", "恢复成游戏自带的谱面？");
    private static final CharSequence[] LINES = {
        Lang.of("CHARTS SYNCED FROM THE CHARTER OR IMPORTED WILL BE DELETED,", "制谱器同步过来的和以前导入的谱面都会删掉，"),
        Lang.of("WITH THE SCORES ON THEM (ALL PLAYERS ON THIS DEVICE).", "在这些谱面上打的成绩也一起删（这台设备上的所有玩家）。"),
        Lang.of("OTHER SCORES, SHELLS AND THE CHARTER'S OWN FILES STAY.", "其他成绩、贝壳，还有制谱器里的谱面都不受影响。")};
    private static final CharSequence UNDO = Lang.of("THIS CANNOT BE UNDONE.", "删掉后无法恢复。");

    private final Button cancel, restore;

    /** Creates the dialog for {@code host}. */
    public RestoreDialog(final Main game, ShellScreen host) {
        super(game, host);
        cancel = widgets.add(new Button(draw, fonts, Button.Variant.SECONDARY, Lang.of("CANCEL", "取消")));
        cancel.setOnTap(new Runnable() {
            @Override
            public void run() {
                close();
            }
        });
        restore = widgets.add(new Button(draw, fonts, Button.Variant.SECONDARY, Lang.of("RESTORE", "恢复")));
        restore.setAccent(Theme.LOST);
        restore.setOnTap(new Runnable() {
            @Override
            public void run() {
                close();
                game.restoreCharts();
            }
        });
    }

    @Override
    protected void layout(float dy) {
        float bh = Button.standardHeight();
        centerCard(860f, 316f + bh, dy);
        float bw = Math.min(380f, (w - 96f - 32f) * 0.5f);
        cancel.setBounds(x + 48f, y + 40f, w - 96f - bw - 32f, bh);
        restore.setBounds(x + w - 48f - bw, y + 40f, bw, bh);
    }

    @Override
    protected void drawContent(Batch b, float alpha) {
        drawTitle(b, TITLE, alpha);
        float tx = x + 48f, ty = y + h - 116f, tw = w - 96f;
        for (int i = 0; i < LINES.length; i++) {
            fonts.drawFit(b, Fonts.Role.UI, 20f, LINES[i], tx, ty - 34f * i, Align.left, tw, 0.8f, Theme.INK1, alpha);
        }
        fonts.drawFit(b, Fonts.Role.UI, 20f, UNDO, tx, ty - 34f * LINES.length - 6f, Align.left, tw, 0.9f, Theme.LOST,
            alpha);
        draw.roundRectStroke(x, y, w, h, 18f, 2f, Theme.LOST, 0.45f * alpha);
    }
}
