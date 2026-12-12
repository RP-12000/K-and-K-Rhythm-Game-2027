package org.kelvinizer.gameplay;

import org.kelvinizer.Params;
import org.kelvinizer.ui.Ui;

/**
 * 游玩场地：谱面坐标按 1920 × 1200 的参考画面写成。16:9 到 16:10 的屏幕按宽高分别缩放并铺满；窄于 16:10 的屏幕继续纵向拉伸到铺满高度；
 * 宽于 16:9 的屏幕保留居中的 16:9 场地，两侧只露背景，
 * 只变换坐标，不拉伸图形。判定线、轨道、音符下落的距离、判定区和四角的 HUD 都跟着框走；音符厚度、文字、波纹不缩放；
 * 旋转的浪花连同绑在上面的键按同一个坐标变换走，旋转的组合不会拆开。
 *
 * <p>The playfield box (Kelvin 2026-12-06: 「曲绘虚化填充整个屏幕但是核心谱面位置放在中间」; it replaces the stretch to
 * fill of 2026-10-12, which pulled choreography apart on phones and tablets), filled to the height of a screen taller
 * than 16 : 10 by its coordinates (Kelvin 2026-12-06: 「4:3平板能不能拉长？我觉得上下留背景不好看」, 「平板不要直接拉伸，
 * 做坐标变换」). Chart geometry is authored in the reference 1920 × 1200 frame since 2026-10-19 (before that
 * 1920 × 1080, read through {@code ChartMapper}'s conversion). The world is the UI's {@code ExtendViewport} (at least
 * 1920 × 1080, centred at (960, 540)); {@link #fit} fills the screen with independent x/y coordinate scales from 16 : 9
 * through 16 : 10. Narrower than 16 : 10 (for example 16 : 12 / 4 : 3), it keeps the full width and stretches
 * coordinates vertically to the screen height. Wider than 16 : 9 it keeps a centred 16 : 9 box and
 * shows backdrop at the sides. After {@link #fit} a reference point maps to
 * {@code X = 960 + (x − 960)·kx}, {@code Y = 540 + (y − 600)·ky}: the reference centre (960, 600) lands on the
 * camera centre.
 *
 * <p>Applied at the source, so renderers and input stay in world coordinates: the engine stretches the
 * line y and window bounds it evaluates for a frame or an input event (lanes widen with {@code kx}, and the
 * note width follows the lane), every distance from a line (note travel, spawn, tail length) is multiplied
 * by {@code ky} after the {@code HIDDEN_POSITION} test on the raw value (a note still reaches its line at
 * its judgement time), and a judgement zone is {@code ±480·ky}. Not scaled: note thickness, pearls,
 * ripples, glows, particles, text, the corner HUD and the pause control (laid out in the box's corners,
 * {@link #safeLeft} etc.); rotation angles stay as authored
 * (bodies are rigid, only positions stretch). A lane note's or mine's rigid body is centred where its size-1.0
 * reference body's centre lands, away from its line ({@link NoteShapes#centreShiftY}). A turned TIDE turns through
 * the stretch ({@code NoteRenderer.tideTurn}: about its pivot by {@code S·R·S⁻¹}, {@code S = diag(kx, ky)}), so its
 * bar, the keys on it and every other TIDE turned about the same point keep together as the authored frame does.
 *
 * <p>Plain static numbers, set by the gameplay screen from the viewport ({@link #fit}) on load and every
 * frame (a desktop resize mid-run is picked up on the next frame). Until the first fit (and after
 * {@link #reset}) the mapping is the identity, {@code kx = ky = 1} about the reference centre, so headless tests
 * and editor previews that never fit see the authored coordinates unchanged.
 */
public final class Field {
    private Field() { }

    /** Reference frame width. */
    public static final float REF_W = Params.REF_W;
    /** Reference frame height. */
    public static final float REF_H = Params.REF_H;
    /** Stretch centre x in the reference frame (the screen centre). */
    public static final float CX = REF_W * 0.5f;
    /** Stretch centre y in the reference frame (the screen centre). */
    public static final float CY = REF_H * 0.5f;
    /** World y of the screen centre after {@link #fit}: the camera centre of every screen. */
    public static final float WORLD_CY = Ui.CY;

    private static float kx = 1f;
    private static float ky = 1f;
    /** World y of the reference centre {@link #CY}: {@link #WORLD_CY} after {@link #fit}, else {@link #CY}. */
    private static float cy = CY;

    /**
     * Fits the field to the visible world. From 16 : 9 through 16 : 10, both coordinate axes fill the screen.
     * Narrower than 16 : 10, the coordinates stretch vertically to fill the screen height. Wider than 16 : 9,
     * the field stays in the centred 16 : 9 box. Non-positive or NaN sizes are ignored.
     *
     * @return true when the stretch changed
     */
    public static boolean fit(float worldW, float worldH) {
        if (!(worldW > 0f) || !(worldH > 0f)) return false;
        boolean moved = cy != WORLD_CY;
        cy = WORLD_CY;
        float aspect = worldW / worldH;
        float sx;
        float sy;
        if (aspect > 16f / 9f) {
            sx = (worldH * 16f / 9f) / REF_W;
            sy = worldH / REF_H;
        } else if (aspect >= 16f / 10f) {
            sx = worldW / REF_W;
            sy = worldH / REF_H;
        } else {
            sx = worldW / REF_W;
            sy = worldH / REF_H;
        }
        return set(sx, sy) || moved;
    }

    /**
     * Sets the stretch directly (tests and previews; positive factors only, otherwise ignored).
     *
     * @return true when the stretch changed
     */
    public static boolean set(float sx, float sy) {
        if (!(sx > 0f) || !(sy > 0f) || sx == Float.POSITIVE_INFINITY || sy == Float.POSITIVE_INFINITY) return false;
        if (sx == kx && sy == ky) return false;
        kx = sx;
        ky = sy;
        return true;
    }

    /** Back to the reference frame: the identity ({@code kx = ky = 1} about the reference centre). */
    public static void reset() {
        kx = 1f;
        ky = 1f;
        cy = CY;
    }

    /** @return horizontal scale (the box's {@code k} after {@link #fit}). */
    public static float kx() {
        return kx;
    }

    /** @return vertical scale (after {@link #fit} the box's {@code k}, or more on a screen taller than 16 : 10). */
    public static float ky() {
        return ky;
    }

    /** @return world x of reference x. */
    public static float x(float refX) {
        return CX + (refX - CX) * kx;
    }

    /** @return world y of reference y. */
    public static float y(float refY) {
        return cy + (refY - CY) * ky;
    }

    /** @return reference x of world x. */
    public static float refX(float worldX) {
        return CX + (worldX - CX) / kx;
    }

    /** @return reference y of world y. */
    public static float refY(float worldY) {
        return CY + (worldY - cy) / ky;
    }

    /**
     * @return a distance along the travel direction (a note's distance from its line, a tail length) in world
     *         units: {@code d·ky}. Test {@code HIDDEN_POSITION} on the raw value first.
     */
    public static float dist(float d) {
        return d * ky;
    }

    /**
     * @return the uniform scale {@code √(kx·ky)} the note glitch and distortion cut their cells with; veils and
     *         curtains stretch with {@link #kx()} / {@link #ky()} themselves (2026-11-04)
     */
    public static float shapeScale() {
        return (float) Math.sqrt(kx * ky);
    }

    /** @return half height of a judgement zone in world units: {@code 480·ky}. */
    public static float zoneHalf() {
        return Params.JUDGE_ZONE_HALF * ky;
    }

    /** @return half height of the visual band around a line in world units: {@code 120·ky}. */
    public static float bandHalf() {
        return Params.JUDGE_BAND_HALF * ky;
    }

    /**
     * @return horizontal scale of the playfield box, read from {@link Ui} so a reset field cannot move the HUD
     */
    public static float boxScale() {
        if (Ui.aspect() > 16f / 9f) return (Ui.worldH() * 16f / 9f) / REF_W;
        return Ui.worldW() / REF_W;
    }

    /** @return world x of the box's left edge. */
    public static float boxLeft() {
        return CX - CX * boxScale();
    }

    /** @return world x of the box's right edge. */
    public static float boxRight() {
        return CX + CX * boxScale();
    }

    /** @return world y of the box's bottom edge (the full height at every aspect). */
    public static float boxBottom() {
        return WORLD_CY - boxHeight() * 0.5f;
    }

    /** @return world y of the box's top edge: the screen's (see {@link #boxBottom}). */
    public static float boxTop() {
        return WORLD_CY + boxHeight() * 0.5f;
    }

    private static float boxHeight() {
        return Ui.worldH();
    }

    /** @return the HUD's left edge: the box's less the edge margin and padding, never left of {@link Ui#safeLeft}. */
    public static float safeLeft() {
        return Math.max(Ui.safeLeft(), boxLeft() + Ui.MIN_MARGIN + Ui.edgePadding());
    }

    /** @return the HUD's right edge (see {@link #safeLeft}). */
    public static float safeRight() {
        return Math.min(Ui.safeRight(), boxRight() - Ui.MIN_MARGIN - Ui.edgePadding());
    }

    /** @return the HUD's top edge (see {@link #safeLeft}). */
    public static float safeTop() {
        return Math.min(Ui.safeTop(), boxTop() - Ui.MIN_MARGIN - Ui.edgePadding());
    }

    /** @return the HUD's bottom edge (see {@link #safeLeft}). */
    public static float safeBottom() {
        return Math.max(Ui.safeBottom(), boxBottom() + Ui.MIN_MARGIN + Ui.edgePadding());
    }
}
