package org.kelvinizer.gameplay;

import com.badlogic.gdx.Application;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes.Usage;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.Matrix4;
import org.kelvinizer.ui.Theme;

/**
 * 键的立体方块（侧面、背面）交给显卡画：每个面只交四个顶点。轨道水雷柱子的红色斜条纹、边、尾盖，水雷方块的暗芯、红边和钉子，
 * 都由显卡按像素算出来；普通键的面是一块纯色。原来每个面的每一条斜纹、每一段边都在处理器上拆成三角形再逐个顶点送出去，
 * 一根柱子几百个顶点；轨道变红、几百上千根柱子同时立着的时候，这是一帧里最大的一块。画出来的和原来一样（只差舍入）。
 * 需要 OpenGL ES 3.0；没有时不用本类，画法还是原来的。
 *
 * <p>The faces of the key boxes drawn by the GPU (Kelvin 2026-11-22 04:52 「即便发热也要达到至少45帧」, 06:43 the stress
 * charts with a forest of standing mines): {@link View3D#drawBoxes} hands over each face that is turned to the camera
 * as one quad, in the boxes' order, and the fragment shader here works out for each pixel what the CPU made as
 * geometry ({@link View3D}'s columnFace and mineFace): a LANE MINE column's long face has its fill, its 45° stripes
 * drifting toward the line, its rims and tail cap; a MINE box's face (and a column's end) its dark core, rims and
 * studs; any other key's face is one colour. The layers of a face are put over one another in the order they were
 * drawn in, with the colours and opacities packed as {@code Color.toFloatBits} packs them, so the picture is the same
 * but for rounding. Needs GLES 3.0 ({@link #usable}); a shader that does not compile turns it off for the session.
 */
final class BoxMesh {
    /** Floats of a vertex: its place (3); across, along and the stripes' phase (3); the face's own eight. */
    private static final int VERTEX = 14;
    /** The most quads of one draw: their vertices are named by 16 bit indices. */
    private static final int MAX_QUADS = 16384;
    private static boolean failed;

    private Mesh mesh;
    private ShaderProgram program;
    private float[] verts = new float[4 * VERTEX * 256];
    private int quads, room;

    /** @return true when the boxes' faces can be drawn this way here ({@link LaneMesh#usable}, the shader made) */
    static boolean usable() {
        return !failed && LaneMesh.usable();
    }

    /**
     * a_uv: across, along, the stripes' phase in periods. a_q: the face's shade, its kind (0 a column's long face, 1
     * a mine's face, 2 a plain one), two opacities; a_r: the rims' opacity. A long face: a_p = the rims' share across,
     * the cap's share along from, to; a_q.zw = the fill's and the stripes' opacity. A mine's face: a_p = the rim's
     * share across and along, 1 when the studs lie along the face's across edges; a_q.z = the core's opacity. A plain
     * face: a_p = its colour, a_q.z = its opacity. What is the same all over a face goes to the pixels as it is at a
     * corner (flat), the colours and opacities already as {@code Color.toFloatBits} packs them and the shapes'
     * shader reads them back.
     */
    private static final String VERTEX_SHADER = "in vec3 a_position;\n"
        + "in vec3 a_uv;\n"
        + "in vec3 a_p;\n"
        + "in vec4 a_q;\n"
        + "in float a_r;\n"
        + "uniform mat4 u_cam;\n"
        + "uniform vec3 u_core;\n"
        + "uniform vec3 u_mine;\n"
        + "out highp vec3 v_uv;\n"
        + "flat out highp vec3 v_p;\n"
        + "flat out mediump vec3 v_core;\n"
        + "flat out mediump vec3 v_mine;\n"
        + "flat out mediump vec4 v_a;\n" // the two opacities, the rims', the kind
        + "float bits(float a) {\n"
        + "  float n = floor(clamp(a, 0.0, 1.0) * 255.0);\n"
        + "  return (n - mod(n, 2.0)) / 254.0;\n"
        + "}\n"
        + "vec3 bits3(vec3 c) {\n"
        + "  return floor(clamp(c, 0.0, 1.0) * 255.0) / 255.0;\n"
        + "}\n"
        + "void main() {\n"
        + "  v_uv = a_uv;\n"
        + "  v_p = a_p;\n"
        + "  v_core = bits3(a_q.y > 1.5 ? a_p : u_core * a_q.x);\n"
        + "  v_mine = bits3(u_mine * a_q.x);\n"
        + "  v_a = vec4(bits(a_q.z), bits(a_q.w), bits(a_r), a_q.y);\n"
        + "  gl_Position = u_cam * vec4(a_position, 1.0);\n"
        + "}\n";

    /** The layers of a face, each over the ones before, as the CPU drew them one after another. */
    private static final String FRAGMENT_SHADER = "precision highp float;\n"
        + "in highp vec3 v_uv;\n"
        + "flat in highp vec3 v_p;\n"
        + "flat in mediump vec3 v_core;\n"
        + "flat in mediump vec3 v_mine;\n"
        + "flat in mediump vec4 v_a;\n"
        + "uniform float u_stripe;\n" // a stripe's width, in periods
        + "out mediump vec4 o_color;\n"
        + "void main() {\n"
        + "  float ma = v_a.z;\n"
        + "  vec3 acc;\n"      // the layers so far: colour times cover
        + "  float through;\n" // how much of what lies behind still shows
        + "  float u = v_uv.x;\n"
        + "  float v = v_uv.y;\n"
        + "  if (v_a.w > 1.5) {\n"
        + "    if (v_a.x <= 0.0) discard;\n"
        + "    o_color = vec4(v_core, v_a.x);\n"
        + "    return;\n"
        + "  }\n"
        + "  if (v_a.w < 0.5) {\n"
        + "    acc = v_core * v_a.x;\n"
        + "    through = 1.0 - v_a.x;\n"
        + "    if (fract(v_uv.z) <= u_stripe) {\n"
        + "      acc = v_mine * v_a.y + acc * (1.0 - v_a.y);\n"
        + "      through *= 1.0 - v_a.y;\n"
        + "    }\n"
        + "    if (u <= v_p.x || u >= 1.0 - v_p.x) {\n"
        + "      acc = v_mine * ma + acc * (1.0 - ma);\n"
        + "      through *= 1.0 - ma;\n"
        + "    }\n"
        + "    if (v >= v_p.y && v <= v_p.z) {\n"
        + "      acc = v_mine * ma + acc * (1.0 - ma);\n"
        + "      through *= 1.0 - ma;\n"
        + "    }\n"
        + "  } else {\n"
        + "    float ru = v_p.x;\n"
        + "    float rv = v_p.y;\n"
        + "    if (u >= ru && u <= 1.0 - ru && v >= rv && v <= 1.0 - rv) {\n"
        + "      acc = v_core * v_a.x;\n"
        + "      through = 1.0 - v_a.x;\n"
        + "    } else {\n"
        + "      acc = v_mine * ma;\n"
        + "      through = 1.0 - ma;\n"
        + "    }\n"
        // the studs: three along each long edge, twice the rim deep; where two overlap both are laid on
        + "    bool wide = v_p.z > 0.5;\n"
        + "    float along = wide ? u : v;\n"
        + "    float across = wide ? v : u;\n"
        + "    float reach = wide ? ru : rv;\n"
        + "    float deep = 2.0 * (wide ? rv : ru);\n"
        + "    float edges = (across <= deep ? 1.0 : 0.0) + (across >= 1.0 - deep ? 1.0 : 0.0);\n"
        + "    float studs = 0.0;\n"
        + "    for (int k = 1; k <= 3; k++) {\n"
        + "      float t = float(k) * 0.25;\n"
        + "      if (along >= t - reach && along <= t + reach) studs += edges;\n"
        + "    }\n"
        + "    for (int k = 0; k < 6; k++) {\n"
        + "      if (float(k) < studs) {\n"
        + "        acc = v_mine * ma + acc * (1.0 - ma);\n"
        + "        through *= 1.0 - ma;\n"
        + "      }\n"
        + "    }\n"
        + "  }\n"
        + "  float cover = 1.0 - through;\n"
        + "  if (cover <= 0.0) discard;\n"
        + "  o_color = vec4(acc / cover, cover);\n"
        + "}\n";

    /**
     * Readies the mesh and the shader (made at the first call).
     *
     * @return false when the faces cannot be drawn this way after all: the caller draws them as before
     */
    boolean begin() {
        if (failed) return false;
        if (program != null) return true;
        try {
            // GLSL ES 3.00 on a phone; a desktop's GL 3 context takes 3.30 (or the phones' with -Dkk.glslEs=true)
            boolean es = Gdx.app.getType() != Application.ApplicationType.Desktop || Boolean.getBoolean("kk.glslEs");
            String version = es ? "#version 300 es\n" : "#version 330\n";
            ShaderProgram p = new ShaderProgram(version + VERTEX_SHADER, version + FRAGMENT_SHADER);
            if (!p.isCompiled()) {
                String log = p.getLog();
                p.dispose();
                throw new IllegalStateException(log);
            }
            program = p;
            make(1024);
        } catch (RuntimeException ex) {
            failed = true;
            if (Gdx.app != null) Gdx.app.error("BoxMesh", "key boxes drawn on the CPU", ex);
            dispose();
            return false;
        }
        return true;
    }

    /** A mesh with room for {@code n} quads, their indices set once. */
    private void make(int n) {
        if (mesh != null) mesh.dispose();
        n = Math.min(n, MAX_QUADS);
        mesh = new Mesh(false, 4 * n, 6 * n, new VertexAttribute(Usage.Position, 3, "a_position"),
            new VertexAttribute(Usage.Generic, 3, "a_uv"), new VertexAttribute(Usage.Generic, 3, "a_p"),
            new VertexAttribute(Usage.Generic, 4, "a_q"), new VertexAttribute(Usage.Generic, 1, "a_r"));
        short[] index = new short[6 * n];
        for (int q = 0; q < n; q++) { // as the CPU's two triangles of a face: 0 1 2, 0 2 3
            int o = 6 * q;
            int v = 4 * q;
            index[o] = (short) v;
            index[o + 1] = (short) (v + 1);
            index[o + 2] = (short) (v + 2);
            index[o + 3] = (short) v;
            index[o + 4] = (short) (v + 2);
            index[o + 5] = (short) (v + 3);
        }
        mesh.setIndices(index);
        room = n;
    }

    /** @return true while faces wait to be drawn ({@link #flush}) */
    boolean pending() {
        return quads > 0;
    }

    /**
     * A LANE MINE column's long face, as {@link View3D}'s columnFace made it: the rectangle from corner A of
     * {@code p3} across to B and along to D; across it runs from {@code sA} to {@code sB} round the column, along
     * from {@code yA} to {@code yD}; shaded by {@code shade} at {@code a}, its stripes drifted by {@code off}.
     */
    void column(float[] p3, int A, int B, int D, float sA, float sB, float yA, float yD, float shade, float a,
                float off, Matrix4 cam) {
        float du = sB - sA;
        float dv = yD - yA;
        float len = Math.abs(dv);
        if (du == 0f || dv == 0f) return;
        float p = NoteShapes.stripeAxisPeriod();
        // stripe k lies between the 45° lines y = s + c and y = s + c + sw, c = off + k·p: the phase y − s − off, in
        // periods, is within a stripe's width of a whole number below it; counted from near this face's first corner
        float t0 = (yA - sA - off) / p;
        float base = (float) Math.floor(t0);
        float tu = -du / p;
        float tv = dv / p;
        float ru = Math.min(0.25f, NoteShapes.LANE_MINE_RIM / Math.abs(du));
        float cap = Math.min(NoteShapes.LANE_MINE_CAP, len) / len;
        float c0 = dv > 0f ? 1f - cap : -1f; // to past the face's end: its last pixels' along may round over it
        float c1 = dv > 0f ? 2f : cap;
        Color core = Theme.MINE_CORE;
        Color m = Theme.MINE;
        float fa = core.a * NoteShapes.LANE_MINE_FILL_A * a;
        float sa = m.a * NoteShapes.STRIPE_A * a;
        float ma = m.a * a;
        int o = quad(cam);
        float t = t0 - base;
        o = vertex(o, p3, A, B, D, 0f, 0f, t, ru, c0, c1, shade, 0f, fa, sa, ma);
        o = vertex(o, p3, A, B, D, 1f, 0f, t + tu, ru, c0, c1, shade, 0f, fa, sa, ma);
        o = vertex(o, p3, A, B, D, 1f, 1f, t + tu + tv, ru, c0, c1, shade, 0f, fa, sa, ma);
        vertex(o, p3, A, B, D, 0f, 1f, t + tv, ru, c0, c1, shade, 0f, fa, sa, ma);
    }

    /**
     * A MINE box's face or an end of a LANE MINE column, as {@link View3D}'s mineFace made it: the rectangle from
     * corner A of {@code p3} along to B and to D, its dark core, red rims {@code rim} wide (a quarter of its shorter
     * side at most) and three studs on each long edge, shaded by {@code shade} at {@code a}.
     */
    void mine(float[] p3, int A, int B, int D, float shade, float a, float rim, Matrix4 cam) {
        float ux = p3[3 * B] - p3[3 * A];
        float uy = p3[3 * B + 1] - p3[3 * A + 1];
        float uz = p3[3 * B + 2] - p3[3 * A + 2];
        float vx = p3[3 * D] - p3[3 * A];
        float vy = p3[3 * D + 1] - p3[3 * A + 1];
        float vz = p3[3 * D + 2] - p3[3 * A + 2];
        float lu = (float) Math.sqrt(ux * ux + uy * uy + uz * uz);
        float lv = (float) Math.sqrt(vx * vx + vy * vy + vz * vz);
        if (!(lu > 0f) || !(lv > 0f)) return;
        float r = Math.min(rim, 0.25f * Math.min(lu, lv));
        float ru = r / lu;
        float rv = r / lv;
        float along = lu >= lv ? 1f : 0f;
        float ca = Theme.MINE_CORE.a * 0.92f * a;
        float ma = Theme.MINE.a * a;
        int o = quad(cam);
        o = vertex(o, p3, A, B, D, 0f, 0f, 0f, ru, rv, along, shade, 1f, ca, 0f, ma);
        o = vertex(o, p3, A, B, D, 1f, 0f, 0f, ru, rv, along, shade, 1f, ca, 0f, ma);
        o = vertex(o, p3, A, B, D, 1f, 1f, 0f, ru, rv, along, shade, 1f, ca, 0f, ma);
        vertex(o, p3, A, B, D, 0f, 1f, 0f, ru, rv, along, shade, 1f, ca, 0f, ma);
    }

    /**
     * Any other key box's face, as {@link View3D#drawBoxes} made it: the corners A, B, C and D of {@code p3} (the
     * triangles A B C and A C D) in colour c at {@code a}.
     */
    void plain(float[] p3, int A, int B, int C, int D, Color c, float a, Matrix4 cam) {
        int o = quad(cam);
        o = corner(o, p3, A, c, a);
        o = corner(o, p3, B, c, a);
        o = corner(o, p3, C, c, a);
        corner(o, p3, D, c, a);
    }

    private int corner(int o, float[] p3, int c, Color col, float a) {
        float[] w = verts;
        w[o] = p3[3 * c];
        w[o + 1] = p3[3 * c + 1];
        w[o + 2] = p3[3 * c + 2];
        w[o + 3] = 0f;
        w[o + 4] = 0f;
        w[o + 5] = 0f;
        w[o + 6] = col.r;
        w[o + 7] = col.g;
        w[o + 8] = col.b;
        w[o + 9] = 1f;
        w[o + 10] = 2f;
        w[o + 11] = a;
        w[o + 12] = 0f;
        w[o + 13] = 0f;
        return o + VERTEX;
    }

    /** @return where the next quad's vertices go in {@link #verts}: with room for it, what waits drawn when full */
    private int quad(Matrix4 cam) {
        if (quads == MAX_QUADS) flush(cam);
        int o = quads * 4 * VERTEX;
        if (verts.length < o + 4 * VERTEX) verts = java.util.Arrays.copyOf(verts, 2 * (o + 4 * VERTEX));
        quads++;
        return o;
    }

    /** The point u along A→B and v along A→D of the face, as {@link View3D}'s facePoint places it. */
    private int vertex(int o, float[] p3, int A, int B, int D, float u, float v, float phase, float p0, float p1,
                       float p2, float shade, float kind, float q2, float q3, float r) {
        float[] w = verts;
        int a = 3 * A;
        w[o] = p3[a] + u * (p3[3 * B] - p3[a]) + v * (p3[3 * D] - p3[a]);
        w[o + 1] = p3[a + 1] + u * (p3[3 * B + 1] - p3[a + 1]) + v * (p3[3 * D + 1] - p3[a + 1]);
        w[o + 2] = p3[a + 2] + u * (p3[3 * B + 2] - p3[a + 2]) + v * (p3[3 * D + 2] - p3[a + 2]);
        w[o + 3] = u;
        w[o + 4] = v;
        w[o + 5] = phase;
        w[o + 6] = p0;
        w[o + 7] = p1;
        w[o + 8] = p2;
        w[o + 9] = shade;
        w[o + 10] = kind;
        w[o + 11] = q2;
        w[o + 12] = q3;
        w[o + 13] = r;
        return o + VERTEX;
    }

    /** Draws the faces handed over since the last call, in their order, through the camera's {@code cam}. */
    void flush(Matrix4 cam) {
        if (quads == 0) return;
        if (room < quads) make(Math.max(quads, 2 * room));
        mesh.setVertices(verts, 0, quads * 4 * VERTEX);
        ShaderProgram p = program;
        p.bind();
        p.setUniformMatrix("u_cam", cam);
        Color core = Theme.MINE_CORE;
        Color m = Theme.MINE;
        p.setUniformf("u_core", core.r, core.g, core.b);
        p.setUniformf("u_mine", m.r, m.g, m.b);
        p.setUniformf("u_stripe", NoteShapes.stripeAxisWidth() / NoteShapes.stripeAxisPeriod());
        mesh.render(p, GL20.GL_TRIANGLES, 0, 6 * quads);
        quads = 0;
    }

    void dispose() {
        if (mesh != null) mesh.dispose();
        if (program != null) program.dispose();
        mesh = null;
        program = null;
        quads = 0;
        room = 0;
    }
}
