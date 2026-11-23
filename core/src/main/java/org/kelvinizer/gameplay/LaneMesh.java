package org.kelvinizer.gameplay;

import com.badlogic.gdx.Application;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes.Usage;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.graphics.glutils.IndexArray;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.graphics.glutils.VertexBufferObject;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.utils.BufferUtils;
import java.nio.FloatBuffer;
import java.util.Arrays;
import org.kelvinizer.ui.SpaceBatch;

/**
 * 轨道交给显卡摆放：每条轨道的柱子、判定区提示、分隔线、判定线、刻度和发光都是同一份「单位形状」，只在显卡里存一次；
 * 处理器每帧只给每条看得见的轨道写一条 {@link #REC} 个数的记录（它的转动和位置、左边和宽度、两条线各抬高多少、不透明度、
 * 变红多少……），显卡照着记录把单位形状摆到每条轨道上。原来每条轨道每帧要在处理器上算一千多个顶点，My Soul Deep 同屏
 * 四千条轨道时这是一帧里最大的一块；一起移动或者不动的轨道，现在处理器几乎不用再为它们做事。需要 OpenGL ES 3.0
 * （uniform block）；没有时不用本类，画法还是原来的，画面一样（只差浮点舍入）。不用实例化绘制：一次绘制画
 * {@link #BLOCK} 条轨道，它们的记录放在一个 uniform block 里（Mate 9 的显卡对实例化绘制的每个实例每遍都有一份开销，
 * 成片排列的轨道这样画快两到三成），轨道的先后不变。
 *
 * <p>The lanes placed by the GPU (Kelvin 2026-11-22 04:37 「把一起动的轨道组处理成一个几何物件画」, 04:52 「即便发热也要
 * 达到至少45帧」). {@link View3D#drawBack} writes one record a lane in view ({@link #data}; {@link #detail} holds those
 * of the lanes large enough on the screen for separators and ticks) and each pass of the field draws the unit shapes
 * for {@link #BLOCK} lanes at a time: the vertex shaders here work out, from a record and the pass's values, the
 * vertices the renderers made on the CPU ({@link View3D}'s columns, {@link FieldRenderer}'s zone hints, separators,
 * line pieces and ticks), with the same conditions, the same order within a pass and the colours packed as
 * {@code Color.toFloatBits} packs them. A piece a renderer would leave out goes to a point outside the view. No
 * instances (the Mate 9's GPU takes long over each instance of each pass whatever it shows: lanes in formation drew a
 * fifth to a third faster this way, measured 2026-11-22): every unit shape is in its mesh once for each lane of a
 * draw, that copy's vertices reading its lane's record ({@code a_w}: which) from the draw's uniform block, a pass's
 * vertices together and its indices lane after lane, so the lanes come in the order they did. Needs GLES 3.0
 * ({@link #usable}); a shader that does not compile turns it off for the session.
 */
final class LaneMesh {
    /**
     * Floats of a lane's record: its frame's three rows (turn and shift: x y z k), then column left, column width,
     * ground line lift, sky line lift (world units); opacity, line opacity, mine red, screen pixels a unit (at most
     * {@link #SCALE_MAX}); the depth of its back, its reach past the ground line and past the sky line (factors; the
     * first −1 less it for a lane drawn apart from the rest, {@link LaneFx}, whose column the rest's pass leaves out),
     * and its index plus one, negative for a lane with a frame of its own.
     */
    static final int REC = 24;
    /** The largest {@link View3D#laneScale} a record holds (for +∞: nothing of that lane is too thin to show). */
    static final float SCALE_MAX = 1e30f;
    /** What a draw of zone hints, of line pieces or of ticks takes at most: one for each line. */
    private static final int MANY = 2;
    /** A ripple's x for none ({@link #piece}). */
    static final float NO_RIPPLE = 1e30f;
    /** How far from a ripple's x a line piece stays level, world units ({@link FieldRenderer}: 4 widths of 120). */
    static final float RIPPLE_REACH = 480f;
    /**
     * The lanes of one draw: their records are a uniform block of 15360 bytes, within the 16384 every GLES 3.0 has
     * room for and a whole number of every offset alignment it may ask (256 at most).
     */
    static final int BLOCK = 160;
    /** False draws the lanes on the CPU as before ({@code -Dkk.cpuLanes=true}; the measuring tools' switch). */
    static boolean enabled = !Boolean.getBoolean("kk.cpuLanes");
    private static boolean failed;
    /** A separator's opacity before the lane's at the stops of its pieces ({@link FieldRenderer#separatorAlpha}). */
    private static final float[] STOPS = new float[FieldRenderer.SEPARATOR_SEGMENTS + 1];

    static {
        for (int k = 0; k < STOPS.length; k++) STOPS[k] = FieldRenderer.separatorAlpha(k / (float) (STOPS.length - 1));
    }

    /** This frame's records: every lane in view, and those with fine details. */
    float[] data = new float[0], detail = new float[0];
    private int count, detailCount, room;
    /**
     * The unit shapes, once for each lane of a draw: {@code all} is drawn for the records of {@link #data},
     * {@code fine} of {@link #detail}.
     */
    private Mesh all, fine;
    /**
     * The uniform buffers of the records of {@code all} and of {@code fine}, of the columns drawn apart from them
     * ({@link #columnsOf}), and what fills them.
     */
    private int allBuf, fineBuf, fxBuf;
    private FloatBuffer upload;
    /** Tells when the uniform buffers went with a lost GL context ({@link Watch}); the mesh it is in is never drawn. */
    private Watch watch;
    private Mesh watched;
    private ShaderProgram zoneP, separatorP, pieceP, tickP, columnP;
    /**
     * Where the indices of each pass lie in its mesh, lane after lane, and how many a lane has (of one zone hint,
     * piece or line's ticks: where those of a draw of n start is at n − 1).
     */
    private int faceAt, faceN, edgeAt, edgeN, separatorAt, separatorN, zoneN, pieceN, tickN;
    private final int[] zoneAt = new int[MANY], pieceAt = new int[MANY], tickAt = new int[MANY];
    private final float[] rip = new float[4];
    /** The zone hints, line pieces and lines of ticks noted for the next draw of each: the shaders' values. */
    private final float[] zoneLine = new float[4 * MANY], zoneCol = new float[4 * MANY], zoneK = new float[4];
    private final float[] pieceLine = new float[4 * MANY], pieceCol = new float[4 * MANY];
    private final float[] pieceRed = new float[4 * MANY], pieceUv = new float[4 * MANY];
    private final float[] pieceK = new float[4 * MANY], pieceRip = new float[4 * MANY];
    private final float[] tickLine = new float[4 * MANY], tickCol = new float[4], tickUv = new float[4];
    private float tickShown;
    private int zones, pieces, tickLines;

    /** @return true when the lanes can be drawn this way here: GLES 3.0, not switched off, the shaders compiled */
    static boolean usable() {
        return enabled && !failed && Gdx.gl30 != null;
    }

    // ------------------------------------------------------------------ shaders

    private static final String ATTRIBUTES = "layout(location = 0) in vec4 a_u;\n"
        + "layout(location = 1) in vec4 a_v;\n"
        + "layout(location = 2) in float a_w;\n"
        + "layout(std140) uniform Lanes {\n"
        + "  vec4 u_rec[" + 6 * BLOCK + "];\n"  // the records of the draw's lanes, six vec4 each
        + "};\n"
        + "vec4 i_m0, i_m1, i_m2, i_a, i_b, i_c;\n"  // the vertex's lane's record
        + "uniform mat4 u_cam;\n"
        + "out vec4 v_color;\n"
        // a point of the lane's flat picture or column, through its frame and the camera
        + "vec4 place(float x, float y, float z) {\n"
        + "  vec4 p = vec4(x, y, z, 1.0);\n"
        + "  return u_cam * vec4(dot(i_m0, p), dot(i_m1, p), dot(i_m2, p), 1.0);\n"
        + "}\n"
        // an opacity as Color.toFloatBits packs it and the batch's shader reads it back; a colour's bytes
        + "float bits(float a) {\n"
        + "  float n = floor(clamp(a, 0.0, 1.0) * 255.0);\n"
        + "  return (n - mod(n, 2.0)) / 254.0;\n"
        + "}\n"
        + "vec3 bits3(vec3 c) {\n"
        + "  return floor(clamp(c, 0.0, 1.0) * 255.0) / 255.0;\n"
        + "}\n"
        + "const float FAINT = " + FieldRenderer.FAINT + ";\n";
    /** Takes the record of the vertex's lane among its draw's ({@code a_w}: which). */
    private static final String PICK = "  int rec = int(a_w) * 6;\n"
        + "  i_m0 = u_rec[rec + 0];\n  i_m1 = u_rec[rec + 1];\n  i_m2 = u_rec[rec + 2];\n"
        + "  i_a = u_rec[rec + 3];\n  i_b = u_rec[rec + 4];\n  i_c = u_rec[rec + 5];\n";
    /** Leaves the vertex's piece out: every vertex of it goes to the same point outside the view. */
    private static final String GONE = "{\n    gl_Position = vec4(2.0, 2.0, 2.0, 1.0);\n    v_color = vec4(0.0);\n"
        + "    return;\n  }\n";
    /**
     * The line of the vertex's hint, piece or tick among the draw's ({@code a_v.x}) and the y lift of the lane's
     * ({@code line.y}: 0 the ground line, 1 the sky line).
     */
    private static final String LIFT = "  vec4 line = u_line[int(a_v.x)];\n"
        + "  float lift = line.y > 0.5 ? i_a.w : i_a.z;\n";

    /** The batch's own fragment shader. */
    private static final String FLAT_FRAGMENT = "precision mediump float;\n"
        + "in lowp vec4 v_color;\n"
        + "in vec2 v_texCoords;\n"
        + "uniform sampler2D u_texture;\n"
        + "out mediump vec4 o_color;\n"
        + "void main() {\n"
        + "  o_color = v_color * texture(u_texture, v_texCoords);\n"
        + "}\n";
    /**
     * The shapes renderer's, with a column's fades: a fragment's opacity goes from stop to stop of the four pieces a
     * fade has ({@link View3D#FADE_SEGMENTS}) as it does between their vertices, by how far into the nearer end's
     * fade it is (kept in full precision: the far end's count of fades can be large).
     */
    private static final String COLUMN_FRAGMENT = "precision mediump float;\n"
        + "in vec4 v_color;\n"
        + "flat in vec4 v_d;\n"
        + "in highp vec2 v_t;\n"
        + "out mediump vec4 o_color;\n"
        + "void main() {\n"
        + "  highp float t = min(v_t.x, v_t.y);\n"
        + "  o_color = vec4(v_color.rgb, dot(v_d, clamp(t * 4.0 - vec4(0.0, 1.0, 2.0, 3.0), 0.0, 1.0)));\n"
        + "}\n";
    /**
     * The batch's own, with a separator's opacity along it: from stop to stop of its six pieces
     * ({@link FieldRenderer#SEPARATOR_SEGMENTS}) as between their vertices; a glow's is its vertices' own.
     */
    private static final String SEPARATOR_FRAGMENT = "precision mediump float;\n"
        + "in lowp vec4 v_color;\n"
        + "in vec2 v_texCoords;\n"
        + "in float v_base;\n"
        + "flat in vec4 v_d;\n"
        + "flat in vec2 v_e;\n"
        + "in float v_t;\n"
        + "uniform sampler2D u_texture;\n"
        + "out mediump vec4 o_color;\n"
        + "void main() {\n"
        + "  float t = v_t * 6.0;\n"
        + "  float a = v_base + dot(v_d, clamp(t - vec4(0.0, 1.0, 2.0, 3.0), 0.0, 1.0))\n"
        + "    + dot(v_e, clamp(t - vec2(4.0, 5.0), 0.0, 1.0));\n"
        + "  o_color = vec4(v_color.rgb, a) * texture(u_texture, v_texCoords);\n"
        + "}\n";

    /**
     * A posed lane's zone hints, one for each line the draw has ({@link FieldRenderer}'s zoneAcross): a_u = across
     * (0 left, 1 right), up (−1, 0, 1 zone halves), opacity (1 on the line, 0 at the zone's edge); a_v.x = which.
     */
    private static final String ZONE = ATTRIBUTES + "out vec2 v_texCoords;\n"
        + "uniform vec4 u_line[" + MANY + "];\n"  // a line's y, which line, the zone's half height, the hint's opacity
        + "uniform vec4 u_col[" + MANY + "];\n"   // the line's colour
        + "uniform vec4 u_k;\n"     // how much the lanes show, the white texel's u and v
        + "void main() {\n"
        + PICK
        + LIFT
        + "  vec4 col = u_col[int(a_v.x)];\n"
        + "  float op = i_b.x * u_k.x;\n"
        + "  v_texCoords = u_k.yz;\n"
        + "  if (!(i_c.w < 0.0 || lift != 0.0) || op * line.w <= 0.001) " + GONE
        + "  gl_Position = place(i_a.x + a_u.x * i_a.y, (line.x + lift) + a_u.y * line.z, 0.0);\n"
        + "  v_color = vec4(bits3(col.rgb), bits(col.a * (line.w * op) * a_u.z));\n"
        + "}\n";

    /**
     * A lane's two separators with their glow ({@link FieldRenderer}'s separator): a_u = edge (0 left, 1 right), x
     * offset, how far from the ground line to the sky line (0..1), opacity before the lane's (a glow's; −1 for the
     * line itself, one piece whose opacities at its seven stops go to the fragment shader as the steps between
     * them).
     */
    private static final String SEPARATOR = ATTRIBUTES + "out vec2 v_texCoords;\n"
        + "out float v_base;\n"
        + "flat out vec4 v_d;\n"
        + "flat out vec2 v_e;\n"
        + "out float v_t;\n"
        + "uniform vec4 u_y;\n"    // the ground line's y, the sky line's, how much the lanes show, the intro
        + "uniform vec4 u_col;\n"  // the ink
        + "uniform vec4 u_k;\n"    // the white texel's u and v
        + "uniform float u_stop[7];\n"  // the line's opacity before the lane's at its seven stops
        + "void main() {\n"
        + PICK
        + "  float op = i_b.x * u_y.z * u_y.w;\n"
        + "  v_texCoords = u_k.xy;\n"
        + "  v_base = 0.0;\n"
        + "  v_d = vec4(0.0);\n"
        + "  v_e = vec2(0.0);\n"
        + "  v_t = a_u.z;\n"
        + "  if (!(op > 0.01) || " + FieldRenderer.SEPARATOR_LINE_A + " * op * 2.0 * i_b.w < FAINT) " + GONE
        + "  float y0 = u_y.x + i_a.z;\n"
        + "  float y1 = u_y.y + i_a.w;\n"
        + "  gl_Position = place((i_a.x + a_u.x * i_a.y) + a_u.y, y0 + (y1 - y0) * a_u.z, 0.0);\n"
        + "  if (a_u.w < 0.0) {\n"
        + "    float q0 = bits(u_col.a * (u_stop[0] * op));\n"
        + "    float q1 = bits(u_col.a * (u_stop[1] * op));\n"
        + "    float q2 = bits(u_col.a * (u_stop[2] * op));\n"
        + "    float q3 = bits(u_col.a * (u_stop[3] * op));\n"
        + "    float q4 = bits(u_col.a * (u_stop[4] * op));\n"
        + "    float q5 = bits(u_col.a * (u_stop[5] * op));\n"
        + "    float q6 = bits(u_col.a * (u_stop[6] * op));\n"
        + "    v_base = q0;\n"
        + "    v_d = vec4(q1 - q0, q2 - q1, q3 - q2, q4 - q3);\n"
        + "    v_e = vec2(q5 - q4, q6 - q5);\n"
        + "  } else {\n"
        + "    v_base = bits(u_col.a * (a_u.w * op));\n"
        + "  }\n"
        + "  v_color = vec4(bits3(u_col.rgb), 1.0);\n"
        + "}\n";

    /**
     * A lane's pieces of lines, one for each the draw has: a line's core (a rect) or a glow (a sprite), as
     * {@link FieldRenderer}'s across and piece; a_u = across, up (0 or 1); a_v.x = which.
     */
    private static final String PIECE = ATTRIBUTES + "out vec2 v_texCoords;\n"
        + "uniform vec4 u_line[" + MANY + "];\n"  // the line's y, which line, the piece's height, its opacity
        + "uniform vec4 u_col[" + MANY + "];\n"   // its colour
        + "uniform vec4 u_red[" + MANY + "];\n"   // what a mine lane's turns to
        + "uniform vec4 u_uv[" + MANY + "];\n"    // its region: u, v, u2, v2
        // how faint it counts (1 a rect, 0.5 a glow), 1 a rect's place, least line opacity
        + "uniform vec4 u_k[" + MANY + "];\n"
        // the x of the line's running ripples: a lane one reaches is not drawn here
        + "uniform vec4 u_rip[" + MANY + "];\n"
        + "void main() {\n"
        + PICK
        + LIFT
        + "  int n = int(a_v.x);\n"
        + "  vec4 k = u_k[n];\n"
        + "  vec4 rip = u_rip[n];\n"
        + "  vec4 uv = u_uv[n];\n"
        + "  float pa = line.w * i_b.y;\n"
        + "  float l = i_a.x;\n"
        + "  float r = i_a.x + i_a.y;\n"
        + "  bvec4 level = bvec4(l - rip.x > 480.0 || r - rip.x < -480.0,\n"
        + "    l - rip.y > 480.0 || r - rip.y < -480.0,\n"
        + "    l - rip.z > 480.0 || r - rip.z < -480.0,\n"
        + "    l - rip.w > 480.0 || r - rip.w < -480.0);\n"
        + "  v_texCoords = vec2(a_u.x > 0.5 ? uv.z : uv.x, a_u.y > 0.5 ? uv.y : uv.w);\n"
        + "  if (pa == 0.0 || !(i_b.y > k.z) || !all(level) || k.x * pa * line.z * i_b.w < FAINT) " + GONE
        + "  float w = r - l;\n"
        + "  float x0 = k.y > 0.5 ? l : (l + r) * 0.5 - w * 0.5;\n"
        + "  float y0 = (line.x + lift) - line.z * 0.5;\n"
        + "  gl_Position = place(x0 + a_u.x * w, y0 + a_u.y * line.z, 0.0);\n"
        + "  vec4 c = i_b.z > 0.0 ? clamp(u_col[n] + i_b.z * (u_red[n] - u_col[n]), 0.0, 1.0) : u_col[n];\n"
        + "  v_color = vec4(bits3(c.rgb), bits(c.a * pa));\n"
        + "}\n";

    /**
     * A lane's two ticks on each line the draw has ({@link FieldRenderer#drawLines}): a_u = edge (0 left, 1 right),
     * across, up (0 or 1); a_v.x = which line of the draw's.
     */
    private static final String TICK = ATTRIBUTES + "out vec2 v_texCoords;\n"
        + "uniform vec4 u_line[" + MANY + "];\n"  // the line's y, which line, the intro's seconds, the middle lane
        + "uniform vec4 u_col;\n"   // the ink
        + "uniform vec4 u_uv;\n"    // the white region
        + "uniform vec4 u_k;\n"     // how much the lanes show
        + "void main() {\n"
        + PICK
        + LIFT
        + "  float t = (line.z - abs((abs(i_c.w) - 1.0) - line.w) * 0.015) / 0.20;\n"
        + "  float k = t <= 0.0 ? 0.0 : t >= 1.0 ? 1.0 : (t - 1.0) * (t - 1.0) * (t - 1.0) + 1.0;\n"
        + "  float op = i_b.x * u_k.x;\n"
        + "  v_texCoords = vec2(a_u.y > 0.5 ? u_uv.z : u_uv.x, a_u.z > 0.5 ? u_uv.y : u_uv.w);\n"
        + "  if (!(k > 0.0) || !(op > 0.01) || " + FieldRenderer.TICK_A + " * op * 2.0 * i_b.w < FAINT) " + GONE
        + "  float x = (i_a.x + a_u.x * i_a.y) - 1.0 + a_u.y * 2.0;\n"
        + "  float y = (line.x + lift) - 10.0 * k;\n"
        + "  gl_Position = place(x, y + a_u.z * (20.0 * k), 0.0);\n"
        + "  v_color = vec4(bits3(u_col.rgb), bits(u_col.a * (" + FieldRenderer.TICK_A + " * op)));\n"
        + "}\n";

    /**
     * A lane's column ({@link View3D}'s makeBack and columnStops): a_u = edge (0 left, 1 right), depth (0 front, 1
     * back), which end (0 the bottom, 1 the top); a_v = 0, its kind (0 an end, 3 on a line), which line, which
     * colour (0 a side, 2 a face plane; the edges' pass adds 1: 1 an edge, 3 a plane's rim). A side is one piece
     * from end to end: each vertex says how far it is into the bottom's fade and into the top's, in fades (1 where
     * that end has none), and the fragment shader bends the opacity at the stops a fade has (a quarter, a half and
     * three quarters of the way: 5/32, 1/2 and 27/32 of the column's, sent as the steps between them).
     */
    private static final String COLUMN = ATTRIBUTES
        + "uniform vec4 u_y;\n"        // the ground line's y, the sky line's, the reach below and above
        + "uniform vec4 u_k;\n"        // the fade's length, the columns' opacity, 1 in the edges' pass
        + "uniform vec4 u_base[4];\n"  // the four colours, each with its opacity
        + "uniform vec4 u_red[4];\n"   // and what a mine lane's turn to
        + "flat out vec4 v_d;\n"
        + "out vec2 v_t;\n"
        + "vec4 bits4(vec4 a) {\n"
        + "  vec4 n = floor(clamp(a, 0.0, 1.0) * 255.0);\n"
        + "  return (n - mod(n, 2.0)) / 254.0;\n"
        + "}\n"
        + "void main() {\n"
        + PICK
        + "  v_d = vec4(0.0);\n"
        + "  v_t = vec2(1.0);\n"
        + "  float op = i_b.x * u_k.y;\n"
        + "  if (op <= 0.002 || i_c.y < 0.0) " + GONE
        + "  float a = u_y.x + i_a.z;\n"
        + "  float b = u_y.y + i_a.w;\n"
        + "  float y = a_v.z > 0.5 ? b : a;\n"
        + "  if (a_v.y < 2.5) {\n"
        + "    float below = u_y.z * i_c.y;\n"
        + "    float above = u_y.w * i_c.z;\n"
        + "    float fb = min(u_k.x, below);\n"
        + "    float fa = min(u_k.x, above);\n"
        + "    float y0 = fb > 0.0 ? min(a, b) - below : (min(a, b) - below) + fb;\n"
        + "    float y1 = fa > 0.0 ? ((max(a, b) + above) - fa) + fa : (max(a, b) + above) - fa;\n"
        + "    bool top = a_u.z > 0.5;\n"
        + "    y = top ? y1 : y0;\n"
        + "    v_t.x = fb > 0.0 ? (top ? (y1 - y0) / fb : 0.0) : 1.0;\n"
        + "    v_t.y = fa > 0.0 ? (top ? 0.0 : (y1 - y0) / fa) : 1.0;\n"
        + "  }\n"
        + "  gl_Position = place(a_u.x > 0.5 ? i_a.x + i_a.y : i_a.x, y, a_u.y > 0.5 ? i_c.x : 0.0);\n"
        + "  int ck = int(a_v.w + u_k.z);\n"
        + "  vec3 c = clamp(u_base[ck].rgb + i_b.z * (u_red[ck].rgb - u_base[ck].rgb), 0.0, 1.0);\n"
        + "  float full = u_base[ck].a * op;\n"
        + "  vec4 q = bits4(vec4(full * 0.15625, full * 0.5, full * 0.84375, full));\n"
        + "  v_d = vec4(q.x, q.y - q.x, q.z - q.y, q.w - q.z);\n"
        + "  v_color = vec4(bits3(c), 1.0);\n"
        + "}\n";

    private static ShaderProgram compile(String vertex, String fragment) {
        // GLSL ES 3.00 on a phone; a desktop's GL 3 context takes 3.30 (or the phones' with -Dkk.glslEs=true)
        boolean es = Gdx.app.getType() != Application.ApplicationType.Desktop || Boolean.getBoolean("kk.glslEs");
        String version = es ? "#version 300 es\n" : "#version 330\n";
        ShaderProgram p = new ShaderProgram(version + vertex, version + fragment);
        if (!p.isCompiled()) {
            String log = p.getLog();
            p.dispose();
            throw new IllegalStateException(log);
        }
        return p;
    }

    // ------------------------------------------------------------------ unit shapes

    private final float[] verts = new float[8 * 64];
    private final short[] quads = new short[256];
    private int vertN, indexN;
    /** Where each pass's vertices start among the shapes being made. */
    private final int[] cut = new int[4];
    private int cuts;
    /** The indices of the mesh being made: each pass's, lane after lane. */
    private short[] both;
    private int bothN;

    private void vertex(float u0, float u1, float u2, float u3, float v0, float v1, float v2, float v3) {
        float[] v = verts;
        int o = vertN * 8;
        v[o] = u0;
        v[o + 1] = u1;
        v[o + 2] = u2;
        v[o + 3] = u3;
        v[o + 4] = v0;
        v[o + 5] = v1;
        v[o + 6] = v2;
        v[o + 7] = v3;
        vertN++;
    }

    /** The two triangles of the quad with corners a, b, c, d (SpriteBatch's order). */
    private void quad(int a, int b, int c, int d) {
        quads[indexN++] = (short) a;
        quads[indexN++] = (short) b;
        quads[indexN++] = (short) c;
        quads[indexN++] = (short) c;
        quads[indexN++] = (short) d;
        quads[indexN++] = (short) a;
    }

    /** {@link #quad(int, int, int, int)} of the four corners added last. */
    private void quad() {
        quad(vertN - 4, vertN - 3, vertN - 2, vertN - 1);
    }

    private void line(int a, int b) {
        quads[indexN++] = (short) a;
        quads[indexN++] = (short) b;
    }

    /** The vertices added from here on are another pass's. */
    private void pass() {
        cut[cuts++] = vertN;
    }

    /** @return where vertex v of the shapes made is in the mesh for the lane-th lane of a draw */
    private int at(int v, int lane) {
        int s = 0;
        while (s + 1 < cuts && cut[s + 1] <= v) s++;
        int next = s + 1 < cuts ? cut[s + 1] : vertN;
        return BLOCK * cut[s] + lane * (next - cut[s]) + (v - cut[s]);
    }

    /**
     * Adds the indices at … at + n − 1 of the shapes made as a pass's, for each lane of a draw in turn.
     *
     * @return where they start; a pass draws n a lane from there
     */
    private int spread(int at, int n) {
        int start = bothN;
        for (int lane = 0; lane < BLOCK; lane++) {
            for (int k = 0; k < n; k++) both[bothN++] = (short) at(quads[at + k], lane);
        }
        return start;
    }

    /** The shapes made, once for each lane of a draw, with the indices {@link #spread} added. */
    private Mesh mesh() {
        float[] v = new float[BLOCK * vertN * 9];
        for (int lane = 0; lane < BLOCK; lane++) {
            for (int k = 0; k < vertN; k++) {
                int o = at(k, lane) * 9;
                System.arraycopy(verts, k * 8, v, o, 8);
                v[o + 8] = lane;
            }
        }
        Mesh m = new Mesh(true, BLOCK * vertN, bothN, new VertexAttribute(Usage.Generic, 4, "a_u"),
            new VertexAttribute(Usage.Generic, 4, "a_v"), new VertexAttribute(Usage.Generic, 1, "a_w"));
        m.setVertices(v, 0, v.length);
        m.setIndices(both, 0, bothN);
        return m;
    }

    /** Makes the unit shapes. */
    private void make() {
        // the shaders bend a fade and a separator at the stops their pieces have on the CPU
        if (View3D.FADE_SEGMENTS != 4 || STOPS.length != 7) throw new IllegalStateException("pieces changed");
        both = new short[BLOCK * 128];
        vertN = indexN = bothN = cuts = 0;
        // the zone hints of a draw: above the line, then below it
        pass();
        int zone0 = indexN;
        for (int n = 0; n < MANY; n++) {
            vertex(0f, 0f, 1f, 0f, n, 0f, 0f, 0f);
            vertex(0f, 1f, 0f, 0f, n, 0f, 0f, 0f);
            vertex(1f, 1f, 0f, 0f, n, 0f, 0f, 0f);
            vertex(1f, 0f, 1f, 0f, n, 0f, 0f, 0f);
            quad();
            vertex(0f, -1f, 0f, 0f, n, 0f, 0f, 0f);
            vertex(1f, -1f, 0f, 0f, n, 0f, 0f, 0f);
            quad(vertN - 2, vertN - 6, vertN - 3, vertN - 1);
        }
        zoneN = (indexN - zone0) / MANY;
        // the line pieces of a draw
        pass();
        int piece0 = indexN;
        for (int n = 0; n < MANY; n++) {
            vertex(0f, 0f, 0f, 0f, n, 0f, 0f, 0f);
            vertex(0f, 1f, 0f, 0f, n, 0f, 0f, 0f);
            vertex(1f, 1f, 0f, 0f, n, 0f, 0f, 0f);
            vertex(1f, 0f, 0f, 0f, n, 0f, 0f, 0f);
            quad();
        }
        pieceN = (indexN - piece0) / MANY;
        // a column: the corners (left or right, front or back) of its bottom and of its top, then those of its two
        // face planes; the faces and the edges share them
        pass();
        int end = vertN;
        for (int c = 0; c < 8; c++) vertex(c & 1, (c >> 1) & 1, c >> 2, 0f, 0f, 0f, 0f, 0f);
        int plane = vertN;
        for (int c = 0; c < 8; c++) vertex(c & 1, (c >> 1) & 1, 0f, 0f, 0f, 3f, c >> 2, 2f);
        // its sides (left, right, back, front), then its two face planes
        int face0 = indexN;
        quad(end, end + 2, end + 6, end + 4);
        quad(end + 1, end + 3, end + 7, end + 5);
        quad(end + 2, end + 3, end + 7, end + 6);
        quad(end, end + 1, end + 5, end + 4);
        for (int p = plane; p < plane + 8; p += 4) quad(p, p + 1, p + 3, p + 2);
        faceN = indexN - face0;
        // its edges, then the planes' rims: back, left, right
        int edge0 = indexN;
        for (int c = 0; c < 4; c++) line(end + c, end + 4 + c);
        for (int p = plane; p < plane + 8; p += 4) {
            line(p + 2, p + 3);
            line(p, p + 2);
            line(p + 1, p + 3);
        }
        edgeN = indexN - edge0;
        for (int n = 1; n <= MANY; n++) {
            zoneAt[n - 1] = spread(zone0, zoneN * n);
            pieceAt[n - 1] = spread(piece0, pieceN * n);
        }
        faceAt = spread(face0, faceN);
        edgeAt = spread(edge0, edgeN);
        all = mesh();
        vertN = indexN = bothN = cuts = 0;
        // each edge's separator: the line (one piece from line to line), then the glow left and right of it
        pass();
        int separator0 = indexN;
        float gw = 0.5f * FieldRenderer.SEPARATOR_GLOW_W, ga = FieldRenderer.SEPARATOR_GLOW_A;
        for (int edge = 0; edge < 2; edge++) {
            vertex(edge, -1f, 0f, -1f, 0f, 0f, 0f, 0f);
            vertex(edge, -1f, 1f, -1f, 0f, 0f, 0f, 0f);
            vertex(edge, 1f, 1f, -1f, 0f, 0f, 0f, 0f);
            vertex(edge, 1f, 0f, -1f, 0f, 0f, 0f, 0f);
            quad();
            vertex(edge, -gw, 0f, 0f, 0f, 0f, 0f, 0f);
            vertex(edge, -gw, 1f, 0f, 0f, 0f, 0f, 0f);
            vertex(edge, 0f, 1f, ga, 0f, 0f, 0f, 0f);
            vertex(edge, 0f, 0f, ga, 0f, 0f, 0f, 0f);
            quad();
            vertex(edge, gw, 1f, 0f, 0f, 0f, 0f, 0f);
            vertex(edge, gw, 0f, 0f, 0f, 0f, 0f, 0f);
            quad(vertN - 3, vertN - 4, vertN - 2, vertN - 1);
        }
        separatorN = indexN - separator0;
        // each edge's tick on each line of a draw
        pass();
        int tick0 = indexN;
        for (int n = 0; n < MANY; n++) {
            for (int edge = 0; edge < 2; edge++) {
                vertex(edge, 0f, 0f, 0f, n, 0f, 0f, 0f);
                vertex(edge, 0f, 1f, 0f, n, 0f, 0f, 0f);
                vertex(edge, 1f, 1f, 0f, n, 0f, 0f, 0f);
                vertex(edge, 1f, 0f, 0f, n, 0f, 0f, 0f);
                quad();
            }
        }
        tickN = (indexN - tick0) / MANY;
        separatorAt = spread(separator0, separatorN);
        for (int n = 1; n <= MANY; n++) tickAt[n - 1] = spread(tick0, tickN * n);
        fine = mesh();
        both = null;
    }

    // ------------------------------------------------------------------ a frame's records

    /** A program of the lanes' passes, its block of records at binding point 0 (where linking it again leaves it). */
    private static ShaderProgram program(String vertex, String fragment) {
        ShaderProgram p = compile(vertex, fragment);
        int at = Gdx.gl30.glGetUniformBlockIndex(p.getHandle(), "Lanes");
        if (at < 0) {
            p.dispose();
            throw new IllegalStateException("no block of records");
        }
        Gdx.gl30.glUniformBlockBinding(p.getHandle(), at, 0);
        return p;
    }

    /**
     * Readies {@link #data} and {@link #detail} for {@code lanes} records (the shaders and shapes at the first call).
     *
     * @return false when the lanes cannot be drawn this way after all: the caller draws them as before
     */
    boolean begin(int lanes) {
        count = detailCount = 0;
        zones = pieces = tickLines = 0;
        if (failed) return false;
        try {
            if (zoneP == null) {
                zoneP = program(ZONE, FLAT_FRAGMENT);
                separatorP = program(SEPARATOR, SEPARATOR_FRAGMENT);
                pieceP = program(PIECE, FLAT_FRAGMENT);
                tickP = program(TICK, FLAT_FRAGMENT);
                columnP = program(COLUMN, COLUMN_FRAGMENT);
                make();
                watch = new Watch();
                watched = new Mesh(watch, new IndexArray(0), false) {
                };
                allBuf = Gdx.gl30.glGenBuffer();
                fineBuf = Gdx.gl30.glGenBuffer();
                fxBuf = Gdx.gl30.glGenBuffer();
            }
        } catch (RuntimeException ex) {
            failed = true;
            if (Gdx.app != null) Gdx.app.error("LaneMesh", "lanes drawn on the CPU", ex);
            dispose();
            return false;
        }
        if (room < lanes) {
            room = Math.max(1024, lanes + lanes / 2);
            // room past the last record for the empty ones that fill its draw
            data = new float[(room + BLOCK) * REC];
            detail = new float[(room + BLOCK) * REC];
        }
        return true;
    }

    /** Sends the first {@code lanes} records of {@link #data} and {@code fine} of {@link #detail} to the GPU. */
    void end(int lanes, int fineLanes) {
        if (watch.lost) { // the context was made again: the old buffers went with the old one
            allBuf = Gdx.gl30.glGenBuffer();
            fineBuf = Gdx.gl30.glGenBuffer();
            fxBuf = Gdx.gl30.glGenBuffer();
            watch.lost = false;
        }
        count = lanes;
        detailCount = fineLanes;
        if (lanes > 0) send(allBuf, data, lanes);
        if (fineLanes > 0) send(fineBuf, detail, fineLanes);
    }

    /**
     * Sends the first n of {@code records} to the uniform buffer {@code buf}, with empty ones after them to the end of
     * the last draw's block: every shader leaves a lane with no opacity out.
     */
    private void send(int buf, float[] records, int n) {
        int whole = (n + BLOCK - 1) / BLOCK * BLOCK;
        if (whole > n) Arrays.fill(records, n * REC, whole * REC, 0f);
        if (upload == null || upload.capacity() < whole * REC) {
            upload = BufferUtils.newFloatBuffer(Math.max(room + BLOCK, whole) * REC);
        }
        BufferUtils.copy(records, upload, whole * REC, 0);
        GL30 gl = Gdx.gl30;
        gl.glBindBuffer(GL30.GL_UNIFORM_BUFFER, buf);
        gl.glBufferData(GL30.GL_UNIFORM_BUFFER, whole * REC * 4, upload, GL20.GL_STREAM_DRAW);
        gl.glBindBuffer(GL30.GL_UNIFORM_BUFFER, 0);
    }

    /**
     * Draws n indices a lane from {@code at} of the mesh m for each of the {@code lanes} records in the uniform buffer
     * {@code buf}, {@link #BLOCK} lanes a draw, with p (bound).
     */
    private void draw(Mesh m, int buf, ShaderProgram p, int type, int at, int n, int lanes) {
        if (watch.lost) return; // no records sent since the context was made again
        GL30 gl = Gdx.gl30;
        m.bind(p);
        for (int from = 0; from < lanes; from += BLOCK) {
            gl.glBindBufferRange(GL30.GL_UNIFORM_BUFFER, 0, buf, from * REC * 4, BLOCK * REC * 4);
            m.render(p, type, at, Math.min(BLOCK, lanes - from) * n, false);
        }
        m.unbind(p);
    }

    // ------------------------------------------------------------------ passes

    /**
     * Every lane's column: its faces, then every lane's edges (blending and the camera's projection as
     * {@link View3D#drawBack} set them for the shapes renderer).
     *
     * @param colours the faces', edges', face planes' and rims' colour and opacity (four floats each), then what a mine
     *                lane's turn to
     */
    void columns(Matrix4 cam, float yl, float yu, float down, float up, float fade, float alpha, float[] colours) {
        if (count > 0) columns(allBuf, count, cam, yl, yu, down, up, fade, alpha, colours);
    }

    /**
     * {@link #columns} for the first n of {@code records} (with room for {@link #BLOCK} more after them), apart from
     * the records of this frame's lanes: the columns of a lane's afterimages, or of lanes drawn alone ({@link LaneFx}).
     */
    void columnsOf(float[] records, int n, Matrix4 cam, float yl, float yu, float down, float up, float fade,
                   float alpha, float[] colours) {
        if (n <= 0 || watch == null || watch.lost) return;
        send(fxBuf, records, n);
        columns(fxBuf, n, cam, yl, yu, down, up, fade, alpha, colours);
    }

    private void columns(int buf, int lanes, Matrix4 cam, float yl, float yu, float down, float up, float fade,
                         float alpha, float[] colours) {
        ShaderProgram p = columnP;
        camera(p, cam);
        set(p, "u_y", yl, yu, down, up);
        set(p, "u_k", fade, alpha, 0f, 0f);
        int at = p.fetchUniformLocation("u_base[0]", false);
        if (at >= 0) p.setUniform4fv(at, colours, 0, 16);
        at = p.fetchUniformLocation("u_red[0]", false);
        if (at >= 0) p.setUniform4fv(at, colours, 16, 16);
        draw(all, buf, p, GL20.GL_TRIANGLES, faceAt, faceN, lanes);
        set(p, "u_k", fade, alpha, 1f, 0f);
        draw(all, buf, p, GL20.GL_LINES, edgeAt, edgeN, lanes);
    }

    /**
     * Notes every posed lane's zone hint on the line at {@code y} ({@code line} 0 the ground line, 1 the sky line),
     * in colour c at {@code a} times each lane's opacity and {@code shown}, for {@link #zones}: the two lines' hints
     * are one pass.
     */
    void zone(SpaceBatch batch, Texture atlas, Matrix4 cam, float y, int line, float half, Color c, float a,
              float shown, float u, float v) {
        if (zones == MANY) zones(batch, atlas, cam);
        int o = 4 * zones++;
        put(zoneLine, o, y, line, half, a);
        put(zoneCol, o, c.r, c.g, c.b, c.a);
        put(zoneK, 0, shown, u, v, 0f);
    }

    /** Draws the zone hints noted since the last call. */
    void zones(SpaceBatch batch, Texture atlas, Matrix4 cam) {
        int n = zones;
        zones = 0;
        if (count == 0 || n == 0) return;
        ShaderProgram p = zoneP;
        flat(p, batch, atlas, cam);
        set(p, "u_line[0]", zoneLine, n);
        set(p, "u_col[0]", zoneCol, n);
        set(p, "u_k", zoneK[0], zoneK[1], zoneK[2], 0f);
        draw(all, allBuf, p, GL20.GL_TRIANGLES, zoneAt[n - 1], zoneN * n, count);
    }

    /** The separators of every lane with fine details, from the line at {@code yl} to the line at {@code yu}. */
    void separators(SpaceBatch batch, Texture atlas, Matrix4 cam, float yl, float yu, float shown, float intro,
                    Color ink, float u, float v) {
        if (detailCount == 0) return;
        ShaderProgram p = separatorP;
        flat(p, batch, atlas, cam);
        set(p, "u_y", yl, yu, shown, intro);
        set(p, "u_col", ink);
        set(p, "u_k", u, v, 0f, 0f);
        int at = p.fetchUniformLocation("u_stop[0]", false);
        if (at >= 0) p.setUniform1fv(at, STOPS, 0, STOPS.length);
        draw(fine, fineBuf, p, GL20.GL_TRIANGLES, separatorAt, separatorN, detailCount);
    }

    /**
     * Notes every lane's piece of the line at {@code y} for {@link #pieces}, which draws those of the two lines in
     * one pass: {@code region} stretched over the column, {@code h} tall about the line, in colour c ({@code red}
     * for a mine lane, as red as it is) at {@code a} times the lane's line opacity.
     *
     * @param rect    true for a line's core (placed and counted faint as a rect), false for a glow
     * @param least   only lanes whose line opacity is over this
     * @param ripples the x of the line's running ripples (4, {@link #NO_RIPPLE} for none): a lane one reaches within
     *                {@link #RIPPLE_REACH} is left out (drawn rippling by the caller); null for none
     */
    void piece(SpaceBatch batch, Texture atlas, Matrix4 cam, boolean rect, float y, int line, float h, Color c,
               Color red, float a, float least, float[] ripples, float u, float v, float u2, float v2) {
        if (pieces == MANY) pieces(batch, atlas, cam);
        int o = 4 * pieces++;
        put(pieceLine, o, y, line, h, a);
        put(pieceCol, o, c.r, c.g, c.b, c.a);
        put(pieceRed, o, red.r, red.g, red.b, red.a);
        put(pieceUv, o, u, v, u2, v2);
        put(pieceK, o, rect ? 1f : 0.5f, rect ? 1f : 0f, least, 0f);
        float[] r = ripples;
        if (r == null) put(pieceRip, o, NO_RIPPLE, NO_RIPPLE, NO_RIPPLE, NO_RIPPLE);
        else put(pieceRip, o, r[0], r[1], r[2], r[3]);
    }

    /** {@link #piece} over a region of the atlas. */
    void piece(SpaceBatch batch, Texture atlas, Matrix4 cam, boolean rect, float y, int line, float h, Color c,
               Color red, float a, TextureRegion region) {
        piece(batch, atlas, cam, rect, y, line, h, c, red, a, -1f, null, region.getU(), region.getV(),
            region.getU2(), region.getV2());
    }

    /** Draws the line pieces noted since the last call. */
    void pieces(SpaceBatch batch, Texture atlas, Matrix4 cam) {
        int n = pieces;
        pieces = 0;
        if (count == 0 || n == 0) return;
        ShaderProgram p = pieceP;
        flat(p, batch, atlas, cam);
        set(p, "u_line[0]", pieceLine, n);
        set(p, "u_col[0]", pieceCol, n);
        set(p, "u_red[0]", pieceRed, n);
        set(p, "u_uv[0]", pieceUv, n);
        set(p, "u_k[0]", pieceK, n);
        set(p, "u_rip[0]", pieceRip, n);
        draw(all, allBuf, p, GL20.GL_TRIANGLES, pieceAt[n - 1], pieceN * n, count);
    }

    /**
     * Notes the ticks of every lane with fine details on the line at {@code y}, {@code introT} seconds into the
     * intro, for {@link #ticks}: the two lines' ticks are one pass.
     */
    void tick(SpaceBatch batch, Texture atlas, Matrix4 cam, float y, int line, float introT, float mid, float shown,
              Color ink, TextureRegion white) {
        if (tickLines == MANY) ticks(batch, atlas, cam);
        put(tickLine, 4 * tickLines++, y, line, introT, mid);
        put(tickCol, 0, ink.r, ink.g, ink.b, ink.a);
        put(tickUv, 0, white.getU(), white.getV(), white.getU2(), white.getV2());
        tickShown = shown;
    }

    /** Draws the ticks noted since the last call. */
    void ticks(SpaceBatch batch, Texture atlas, Matrix4 cam) {
        int n = tickLines;
        tickLines = 0;
        if (detailCount == 0 || n == 0) return;
        ShaderProgram p = tickP;
        flat(p, batch, atlas, cam);
        set(p, "u_line[0]", tickLine, n);
        set(p, "u_col", tickCol[0], tickCol[1], tickCol[2], tickCol[3]);
        set(p, "u_uv", tickUv[0], tickUv[1], tickUv[2], tickUv[3]);
        set(p, "u_k", tickShown, 0f, 0f, 0f);
        draw(fine, fineBuf, p, GL20.GL_TRIANGLES, tickAt[n - 1], tickN * n, detailCount);
    }

    /** @return the 4 floats the caller fills with the x of a line's running ripples for {@link #piece} */
    float[] ripples() {
        return rip;
    }

    /** Frees the GL resources. */
    void dispose() {
        if (all != null) all.dispose();
        if (fine != null) fine.dispose();
        all = fine = null;
        ShaderProgram[] ps = {zoneP, separatorP, pieceP, tickP, columnP};
        for (ShaderProgram p : ps) {
            if (p != null) p.dispose();
        }
        zoneP = separatorP = pieceP = tickP = columnP = null;
        // after a lost context the names are no longer these buffers'
        if (watch != null && !watch.lost && allBuf != 0) {
            Gdx.gl30.glDeleteBuffer(allBuf);
            Gdx.gl30.glDeleteBuffer(fineBuf);
            Gdx.gl30.glDeleteBuffer(fxBuf);
        }
        allBuf = fineBuf = fxBuf = 0;
        if (watched != null) watched.dispose();
        watched = null;
        watch = null;
        room = count = detailCount = 0;
    }

    private static void set(ShaderProgram p, String name, float x, float y, float z, float w) {
        int at = p.fetchUniformLocation(name, false);
        if (at >= 0) p.setUniformf(at, x, y, z, w);
    }

    private static void set(ShaderProgram p, String name, Color c) {
        set(p, name, c.r, c.g, c.b, c.a);
    }

    /** Sets the first n vec4 of the array {@code name} (its first element's name) from f. */
    private static void set(ShaderProgram p, String name, float[] f, int n) {
        int at = p.fetchUniformLocation(name, false);
        if (at >= 0) p.setUniform4fv(at, f, 0, 4 * n);
    }

    private static void put(float[] f, int o, float x, float y, float z, float w) {
        f[o] = x;
        f[o + 1] = y;
        f[o + 2] = z;
        f[o + 3] = w;
    }

    private static void camera(ShaderProgram p, Matrix4 cam) {
        p.bind();
        int at = p.fetchUniformLocation("u_cam", false);
        if (at >= 0) p.setUniformMatrix(at, cam);
    }

    /** {@link #camera} for a pass of the flat picture: what the batch holds is drawn first; its blending, the atlas. */
    private static void flat(ShaderProgram p, SpaceBatch batch, Texture atlas, Matrix4 cam) {
        batch.flush();
        GL20 gl = Gdx.gl;
        if (!batch.isBlendingEnabled()) {
            gl.glDisable(GL20.GL_BLEND);
        } else {
            gl.glEnable(GL20.GL_BLEND);
            if (batch.getBlendSrcFunc() != -1) {
                gl.glBlendFuncSeparate(batch.getBlendSrcFunc(), batch.getBlendDstFunc(), batch.getBlendSrcFuncAlpha(),
                    batch.getBlendDstFuncAlpha());
            }
        }
        atlas.bind();
        camera(p, cam);
        int at = p.fetchUniformLocation("u_texture", false);
        if (at >= 0) p.setUniformi(at, 0);
    }

    /**
     * Tells when the GL context was lost and made again: libGDX then makes its meshes' buffers again, this one among
     * them, and the uniform buffers here, which are not its own, went with the old context.
     */
    private static final class Watch extends VertexBufferObject {
        boolean lost;

        Watch() {
            super(true, 1, new VertexAttribute(Usage.Generic, 1, "a_w"));
        }

        @Override
        public void invalidate() {
            super.invalidate();
            lost = true;
        }
    }
}
