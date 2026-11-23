package org.kelvinizer.gameplay;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes.Usage;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.utils.BufferUtils;
import com.badlogic.gdx.utils.Disposable;
import org.kelvinizer.elements.Chart;
import org.kelvinizer.elements.Lane;
import org.kelvinizer.elements.LaneLayout;
import org.kelvinizer.elements.NoteDistortion;
import org.kelvinizer.elements.NoteGlitch;
import org.kelvinizer.elements.NoteTrail;
import org.kelvinizer.ui.GlitchText;

import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 立体场景里轨道的残影、故障和扭曲（Kelvin 2026-11-23「直接做轨道的glitch和残影和distortion」，谱面版本仍是 2.5）。
 * 残影：按轨道过去那几拍的样子再画几根淡一些的柱子，画在所有柱子下面，最旧的先画。
 * 故障和扭曲：这一拍在故障或扭曲的轨道单独画到一张和画面一样大的离屏画面上，再用着色器贴回去：像键的故障那样撕成横条、
 * 红蓝错开、偶尔变暗，像水幕那样晃动；大小按屏幕的参考单位（1920×1200）算，不管轨道离镜头多远。
 * 故障和扭曲写得完全一样的几条轨道（比如十字架的竖和横）算一个东西：一起画、一起撕、绕它们的中间一起晃。
 * 只作用在轨道自己的柱子上（侧面、两端、边线、判定线处的面），不带键，也不带平面上的分隔线；判定不变。
 *
 * <p>A lane's afterimages, glitches and distortions in 3D ({@link Lane#trails7}; Kelvin 2026-11-23 「直接做轨道的
 * glitch和残影和distortion」, chart version still 2.5), for {@link View3D#drawBack}. They show on the lane's column
 * (its sides, ends, edges and its planes at the lines), not on its keys or its pieces of the flat picture; judging
 * does not change.
 * <ul>
 *   <li>An afterimage is the column again as the lane was at an earlier beat ({@link #past}), the copies as a key's
 *       trail has them ({@link NoteTrail}): copy k at {@code momentOf(beat, k)}, at {@code alphaOf(k)} times the
 *       lane's opacity then and at most {@link NoteTrail#READABILITY_CAP} times its opacity now; drawn under the
 *       columns, the oldest first.</li>
 *   <li>A lane that glitches or bends at the beat ({@link #plan}) is drawn alone into a layer the size of the view
 *       ({@link #open}, {@link #in}) and put back over the columns through a shader ({@link #out}): torn into strips,
 *       split into red and blue and dimmed now and then as a key's glitch is ({@link GlitchCapture}: the same
 *       chances, sizes and seed), and moved by the veils' water wobble ({@link VeilRenderer#wobbleX}) about the
 *       middle of where it shows, as strongly as a key bends ({@link NoteDistortion#strengthAt}). Sizes are reference
 *       units of the view (1920 × 1200), whatever the lane's depth: a lane far off glitches as much as one near.
 *       Lanes with the same glitches and distortions are one picture ({@link #lead}), as the two bars of a cross:
 *       drawn into the layer together, torn as the first of them is and bent about their middle.
 *       Without the layer (its shader did not compile) the lane is drawn with the rest.</li>
 * </ul>
 */
final class LaneFx implements Disposable {
    /** Most moving strips a lane is torn into ({@link GlitchCapture#MAX_STRIPS}). */
    private static final int MAX_STRIPS = GlitchCapture.MAX_STRIPS;
    /** Floats of an alone lane's look: glitch intensity, split, slice and flicker (0 without a glitch), bend. */
    private static final int LOOK = 5;

    /** The chart the lanes were looked through for, its lanes with any of these and those with afterimages. */
    private Chart chart;
    private int[] fxLanes = new int[0], trailLanes = new int[0];
    private int fxCount, trailCount;
    /** For each of {@link #fxLanes}, the first of them with the same glitches and distortions (itself if none). */
    private int[] fxSame = new int[0];
    /** A layout of {@link #chart} to bring one lane to an earlier beat in ({@link #past}); set when first asked. */
    private final LaneLayout past = new LaneLayout();
    private boolean pastSet;

    /**
     * This frame's lanes drawn alone ({@link #plan}), each with its seed, its look and the one leading it (the first
     * of them with the same glitches and distortions); by lane index, one more than where it is among them (0: none).
     */
    private int[] slot = new int[0];
    private int[] alone = new int[0], seeds = new int[0], leads = new int[0];
    private float[] looks = new float[0];
    private int aloneCount;
    /** The second of the water wobble's loop this frame ({@link VeilRenderer#loopTime}). */
    private float wobbleT;

    private ShaderProgram shader;
    private Mesh quad;
    private FrameBuffer layer;
    private boolean failed;
    private final IntBuffer ints = BufferUtils.newIntBuffer(16);
    /** What was bound when the layer was readied ({@link #open}): the frame buffer, the viewport, the scissor test. */
    private int bound, vx, vy, vw, vh;
    private boolean scissor;
    private final float[] strips = new float[4 * MAX_STRIPS];
    private final float[] corners = new float[8];
    private int rng;

    // ------------------------------------------------------------------ the lanes

    /**
     * Readies this frame: the lanes of {@code c} looked through when it is another chart, then the lanes of
     * {@code lay} (its layout) that glitch or bend at {@code beat} noted with their looks.
     *
     * @param seconds the song's time, for the water wobble's loop
     */
    void plan(Chart c, LaneLayout lay, float beat, float seconds) {
        for (int k = 0; k < aloneCount; k++) slot[alone[k]] = 0;
        aloneCount = 0;
        if (c != chart) scan(c);
        if (fxCount == 0) return;
        int count = lay.count();
        if (slot.length < count) slot = new int[count];
        boolean reduce = GlitchText.reduceFlashing();
        wobbleT = VeilRenderer.loopTime(seconds);
        for (int j = 0; j < fxCount; j++) {
            int i = fxLanes[j];
            if (i >= count) continue;
            Lane l = lay.lane(i);
            NoteGlitch g = l.glitches7().isEmpty() ? null : NoteGlitch.activeAt(l.glitches7(), beat);
            float intensity = g != null ? g.intensityAt(beat) : 0f;
            float bend = l.distortions7().isEmpty() ? 0f
                : NoteDistortion.strengthAt(l.distortions7(), beat, NoteDistortion.NOTE_BASE);
            boolean tear = intensity > 0.001f, bends = bend > 0.001f;
            if (!tear && !bends) continue;
            if (alone.length <= aloneCount) {
                int n = 2 * aloneCount + 4;
                alone = Arrays.copyOf(alone, n);
                seeds = Arrays.copyOf(seeds, n);
                leads = Arrays.copyOf(leads, n);
                looks = Arrays.copyOf(looks, n * LOOK);
            }
            int first = fxSame[j]; // the same lists: alone at the same beats, with the same look
            leads[aloneCount] = first != i && first < count && slot[first] > 0 ? slot[first] - 1 : aloneCount;
            int o = aloneCount * LOOK;
            seeds[aloneCount] = tear ? GlitchCapture.seed(i, g.step(beat, reduce ? 0.5f : 1f),
                Float.floatToIntBits(g.from())) : 0;
            looks[o] = tear ? intensity : 0f;
            looks[o + 1] = tear ? g.split() : 0f;
            looks[o + 2] = tear ? g.slice() : 0f;
            looks[o + 3] = tear && !reduce ? g.flicker() : 0f;
            looks[o + 4] = bends ? bend : 0f;
            alone[aloneCount++] = i;
            slot[i] = aloneCount;
        }
    }

    /**
     * Notes the lanes of {@code c} with afterimages, glitches or distortions (and for each the first with the same
     * glitches and distortions), and those with afterimages.
     */
    private void scan(Chart c) {
        chart = c;
        pastSet = false;
        fxCount = trailCount = 0;
        Lane[] lanes = c != null ? c.lanes() : new Lane[0];
        Map<List<Object>, Integer> firsts = new HashMap<>();
        for (int i = 0; i < lanes.length; i++) {
            if (!lanes[i].hasFx7()) continue;
            if (fxLanes.length <= fxCount) {
                fxLanes = Arrays.copyOf(fxLanes, 2 * fxCount + 4);
                fxSame = Arrays.copyOf(fxSame, fxLanes.length);
            }
            Lane l = lanes[i];
            Integer first = firsts.putIfAbsent(Arrays.asList(l.glitches7(), l.distortions7()), i);
            fxSame[fxCount] = first != null ? first : i;
            fxLanes[fxCount++] = i;
            if (lanes[i].trails7().isEmpty()) continue;
            if (trailLanes.length <= trailCount) trailLanes = Arrays.copyOf(trailLanes, 2 * trailCount + 4);
            trailLanes[trailCount++] = i;
        }
    }

    /** @return true when lane i is drawn alone this frame ({@link #plan}): it glitches or bends */
    boolean alone(int i) {
        return i < slot.length && slot[i] > 0;
    }

    /** @return how many lanes are drawn alone this frame */
    int aloneCount() {
        return aloneCount;
    }

    /** @return the index of the k-th lane drawn alone this frame */
    int aloneLane(int k) {
        return alone[k];
    }

    /**
     * @return which of this frame's lanes drawn alone leads the k-th (k itself, or an earlier one): lanes with the same
     *         glitches and distortions are one picture, torn and bent as their first one is (its seed, about their
     *         middle), as the two bars of a cross
     */
    int lead(int k) {
        return leads[k];
    }

    /** @return how many lanes of the chart have afterimages */
    int trailCount() {
        return trailCount;
    }

    /** @return the index of the t-th lane with afterimages */
    int trailLane(int t) {
        return trailLanes[t];
    }

    /**
     * @return lane i as it was at beat {@code s}: a layout of the chart brought to {@code s} for that lane alone
     *         ({@link LaneLayout#updateLane}; its other lanes are not), at the key size of {@code lay}
     */
    LaneLayout past(LaneLayout lay, int i, float s) {
        if (!pastSet) {
            past.setLanes(chart);
            pastSet = true;
        }
        past.setKeyScale(lay.keyScale());
        past.updateLane(s, Field.x(LaneLayout.VIEW_LEFT), Field.x(LaneLayout.VIEW_RIGHT), Field.kx(), i);
        return past;
    }

    // ------------------------------------------------------------------ the layer

    /**
     * Readies the layer for this frame's lanes drawn alone: what is bound (the frame buffer, the viewport, the
     * scissor test) is noted and the layer made the size of the viewport.
     *
     * @return false when there is no layer (its shader did not compile): those lanes are drawn with the rest
     */
    boolean open() {
        if (failed) return false;
        try {
            if (shader == null) {
                ShaderProgram p = new ShaderProgram(VERTEX, FRAGMENT);
                if (!p.isCompiled()) {
                    if (Gdx.app != null) Gdx.app.error("LaneFx", p.getLog());
                    p.dispose();
                    failed = true;
                    return false;
                }
                shader = p;
                quad = new Mesh(false, 4, 0, new VertexAttribute(Usage.Position, 2, ShaderProgram.POSITION_ATTRIBUTE));
            }
            GL20 gl = Gdx.gl;
            ints.clear();
            gl.glGetIntegerv(GL20.GL_FRAMEBUFFER_BINDING, ints);
            bound = ints.get(0);
            ints.clear();
            gl.glGetIntegerv(GL20.GL_VIEWPORT, ints);
            vx = ints.get(0);
            vy = ints.get(1);
            vw = ints.get(2);
            vh = ints.get(3);
            if (vw <= 0 || vh <= 0) return false;
            scissor = gl.glIsEnabled(GL20.GL_SCISSOR_TEST);
            if (layer == null || layer.getWidth() != vw || layer.getHeight() != vh) {
                if (layer != null) layer.dispose();
                layer = null;
                layer = new FrameBuffer(Pixmap.Format.RGBA8888, vw, vh, false);
                layer.getColorBufferTexture().setFilter(Texture.TextureFilter.Nearest, Texture.TextureFilter.Nearest);
            }
            return true;
        } catch (RuntimeException ex) {
            failed = true;
            if (Gdx.app != null) Gdx.app.error("LaneFx", "lanes drawn without glitches and distortions", ex);
            dispose();
            return false;
        }
    }

    /** @return the viewport's width in pixels ({@link #open}) */
    int viewW() {
        return vw;
    }

    /** @return the viewport's height in pixels ({@link #open}) */
    int viewH() {
        return vh;
    }

    /**
     * Starts drawing a lane alone ({@link #open} first): into the layer, cleared, its colours as the screen would
     * take them and its opacity adding up, so that {@link #out} puts it on as it would have been drawn.
     */
    void in() {
        GL20 gl = Gdx.gl;
        if (scissor) gl.glDisable(GL20.GL_SCISSOR_TEST);
        gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, layer.getFramebufferHandle());
        gl.glViewport(0, 0, vw, vh);
        gl.glClearColor(0f, 0f, 0f, 0f);
        gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
        gl.glBlendFuncSeparate(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA, GL20.GL_ONE,
            GL20.GL_ONE_MINUS_SRC_ALPHA);
    }

    /**
     * Ends {@link #in}: what was bound is bound again and the layer put on it as the k-th lane drawn alone glitches
     * and bends, over {@code box} (left, bottom, right, top; pixels of the viewport), where it shows, and as far round
     * it as its look moves it. Blending is left as {@link View3D} has it.
     */
    void out(int k, float[] box) {
        GL20 gl = Gdx.gl;
        gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, bound);
        gl.glViewport(vx, vy, vw, vh);
        if (scissor) gl.glEnable(GL20.GL_SCISSOR_TEST);
        float u = (float) Math.sqrt(vw / 1920.0 * (vh / 1200.0)); // a reference unit, pixels
        int o = k * LOOK;
        float intensity = looks[o], split = looks[o + 1], slice = looks[o + 2], flicker = looks[o + 3];
        float bend = looks[o + 4];
        float alpha = 1f, shift = 0f, splitA = 0f;
        int n = 0;
        if (intensity > 0f) { // as GlitchCapture.replay draws a key
            rng = seeds[k] != 0 ? seeds[k] : 0x6D2B79F5;
            if (flicker > 0f && next() < GlitchCapture.FLICKER_CHANCE * intensity * flicker) {
                alpha = GlitchCapture.FLICKER_DIM;
            }
            n = strips(box[1], box[3], u, intensity, slice);
            if (split > 0f && alpha == 1f) {
                shift = (2f + 10f * intensity) * split * u;
                splitA = Math.min(1f, (0.35f + 0.45f * intensity) * Math.min(1f, split));
            }
        }
        // how far the look may move what is in the box: its strips, its split and the wobble (at most 12.5 units)
        float reach = (intensity > 0f ? (4f + 40f * intensity * slice) * u : 0f) + shift + 12.5f * bend * u + 2f;
        float x0 = Math.max(0f, box[0] - reach), x1 = Math.min(vw, box[2] + reach);
        float y0 = Math.max(0f, box[1] - reach), y1 = Math.min(vh, box[3] + reach);
        if (x0 < x1 && y0 < y1) {
            float[] c = corners;
            c[0] = c[6] = 2f * x0 / vw - 1f;
            c[2] = c[4] = 2f * x1 / vw - 1f;
            c[1] = c[3] = 2f * y0 / vh - 1f;
            c[5] = c[7] = 2f * y1 / vh - 1f;
            quad.setVertices(c);
            gl.glBlendFunc(GL20.GL_ONE, GL20.GL_ONE_MINUS_SRC_ALPHA); // the layer's colours are times their opacity
            layer.getColorBufferTexture().bind(0);
            ShaderProgram p = shader;
            p.bind();
            int at = p.fetchUniformLocation("u_tex", false);
            if (at >= 0) p.setUniformi(at, 0);
            set(p, "u_view", vx, vy, vw, vh);
            at = p.fetchUniformLocation("u_strips[0]", false);
            if (at >= 0) p.setUniform4fv(at, strips, 0, 4 * MAX_STRIPS);
            set(p, "u_k", shift, splitA, alpha, bend);
            set(p, "u_w", 0.5f * (box[0] + box[2]), 0.5f * (box[1] + box[3]), u, wobbleT);
            set(p, "u_n", n, 0f, 0f, 0f);
            quad.render(p, GL20.GL_TRIANGLE_FAN);
        }
        gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
    }

    private static void set(ShaderProgram p, String name, float x, float y, float z, float w) {
        int at = p.fetchUniformLocation(name, false);
        if (at >= 0) p.setUniformf(at, x, y, z, w);
    }

    /**
     * Cuts the rows {@code lo..hi} (pixels) into strips as {@link GlitchCapture} cuts a key's height, its sizes in
     * reference units of {@code u} pixels, and keeps the moving ones in {@link #strips} (bottom, top, shift).
     *
     * @return how many moving strips
     */
    private int strips(float lo, float hi, float u, float intensity, float slice) {
        float h = (hi - lo) / u;
        if (!(h > 0f) || !(slice > 0f)) return 0;
        float maxBand = Math.max(3f, Math.min(h / 3f, Math.max(24f, h / 10f)));
        float chance = Math.min(1f, (0.25f + 0.6f * intensity) * slice);
        float reach = 1f + 40f * intensity * slice;
        int n = 0, made = 0;
        boolean still = false; // the last strip made was still (GlitchCapture merges still neighbours)
        for (float y = 0f; y < h && made < MAX_STRIPS - 1; ) {
            float band = 2f + next() * (maxBand - 2f);
            float dx = 0f;
            if (next() < chance) dx = (next() < 0.5f ? -1f : 1f) * (3f + next() * reach);
            if (dx != 0f || made == 0 || !still) made++;
            still = dx == 0f;
            if (dx != 0f) {
                int o = 4 * n++;
                strips[o] = lo + y * u;
                strips[o + 1] = lo + (y + band) * u;
                strips[o + 2] = dx * u;
            }
            y += band;
        }
        return n;
    }

    /** @return a pseudo-random float in [0, 1) (xorshift, as {@link GlitchCapture}'s) */
    private float next() {
        int x = rng;
        x ^= x << 13;
        x ^= x >>> 17;
        x ^= x << 5;
        rng = x;
        return (x >>> 8) * (1f / (1 << 24));
    }

    @Override
    public void dispose() {
        if (shader != null) shader.dispose();
        if (quad != null) quad.dispose();
        if (layer != null) layer.dispose();
        shader = null;
        quad = null;
        layer = null;
    }

    private static final String VERTEX = "attribute vec2 a_position;\n"
        + "void main() {\n"
        + "    gl_Position = vec4(a_position, 0.0, 1.0);\n"
        + "}\n";

    /** The layer put on: wobbled, torn, split into red and blue under it ({@link #out}). */
    private static final String FRAGMENT = "#ifdef GL_ES\n"
        + "#ifdef GL_FRAGMENT_PRECISION_HIGH\n"
        + "precision highp float;\n"
        + "#else\n"
        + "precision mediump float;\n"
        + "#endif\n"
        + "#endif\n"
        + "uniform sampler2D u_tex;\n"
        + "uniform vec4 u_view;\n"                        // the viewport: x, y, width, height (pixels)
        + "uniform vec4 u_strips[" + MAX_STRIPS + "];\n"  // the moving strips: bottom, top, shift (pixels)
        + "uniform vec4 u_n;\n"                           // how many
        + "uniform vec4 u_k;\n"                           // the split's shift and opacity, the lane's, the bend
        + "uniform vec4 u_w;\n"                           // the wobble's middle (pixels), a unit (pixels), its second
        + "const float OM = " + (float) (2.0 * Math.PI / VeilRenderer.LOOP_SEC) + ";\n"
        + "vec4 at(vec2 q) {\n"
        + "    if (q.x < 0.0 || q.y < 0.0 || q.x > u_view.z || q.y > u_view.w) return vec4(0.0);\n"
        + "    return texture2D(u_tex, q / u_view.zw);\n"
        + "}\n"
        + "void main() {\n"
        + "    vec2 p = gl_FragCoord.xy - u_view.xy;\n"
        + "    if (u_k.w > 0.0) {\n"                      // VeilRenderer.wobbleX and wobbleY: what shows here moved
        + "        vec2 l = (p - u_w.xy) / u_w.z;\n"
        + "        float t = OM * u_w.w;\n"
        + "        float wx = 9.0 * sin(l.y / 47.0 + 1.7 + t) + 3.5 * sin((l.x + l.y) / 29.0 + 0.4 - 2.0 * t);\n"
        + "        float wy = 9.0 * sin(l.x / 53.0 + 0.6 - t) + 3.5 * sin((l.x - l.y) / 31.0 + 2.1 + 2.0 * t);\n"
        + "        p += vec2(wx, wy) * (u_k.w * u_w.z);\n"
        + "    }\n"
        + "    float dx = 0.0;\n"
        + "    for (int i = 0; i < " + MAX_STRIPS + "; i++) {\n"
        + "        if (float(i) >= u_n.x) break;\n"
        + "        vec4 s = u_strips[i];\n"
        + "        if (p.y >= s.x && p.y < s.y) dx = s.z;\n"
        + "    }\n"
        + "    vec2 q = p - vec2(dx, 0.0);\n"
        + "    vec4 c = vec4(0.0);\n"
        + "    if (u_k.y > 0.0) {\n"                      // red to the left, blue to the right over it
        + "        vec4 r = at(q + vec2(u_k.x, 0.0));\n"
        + "        vec4 b = at(q - vec2(u_k.x, 0.0));\n"
        + "        c = vec4(vec3(1.0, 0.18, 0.32) * r.a, r.a) * u_k.y;\n"
        + "        vec4 bb = vec4(vec3(0.25, 0.55, 1.0) * b.a, b.a) * u_k.y;\n"
        + "        c = bb + c * (1.0 - bb.a);\n"
        + "    }\n"
        + "    vec4 m = at(q) * u_k.z;\n"
        + "    gl_FragColor = m + c * (1.0 - m.a);\n"
        + "}\n";
}
