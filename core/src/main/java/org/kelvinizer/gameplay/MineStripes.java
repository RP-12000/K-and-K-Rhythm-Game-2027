package org.kelvinizer.gameplay;

import com.badlogic.gdx.Application;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;

/**
 * 轨道水雷柱子正面的斜条纹和钉子交给显卡分：原来每一条斜纹、每一颗钉子都在处理器上切好、各送一块，一根柱子几十块，
 * 上千根柱子同时立着的时候是一帧里最大的一块。现在一根柱子的斜纹只送一块、每边的钉子各一块，哪些像素落在条纹或钉子上
 * 由显卡按位置算。画出来的和原来一样（只差条纹边上的舍入）。需要 OpenGL ES 3.0；没有时不用本类，画法还是原来的。
 *
 * <p>The shared batch's shader while {@link NoteRenderer#drawBands} draws the LANE MINE columns' flat fronts in the 3D
 * view (Kelvin 2026-11-22 04:52 「即便发热也要达到至少45帧」, 06:43 the stress charts with a forest of standing mines).
 * A quad's texture coordinates are a pattern here, not a place in the atlas: u is the phase at the vertex, v how much
 * of each period is on, and a pixel is drawn where the fraction of its phase is no more than that, in the vertex
 * colour times the atlas's white as the batch's own shader draws it. So one quad over a column carries all its 45°
 * stripes and one down each rim all that rim's studs, where the CPU cut out and sent every stripe and stud by itself;
 * a plain quad has phase 0 and the whole period on. The pixels are the same but for rounding at the stripes' edges.
 * Needs GLES 3.0 ({@link #usable}); a shader that does not compile turns it off for the session.
 */
final class MineStripes {
    private static boolean failed;

    private ShaderProgram program;

    /** @return true when the columns' stripes can be drawn this way here ({@link LaneMesh#usable}, the shader made) */
    static boolean usable() {
        return !failed && LaneMesh.usable();
    }

    /** The batch's own vertex shader, the texture coordinates passed on in full precision. */
    private static final String VERTEX_SHADER = "in vec4 a_position;\n"
        + "in vec4 a_color;\n"
        + "in vec2 a_texCoord0;\n"
        + "uniform mat4 u_projTrans;\n"
        + "out vec4 v_color;\n"
        + "out highp vec2 v_pattern;\n"
        + "void main() {\n"
        + "  v_color = a_color;\n"
        + "  v_color.a = v_color.a * (255.0 / 254.0);\n"
        + "  v_pattern = a_texCoord0;\n"
        + "  gl_Position = u_projTrans * a_position;\n"
        + "}\n";

    /** The batch's own fragment shader at the atlas's white ({@code u_white}), where the pattern is on. */
    private static final String FRAGMENT_SHADER = "precision mediump float;\n"
        + "in lowp vec4 v_color;\n"
        + "in highp vec2 v_pattern;\n"
        + "uniform sampler2D u_texture;\n"
        + "uniform highp vec2 u_white;\n"
        + "out vec4 o_color;\n"
        + "void main() {\n"
        + "  if (fract(v_pattern.x) > v_pattern.y) discard;\n"
        + "  o_color = v_color * texture(u_texture, u_white);\n"
        + "}\n";

    /** @return the shader, made at the first call; null when it cannot be made: the caller draws as before */
    ShaderProgram program() {
        if (failed) return null;
        if (program != null) return program;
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
        } catch (RuntimeException ex) {
            failed = true;
            if (Gdx.app != null) Gdx.app.error("MineStripes", "mine columns' stripes drawn on the CPU", ex);
            return null;
        }
        return program;
    }

    void dispose() {
        if (program != null) program.dispose();
        program = null;
    }
}
