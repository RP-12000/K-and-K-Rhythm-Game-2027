package org.kelvinizer.gameplay;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.math.MathUtils;
import org.kelvinizer.elements.Chart;
import org.kelvinizer.ui.Draw;

/**
 * 垂判 / 无垂判 的提示箭头：切换前 1 秒在屏幕正中出现两个 Orzmic 式的粉色折线箭头。切到垂判时一上一下朝外，到切换那一刻向外飞走并淡出；
 * 切回无垂判时反过来朝里（上面的朝下、下面的朝上），到那一刻向中间收拢并淡出。
 *
 * <p>The warning arrows of the 垂判 / 无垂判 switches (chart key {@code vjudge}, 2026-12-10). One second before a switch
 * two chevrons appear centred on the screen (always the screen's middle, wherever the lines are; Kelvin 2026-12-10
 * 「垂判的箭头稍微低了一点，始终居中于屏幕」): each two thin straight pink strokes with a soft glow. Before a switch to
 * 垂判 they point outward (the upper one up, the lower one down) and at the switch fly outward while fading; before a
 * switch back to 无垂判 they point inward (the upper one down, the lower one up) and at the switch close in toward the
 * centre while fading. They fade in over 0.2 s with a small bounce and fade out over 0.35 s. A switch that does not
 * change the state shows nothing. Drawn in the additive block; no allocation after the first frame.
 */
final class VJudgeArrows {
    /** How long before a switch the arrows appear, ms. */
    static final float LEAD_MS = 1000f;
    /** Fade in and fade out, ms. */
    static final float IN_MS = 200f;
    static final float OUT_MS = 350f;
    /** Speed outward (to 垂判) and inward (to 无垂判) after the switch, reference units per second. */
    static final float OUT_SPEED = 900f;
    static final float IN_SPEED = 600f;
    /** Shape in the 1920 × 1200 frame: the far point of a chevron, its near ends, its half width, the stroke. */
    static final float FAR = 270f;
    static final float NEAR = 120f;
    static final float HALF_W = 300f;
    static final float STROKE = 9f;
    static final float GLOW = 34f;
    /** Pink, RGB 244, 150, 170. */
    static final Color PINK = new Color(244 / 255f, 150 / 255f, 170 / 255f, 1f);

    private TextureRegion core;

    /** Draws the arrows of the switch at hand, if any, at the engine's visual time. */
    void draw(Draw draw, GameEngine e) {
        Chart chart = e.chart();
        if (chart == null) return;
        float[] beats = chart.vJudgeBeats();
        if (beats.length == 0) return;
        boolean[] on = chart.vJudgeOn();
        double now = e.visualMs();
        boolean before = true; // 垂判 before the first switch (the default since 2026-12-11): no arrows at the start
        for (int k = 0; k < beats.length; k++) {
            boolean state = on[k];
            if (state != before) {
                double at = chart.beatToMs(beats[k]);
                if (now >= at - LEAD_MS && now < at + OUT_MS) {
                    if (core == null) core = new TextureRegion(draw.white(), 1, 1, 2, 2);
                    pair(draw, (float) (now - at), state);
                }
                if (at - LEAD_MS > now) break;
            }
            before = state;
        }
    }

    /**
     * The two chevrons {@code dt} ms from the switch (negative before it).
     *
     * @param outward true before a switch to 垂判 (pointing away from the centre), false before one to 无垂判
     */
    private void pair(Draw draw, float dt, boolean outward) {
        float alpha;
        float scale = 1f;
        float shift = 0f; // reference units away from the centre (negative: toward it)
        if (dt < 0f) {
            float s = (dt + LEAD_MS) / IN_MS;
            if (s < 1f) {
                alpha = s;
                scale = 0.8f + 0.2f * backOut(s); // a small bounce
            } else {
                alpha = 1f;
            }
        } else {
            float u = dt / OUT_MS;
            alpha = 1f - u;
            shift = (outward ? OUT_SPEED : -IN_SPEED) * dt / 1000f;
        }
        if (alpha <= 0.002f) return;
        float tip = outward ? FAR : NEAR;   // the point of the chevron
        float ends = outward ? NEAR : FAR;  // its two open ends
        for (int side = -1; side <= 1; side += 2) { // below, then above the centre
            float mid = (tip + ends) * 0.5f;
            float ty = side * (mid + (tip - mid) * scale + shift);
            float ey = side * (mid + (ends - mid) * scale + shift);
            float hw = HALF_W * scale;
            stroke(draw, 0f, ty, -hw, ey, alpha);
            stroke(draw, 0f, ty, hw, ey, alpha);
        }
    }

    /** One straight stroke between two points given from the screen's centre in reference units. */
    private void stroke(Draw draw, float x0, float y0, float x1, float y1, float alpha) {
        float kx = Field.kx();
        float ky = Field.ky();
        float ax = Field.CX + x0 * kx;
        float ay = Field.WORLD_CY + y0 * ky;
        float bx = Field.CX + x1 * kx;
        float by = Field.WORLD_CY + y1 * ky;
        float dx = bx - ax;
        float dy = by - ay;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len < 0.5f) return;
        float deg = MathUtils.atan2(dy, dx) * MathUtils.radiansToDegrees;
        float cx = (ax + bx) * 0.5f;
        float cy = (ay + by) * 0.5f;
        float k = Field.shapeScale();
        // rounded ends: the glow and core reach a little past each end
        draw.sprite(draw.glowV(), cx, cy, len + GLOW * k * 0.5f, GLOW * k, deg, PINK, 0.35f * alpha);
        draw.sprite(core, cx, cy, len + STROKE * k, STROKE * k, deg, PINK, 0.95f * alpha);
    }

    /** Ease out with a small overshoot (back-out), 0 → 1. */
    private static float backOut(float s) {
        float c1 = 1.70158f;
        float c3 = c1 + 1f;
        float u = s - 1f;
        return 1f + c3 * u * u * u + c1 * u * u;
    }
}
