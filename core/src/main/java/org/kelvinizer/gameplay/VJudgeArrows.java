package org.kelvinizer.gameplay;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.math.MathUtils;
import org.kelvinizer.elements.Chart;
import org.kelvinizer.ui.Draw;

/**
 * 垂判 / 无垂判 的提示箭头：切换前 1 秒在屏幕中线上、靠近天线和地线的地方出现两个扁平的粉色折线箭头。切到垂判时一上一下朝外，
 * 到切换那一刻向外飞走并淡出；切回无垂判时反过来朝里（上面的朝下、下面的朝上），到那一刻向内轻微平移（缓出）并淡出。
 *
 * <p>The warning arrows of the 垂判 / 无垂判 switches (chart key {@code vjudge}, 2026-12-10). One second before a switch
 * two flat chevrons appear on the screen's vertical centre line, one above and one below the centre, out near the
 * default sky and ground lines (2026-12-12 「现在太靠中间了，且箭头太高了，稍微平一点」: moved from 120–270 to
 * {@link #NEAR}–{@link #FAR} reference units from the centre, inside the HUD's top and bottom bands, and flattened to
 * 85 units along their direction from 150), each two thin straight pink strokes with a soft glow. Before a switch to
 * 垂判 they point outward (the upper one up, the lower one down) and at the switch fly outward while fading over
 * 0.35 s; before a switch back to 无垂判 they point inward (the upper one down, the lower one up) and at the switch
 * slide {@link #IN_SHIFT} units inward with an ease-out while fading over {@link #IN_OUT_MS} ms (2026-12-12
 * 「改成两个箭头向内轻微位移然后淡出」; they used to close in toward the centre). They fade in over 0.2 s with a small
 * bounce. A switch that does not change the state shows nothing. Drawn in the additive block; no allocation after
 * the first frame.
 */
final class VJudgeArrows {
    /** How long before a switch the arrows appear, ms. */
    static final float LEAD_MS = 1000f;
    /** Fade in and fade out, ms. */
    static final float IN_MS = 200f;
    static final float OUT_MS = 350f;
    /** Speed outward after a switch to 垂判, reference units per second. */
    static final float OUT_SPEED = 900f;
    /** After a switch to 无垂判: the inward slide (reference units, eased out) and the whole fade, ms. */
    static final float IN_SHIFT = 36f;
    static final float IN_OUT_MS = 500f;
    /** Share of {@link #IN_OUT_MS} the arrows stay opaque while they start to slide, before fading. */
    static final float IN_HOLD = 0.3f;
    /**
     * Before a switch to 垂判 the arrows appear {@link #ENTER_FROM} units farther out and glide inward to their place
     * over {@link #ENTER_MS} ms (ease-out cubic) (Kelvin 2026-12-18: 「切入垂判的箭头出现在远一点的地方，然后往内动多一点」).
     */
    static final float ENTER_FROM = 150f;
    static final float ENTER_MS = 750f;
    /**
     * Shape in the 1920 × 1200 frame: the far point of a chevron, its near ends (both from the screen's centre; inside
     * the default sky / ground lines at ±480, so the HUD bands never cover them), its half width, the stroke.
     */
    static final float FAR = 340f;  // 430 → 340, 2026-12-17 「垂判提示…也往屏幕中间再挪一点」
    static final float NEAR = 255f; // 345 → 255
    static final float HALF_W = 300f;
    static final float STROKE = 12f; // 9 → 12, and a brighter glow: easier to see
    static final float GLOW = 48f;   // 34 → 48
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
                if (now >= at - LEAD_MS && now < at + (state ? OUT_MS : IN_OUT_MS)) {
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
            if (outward) {
                float g = Math.min(1f, (dt + LEAD_MS) / ENTER_MS);
                float v = 1f - g;
                shift = ENTER_FROM * v * v * v;
            }
        } else if (outward) {
            alpha = 1f - dt / OUT_MS;
            shift = OUT_SPEED * dt / 1000f;
        } else {
            float u = Math.min(1f, dt / IN_OUT_MS);
            float v = 1f - u;
            shift = -IN_SHIFT * (1f - v * v * v); // ease-out cubic
            alpha = u <= IN_HOLD ? 1f : 1f - (u - IN_HOLD) / (1f - IN_HOLD);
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
        draw.sprite(draw.glowV(), cx, cy, len + GLOW * k * 0.5f, GLOW * k, deg, PINK, 0.55f * alpha);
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
