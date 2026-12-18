package org.kelvinizer.gameplay;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.graphics.glutils.GLOnlyTextureData;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.utils.BufferUtils;
import com.badlogic.gdx.utils.Disposable;
import org.kelvinizer.elements.Veil;
import org.kelvinizer.ui.Draw;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/**
 * 水帘的画法：读已经画好的画面，用着色器把它下面的东西模糊、加上软边和落下的细水纹；水帘只是画面，从不影响判定。
 * 贵的部分先在半分辨率的缓冲里算好再贴上去，模糊先缩到八分之一分辨率用两遍高斯做好，水的晃动和软边也在八分之一分辨率里先算。
 * 有水帘时整帧先画到一块和窗口一样大的缓冲里，最后一次贴到屏幕上，水帘都从那里读，不管有几块都不复制屏幕。同一帧的几块水帘叠在
 * 一块半分辨率的缓冲里，整帧只缩小一次，最后贴到屏幕时和整帧一起合成，后一块模糊的是前面几块叠在缩小的画面上的样子。
 * （这个类原来也画漩涡和被漩涡判成无效的手指；漩涡在 2026-12-12 去掉了，着色器里漩涡的几种模式留着没用。）
 *
 * <p>Draws the curtains (水帘, CHART_FORMAT §6.1): each reads the frame under it (from the scene buffer, see below) and
 * lays over it a blurred copy with a soft edge and thin streaks of water falling through it, judgement lines, hit
 * effects and HUD included; it has no skin, outline or glitch and never blocks a touch. Shapes stretch with the field
 * like every other chart event: the centre maps through {@link Field#x} / {@link Field#y} and the outline is authored
 * in the reference frame and multiplied by {@link Field#kx()} and {@link Field#ky()} separately (Kelvin 2026-11-04).
 * A curtain is worked out whole at half resolution first ({@link #prePass}, Kelvin 2026-12-06: the frame rate dropped
 * under curtains) and laid over the frame as it is; its blur is a Gaussian at eighth resolution and its wobble and
 * edge an eighth-resolution field ({@link #curtainBelow}). While a curtain shows, the frame is drawn into a buffer the
 * size of the window ({@link #sceneBegin}) and shown once at the end ({@link #sceneEnd}); the curtains read it there,
 * so however many there are the window is never copied. The curtains of a frame are stacked in one half-resolution
 * buffer: the frame is brought down once for all of them and they are laid over it as the frame goes onto the window,
 * in the same pass. The copy ({@code glCopyTexSubImage2D}) is left only for when those buffers cannot be made. No
 * allocation per frame (the buffers are made again only when the viewport size changes).
 * <p>The class used to draw the veils (漩涡) and the glitch mark of a finger a veil made invalid too; veils were
 * removed on 2026-12-12 with their passes, the mark and its shader. The veil modes (0 to 4) of {@code VEIL_FRAGMENT}
 * are still in the shader text but no longer drawn.
 */
public final class VeilRenderer implements Disposable {
    /** Seconds of one loop of the veil's own motion. */
    public static final float LOOP_SEC = 6f;
    /** Angular speed of that loop (rad/s). */
    private static final float OM = (float) (2.0 * Math.PI / LOOP_SEC);

    private static final String VERTEX = "attribute vec4 a_position;\n"
        + "attribute vec4 a_color;\n"
        + "attribute vec2 a_texCoord0;\n"
        + "uniform mat4 u_projTrans;\n"
        + "varying vec4 v_color;\n"
        + "varying vec2 v_texCoords;\n"
        + "void main() {\n"
        + "    v_color = a_color;\n"
        + "    v_color.a = v_color.a * (255.0 / 254.0);\n"
        + "    v_texCoords = a_texCoord0;\n"
        + "    gl_Position = u_projTrans * a_position;\n"
        + "}\n";

    private static final String HEAD = "#ifdef GL_ES\n"
        + "#ifdef GL_FRAGMENT_PRECISION_HIGH\n"
        + "precision highp float;\n"
        + "#else\n"
        + "precision mediump float;\n"
        + "#endif\n"
        + "#define LOWP lowp\n"
        + "#else\n"
        + "#define LOWP\n"
        + "#endif\n"
        + "varying LOWP vec4 v_color;\n"
        + "varying vec2 v_texCoords;\n"
        + "uniform sampler2D u_texture;\n"
        // capture: viewport x, y, 1/width, 1/height; the copied rectangle (window px) samples are clamped to
        + "uniform vec4 u_cap;\n"
        + "uniform vec4 u_rect;\n"
        // 1 when drawing into the scratch buffer (see Scene): where the pass would discard it writes the picture as
        // it was instead, so the patch copied back is whole
        + "uniform float u_opq;\n"
        + "vec3 cap(vec2 w) {\n"
        + "    return texture2D(u_texture, (clamp(w, u_rect.xy, u_rect.zw) - u_cap.xy) * u_cap.zw).rgb;\n"
        + "}\n";

    /** The veil: mode 0 draws it over the copy, 1 / 2 pass sprites only outside / inside it (the HUD clip). */
    private static final String VEIL_FRAGMENT = HEAD
        + "uniform vec4 u_win;\n"   // window px of world (0, 0); world units per px x, y
        + "uniform vec4 u_xf;\n"    // centre (world), 1 / scale, scale
        + "uniform vec4 u_an;\n"    // world units per reference unit: x, y (the field's stretch)
        + "uniform vec4 u_rot;\n"   // cos, sin of the turn; px per world unit x, y
        + "uniform vec4 u_shape;\n" // 0 circle / 1 polygon, radius, points, opacity
        + "uniform vec4 u_pts[9];\n"
        + "uniform vec4 u_anim;\n"  // t (s), distortion, mode, glitch seed
        + "uniform vec4 u_gl;\n"    // glitch: slide chance, reach, colour split, dim chance
        + "uniform vec4 u_keep;\n"  // judgement line strokes: lower y, half, upper y, half (world)
        + "uniform vec4 u_keepX;\n" // their window left, right (world)
        + "uniform vec4 u_blur;\n"  // curtain: blur (reference units), the field's wobble range (units)
        // the half-resolution pre-pass (modes 4 and 5): what it drew, and window px of its fragments
        + "uniform sampler2D u_pat;\n"
        + "uniform vec4 u_sm;\n"   // window px of fragment (0, 0); window px per fragment x, y
        // the curtain's field (mode 6): what it drew; window px of its (0, 0), 1 / its size in window px
        + "uniform sampler2D u_fld;\n"
        + "uniform vec4 u_fs;\n"
        + "const float OM = 1.0471976;\n"
        + "const vec3 FILL = vec3(0.0549, 0.1725, 0.5490);\n"
        + "const vec3 LINE = vec3(0.3843, 0.6667, 0.9569);\n"
        + "const vec3 EDGE = vec3(0.5020, 0.7608, 0.9804);\n"
        + "vec2 toLocal(vec2 world) {\n"
        // turn the offset back (rigid), then undo the field's stretch: the outline is stretched, then turned
        + "    vec2 d = world - u_xf.xy;\n"
        + "    vec2 r = vec2(u_rot.x * d.x + u_rot.y * d.y, u_rot.x * d.y - u_rot.y * d.x);\n"
        + "    return r / u_an.xy;\n"
        + "}\n"
        + "vec2 wobble(vec2 p, float t) {\n"
        + "    return vec2(9.0 * sin(p.y / 47.0 + 1.7 + OM * t) + 3.5 * sin((p.x + p.y) / 29.0 + 0.4 - 2.0 * OM * t),\n"
        + "        9.0 * sin(p.x / 53.0 + 0.6 - OM * t) + 3.5 * sin((p.x - p.y) / 31.0 + 2.1 + 2.0 * OM * t));\n"
        + "}\n"
        + "void edge(vec2 p, vec2 a, vec2 b, inout float d, inout float s) {\n"
        + "    vec2 e = b - a;\n"
        + "    vec2 w = p - a;\n"
        + "    float h = clamp(dot(w, e) / max(dot(e, e), 1e-6), 0.0, 1.0);\n"
        + "    d = min(d, length(w - e * h));\n"
        + "    if ((a.y > p.y) != (b.y > p.y) && p.x < e.x * (p.y - a.y) / e.y + a.x) s = -s;\n"
        + "}\n"
        // signed distance to the outline in reference units, positive inside (even-odd)
        + "float shapeSdf(vec2 p) {\n"
        + "    if (u_shape.x < 0.5) return u_shape.y - length(p);\n"
        + "    float d = 1e9;\n"
        + "    float s = -1.0;\n"
        + "    int n = int(u_shape.z + 0.5);\n"
        + "    for (int k = 0; k < 8; k++) {\n"
        + "        if (2 * k >= n) break;\n"
        + "        edge(p, u_pts[k].xy, u_pts[k].zw, d, s);\n"
        + "        if (2 * k + 1 >= n) break;\n"
        + "        edge(p, u_pts[k].zw, u_pts[k + 1].xy, d, s);\n"
        + "    }\n"
        + "    return s * d;\n"
        + "}\n"
        + "float caustic(vec2 q, float t) {\n"
        + "    vec2 w = q + vec2(9.0 * sin(q.y / 37.0 + 1.3 + OM * t) + 5.0 * sin((q.x + q.y) / 23.0 - 2.0 * OM * t),\n"
        + "        9.0 * sin(q.x / 41.0 + 0.4 - OM * t) + 5.0 * sin((q.x - q.y) / 29.0 + 2.0 * OM * t));\n"
        + "    vec2 g = floor(w / 72.0);\n"
        + "    float f1 = 1e9;\n"
        + "    float f2 = 1e9;\n"
        + "    for (int i = -1; i <= 1; i++) {\n"
        + "        for (int j = -1; j <= 1; j++) {\n"
        + "            vec2 c = g + vec2(float(i), float(j));\n"
        + "            vec2 h = fract(sin(vec2(dot(c, vec2(127.1, 311.7)), dot(c, vec2(269.5, 183.3))))\n"
        + "                * 43758.5453);\n"
        + "            float d = length(w - (c + 0.15 + 0.7 * h) * 72.0);\n"
        + "            if (d < f1) { f2 = f1; f1 = d; } else if (d < f2) { f2 = d; }\n"
        + "        }\n"
        + "    }\n"
        + "    float e = (f2 - f1) / 3.2;\n"
        + "    float v = 0.55 + 0.45 * (0.5 + 0.5 * sin(q.x / 90.0 + 2.0 * sin(q.y / 130.0) + OM * t));\n"
        + "    return clamp(exp(-e * e) * v, 0.0, 1.0);\n"
        + "}\n"
        + "vec2 causticWarp(vec2 q, float t) {\n"
        + "    return 6.5 * vec2(sin(q.y / 21.0 + 1.7 * sin(q.x / 47.0) + 2.0 * OM * t)\n"
        + "        + 0.5 * sin((q.x + q.y) / 17.0 - 3.0 * OM * t),\n"
        + "        sin(q.x / 27.0 + 1.3 * sin(q.y / 39.0) - 2.0 * OM * t)\n"
        + "        + 0.5 * sin((q.x - q.y) / 19.0 + 3.0 * OM * t));\n"
        + "}\n"
        // the veil at a world point: signed distance, pattern and where the water bends the view to (window px)
        + "float field(vec2 world, float t, out float pat, out vec2 off) {\n"
        + "    float ds = u_anim.y;\n"
        + "    vec2 p = toLocal(world);\n"
        + "    p += ds * wobble(p, t);\n"
        + "    float sdf = shapeSdf(p);\n"
        + "    vec2 o;\n"
        + "    if (u_shape.x < 0.5) {\n"
        + "        float r = length(p) + 1e-3;\n"
        + "        float x = r - 15.0 - 15.0 * t;\n"
        + "        float f = clamp((r - 8.0) / 18.0, 0.0, 1.0) * clamp((u_shape.y - r - 5.0) / 20.0, 0.0, 1.0);\n"
        + "        float c = cos(3.14159265 * x / 30.0);\n"
        + "        pat = pow(c * c, 10.0) * f * 0.532;\n"
        + "        o = 6.5 * sin(6.2831853 * x / 30.0) * f * p / r;\n"
        + "    } else {\n"
        + "        vec2 q = p + 100.0;\n"
        + "        pat = caustic(q, t) * 0.46;\n"
        + "        o = causticWarp(q, t);\n"
        + "    }\n"
        + "    o *= ds;\n"
        // next to a judgement line the view bends less (|o| stays under 14 ds), never as far as the line: no ghost
        // of it in the water
        + "    if (world.x >= u_keepX.x && world.x <= u_keepX.y) {\n"
        + "        float d = min(abs(world.y - u_keep.x) - u_keep.y, abs(world.y - u_keep.z) - u_keep.w);\n"
        + "        o *= clamp((d - 1.0) / (1.0 + 14.0 * ds * u_xf.w), 0.0, 1.0);\n"
        + "    }\n"
        + "    off = vec2(u_rot.x * o.x - u_rot.y * o.y, u_rot.y * o.x + u_rot.x * o.y) * u_xf.w * u_rot.zw;\n"
        + "    return sdf;\n"
        + "}\n"
        // the water skin as one premultiplied layer: fill, pattern, inner glow, crisp outline
        // the same at full resolution, the pattern, the bend and the signed distance (window px, -4..60, in alpha) read
        // back from the pre-pass (mode 4); within a few px of the outline the distance is worked out here again, so the
        // edge stays exact (Kelvin 2026-12-06: the outline and wobble per pixel cost Mate 9 its frame rate)
        + "float fieldHalf(vec2 frag, vec2 world, float t, out float pat, out vec2 off) {\n"
        + "    vec4 h = texture2D(u_pat, (clamp(frag, u_rect.xy, u_rect.zw) - u_cap.xy) * u_cap.zw);\n"
        + "    pat = h.b;\n"
        + "    off = (h.rg - 0.5) * 96.0;\n"
        + "    float sp = h.a * 64.0 - 4.0;\n"
        + "    if (sp > -3.0 && sp < 4.0) {\n"
        + "        vec2 p = toLocal(world);\n"
        + "        p += u_anim.y * wobble(p, t);\n"
        + "        return shapeSdf(p);\n"
        + "    }\n"
        + "    return sp / (u_xf.w * sqrt(abs(u_rot.z * u_rot.w)));\n"
        + "}\n"
        + "vec4 layers(float sdf, float pat, float cov, vec3 under, float pxs) {\n"
        + "    float nm = clamp((dot(under, vec3(85.0)) - 62.0) / 55.0, 0.0, 1.0);\n"
        + "    vec3 c = vec3(0.0);\n"
        + "    float al = 0.0;\n"
        + "    float a = 0.55 * cov * (1.0 - 0.8 * nm);\n"
        + "    c = c * (1.0 - a) + FILL * a; al = al * (1.0 - a) + a;\n"
        + "    a = pat * cov * (1.0 - 0.5 * nm);\n"
        + "    c = c * (1.0 - a) + LINE * a; al = al * (1.0 - a) + a;\n"
        + "    a = 0.16 * exp(-max(sdf, 0.0) / 22.0) * cov;\n"
        + "    c = c * (1.0 - a) + EDGE * a; al = al * (1.0 - a) + a;\n"
        + "    a = clamp(1.6 - abs(sdf * pxs - 1.0), 0.0, 1.0) * 0.8 * cov;\n"
        + "    c = c * (1.0 - a) + EDGE * a; al = al * (1.0 - a) + a;\n"
        + "    return vec4(c, al);\n"
        + "}\n"
        + "vec4 skinAt(vec2 frag, vec2 world, float t, float pxs) {\n"
        + "    float pat;\n"
        + "    vec2 off;\n"
        + "    float sdf = fieldHalf(frag, world, t, pat, off);\n"
        + "    float cov = clamp(sdf * pxs + 0.5, 0.0, 1.0) * u_shape.w;\n"
        + "    return layers(sdf, pat, cov, cap(frag + off), pxs);\n"
        + "}\n"
        + "float rnd(float row, float k) {\n"
        + "    return fract(sin(row * 12.9898 + u_anim.w * 78.233 + k * 37.719) * 43758.5453);\n"
        + "}\n"
        + "float hash(vec2 q) {\n"
        + "    return fract(sin(dot(q, vec2(12.9898, 78.233))) * 43758.5453);\n"
        + "}\n"
        // the curtain's blur: the picture blurred beforehand at eighth resolution ({@link #curtainBelow}, on u_pat),
        // read once; under 3 px it fades in from the plain picture, so a curtain whose blur grows from 0 starts sharp
        + "vec3 blurAt(vec2 c) {\n"
        + "    float r = u_blur.x * u_xf.w * sqrt(abs(u_rot.z * u_rot.w));\n"
        + "    if (r < 0.25) return cap(c);\n"
        + "    vec3 s = texture2D(u_pat, (clamp(c, u_rect.xy, u_rect.zw) - u_fs.xy) * u_fs.zw).rgb;\n"
        + "    if (r >= 3.0) return s;\n"
        + "    return mix(cap(c), s, r / 3.0);\n"
        + "}\n"
        // the curtain (mode 5, worked out whole at half resolution and laid over the frame): what is under it
        // blurred, soft edge, thin streaks of water falling through it; the wobble and the edge come from the
        // eighth-resolution field (mode 6, on u_fld: both change slowly across the screen).
        // The pattern falls 160 units a second and repeats every 240, so the 6 s loop joins up
        + "vec4 curtain(vec2 frag, vec2 world, float t) {\n"
        + "    float pxs = u_xf.w * sqrt(abs(u_rot.z * u_rot.w));\n"
        + "    vec4 f = texture2D(u_fld, (frag - u_fs.xy) * u_fs.zw);\n"
        + "    float cov = f.z * u_shape.w;\n"
        + "    if (cov < 0.002) return vec4(0.0);\n"
        + "    vec2 p = toLocal(world) + (f.xy - 0.5) * (2.0 * u_blur.y);\n"
        + "    vec2 q = vec2(p.x, p.y + 160.0 * t);\n"
        + "    float col = floor(q.x / 9.0);\n"
        + "    float h1 = hash(vec2(col, 1.7));\n"
        + "    vec2 c = frag + vec2(2.5 * sin(q.y / 23.0 + col * 1.7) * pxs, 0.0);\n"
        + "    vec3 b = mix(blurAt(c), vec3(0.10, 0.30, 0.42), 0.14) * 1.05;\n"
        // no streak in half the columns, nor away from a column's middle: the rest is skipped there
        + "    float mid = abs(fract(q.x / 9.0) - 0.5);\n"
        + "    if (h1 < 0.5 || mid >= 0.37) return vec4(b, cov);\n"
        + "    float h2 = hash(vec2(col, 5.3));\n"
        + "    float y = fract((q.y + h2 * 240.0) / 240.0);\n"
        + "    float line = smoothstep(0.12 + 0.25 * h1, 0.0, mid);\n"
        + "    float s = line * smoothstep(0.0, 0.12, y) * smoothstep(0.95, 0.4, y) * step(0.5, h1);\n"
        + "    b = mix(b, vec3(0.86, 0.95, 1.0), 0.22 * s);\n"
        + "    return vec4(b, cov);\n"
        + "}\n"
        + "void main() {\n"
        + "    vec2 frag = u_sm.xy + gl_FragCoord.xy * u_sm.zw;\n"
        + "    vec2 world = (frag - u_win.xy) * u_win.zw;\n"
        + "    float t = u_anim.x;\n"
        // the curtain's field (mode 6, eighth resolution): the wobble, ±u_blur.y units, and the soft edge
        + "    if (u_anim.z > 5.5) {\n"
        + "        vec2 p = toLocal(world);\n"
        + "        vec2 o = u_anim.y * wobble(p, t);\n"
        + "        float e = smoothstep(-6.0, 22.0, shapeSdf(p + o));\n"
        + "        gl_FragColor = vec4(clamp(o / (2.0 * u_blur.y) + 0.5, 0.0, 1.0), e, 1.0);\n"
        + "        return;\n"
        + "    }\n"
        + "    if (u_anim.z > 4.5) {\n"
        + "        gl_FragColor = curtain(frag, world, t);\n"
        + "        return;\n"
        + "    }\n"
        + "    if (u_anim.z > 3.5) {\n"
        // well outside the outline (4 px) nothing shows: skip the pattern
        + "        vec2 hq = toLocal(world);\n"
        + "        hq += u_anim.y * wobble(hq, t);\n"
        + "        if (shapeSdf(hq) * u_xf.w * sqrt(abs(u_rot.z * u_rot.w)) < -4.0) {\n"
        + "            gl_FragColor = vec4(0.5, 0.5, 0.0, 0.0);\n"
        + "            return;\n"
        + "        }\n"
        + "        float hp;\n"
        + "        vec2 ho;\n"
        + "        float hs = field(world, t, hp, ho) * u_xf.w * sqrt(abs(u_rot.z * u_rot.w));\n"
        + "        gl_FragColor = vec4(clamp(ho / 96.0 + 0.5, 0.0, 1.0), hp, clamp((hs + 4.0) / 64.0, 0.0, 1.0));\n"
        + "        return;\n"
        + "    }\n"
        + "    if (u_anim.z > 0.5) {\n"
        + "        vec2 p = toLocal(world);\n"
        + "        p += u_anim.y * wobble(p, t);\n"
        + "        if ((shapeSdf(p) >= 0.0) != (u_anim.z > 1.5)) discard;\n"
        + "        gl_FragColor = v_color * texture2D(u_texture, v_texCoords);\n"
        + "        return;\n"
        + "    }\n"
        + "    if (world.x >= u_keepX.x && world.x <= u_keepX.y\n"
        + "        && (abs(world.y - u_keep.x) <= u_keep.y || abs(world.y - u_keep.z) <= u_keep.w)) {\n"
        + "        if (u_opq > 0.5) { gl_FragColor = vec4(cap(frag), 1.0); return; }\n"
        + "        discard;\n"
        + "    }\n"
        + "    float pxs = u_xf.w * sqrt(abs(u_rot.z * u_rot.w));\n"
        + "    float pat;\n"
        + "    vec2 off;\n"
        + "    float sdf = fieldHalf(frag, world, t, pat, off);\n"
        + "    float cov = clamp(sdf * pxs + 0.5, 0.0, 1.0) * u_shape.w;\n"
        // outside the outline nothing of the skin shows (every layer is times cov): the picture stays as it is
        + "    if (cov <= 0.0 && u_gl.x + u_gl.z + u_gl.w <= 0.0) {\n"
        + "        if (u_opq > 0.5) { gl_FragColor = vec4(cap(frag), 1.0); return; }\n"
        + "        discard;\n"
        + "    }\n"
        + "    vec3 under = cap(frag + off);\n"
        // fully inside, the picture as it is does not show: not read
        + "    vec3 reg = cov >= 1.0 ? under : mix(cap(frag), under, cov);\n"
        + "    if (u_gl.x + u_gl.z + u_gl.w <= 0.0) {\n"
        + "        vec4 s = layers(sdf, pat, cov, under, pxs);\n"
        + "        if (cov <= 0.0 && s.a < 0.002) {\n"
        + "            if (u_opq > 0.5) { gl_FragColor = vec4(reg, 1.0); return; }\n"
        + "            discard;\n"
        + "        }\n"
        + "        gl_FragColor = vec4(reg * (1.0 - s.a) + s.rgb, 1.0);\n"
        + "        return;\n"
        + "    }\n"
        // glitch: rows of the skin slide sideways and dim, red and blue part; what is under stays steady
        + "    float ry = (world.y - u_xf.y) * u_xf.z;\n"
        + "    float blk = floor(ry / 32.0);\n"
        + "    float m = 1.0 + floor(rnd(blk, 0.0) * 4.0);\n"
        + "    float row = blk * 4.0 + floor(fract(ry / 32.0) * m);\n"
        + "    float sh = 0.0;\n"
        + "    if (rnd(row, 1.0) < u_gl.x) sh = (rnd(row, 2.0) < 0.5 ? -1.0 : 1.0) * (3.0 + rnd(row, 3.0) * u_gl.y);\n"
        + "    float dim = rnd(row, 4.0) < u_gl.w ? 0.2 : 1.0;\n"
        + "    float sw = sh * u_xf.w;\n"
        + "    float sp = u_gl.z * u_xf.w;\n"
        + "    vec4 sg = skinAt(frag - vec2(sw * u_rot.z, 0.0), world - vec2(sw, 0.0), t, pxs) * dim;\n"
        + "    vec4 sr = sg;\n"
        + "    vec4 sb = sg;\n"
        + "    if (sp > 0.0) {\n"
        + "        sr = skinAt(frag - vec2((sw + sp) * u_rot.z, 0.0), world - vec2(sw + sp, 0.0), t, pxs) * dim;\n"
        + "        sb = skinAt(frag - vec2((sw - sp) * u_rot.z, 0.0), world - vec2(sw - sp, 0.0), t, pxs) * dim;\n"
        + "    }\n"
        + "    if (cov <= 0.0 && max(sg.a, max(sr.a, sb.a)) < 0.002) {\n"
        + "        if (u_opq > 0.5) { gl_FragColor = vec4(reg, 1.0); return; }\n"
        + "        discard;\n"
        + "    }\n"
        + "    gl_FragColor = vec4(reg.r * (1.0 - sr.a) + sr.r, reg.g * (1.0 - sg.a) + sg.g,\n"
        + "        reg.b * (1.0 - sb.a) + sb.b, 1.0);\n"
        + "}\n";

    /**
     * The curtain's blur ({@link #curtainBelow}): mode 0 averages an 8 × 8 block of the copy (16 bilinear reads
     * of 2 × 2), mode 1 is one direction of a Gaussian (15 reads {@code u_step.xy} apart, sigma
     * {@code u_step.z} reads). Every read is clamped to the copied rectangle {@code u_lim} (texture coordinates).
     */
    /**
     * The scene shown on the window with the stacked curtains laid over it in the same pass ({@link #composeEnd}):
     * {@code over} (premultiplied, the viewport at half resolution) over the scene inside the box, as
     * {@link #layHalf} blends it.
     */
    private static final String COMPOSE_FRAGMENT = "#ifdef GL_ES\n"
        + "#ifdef GL_FRAGMENT_PRECISION_HIGH\n"
        + "precision highp float;\n"
        + "#else\n"
        + "precision mediump float;\n"
        + "#endif\n"
        + "#endif\n"
        + "varying vec2 v_texCoords;\n"
        + "uniform sampler2D u_texture;\n"
        + "uniform sampler2D u_over;\n"
        // the box (window px: left, bottom, right, top) and the viewport (x, y, 1 / width, 1 / height)
        + "uniform vec4 u_ob;\n"
        + "uniform vec4 u_om;\n"
        + "void main() {\n"
        + "    vec4 c = texture2D(u_texture, v_texCoords);\n"
        + "    vec2 f = gl_FragCoord.xy;\n"
        + "    if (f.x >= u_ob.x && f.x < u_ob.z && f.y >= u_ob.y && f.y < u_ob.w) {\n"
        + "        vec4 a = texture2D(u_over, (f - u_om.xy) * u_om.zw);\n"
        + "        c = c * (1.0 - a.a) + a;\n"
        + "    }\n"
        + "    gl_FragColor = c;\n"
        + "}\n";

    private static final String BLUR_FRAGMENT = "#ifdef GL_ES\n"
        + "#ifdef GL_FRAGMENT_PRECISION_HIGH\n"
        + "precision highp float;\n"
        + "#else\n"
        + "precision mediump float;\n"
        + "#endif\n"
        + "#endif\n"
        + "varying vec2 v_texCoords;\n"
        + "uniform sampler2D u_texture;\n"
        + "uniform vec4 u_lim;\n"  // texture coordinates the reads are clamped to: min x, y, max x, y
        + "uniform vec4 u_step;\n" // between two reads x, y; sigma in reads; mode
        // mode 2 (stacked curtains): the frame brought down to eighth resolution, the stack is laid over it
        + "uniform sampler2D u_base;\n"
        + "vec3 at(vec2 uv) {\n"
        + "    return texture2D(u_texture, clamp(uv, u_lim.xy, u_lim.zw)).rgb;\n"
        + "}\n"
        + "void main() {\n"
        + "    vec2 uv = v_texCoords;\n"
        + "    vec2 h = u_step.xy;\n"
        + "    if (u_step.w > 1.5) {\n"
        // 4 bilinear reads 1 px off the centre: the 4 × 4 half-resolution pixels of one eighth pixel (premultiplied)
        + "        vec4 a = texture2D(u_texture, clamp(uv + h * vec2(-1.0, -1.0), u_lim.xy, u_lim.zw))\n"
        + "            + texture2D(u_texture, clamp(uv + h * vec2(1.0, -1.0), u_lim.xy, u_lim.zw))\n"
        + "            + texture2D(u_texture, clamp(uv + h * vec2(-1.0, 1.0), u_lim.xy, u_lim.zw))\n"
        + "            + texture2D(u_texture, clamp(uv + h * vec2(1.0, 1.0), u_lim.xy, u_lim.zw));\n"
        + "        a *= 0.25;\n"
        + "        gl_FragColor = vec4(a.rgb + texture2D(u_base, uv).rgb * (1.0 - a.a), 1.0);\n"
        + "        return;\n"
        + "    }\n"
        + "    if (u_step.w < 0.5) {\n"
        + "        vec3 box = vec3(0.0);\n"
        + "        for (int i = 0; i < 4; i++) {\n"
        + "            for (int j = 0; j < 4; j++) {\n"
        + "                box += at(uv + h * vec2(float(2 * i - 3), float(2 * j - 3)));\n"
        + "            }\n"
        + "        }\n"
        + "        gl_FragColor = vec4(box / 16.0, 1.0);\n"
        + "        return;\n"
        + "    }\n"
        + "    vec3 acc = at(uv);\n"
        + "    float ws = 1.0;\n"
        + "    float k = -0.5 / (u_step.z * u_step.z);\n"
        + "    for (int i = 1; i <= 7; i++) {\n"
        + "        float f = float(i);\n"
        + "        float w = exp(k * f * f);\n"
        + "        acc += w * (at(uv + h * f) + at(uv - h * f));\n"
        + "        ws += 2.0 * w;\n"
        + "    }\n"
        + "    gl_FragColor = vec4(acc / ws, 1.0);\n"
        + "}\n";

    // the veil uniforms, in this order
    private static final String[] VEIL_UNIFORMS = {"u_cap", "u_rect", "u_win", "u_xf", "u_rot", "u_shape", "u_pts",
        "u_anim", "u_gl", "u_keep", "u_keepX", "u_blur", "u_an", "u_pat", "u_sm", "u_fld", "u_fs", "u_opq"};
    private static final int CAP = 0, RECT = 1, WIN = 2, XF = 3, ROT = 4, SHAPE = 5, PTS = 6, ANIM = 7, GL = 8,
        KEEP = 9, KEEP_X = 10, BLUR = 11, AN = 12, PAT = 13, SM = 14, FLD = 15, FS = 16, OPQ = 17;

    private final Draw draw;
    private ShaderProgram veilShader;
    private boolean veilFailed;
    private final int[] veilLoc = new int[VEIL_UNIFORMS.length];
    private Texture capture;
    /** The half-resolution pre-pass: a curtain's blurred picture. */
    private FrameBuffer half;
    /**
     * The curtain's picture at eighth resolution (blurred, in the end), the buffer between its two
     * Gaussian passes, and its field (wobble and edge, eighth resolution).
     */
    private FrameBuffer across;
    private FrameBuffer eighth;
    private FrameBuffer field;
    /**
     * The curtains stacked this frame ({@link #prePass}), half resolution, premultiplied, and the frame brought down
     * to eighth resolution once for them ({@link #baseDown}).
     */
    private FrameBuffer acc;
    private FrameBuffer base;
    private final int[] bf = new int[4];
    /** A white pixel: what a pass that reads no texture draws with (binding the frame would make it wait). */
    private Texture blank;
    private final FloatBuffer clearColor = BufferUtils.newFloatBuffer(16);
    private float saveTint;
    private ShaderProgram blurShader;
    private boolean blurFailed;
    private ShaderProgram composeShader;
    private boolean composeFailed;
    private final Matrix4 unitProj = new Matrix4().setToOrtho2D(0f, 0f, 1f, 1f);
    private final Matrix4 noTrans = new Matrix4();
    private final Matrix4 saveProj = new Matrix4();
    private final Matrix4 saveTrans = new Matrix4();
    private int capW;
    private int capH;
    /**
     * The scene buffer: while a curtain shows, the whole frame is drawn into {@code main}, the size of the window
     * ({@link #sceneBegin}), and shown on the window once at the end ({@link #sceneEnd}). Every curtain reads the
     * frame from there: copying the window instead ({@code glCopyTexSubImage2D}) made Mate 9 wait, and each copy moved
     * the drawing thread off the fast cores again (Kelvin 2026-12-06). A curtain reads {@code main} only in its
     * pre-passes, so it is laid straight onto it. When this renderer draws the last effect of the frame
     * ({@link #lastReader}) it shows the scene on the window first and draws itself there, so the rest of the frame
     * goes straight to the window. One window-size buffer, however many curtains show.
     */
    private static final class Scene {
        FrameBuffer main;
        /** Whether the frame is being drawn into {@link #main} now. */
        boolean active;
        /** The game's viewport while drawing into {@link #main}: x, y, width, height. */
        final int[] vp = new int[4];
    }

    private final Scene sc = new Scene();
    /** The buffer the frame is drawn into now (the scene), null for the window: where a pass goes back to. */
    private static FrameBuffer drawingInto;
    /** The box {@link #box} worked out. */
    private float bx0, by0, bx1, by1;
    /** See {@link #lastReader}. */
    private boolean last;
    /** For a stacked curtain: no curtain stacked before it this frame overlaps its box ({@link #curtainBelow}). */
    private boolean stackApart;
    /** Curtains stacked in {@link #acc} so far this frame, and the world box they cover. */
    private int stacked;
    private float sx0, sy0, sx1, sy1;
    /**
     * The curtains of one layer ({@link #layered}): none overlaps another, all blur alike (Kelvin 2026-12-12: each
     * curtain took four passes of its own, twenty small curtains ran at 43 frames a second on Mate 9). Their boxes,
     * x0 y0 x1 y1 each, in {@link #gb}.
     */
    private int[] gk = new int[0];
    private float[] gb = new float[0];
    /** Each curtain's layer ({@link #layered}). */
    private int[] lg = new int[0];
    /** A buffer could not be made: none is tried again this session (see {@link #buffer}). */
    private static boolean buffersFailed;
    /** What the scene renders at while {@link #lowRes} is on: 85 % of the window each way (Kelvin 2026-12-12). */
    static final float LOW_RES = 0.85f;
    /**
     * Set by the gameplay screen before {@link #sceneBegin}: true while many curtains show, when the scene buffer is
     * made {@link #LOW_RES} of the window and stretched onto it at the end (Kelvin 2026-12-12, Mate 9).
     */
    public static boolean lowRes;
    /** The scale of the scene begun last: {@link #LOW_RES} or 1. */
    static float sceneScale = 1f;
    /** What the shader reads as the picture under: the texture, the window px of its (0, 0), its size in px. */
    private Texture src;
    private float srcX;
    private float srcY;
    private int srcW = 1;
    private int srcH = 1;
    private final IntBuffer viewport = BufferUtils.newIntBuffer(16);
    private final Matrix4 combined = new Matrix4();
    private int vpX;
    private int vpY;
    private int vpW;
    private int vpH;
    /** Pixels per world unit, and the window pixel of world (0, 0). */
    private float pxX;
    private float pxY;
    private float winX;
    private float winY;
    /** The copied rectangle (window pixel centres) the shader clamps its samples to. */
    private float rectX0;
    private float rectY0;
    private float rectX1;
    private float rectY1;
    private final float[] pts = new float[36];

    // this frame's showing curtains
    private int count;
    private int clip = -1;
    private float time;
    private Veil[] ref = new Veil[0];
    private float[] cx = new float[0];
    private float[] cy = new float[0];
    private float[] cos = new float[0];
    private float[] sin = new float[0];
    private float[] alpha = new float[0];
    private float[] dist = new float[0];
    private float[] reach = new float[0];
    private float[] glSlide = new float[0];
    private float[] glReach = new float[0];
    private float[] glSplit = new float[0];
    private float[] glDim = new float[0];
    private float[] glSeed = new float[0];
    private float[] blur = new float[0];
    private float scale = 1f;

    /**
     * @return x of the water wobble at local point (lx, ly) (reference units) at second {@code t} of the loop: two
     *         sine layers of 9 and 3.5 units, the shader's {@code wobble} (notes bend with it, CHART_FORMAT_v4 §6.11)
     */
    static float wobbleX(float lx, float ly, float t) {
        return 9f * MathUtils.sin(ly / 47f + 1.7f + OM * t)
            + 3.5f * MathUtils.sin((lx + ly) / 29f + 0.4f - 2f * OM * t);
    }

    /** @return y of the water wobble at local point (lx, ly) at second {@code t} ({@link #wobbleX}). */
    static float wobbleY(float lx, float ly, float t) {
        return 9f * MathUtils.sin(lx / 53f + 0.6f - OM * t)
            + 3.5f * MathUtils.sin((lx - ly) / 31f + 2.1f + 2f * OM * t);
    }

    /** @return {@code now} folded into one loop of the water's motion (0..{@link #LOOP_SEC}). */
    static float loopTime(float now) {
        float t = now % LOOP_SEC;
        return t < 0f ? t + LOOP_SEC : t;
    }

    /** Creates the curtain renderer (水帘, CHART_FORMAT §6.1). */
    public VeilRenderer(Draw draw) {
        this.draw = draw;
    }

    /**
     * Compiles the shaders and makes the capture texture now, so the first curtain of a run costs no stall: compiling
     * the fragment shader in the first drawn frame let the song clock (nanoTime-anchored) jump past the first note's
     * fall — seen only on the first run of a session and only in a chart with a curtain (Kelvin 2026-11-04). Call
     * while the screen is covered; cheap after the first call.
     */
    public void prewarm() {
        for (int i = 0; prewarmStep(i); i++) {
            // one piece after another
        }
    }

    /**
     * One piece of {@link #prewarm}, so a loading cover can keep moving between them: piece 0 to 2 compile the
     * shaders, one each, piece 3 makes the buffers.
     *
     * @return true while there are more pieces after {@code i}
     */
    public boolean prewarmStep(int i) {
        switch (i) {
            case 0: veilProgram(); return true;
            case 1: blurProgram(); return true;
            case 2: composeProgram(); return true;
            case 3: prewarmBuffers(); return false;
            default: return false;
        }
    }

    private void prewarmBuffers() {
        if (Gdx.gl == null) return;
        viewport.clear();
        Gdx.gl.glGetIntegerv(GL20.GL_VIEWPORT, viewport);
        vpW = viewport.get(2);
        vpH = viewport.get(3);
        if (vpW <= 0 || vpH <= 0) return;
        blank();
        // the buffers too: made in the first frame of a curtain they cost it a stall
        try {
            half = buffer(half, (vpW + 1) / 2, (vpH + 1) / 2);
            field = buffer(field, (vpW + 7) / 8, (vpH + 7) / 8);
            eighth = buffer(eighth, (vpW + 7) / 8, (vpH + 7) / 8);
            across = buffer(across, (vpW + 7) / 8, (vpH + 7) / 8);
            acc = buffer(acc, (vpW + 1) / 2, (vpH + 1) / 2);
            base = buffer(base, (vpW + 7) / 8, (vpH + 7) / 8);
            int w = Gdx.graphics.getBackBufferWidth(), h = Gdx.graphics.getBackBufferHeight();
            if (w > 0 && h > 0) sc.main = buffer(sc.main, w, h);
        } catch (RuntimeException e) {
            // logged once by buffer()
            // without the scene the old copy is used: have its texture ready
            captureReady();
        }
    }

    /**
     * Works out which curtains show at {@code beat} and how; call once a frame before {@link #clipBegin} and
     * {@link #draw}. Allocates only when a chart with more curtains than before comes.
     *
     * @param now  seconds of the run's own clock (the curtains' motion stops while paused)
     * @param fade the chart's opacity (the resume countdown fades it in)
     * @return true when at least one curtain shows
     */
    public boolean prepare(Veil[] veils, float beat, float now, float fade) {
        count = 0;
        clip = -1;
        time = loopTime(now);
        if (veils == null || veils.length == 0 || !(fade > 0f)) return false;
        room(veils.length);
        scale = Field.shapeScale();
        float best = 0f;
        for (int i = 0; i < veils.length; i++) {
            Veil v = veils[i];
            float a = v.opacityAt(beat) * fade;
            if (!(a > 0.003f)) continue;
            int k = count++;
            ref[k] = v;
            cx[k] = Field.x(v.xAt(beat));
            cy[k] = Field.y(v.yAt(beat));
            double th = Math.toRadians(v.rotationAt(beat));
            cos[k] = (float) Math.cos(th);
            sin[k] = (float) Math.sin(th);
            alpha[k] = Math.min(1f, a);
            dist[k] = v.distortionAt(beat);
            glSlide[k] = 0f;
            glReach[k] = 0f;
            glSplit[k] = 0f;
            glDim[k] = 0f;
            glSeed[k] = 0f;
            float margin = 4f + 12.5f * dist[k];
            blur[k] = v.blurAt(beat); // a curtain takes no glitch (its glitch segments are kept, not drawn)
            // the quad's reach in reference units: draw() multiplies it by the field's x and y stretch separately
            reach[k] = v.extent() + margin;
            float weight = v.extent() * v.extent() * a;
            if (weight > best) {
                best = weight;
                clip = k;
            }
        }
        return count > 0;
    }

    private void room(int n) {
        if (ref.length >= n) return;
        ref = new Veil[n];
        cx = new float[n];
        cy = new float[n];
        cos = new float[n];
        sin = new float[n];
        alpha = new float[n];
        dist = new float[n];
        reach = new float[n];
        glSlide = new float[n];
        glReach = new float[n];
        glSplit = new float[n];
        glDim = new float[n];
        glSeed = new float[n];
        blur = new float[n];
    }

    /**
     * Sends what {@code b} draws next only outside ({@code inside} false) or only inside the most prominent showing
     * curtain (largest by size and opacity), as drawn this frame: the combo and the judgement word are drawn inside it
     * again after {@link #draw}, so they stay readable above it. Ends with {@link #clipEnd}.
     *
     * @return false when there is nothing to clip (then draw normally and do not call {@link #clipEnd})
     */
    public boolean clipBegin(SpriteBatch b, boolean inside) {
        if (clip < 0 || !veilProgram()) return false;
        frame(b);
        b.setShader(veilShader);
        uniforms(clip);
        veilShader.setUniformf(veilLoc[ANIM], time, dist[clip], inside ? 2f : 1f, 0f);
        return true;
    }

    /** Back to the batch's own shader after {@link #clipBegin} (flushes the clipped draws). */
    public void clipEnd(SpriteBatch b) {
        b.setShader(null);
    }

    /**
     * Draws every showing curtain over what {@code b} has drawn so far (flushes first), keeping nothing crisp under
     * them: the curtains blur the judgement lines too.
     */
    public void draw(SpriteBatch b) {
        drawCurtains(b);
    }

    /**
     * Has what {@code b} draws from now on go into the scene buffer, the size of the window, instead of the window,
     * until {@link #sceneEnd} (call at the start of a frame in which a curtain shows): the curtains then read the frame
     * there instead of copying the window. Flushes first.
     *
     * @return false when nothing changes (already begun, or the buffer cannot be made: the copy is used then)
     */
    public boolean sceneBegin(SpriteBatch b) {
        if (sc.active || Gdx.gl == null) return false;
        int w = Gdx.graphics.getBackBufferWidth(), h = Gdx.graphics.getBackBufferHeight();
        if (w <= 0 || h <= 0) return false;
        try {
            sceneScale = lowRes ? LOW_RES : 1f;
            int sw = Math.round(w * sceneScale), sh = Math.round(h * sceneScale);
            sc.main = buffer(sc.main, sw, sh);
        } catch (RuntimeException e) {
            // logged once by buffer()
            return false;
        }
        b.flush();
        viewport.clear();
        Gdx.gl.glGetIntegerv(GL20.GL_VIEWPORT, viewport);
        for (int i = 0; i < 4; i++) sc.vp[i] = viewport.get(i);
        boolean scissor = Gdx.gl.glIsEnabled(GL20.GL_SCISSOR_TEST);
        if (scissor) Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
        sc.main.begin();
        Gdx.gl.glViewport(Math.round(sc.vp[0] * sceneScale), Math.round(sc.vp[1] * sceneScale),
            Math.round(sc.vp[2] * sceneScale), Math.round(sc.vp[3] * sceneScale));
        // as the window was cleared at the start of the frame
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
        if (scissor) Gdx.gl.glEnable(GL20.GL_SCISSOR_TEST);
        sc.active = true;
        drawingInto = sc.main;
        return true;
    }

    /**
     * Ends {@link #sceneBegin}: the scene buffer is drawn onto the window as it is, whole, the one time this frame
     * touches the window. Does nothing when the scene was not begun. Flushes first.
     */
    public void sceneEnd(SpriteBatch b) {
        sceneEnd(b, null);
    }

    /** {@link #sceneEnd(SpriteBatch)}, the scene drawn onto the window with {@code show} (null: the batch's own). */
    private void sceneEnd(SpriteBatch b, ShaderProgram show) {
        if (!sc.active) return;
        b.flush();
        sc.active = false;
        drawingInto = null;
        FrameBuffer.unbind();
        // the whole window, also when the scene is smaller (lowRes): it is stretched onto it
        int w = Gdx.graphics.getBackBufferWidth(), h = Gdx.graphics.getBackBufferHeight();
        Gdx.gl.glViewport(0, 0, w, h);
        boolean scissor = Gdx.gl.glIsEnabled(GL20.GL_SCISSOR_TEST);
        if (scissor) Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
        // all of the window is drawn over: cleared first, the GPU does not bring its old content in
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
        boolean blend = b.isBlendingEnabled();
        ShaderProgram shader = b.getShader();
        toUnit(b, show);
        b.disableBlending();
        b.draw(sc.main.getColorBufferTexture(), 0f, 0f, 1f, 1f, 0f, 0f, 1f, 1f);
        b.flush();
        b.setProjectionMatrix(saveProj);
        b.setTransformMatrix(saveTrans);
        b.setPackedColor(saveTint);
        b.setShader(shader);
        if (blend) b.enableBlending();
        Gdx.gl.glViewport(sc.vp[0], sc.vp[1], sc.vp[2], sc.vp[3]);
        if (scissor) Gdx.gl.glEnable(GL20.GL_SCISSOR_TEST);
    }

    /**
     * Whether this renderer draws the last effect of the frame that reads the frame (nothing reads it after this one's
     * {@link #draw}): its last pass then shows the scene on the window first ({@link #sceneEnd}) and draws itself
     * there. Set before {@link #draw}.
     */
    public void lastReader(boolean last) {
        this.last = last;
    }

    /**
     * Before the last pass of {@link #drawCurtains} when this is the frame's last reader: shows the scene on the window
     * ({@link #sceneEnd}), so that pass and the rest of the frame are drawn there.
     *
     * @return true when the scene was shown (the pass then draws onto the window, reading the scene's texture)
     */
    private boolean endEarly(SpriteBatch b) {
        // a smaller scene (lowRes) is stretched onto the window only at the end of the frame
        if (!last || !sc.active || sceneScale != 1f) return false;
        sceneEnd(b);
        return true;
    }

    /**
     * For the last reader's stacked curtains: shows the scene on the window with {@link #acc} laid over it in the box
     * (x0, y0)–(x1, y1) in one pass, instead of showing the scene and then laying the stack in a second full-screen
     * pass (Kelvin 2026-12-06: each full-screen pass costs Mate 9 about 3 ms). Leaves the veil shader bound and
     * blending off, as {@link #layHalf} does.
     *
     * @return false when it cannot be done this way (not the last reader, no scene, a scissor on, no shader)
     */
    private boolean composeEnd(SpriteBatch b, float x0, float y0, float x1, float y1) {
        if (!last || !sc.active || Gdx.gl.glIsEnabled(GL20.GL_SCISSOR_TEST) || !composeProgram()) return false;
        float ax = winX + x0 * pxX, bx = winX + x1 * pxX, ay = winY + y0 * pxY, by = winY + y1 * pxY;
        acc.getColorBufferTexture().bind(1);
        Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
        b.setShader(composeShader);
        composeShader.setUniformi("u_over", 1);
        // the box and the stack's place are in scene px; the pass runs on the window (larger by 1 / sceneScale)
        float k = sceneScale;
        composeShader.setUniformf("u_ob", Math.min(ax, bx) / k, Math.min(ay, by) / k, Math.max(ax, bx) / k,
            Math.max(ay, by) / k);
        composeShader.setUniformf("u_om", vpX / k, vpY / k, k / vpW, k / vpH);
        sceneEnd(b, composeShader);
        b.setShader(veilShader);
        return true;
    }

    private boolean composeProgram() {
        if (composeShader == null && !composeFailed) {
            ShaderProgram p = new ShaderProgram(VERTEX, COMPOSE_FRAGMENT);
            if (p.isCompiled()) {
                composeShader = p;
            } else {
                if (Gdx.app != null) Gdx.app.error("VeilRenderer", p.getLog());
                p.dispose();
                composeFailed = true;
            }
        }
        return composeShader != null;
    }

    /** Sets (bx0, by0)–(bx1, by1) to the world box curtain k reads and its pre-pass covers. */
    private void box(int k) {
        float rx = reach[k] * Field.kx();
        float ry = reach[k] * Field.ky();
        // the copy also covers where the water bends the view from
        float bend = 14f * dist[k] + 2f + blur[k] + 4f;
        float bx = bend * Field.kx();
        float by = bend * Field.ky();
        bx0 = cx[k] - rx - bx;
        by0 = cy[k] - ry - by;
        bx1 = cx[k] + rx + bx;
        by1 = cy[k] + ry + by;
    }

    private void drawCurtains(SpriteBatch b) {
        if (count == 0 || !veilProgram()) return;
        b.flush();
        frame(b);
        if (!sc.active && !captureReady()) return;
        b.setShader(veilShader);
        b.disableBlending();
        // nothing kept crisp: the curtains blur the judgement lines too
        veilShader.setUniformf(veilLoc[KEEP], 0f, -1f, 0f, -1f);
        veilShader.setUniformf(veilLoc[KEEP_X], 0f, 0f, 0f, 0f);
        // without the scene the pass draws over the window's copy: what it skips stays as it is
        veilShader.setUniformf(veilLoc[OPQ], 0f);
        // curtains stacked in acc so far this frame, the world box they cover, and whether base holds the frame now
        stacked = 0;
        boolean baseOk = false;
        sx0 = sy0 = sx1 = sy1 = 0f;
        if (sc.active && count > 1 && layered(b)) {
            // every curtain stacked, layer by layer: laid with the scene shown, as below
            if (!composeEnd(b, sx0, sy0, sx1, sy1)) {
                endEarly(b);
                layHalf(b, acc, true, sx0, sy0, sx1, sy1);
            }
            b.enableBlending();
            b.setShader(null);
            return;
        }
        for (int k = 0; k < count; k++) {
            box(k);
            float x0 = bx0, y0 = by0, x1 = bx1, y1 = by1;
            if (!copy(b, x0, y0, x1, y1, veilLoc)) continue;
            uniforms(k);
            veilShader.setUniformf(veilLoc[GL], glSlide[k], glReach[k], glSplit[k], glDim[k]);
            veilShader.setUniformf(veilLoc[BLUR], blur[k], 0f, 0f, 0f);
            if (sc.active && stackable(k)) {
                // stacked: worked out without reading the frame again and laid with the others at the end
                if (!baseOk) baseOk = baseDown(b);
                stackApart = stacked == 0 || x1 < sx0 || x0 > sx1 || y1 < sy0 || y0 > sy1;
                if (baseOk && prePass(b, k, x0, y0, x1, y1, stacked)) {
                    addStack(x0, y0, x1, y1);
                    continue;
                }
            }
            if (stacked > 0) {
                // this one reads the frame itself: the stacked ones go down first
                layHalf(b, acc, true, sx0, sy0, sx1, sy1);
                stacked = 0;
            }
            if (!prePass(b, k, x0, y0, x1, y1, -1)) continue;
            // laid onto the frame itself (the scene, when there is one): the next curtain reads it with this one in
            // it, so it blurs this one too
            if (k == count - 1) endEarly(b);
            layHalf(b, half, false, x0, y0, x1, y1);
            baseOk = false;
        }
        if (stacked > 0 && !composeEnd(b, sx0, sy0, sx1, sy1)) {
            endEarly(b);
            layHalf(b, acc, true, sx0, sy0, sx1, sy1);
        }
        b.enableBlending();
        b.setShader(null);
    }

    /** How many curtains show (after {@link #prepare}). */
    public int showing() {
        return count;
    }

    /** Adds a box to the stack's ({@link #sx0} …) and counts one more stacked curtain. */
    private void addStack(float x0, float y0, float x1, float y1) {
        if (stacked == 0) {
            sx0 = x0;
            sy0 = y0;
            sx1 = x1;
            sy1 = y1;
        } else {
            sx0 = Math.min(sx0, x0);
            sy0 = Math.min(sy0, y0);
            sx1 = Math.max(sx1, x1);
            sy1 = Math.max(sy1, y1);
        }
        stacked++;
    }

    /**
     * Stacks every showing curtain when all can be ({@link #stackable}), layer by layer: a curtain goes in the layer
     * after every earlier curtain whose box overlaps its own, and with curtains that blur as it does, so within a layer
     * no two overlap ({@link #stackGroup}). Each still blurs the curtains under it, as when they were stacked one by
     * one. Uses {@link #gk}, {@link #gb}.
     *
     * @return false when it cannot be done (nothing stacked; draw them one by one)
     */
    private boolean layered(SpriteBatch b) {
        for (int k = 0; k < count; k++) {
            if (!stackable(k)) return false;
        }
        if (gk.length < count) {
            gk = new int[count];
            gb = new float[4 * count];
        }
        if (lg.length < count) lg = new int[count];
        int layers = 0;
        for (int k = 0; k < count; k++) {
            box(k);
            float ax0 = bx0, ay0 = by0, ax1 = bx1, ay1 = by1;
            int g = 0;
            for (int j = 0; j < k; j++) {
                box(j);
                if (!(ax1 < bx0 || ax0 > bx1 || ay1 < by0 || ay0 > by1)) g = Math.max(g, lg[j] + 1);
            }
            // one blur a layer
            for (boolean clash = true; clash; ) {
                clash = false;
                for (int j = 0; j < k && !clash; j++) clash = lg[j] == g && blur[j] != blur[k];
                if (clash) g++;
            }
            lg[k] = g;
            layers = Math.max(layers, g + 1);
        }
        box(0);
        if (!copy(b, bx0, by0, bx1, by1, veilLoc) || !baseDown(b)) return false;
        for (int g = 0; g < layers; g++) {
            int n = 0;
            for (int k = 0; k < count; k++) {
                if (lg[k] != g) continue;
                box(k);
                gk[n] = k;
                gb[4 * n] = bx0;
                gb[4 * n + 1] = by0;
                gb[4 * n + 2] = bx1;
                gb[4 * n + 3] = by1;
                n++;
            }
            if (!stackGroup(b, n, g > 0)) {
                stacked = 0;
                return false;
            }
            for (int i = 0; i < n; i++) addStack(gb[4 * i], gb[4 * i + 1], gb[4 * i + 2], gb[4 * i + 3]);
        }
        return true;
    }

    /**
     * {@link #prePass} of n curtains at once whose boxes do not overlap and that blur alike: their fields in one pass,
     * what is under them blurred once for all (the frame, base, or with {@code over} the stack so far laid over it; the
     * blur reads within the box around them all), then all laid into {@link #acc}. Leaves the veil shader bound and
     * blending off.
     *
     * @return false when it cannot be done (nothing drawn into acc)
     */
    private boolean stackGroup(SpriteBatch b, int n, boolean over) {
        int hw = (vpW + 1) / 2, hh = (vpH + 1) / 2;
        try {
            field = buffer(field, (vpW + 7) / 8, (vpH + 7) / 8);
            eighth = buffer(eighth, (vpW + 7) / 8, (vpH + 7) / 8);
            across = buffer(across, (vpW + 7) / 8, (vpH + 7) / 8);
        } catch (RuntimeException e) {
            return false;
        }
        boolean scissor = Gdx.gl.glIsEnabled(GL20.GL_SCISSOR_TEST);
        if (scissor) Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
        int fw = field.getWidth(), fh = field.getHeight();
        Texture bt = base.getColorBufferTexture();
        float lx0 = Float.MAX_VALUE, ly0 = Float.MAX_VALUE, lx1 = -Float.MAX_VALUE, ly1 = -Float.MAX_VALUE;
        field.begin();
        for (int i = 0; i < n; i++) {
            int k = gk[i];
            float x0 = gb[4 * i], y0 = gb[4 * i + 1], x1 = gb[4 * i + 2], y1 = gb[4 * i + 3];
            copy(b, x0, y0, x1, y1, veilLoc);
            lx0 = Math.min(lx0, rectX0);
            ly0 = Math.min(ly0, rectY0);
            lx1 = Math.max(lx1, rectX1);
            ly1 = Math.max(ly1, rectY1);
            uniforms(k);
            veilShader.setUniformf(veilLoc[SM], vpX, vpY, 8f, 8f);
            veilShader.setUniformf(veilLoc[BLUR], blur[k], Math.max(1f, 12.5f * Math.abs(dist[k])), 0f, 0f);
            veilShader.setUniformf(veilLoc[ANIM], time, dist[k], 6f, glSeed[k]);
            float mx = 16f / Math.abs(pxX), my = 16f / Math.abs(pxY);
            b.draw(bt, x0 - mx, y0 - my, x1 - x0 + 2f * mx, y1 - y0 + 2f * my);
            b.flush();
        }
        // the blur of base, once: the same Gaussian each of them would run
        float r = blur[gk[0]] * scale * (float) Math.sqrt(Math.abs(pxX * pxY));
        float sigma = Math.max(0.5f, r / 16f);
        float gap = Math.max(1f, 2.5f * sigma / 7f);
        toUnit(b, blurShader);
        blurShader.setUniformf("u_lim", (lx0 - srcX) / srcW, (ly0 - srcY) / srcH, (lx1 - srcX) / srcW,
            (ly1 - srcY) / srcH);
        Texture below = bt;
        if (over) {
            // the stack so far (half resolution, 4 × 4 averages) laid over base, as curtainBelow does
            eighth.begin();
            bt.bind(3);
            Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
            blurShader.setUniformi("u_base", 3);
            blurShader.setUniformf("u_step", 1f / acc.getWidth(), 1f / acc.getHeight(), 1f, 2f);
            b.draw(acc.getColorBufferTexture(), 0f, 0f, 1f, 1f, 0f, 0f, 1f, 1f);
            b.flush();
            below = eighth.getColorBufferTexture();
        }
        across.begin();
        blurShader.setUniformf("u_step", gap / fw, 0f, sigma / gap, 1f);
        b.draw(below, 0f, 0f, 1f, 1f, 0f, 0f, 1f, 1f);
        b.flush();
        eighth.begin();
        blurShader.setUniformf("u_step", 0f, gap / fh, sigma / gap, 1f);
        b.draw(across.getColorBufferTexture(), 0f, 0f, 1f, 1f, 0f, 0f, 1f, 1f);
        b.flush();
        fromUnit(b);
        eighth.getColorBufferTexture().bind(1);
        field.getColorBufferTexture().bind(2);
        Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
        veilShader.setUniformi(veilLoc[PAT], 1);
        veilShader.setUniformi(veilLoc[FLD], 2);
        veilShader.setUniformf(veilLoc[FS], vpX, vpY, 1f / (8f * fw), 1f / (8f * fh));
        // all of them into the stack, as prePass lays one
        acc.begin();
        if (stacked == 0) clearToNothing();
        bf[0] = b.getBlendSrcFunc();
        bf[1] = b.getBlendDstFunc();
        bf[2] = b.getBlendSrcFuncAlpha();
        bf[3] = b.getBlendDstFuncAlpha();
        b.enableBlending();
        b.setBlendFunctionSeparate(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA, GL20.GL_ONE,
            GL20.GL_ONE_MINUS_SRC_ALPHA);
        for (int i = 0; i < n; i++) {
            int k = gk[i];
            float x0 = gb[4 * i], y0 = gb[4 * i + 1], x1 = gb[4 * i + 2], y1 = gb[4 * i + 3];
            copy(b, x0, y0, x1, y1, veilLoc);
            uniforms(k);
            veilShader.setUniformf(veilLoc[GL], glSlide[k], glReach[k], glSplit[k], glDim[k]);
            veilShader.setUniformf(veilLoc[BLUR], blur[k], Math.max(1f, 12.5f * Math.abs(dist[k])), 0f, 0f);
            veilShader.setUniformf(veilLoc[SM], vpX, vpY, vpW / (float) hw, vpH / (float) hh);
            veilShader.setUniformf(veilLoc[ANIM], time, dist[k], 5f, glSeed[k]);
            float mx = 4f / Math.abs(pxX), my = 4f / Math.abs(pxY);
            b.draw(bt, x0 - mx, y0 - my, x1 - x0 + 2f * mx, y1 - y0 + 2f * my);
            b.flush();
        }
        b.setBlendFunctionSeparate(bf[0], bf[1], bf[2], bf[3]);
        b.disableBlending();
        backToFrame(vpX, vpY, vpW, vpH);
        if (scissor) Gdx.gl.glEnable(GL20.GL_SCISSOR_TEST);
        veilShader.setUniformf(veilLoc[SM], 0f, 0f, 1f, 1f);
        return true;
    }

    /**
     * Whether curtain k can be stacked ({@link #acc}): drawn into the scene, its blur at least 3 px (it then reads only
     * the blurred picture, never the sharp frame) and its buffers made.
     */
    private boolean stackable(int k) {
        float r = blur[k] * scale * (float) Math.sqrt(Math.abs(pxX * pxY));
        if (!(r >= 3.01f) || !blurProgram()) return false;
        try {
            acc = buffer(acc, (vpW + 1) / 2, (vpH + 1) / 2);
            base = buffer(base, (vpW + 7) / 8, (vpH + 7) / 8);
        } catch (RuntimeException e) {
            // logged once by buffer()
            return false;
        }
        return true;
    }

    /**
     * Brings the frame (the scene) down into {@link #base} by 8 × 8 averages, the whole viewport: the one read of the
     * frame the stacked curtains make (Kelvin 2026-12-06: every curtain reading the frame again made the GPU wait for
     * it each time, four full-screen curtains ran at 36 frames a second on Mate 9). Call after {@link #copy}.
     *
     * @return false when the buffer cannot be made
     */
    private boolean baseDown(SpriteBatch b) {
        boolean scissor = Gdx.gl.glIsEnabled(GL20.GL_SCISSOR_TEST);
        if (scissor) Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
        toUnit(b, blurShader);
        blurShader.setUniformf("u_lim", (vpX + 0.5f - srcX) / srcW, (vpY + 0.5f - srcY) / srcH,
            (vpX + vpW - 0.5f - srcX) / srcW, (vpY + vpH - 0.5f - srcY) / srcH);
        base.begin();
        blurShader.setUniformf("u_step", 1f / srcW, 1f / srcH, 1f, 0f);
        b.draw(src, 0f, 0f, 1f, 1f, (vpX - srcX) / srcW, (vpY - srcY) / srcH, (vpX + vpW - srcX) / srcW,
            (vpY + vpH - srcY) / srcH);
        b.flush();
        fromUnit(b);
        backToFrame(vpX, vpY, vpW, vpH);
        if (scissor) Gdx.gl.glEnable(GL20.GL_SCISSOR_TEST);
        return true;
    }

    /**
     * Draws curtain k whole once for every 2 × 2 window pixels into {@link #half} (the area of the copy
     * (x0, y0)–(x1, y1), world units, and a few pixels more; mode 5: the edge, the streaks and its picture blurred
     * first by {@link #curtainBelow}); it is then laid over the frame by {@link #layHalf} (Kelvin 2026-12-06: the frame
     * rate dropped under veils and curtains). The buffers follow one another without going back to the screen in
     * between (each return costs Mate 9 a wait). Leaves the veil shader bound.
     * <p>A stacked curtain ({@code stack} ≥ 0, the curtains stacked before it this frame) is drawn into {@link #acc}
     * instead, over the ones before it (premultiplied), and reads only {@link #base} and the stack, never the frame:
     * the stack is laid onto the frame once, after the last of them ({@link #layHalf}).
     *
     * @param stack -1 for a curtain drawn on its own
     * @return false when a buffer cannot be made
     */
    private boolean prePass(SpriteBatch b, int k, float x0, float y0, float x1, float y1, int stack) {
        int hw = (vpW + 1) / 2, hh = (vpH + 1) / 2;
        try {
            half = buffer(half, hw, hh);
            field = buffer(field, (vpW + 7) / 8, (vpH + 7) / 8);
            eighth = buffer(eighth, (vpW + 7) / 8, (vpH + 7) / 8);
            across = buffer(across, (vpW + 7) / 8, (vpH + 7) / 8);
        } catch (RuntimeException e) {
            // logged once by buffer()
            return false;
        }
        boolean scissor = Gdx.gl.glIsEnabled(GL20.GL_SCISSOR_TEST);
        if (scissor) Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
        curtainBelow(b, k, x0, y0, x1, y1, stack);
        Texture read = src;
        FrameBuffer into = half;
        if (stack < 0) {
            into.begin();
            // only the box is drawn and read: cleared first, the GPU does not bring the rest in
            Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
        } else {
            acc.begin();
            if (stack == 0) clearToNothing();
            // over the curtains before it, premultiplied: colour × cover added, the rest let through
            bf[0] = b.getBlendSrcFunc();
            bf[1] = b.getBlendDstFunc();
            bf[2] = b.getBlendSrcFuncAlpha();
            bf[3] = b.getBlendDstFuncAlpha();
            b.enableBlending();
            b.setBlendFunctionSeparate(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA, GL20.GL_ONE,
                GL20.GL_ONE_MINUS_SRC_ALPHA);
            // its blur is 3 px or more, so the shader never reads this texture: anything but the frame will do
            read = base.getColorBufferTexture();
        }
        veilShader.setUniformf(veilLoc[SM], vpX, vpY, vpW / (float) hw, vpH / (float) hh);
        veilShader.setUniformf(veilLoc[ANIM], time, dist[k], 5f, glSeed[k]);
        float mx = 4f / Math.abs(pxX), my = 4f / Math.abs(pxY);
        b.draw(read, x0 - mx, y0 - my, x1 - x0 + 2f * mx, y1 - y0 + 2f * my);
        b.flush();
        if (stack >= 0) {
            b.setBlendFunctionSeparate(bf[0], bf[1], bf[2], bf[3]);
            b.disableBlending();
        }
        backToFrame(vpX, vpY, vpW, vpH);
        if (scissor) Gdx.gl.glEnable(GL20.GL_SCISSOR_TEST);
        veilShader.setUniformf(veilLoc[SM], 0f, 0f, 1f, 1f);
        into.getColorBufferTexture().bind(1);
        Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
        veilShader.setUniformi(veilLoc[PAT], 1);
        return true;
    }

    /**
     * What the half-resolution pass of curtain k reads, all at eighth resolution (Kelvin 2026-12-06: the 17-read
     * spiral blur and the per-pixel wobble kept Mate 9 under 50 frames a second under a full-screen curtain):
     * <ul>
     *   <li>its field (mode 6) in {@link #field}, texture unit 2: how far the wobble moves each point and the soft
     *       edge, both slow to change across the screen (it was four sines and the outline per pixel);</li>
     *   <li>the picture under it blurred, in {@link #eighth}, texture unit 1: the copy brought down by 8 × 8 averages,
     *       then a Gaussian across and one down, sigma half the blur radius (as wide as the spiral it replaces);
     *       the plain copy when the blur is under a quarter pixel or cannot be done.</li>
     * </ul>
     * Leaves the last buffer bound (the caller goes on into {@link #half}), the veil shader bound and the batch's
     * matrices as they were. The buffers must be made.
     * <p>Stacked ({@code stack} ≥ 0, see {@link #prePass}) the picture under it is {@link #base} (the frame brought
     * down once) with the curtains stacked before it laid over it at eighth resolution, so the frame is not read
     * again; the field pass then binds {@link #base} too (it reads no texture, but binding the frame would make it
     * wait for the frame).
     */
    private void curtainBelow(SpriteBatch b, int k, float x0, float y0, float x1, float y1, int stack) {
        int fw = field.getWidth(), fh = field.getHeight();
        // the wobble is at most 12.5 units times the distortion
        float range = Math.max(1f, 12.5f * Math.abs(dist[k]));
        veilShader.setUniformf(veilLoc[BLUR], blur[k], range, 0f, 0f);
        field.begin();
        veilShader.setUniformf(veilLoc[SM], vpX, vpY, 8f, 8f);
        veilShader.setUniformf(veilLoc[ANIM], time, dist[k], 6f, glSeed[k]);
        // two field pixels more than the copy each way, for the reads between pixels at its edge
        float mx = 16f / Math.abs(pxX), my = 16f / Math.abs(pxY);
        b.draw(stack >= 0 ? base.getColorBufferTexture() : src, x0 - mx, y0 - my, x1 - x0 + 2f * mx,
            y1 - y0 + 2f * my);
        b.flush();
        boolean blurred = false;
        float r = blur[k] * scale * (float) Math.sqrt(Math.abs(pxX * pxY));
        if (r >= 0.25f && blurProgram()) {
            toUnit(b, blurShader);
            blurShader.setUniformf("u_lim", (rectX0 - srcX) / srcW, (rectY0 - srcY) / srcH, (rectX1 - srcX) / srcW,
                (rectY1 - srcY) / srcH);
            Texture below = eighth.getColorBufferTexture();
            if (stack < 0) {
                // down: the 2 × 2 blocks of the 8 × 8 around a target pixel's centre, at 1 and 3 copy pixels off it
                eighth.begin();
                blurShader.setUniformf("u_step", 1f / srcW, 1f / srcH, 1f, 0f);
                // the viewport's part of what is read
                b.draw(src, 0f, 0f, 1f, 1f, (vpX - srcX) / srcW, (vpY - srcY) / srcH, (vpX + vpW - srcX) / srcW,
                    (vpY + vpH - srcY) / srcH);
                b.flush();
            } else if (stack == 0 || stackApart) {
                // the first of a stack, or none before it overlaps it: the frame as base holds it
                below = base.getColorBufferTexture();
            } else {
                // the stack so far (half resolution, 4 × 4 averages) laid over base
                eighth.begin();
                base.getColorBufferTexture().bind(3);
                Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
                blurShader.setUniformi("u_base", 3);
                blurShader.setUniformf("u_step", 1f / acc.getWidth(), 1f / acc.getHeight(), 1f, 2f);
                b.draw(acc.getColorBufferTexture(), 0f, 0f, 1f, 1f, 0f, 0f, 1f, 1f);
                b.flush();
            }
            // the Gaussian: 7 reads each way cover 2.5 sigma, an eighth pixel apart at least
            float sigma = Math.max(0.5f, r / 16f);
            float gap = Math.max(1f, 2.5f * sigma / 7f);
            across.begin();
            blurShader.setUniformf("u_step", gap / fw, 0f, sigma / gap, 1f);
            b.draw(below, 0f, 0f, 1f, 1f, 0f, 0f, 1f, 1f);
            b.flush();
            eighth.begin();
            blurShader.setUniformf("u_step", 0f, gap / fh, sigma / gap, 1f);
            b.draw(across.getColorBufferTexture(), 0f, 0f, 1f, 1f, 0f, 0f, 1f, 1f);
            b.flush();
            fromUnit(b);
            blurred = true;
        }
        if (blurred) {
            eighth.getColorBufferTexture().bind(1);
        } else {
            // no blurred picture: the curtain shows the plain one (its blur read as 0)
            veilShader.setUniformf(veilLoc[BLUR], 0f, range, 0f, 0f);
            src.bind(1);
        }
        field.getColorBufferTexture().bind(2);
        Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
        veilShader.setUniformi(veilLoc[PAT], 1);
        veilShader.setUniformi(veilLoc[FLD], 2);
        veilShader.setUniformf(veilLoc[FS], vpX, vpY, 1f / (8f * fw), 1f / (8f * fh));
    }

    /**
     * Lays the curtain the pre-pass drew whole at half resolution (colour, and its cover as alpha) over the frame in
     * the world box (x0, y0)–(x1, y1) with plain blending: one texture read a pixel at full resolution (Kelvin
     * 2026-12-06: under a full-screen curtain Mate 9 ran at 21 frames a second). Leaves the veil shader bound and
     * blending off, as {@link #draw} expects.
     *
     * @param from          {@link #half} (one curtain), or {@link #acc} (the stacked ones, the box covering them all)
     * @param premultiplied true for {@link #acc}, whose colour is multiplied by its cover already
     */
    private void layHalf(SpriteBatch b, FrameBuffer from, boolean premultiplied, float x0, float y0, float x1,
                         float y1) {
        b.setShader(null);
        b.enableBlending();
        int src = b.getBlendSrcFunc(), dst = b.getBlendDstFunc();
        int srcA = b.getBlendSrcFuncAlpha(), dstA = b.getBlendDstFuncAlpha();
        b.setBlendFunction(premultiplied ? GL20.GL_ONE : GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
        float u0 = (winX + x0 * pxX - vpX) / vpW, u1 = (winX + x1 * pxX - vpX) / vpW;
        float v0 = (winY + y0 * pxY - vpY) / vpH, v1 = (winY + y1 * pxY - vpY) / vpH;
        b.draw(from.getColorBufferTexture(), x0, y0, x1 - x0, y1 - y0, u0, v0, u1, v1);
        b.flush();
        b.setBlendFunctionSeparate(src, dst, srcA, dstA);
        b.disableBlending();
        b.setShader(veilShader);
    }

    /** @return {@link #blank}, made the first time */
    private Texture blank() {
        if (blank == null) {
            Pixmap one = new Pixmap(1, 1, Pixmap.Format.RGBA8888);
            one.setColor(Color.WHITE);
            one.fill();
            blank = new Texture(one);
            one.dispose();
        }
        return blank;
    }

    /** Clears the bound buffer to transparent black, the clear colour kept as it was (the window's). */
    private void clearToNothing() {
        clearColor.clear();
        Gdx.gl.glGetFloatv(GL20.GL_COLOR_CLEAR_VALUE, clearColor);
        Gdx.gl.glClearColor(0f, 0f, 0f, 0f);
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
        Gdx.gl.glClearColor(clearColor.get(0), clearColor.get(1), clearColor.get(2), clearColor.get(3));
    }

    /**
     * Has every pass go back to {@code f} after a buffer of this class instead of the window (null: the window again),
     * for a frame drawn into the caller's own buffer, such as the Charter's video export; without it the rest of that
     * frame went to the window and the export lost all but the curtains (Kelvin 2026-12-13). Not while a scene is
     * begun ({@link #sceneBegin}), which sets this itself.
     */
    public static void drawInto(FrameBuffer f) {
        drawingInto = f;
    }

    /**
     * Draws into the frame again after a buffer of this class (the window, or a curtain's scene), viewport as given.
     */
    private static void backToFrame(int x, int y, int w, int h) {
        if (drawingInto != null) {
            drawingInto.bind();
        } else {
            FrameBuffer.unbind();
        }
        Gdx.gl.glViewport(x, y, w, h);
    }

    /** Draws with shader s over the whole of the target, (0, 0)–(1, 1), white; {@link #fromUnit} undoes it. */
    private void toUnit(SpriteBatch b, ShaderProgram s) {
        saveProj.set(b.getProjectionMatrix());
        saveTrans.set(b.getTransformMatrix());
        saveTint = b.getPackedColor();
        b.setShader(s);
        b.setColor(Color.WHITE);
        b.setProjectionMatrix(unitProj);
        b.setTransformMatrix(noTrans);
    }

    private void fromUnit(SpriteBatch b) {
        b.setProjectionMatrix(saveProj);
        b.setTransformMatrix(saveTrans);
        b.setPackedColor(saveTint);
        b.setShader(veilShader);
    }

    /** @return {@code f} when it is w × h already, else a new linear-filtered buffer of that size (f disposed) */
    /**
     * @return {@code f} when it is w × h already, else a new w × h buffer ({@code f} disposed)
     * @throws IllegalStateException when a buffer cannot be made: the first failure is logged once and no buffer is
     *                               tried again this session (Kelvin 2026-12-06: on Andarium or a phone short of memory
     *                               the effects then fall back to the copy, or are left out, without retrying each
     *                               frame)
     */
    private static FrameBuffer buffer(FrameBuffer f, int w, int h) {
        if (f != null && f.getWidth() == w && f.getHeight() == h) return f;
        if (buffersFailed) throw new IllegalStateException("veil buffers failed before");
        if (f != null) f.dispose();
        try {
            FrameBuffer n = new FrameBuffer(Pixmap.Format.RGBA8888, w, h, false);
            n.getColorBufferTexture().setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
            return n;
        } catch (RuntimeException e) {
            buffersFailed = true;
            if (Gdx.app != null) Gdx.app.error("VeilRenderer", "cannot make a " + w + " x " + h + " buffer", e);
            throw e;
        }
    }

    private boolean blurProgram() {
        if (blurShader == null && !blurFailed) {
            ShaderProgram p = new ShaderProgram(VERTEX, BLUR_FRAGMENT);
            if (!p.isCompiled()) {
                if (Gdx.app != null) Gdx.app.error("VeilRenderer", p.getLog());
                p.dispose();
                blurFailed = true;
            } else {
                blurShader = p;
            }
        }
        return blurShader != null;
    }

    // ------------------------------------------------------------------ shared

    /** Reads the viewport and the batch's matrices: where world points land in window pixels. */
    private void frame(SpriteBatch b) {
        viewport.clear();
        Gdx.gl.glGetIntegerv(GL20.GL_VIEWPORT, viewport);
        vpX = viewport.get(0);
        vpY = viewport.get(1);
        vpW = viewport.get(2);
        vpH = viewport.get(3);
        combined.set(b.getProjectionMatrix()).mul(b.getTransformMatrix());
        float[] m = combined.val;
        pxX = m[Matrix4.M00] * 0.5f * vpW;
        pxY = m[Matrix4.M11] * 0.5f * vpH;
        winX = vpX + (m[Matrix4.M03] + 1f) * 0.5f * vpW;
        winY = vpY + (m[Matrix4.M13] + 1f) * 0.5f * vpH;
    }

    /** Makes the capture texture the size of the viewport (again only when that size changes). */
    private boolean captureReady() {
        if (vpW <= 0 || vpH <= 0) return false;
        if (capture != null && capW == vpW && capH == vpH) return true;
        if (capture != null) capture.dispose();
        capW = vpW;
        capH = vpH;
        // managed, so a lost GL context gets it back (its pixels are copied again at every use anyway)
        capture = new Texture(new GLOnlyTextureData(capW, capH, 0, GL20.GL_RGB, GL20.GL_RGB, GL20.GL_UNSIGNED_BYTE) {
            @Override
            public boolean isManaged() {
                return true;
            }
        });
        capture.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
        capture.setWrap(Texture.TextureWrap.ClampToEdge, Texture.TextureWrap.ClampToEdge);
        return true;
    }

    /**
     * Copies the window pixels under the world box (x0, y0)–(x1, y1), clipped to the viewport, into the capture
     * texture at the same place, and tells the shader with locations {@code loc} where it is.
     *
     * @return false when the box is off screen
     */
    private boolean copy(SpriteBatch b, float x0, float y0, float x1, float y1, int[] loc) {
        float ax = winX + x0 * pxX;
        float bx = winX + x1 * pxX;
        float ay = winY + y0 * pxY;
        float by = winY + y1 * pxY;
        int rx0 = Math.max(vpX, (int) Math.floor(Math.min(ax, bx)));
        int rx1 = Math.min(vpX + vpW, (int) Math.ceil(Math.max(ax, bx)));
        int ry0 = Math.max(vpY, (int) Math.floor(Math.min(ay, by)));
        int ry1 = Math.min(vpY + vpH, (int) Math.ceil(Math.max(ay, by)));
        if (rx1 <= rx0 || ry1 <= ry0) return false;
        if (sc.active) {
            // the frame is in the scene buffer already: read it there, nothing is copied
            src = sc.main.getColorBufferTexture();
            srcX = 0f;
            srcY = 0f;
            srcW = sc.main.getWidth();
            srcH = sc.main.getHeight();
        } else {
            capture.bind();
            Gdx.gl.glCopyTexSubImage2D(GL20.GL_TEXTURE_2D, 0, rx0 - vpX, ry0 - vpY, rx0, ry0, rx1 - rx0, ry1 - ry0);
            src = capture;
            srcX = vpX;
            srcY = vpY;
            srcW = capW;
            srcH = capH;
        }
        ShaderProgram s = veilShader;
        rectX0 = rx0 + 0.5f;
        rectY0 = ry0 + 0.5f;
        rectX1 = rx1 - 0.5f;
        rectY1 = ry1 - 0.5f;
        if (b.getShader() == s) setCapture(s, loc);
        return true;
    }

    private void setCapture(ShaderProgram s, int[] loc) {
        s.setUniformf(loc[CAP], srcX, srcY, 1f / srcW, 1f / srcH);
        s.setUniformf(loc[RECT], rectX0, rectY0, rectX1, rectY1);
    }

    /** The uniforms of showing curtain k (its shape and where it is). */
    private void uniforms(int k) {
        Veil v = ref[k];
        ShaderProgram s = veilShader;
        if (src != null) setCapture(s, veilLoc);
        s.setUniformf(veilLoc[WIN], winX, winY, 1f / pxX, 1f / pxY);
        s.setUniformf(veilLoc[SM], 0f, 0f, 1f, 1f);
        s.setUniformf(veilLoc[XF], cx[k], cy[k], 1f / scale, scale);
        s.setUniformf(veilLoc[AN], Field.kx(), Field.ky(), 0f, 0f);
        s.setUniformf(veilLoc[ROT], cos[k], sin[k], pxX, pxY);
        int n = v.shape() == Veil.Shape.CIRCLE ? 0 : v.pointCount();
        s.setUniformf(veilLoc[SHAPE], n == 0 ? 0f : 1f, v.radius(), n, alpha[k]);
        if (n > 0) {
            for (int i = 0; i < n; i++) {
                pts[2 * i] = v.pointX(i);
                pts[2 * i + 1] = v.pointY(i);
            }
            pts[2 * n] = pts[0];
            pts[2 * n + 1] = pts[1];
            s.setUniform4fv(veilLoc[PTS], pts, 0, pts.length);
        }
        s.setUniformf(veilLoc[GL], 0f, 0f, 0f, 0f);
    }

    private boolean veilProgram() {
        if (veilShader == null && !veilFailed) {
            veilShader = compile(VEIL_FRAGMENT, VEIL_UNIFORMS, veilLoc);
            veilFailed = veilShader == null;
        }
        return veilShader != null;
    }

    private static ShaderProgram compile(String fragment, String[] names, int[] loc) {
        ShaderProgram p = new ShaderProgram(VERTEX, fragment);
        if (!p.isCompiled()) {
            if (Gdx.app != null) Gdx.app.error("VeilRenderer", p.getLog());
            p.dispose();
            return null;
        }
        for (int i = 0; i < names.length; i++) loc[i] = p.fetchUniformLocation(names[i], false);
        return p;
    }

    @Override
    public void dispose() {
        if (capture != null) capture.dispose();
        capture = null;
        if (half != null) half.dispose();
        half = null;
        if (across != null) across.dispose();
        across = null;
        if (eighth != null) eighth.dispose();
        if (field != null) field.dispose();
        eighth = null;
        field = null;
        if (acc != null) acc.dispose();
        if (base != null) base.dispose();
        if (blank != null) blank.dispose();
        acc = null;
        base = null;
        blank = null;
        if (sc.main != null && drawingInto == sc.main) drawingInto = null;
        if (sc.main != null) sc.main.dispose();
        sc.main = null;
        sc.active = false;
        if (blurShader != null) blurShader.dispose();
        blurShader = null;
        if (composeShader != null) composeShader.dispose();
        composeShader = null;
        if (veilShader != null) veilShader.dispose();
        veilShader = null;
    }
}
