package org.kelvinizer.gameplay;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Matrix4;
import org.kelvinizer.elements.Chart;
import org.kelvinizer.elements.LaneLayout;
import org.kelvinizer.elements.Line;
import org.kelvinizer.elements.Note;
import org.kelvinizer.elements.Sea;
import org.kelvinizer.fx.HitFx;
import org.kelvinizer.play.Judgement;
import org.kelvinizer.ui.Anim;
import org.kelvinizer.ui.Draw;
import org.kelvinizer.ui.Theme;

/**
 * 浪花命中效果：一整条柔和光带从判定线浮起、散开，被抬起的水退回淡出，并短暂变暗；潮汐按住时，细光带按
 * 固定节奏不断浮起。轨道分开时（v7 的轨道都是）只在浪花跨过的每条轨道上各出一段，3D 里是贴着那条轨道的立体光带。
 * The TIDE hit effect, v3 (DESIGN §19.2, §20.3, §21.1, §21.6): a soft
 * window-wide band of light lifts off the hit line and floats away as a whole, dissolves, and the
 * water it lifted slides back and fades under a brief darkening; a running TIDE STREAM keeps thin
 * bands peeling off its line on a fixed clock. There is no point effect at the touch x: TIDE hits
 * never reach {@link HitFx}.
 *
 * <ul>
 *   <li><b>Hit</b> ({@link #hit}): across the window (inset {@value #INSET} at each end, soft
 *       ends), from the hit line toward the other line (up from the lower line, down from the
 *       upper line). <i>Rise</i> 0–380 ms: a Gaussian band (exp(−(d/σ)²), σ {@value #BAND_SIGMA},
 *       no core, no line), peak α {@value #BAND_A}, its centre floating {@code pow2Out} to
 *       {@link #REACH_RESONANCE} of the gap (ECHO: lower, {@link #REACH_ECHO}, and fainter,
 *       α × {@value #ECHO_K}, as in the approved mock-up); beneath it the lifted
 *       water, α .15 × (0.35 at the line → 1 at the band) with a soft 55-unit top edge.
 *       <i>Dissolve</i> 300–480 ms: σ × 2.2 while the band fades out. <i>Recede</i> 380–900 ms:
 *       no band; the water's top edge falls back to the line ({@code pow2In}) while it fades.
 *       <i>Veil</i> {@code #02040F}: peak α .16 at 480 ms, gone by 850 ms, over the hit half of
 *       the gap and half as strong over the far half. The line itself swells
 *       ({@link FieldRenderer#swell}) instead of the point ripple.</li>
 *   <li><b>Colours</b> (DESIGN §21.1, §21.6): RESONANCE in {@code tide} on the lower line and
 *       {@code skyTide} on the upper line, ECHO in {@code echo} on both.</li>
 *   <li><b>Several at once</b>: one effect per line per frame (a TIDE group, or TIDEs judged in
 *       the same frame, keep the larger reach); a new one on the same line restarts it; both lines
 *       play at once, floating toward each other. LOST plays nothing.</li>
 *   <li><b>TIDE STREAM</b>: while one runs, its line keeps the low tide level (12 % of the gap,
 *       α .12 breathing ± .03 at 1.2 Hz, the same whether or not a finger covers the line just
 *       then). One emitter per running TIDE STREAM peels thin bands (σ {@value #STREAM_SIGMA},
 *       α {@value #STREAM_A}) off the line at {@link HitFx#holdRate}, the lane STREAM hold particle
 *       rate (22/s High, 12/s Low, none Off); each floats 25 % of the gap in 600 ms
 *       ({@code pow2Out}) while it dims. Band k is born at {@code head + k / rate}, {@code head}
 *       being the stream's head judgement time from the engine, so finger or key swaps never
 *       pause, restart or shift the bands (DESIGN §20.3). {@link #complete}: one rise/recede at
 *       30 % without veil; {@link #drain} (a break): the level drains to the line over 150 ms
 *       under a veil of α .12. Either way emission stops and the bands in flight finish.</li>
 *   <li>{@code reduceFlashing}: α × .5, no veil, reach at most 30 %. Particle quality Off keeps
 *       the rise and recede, without the dissolve widening, the line swell or the stream bands.</li>
 *   <li><b>Separate lanes</b> (all of chart format v7's; Kelvin 2026-11-11 05:30 「原来的那种，但只在那些跨过的轨道+变成
 *       三维」): every part plays per column instead of across the window, on each column the TIDE spans
 *       ({@link #columns}; with no lanes listed, every column): from that column's line toward its other line, across
 *       its width without soft ends, and without the line swell. In 3D a column's part is a box as wide and deep as the
 *       column, through the lane's frame: its strips on the four upright faces at {@value #FACE_K} α each (facing
 *       straight the front and back lie over each other as the one strip did), each band also a sheet across the box
 *       at its centre ({@link #face}).</li>
 * </ul>
 *
 * <p><b>Layering and blend.</b> Drawn in normal block A after the lane field
 * ({@link FieldRenderer#drawUnder}) and before the HUD shapes, so it lies above the backdrop and
 * lane field and beneath the notes, the judgement word and the HUD (DESIGN §19.2). The design draws
 * the bands, the water and the level additively; an additive pass beneath the notes would cost a
 * blend switch, i.e. two more draw calls. They are drawn with the normal blend instead, in an
 * additive-equivalent colour: colour c at α becomes {@link #FIELD} + c / {@link #ADD_GAIN} at
 * α × {@link #ADD_GAIN}, which over {@code FIELD} (the field colour measured in game beneath the
 * gap) adds exactly c × α, and over the field's other dark blues stays within a few percent of α
 * of it. Plain normal blending instead loses α × the background, mostly in blue, so the band would
 * read greener and dimmer than the approved mock-up clip of the TIDE drop (v4).
 * A band also lies on the lifted water or the level, which the normal blend would partly cover:
 * its α is divided by (1 − the α beneath its centre) ({@link #over}), so the stack adds up there
 * as the additive design does. The veil is a normal-blend darkening by design. Bands use the
 * {@code glow_v} gaussian of the shared atlas, the water and the veils vertex-coloured
 * {@code white}: per-vertex quads, no extra draw call, no allocation after construction. Hit
 * effects run on run seconds, stream bands on the engine's judge time; both freeze while paused.
 */
final class TideWash {
    // ---- hit (rise / dissolve / recede / veil), seconds
    static final float RISE_SEC = 0.38f;
    static final float DISSOLVE_FROM_SEC = 0.30f;
    static final float DISSOLVE_TO_SEC = 0.48f;
    static final float RECEDE_FROM_SEC = 0.38f;
    static final float END_SEC = 0.90f;
    static final float VEIL_FROM_SEC = 0.38f;
    static final float VEIL_PEAK_SEC = 0.48f;
    static final float VEIL_END_SEC = 0.85f;
    /** Fade-in of the band and water at the line (not in the design; keeps the band from popping on). */
    static final float BAND_IN_SEC = 0.04f;
    /** Band profile exp(−(d/σ)²) (world units). */
    static final float BAND_SIGMA = 30f;
    static final float DISSOLVE_WIDEN = 2.2f;
    static final float BAND_A = 0.30f;
    static final float WATER_A = 0.15f;
    /** Water α at the line, as a share of {@link #WATER_A} (1 at the band). */
    static final float WATER_LINE_K = 0.35f;
    /** Soft top edge of the lifted water (world units). */
    static final float WATER_EDGE = 55f;
    static final float VEIL_A = 0.16f;
    /** Veil strength on the far half of the gap, as a share of the hit half. */
    static final float VEIL_FAR_K = 0.5f;
    /** Half height of the soft step between the veil's hit half and far half (world units). */
    static final float VEIL_STEP = 40f;
    /** Reach of a RESONANCE hit (fraction of the gap between the lines). */
    static final float REACH_RESONANCE = 0.45f;
    /** Reach of an ECHO hit. */
    static final float REACH_ECHO = 0.30f;
    /**
     * α factor of an ECHO rise/recede and its line swell: the approved mock-up draws ECHO "lower and
     * fainter" (its caption: 浮得低一些、淡一些); measured on {@code v4_tide_drop.mp4}, its ECHO
     * band peaks at .72 of the RESONANCE band on both lines.
     */
    static final float ECHO_K = 0.72f;
    /** Reach of the rise/recede of a completed TIDE STREAM. */
    static final float REACH_COMPLETE = 0.30f;
    /** Reach cap with {@code reduceFlashing}. */
    static final float REACH_REDUCED = 0.30f;
    // ---- TIDE STREAM level, drain and light bands
    /** Tide level of a running TIDE STREAM (fraction of the gap). */
    static final float LEVEL_REACH = 0.12f;
    static final float LEVEL_A = 0.12f;
    static final float LEVEL_BREATH = 0.03f;
    static final float LEVEL_HZ = 1.2f;
    static final float LEVEL_RISE_SEC = 0.18f;
    static final float LEVEL_FALL_SEC = 0.25f;
    static final float DRAIN_SEC = 0.15f;
    static final float DRAIN_VEIL_A = 0.12f;
    /** Stream band profile exp(−(d/σ)²) (world units). */
    static final float STREAM_SIGMA = 9f;
    static final float STREAM_A = 0.13f;
    /** Travel of a stream band (fraction of the gap) over its life. */
    static final float STREAM_TRAVEL = 0.25f;
    static final float STREAM_LIFE_MS = 600f;
    /**
     * A stream whose emitter starts later than this after its head (judge ms) was running while
     * the bands were off (quality Off): its bands start now instead of replaying the past.
     */
    static final float LATE_START_MS = 250f;
    /** Emitters (band segments) at once: one per running TIDE STREAM, plus ending ones. */
    static final int MAX_EMITTERS = 12;
    // ---- additive-equivalent drawing (see the class notes)
    /** Field colour beneath the gap that the normal-blend draw is matched to (measured in game). */
    static final Color FIELD = new Color(0x0B1A35FF);
    /** α factor of the additive-equivalent draw; at least 1.26 keeps every wash colour within 1. */
    static final float ADD_GAIN = 1.3f;
    // ---- geometry
    /** Inset of every band, water and veil from each window end (world units). */
    static final float INSET = 12f;
    /** Soft end of the bands, water and veils inside the inset (world units). */
    static final float END_FEATHER = 24f;
    /**
     * Smallest gap the effect measures (lines closer than two judgement zones still get one), in reference
     * units; the world gap is stretched with the zones ({@link Field#dist}).
     */
    static final float MIN_GAP = 2f * org.kelvinizer.Params.JUDGE_BAND_HALF;
    /** {@code glow_v} height per unit of σ: its profile is exp(−4.5 t²) over t ∈ [−1, 1]. */
    static final float GLOW_V_PER_SIGMA = 2f * (float) Math.sqrt(4.5);
    /** Quads per horizontal strip (two soft ends and the middle). */
    static final int STRIP_QUADS = 3;
    static final int LEVEL_QUADS = 2 * STRIP_QUADS;
    static final int WATER_QUADS = 2 * STRIP_QUADS;
    static final int BAND_QUADS = STRIP_QUADS;
    static final int VEIL_QUADS = 3 * STRIP_QUADS;
    /** α factor of each upright face of a column's box in 3D (separate lanes, see the class notes). */
    static final float FACE_K = 0.5f;
    /** Quads of a strip on a column's box (its four upright faces), and of a band there (and its sheet). */
    static final int BOX_STRIP_QUADS = 4;
    static final int BOX_BAND_QUADS = BOX_STRIP_QUADS + 1;

    private final Batch batch;
    private final Texture tex;
    private final FieldRenderer field;
    private final float wu;
    private final float wv;
    private final float gu;
    private final float gv0;
    private final float gv1;
    private final float[] q = new float[20];
    /** Column edges of the current window: outer left, inner left, inner right, outer right. */
    private float xa, xb, xc, xd;
    /** True while the strips have soft ends (the window, a sea); false on a lane's column ({@link #column}). */
    private boolean soft = true;
    // the column drawn now ({@link #column}): its line's y, toward its other line, their gap; in 3D its box
    private float colY, colDir, colGap;
    /** True while the parts go on the four upright faces of the column's box ({@link #face}). */
    private boolean box;
    /** The depth of the box's back (view units, negative inward) and the column's edges. */
    private float boxZ, boxL, boxR;
    /** The projection of the column's front (through its lane's frame), a face's own and its local map. */
    private final Matrix4 pose = new Matrix4();
    private final Matrix4 faceP = new Matrix4();
    private final Matrix4 faceM = new Matrix4();

    /** True over separate lanes: every part plays per column ({@link #columns}). */
    private boolean apart;
    /** Columns this chart: 1 (the window) unless {@link #apart}, then the lane count. */
    private int cols = 1;
    /** The columns {@link #columns} found last. */
    private int[] spanCols = new int[8];
    /** The engine of the last {@link #update}, for the triggers that name none. */
    private GameEngine eng;
    // hit effect per line and column ([line][column]; column 0 the window unless apart)
    private final float[][] effT = new float[Line.COUNT][1];
    private final float[][] effReach = new float[Line.COUNT][1];
    private final boolean[][] effVeil = new boolean[Line.COUNT][1];
    private final boolean[][] effEcho = new boolean[Line.COUNT][1];
    // hit effect of the latest TIDE on a sea (Kelvin 2026-11-07 16:04): along that sea, turned with it
    private Sea sea;
    private Line seaLine;
    private float seaT;
    private float seaReach;
    private boolean seaEcho;
    private final Matrix4 seaSaved = new Matrix4();
    /** The 3D view this frame, for a turned sea's frame ({@link #setSpace}); null while flat. */
    private View3D space;
    private final Matrix4 seaTurn = new Matrix4();
    // tide level and drain per line and column
    private final float[][] level = new float[Line.COUNT][1];
    private final float[][] drainT = new float[Line.COUNT][1];
    private final float[][] drainH = new float[Line.COUNT][1];
    private final float[][] drainA = new float[Line.COUNT][1];
    /** Per line and column: a running TIDE STREAM covers it ({@link #markRunning}). */
    private final boolean[][] running = new boolean[Line.COUNT][1];
    /**
     * False while every column is at rest (no hit effect, level or drain on it or still to come, none under a running
     * TIDE STREAM): a frame's passes over the columns are left out then (Kelvin 2026-11-21, weaker devices: My Soul
     * Deep has 7 693 columns and 16 TIDEs in all). Whatever starts something on a column sets it, and so does a clock
     * that steps back (an effect that was over may run again); {@link #update} clears it when it finds all at rest.
     */
    private boolean awake;
    /** True when a column of {@link #running} was marked since the last time all were cleared. */
    private boolean marked;
    /**
     * The first and last column something may be going on over (none while the last is the lesser): every other one
     * is at rest on both lines and under no band, so a frame's passes go over these only (Kelvin 2026-11-22, weaker
     * devices: a stress chart has 15 380 columns and one TIDE at a time). {@link #reach} widens them, and
     * {@link #update} draws them in again.
     */
    private int first = Integer.MAX_VALUE;
    private int last = -1;
    /** True till the next {@link #update} when any column may be going on: the clock stepped back, or they changed. */
    private boolean whole;
    // band emitters (struct of arrays); a rate change splits an emitter into segments
    /** Over separate lanes, per emitter: {@link #stamp} on each column its TIDE STREAM spans this frame. */
    private final int[][] emCol = new int[MAX_EMITTERS][0];
    private final int[] emColN = new int[MAX_EMITTERS];
    private int stamp;
    private final boolean[] emActive = new boolean[MAX_EMITTERS];
    private final boolean[] emSeen = new boolean[MAX_EMITTERS];
    private final int[] emNote = new int[MAX_EMITTERS];
    private final int[] emLine = new int[MAX_EMITTERS];
    private final boolean[] emEcho = new boolean[MAX_EMITTERS];
    /** Head judgement time of the stream (judge ms): band k is born at origin + k·period. */
    private final double[] emOrigin = new double[MAX_EMITTERS];
    private final double[] emPeriod = new double[MAX_EMITTERS];
    /** The segment's bands are born after this time (exclusive; −∞ from the head on). */
    private final double[] emFrom = new double[MAX_EMITTERS];
    /** ... and at or before this one (+∞ while the segment emits). */
    private final double[] emEnd = new double[MAX_EMITTERS];
    // rate change scratch (no allocation)
    private final int[] reNote = new int[MAX_EMITTERS];
    private final int[] reLine = new int[MAX_EMITTERS];
    private final boolean[] reEcho = new boolean[MAX_EMITTERS];
    private final double[] reOrigin = new double[MAX_EMITTERS];

    private boolean reduce;
    private int quality = HitFx.QUALITY_HIGH;
    private float rate = HitFx.holdRate(HitFx.QUALITY_HIGH);
    private float now;
    private double songMs;
    private long triggers;
    private long swells;

    /** Creates the effect over the shared atlas; the line swell of a hit goes to {@code field}. */
    TideWash(Draw draw, FieldRenderer field) {
        this(draw.batch(), draw.atlasTexture(), draw.white(), draw.glowV(), field);
    }

    /**
     * Creates the effect over the regions {@code white} and {@code glowV} of {@code tex}, drawn
     * into {@code batch}; {@code field} may be null (no line swell). Tests use it with a
     * recording batch, without GL.
     */
    /** Sets the 3D view the field is drawn through this frame, or null while flat. */
    void setSpace(View3D space) {
        this.space = space;
    }

    TideWash(Batch batch, Texture tex, TextureRegion white, TextureRegion glowV, FieldRenderer field) {
        this.field = field;
        this.batch = batch;
        this.tex = tex;
        wu = 0.5f * (white.getU() + white.getU2());
        wv = 0.5f * (white.getV() + white.getV2());
        gu = 0.5f * (glowV.getU() + glowV.getU2());
        gv0 = glowV.getV();
        gv1 = glowV.getV2();
        clear();
    }

    /** Clears every running effect, level, drain and stream band. */
    void clear() {
        for (int l = 0; l < Line.COUNT; l++) {
            java.util.Arrays.fill(effT[l], -100f);
            java.util.Arrays.fill(effReach[l], 0f);
            java.util.Arrays.fill(effVeil[l], false);
            java.util.Arrays.fill(effEcho[l], false);
            java.util.Arrays.fill(level[l], 0f);
            java.util.Arrays.fill(drainT[l], -100f);
            java.util.Arrays.fill(drainH[l], 0f);
            java.util.Arrays.fill(drainA[l], 0f);
        }
        for (int s = 0; s < MAX_EMITTERS; s++) emActive[s] = false;
        sea = null;
        seaT = -100f;
        awake = false;
        first = Integer.MAX_VALUE;
        last = -1;
        whole = false;
    }

    /**
     * Sets this frame's style: {@code reduceFlashing} (α × .5, no veil, reach ≤ 30 %) and the
     * particle quality ({@code HitFx.QUALITY_*}: the stream band rate; Off also drops the dissolve
     * widening and the line swell). A rate change ends the emitting segments now and continues
     * them at the new rate on the same head clock.
     */
    void setStyle(boolean reduceFlashing, int particleQuality) {
        reduce = reduceFlashing;
        quality = particleQuality;
        float r = HitFx.holdRate(particleQuality);
        if (r == rate) return;
        rate = r;
        int n = 0;
        for (int s = 0; s < MAX_EMITTERS; s++) {
            if (!emActive[s] || emEnd[s] != Double.POSITIVE_INFINITY) continue;
            emEnd[s] = songMs;
            reNote[n] = emNote[s];
            reLine[n] = emLine[s];
            reEcho[n] = emEcho[s];
            reOrigin[n] = emOrigin[s];
            n++;
        }
        if (rate <= 0f) return;
        for (int j = 0; j < n; j++) segment(reNote[j], reLine[j], reEcho[j], reOrigin[j], songMs);
    }

    // ------------------------------------------------------------------ triggers

    /** {@link #hit(GameEngine, int, Line, boolean, float)} of no TIDE in particular (separate lanes: every column). */
    void hit(Line line, boolean resonance, float now) {
        hit(eng, -1, line, resonance, now);
    }

    /**
     * A TIDE (drop or TIDE STREAM head, or a whole group) judged on {@code line} at run time
     * {@code now}: the rise, dissolve, recede and veil (RESONANCE reaches 45 % of the gap, ECHO
     * 30 %) and, unless the particle quality is Off, the line swell. Over separate lanes TIDE {@code note}'s, on each
     * column it spans and along each sea it spans ({@link #hitSea}), without the swell.
     */
    void hit(GameEngine e, int note, Line line, boolean resonance, float now) {
        if (line == null) return;
        triggers++;
        boolean look = false;
        for (int k = 0, n = columns(e, note); k < n; k++) {
            look |= start(line, spanCols[k], resonance ? REACH_RESONANCE : REACH_ECHO, true, !resonance, now);
        }
        if (look && !apart && quality != HitFx.QUALITY_OFF) {
            swells++;
            if (field != null) {
                field.swell(line, colour(line, !resonance), (reduce ? 0.5f : 1f) * (resonance ? 1f : ECHO_K), now);
            }
        }
        Note n = apart && e != null && note >= 0 ? e.chart().note(note) : null;
        for (int k = 0; n != null && k < n.spanCount(); k++) {
            int j = n.spanValue(k);
            if (!n.spanSea(k) || j < 0 || j >= e.chart().seas().size()) continue;
            hitSea(e.chart().seas().get(j), line, resonance, now);
        }
    }

    /**
     * A TIDE on sea {@code s} judged: the hit's rise, dissolve and recede along that sea instead of along
     * {@code line} (its colour and direction), turned with the sea; no veil and no line swell. One at a time.
     */
    void hitSea(Sea s, Line line, boolean resonance, float now) {
        float reach = resonance ? REACH_RESONANCE : REACH_ECHO;
        if (s == null || line == null || (seaT == now && sea == s && reach <= seaReach)) return;
        triggers++;
        sea = s;
        seaLine = line;
        seaT = now;
        seaReach = reach;
        seaEcho = !resonance;
    }

    private boolean seaActive() {
        float t = now - seaT;
        return sea != null && t >= 0f && t < END_SEC;
    }

    /** {@link #complete(GameEngine, int, Line, boolean, float)} of no particular TIDE STREAM. */
    void complete(Line line, boolean resonance, float now) {
        complete(eng, -1, line, resonance, now);
    }

    /**
     * TIDE STREAM {@code note} of {@code line} completed: one rise/recede at 30 % in its head's colour, no veil (over
     * separate lanes on each column it spans).
     */
    void complete(GameEngine e, int note, Line line, boolean resonance, float now) {
        if (line == null) return;
        triggers++;
        for (int k = 0, n = columns(e, note); k < n; k++) {
            start(line, spanCols[k], REACH_COMPLETE, false, !resonance, now);
        }
    }

    /**
     * Starts (or, in the same frame, merges into) the effect of a line's column c.
     *
     * @return true when the effect starts or takes this trigger's look
     */
    private boolean start(Line line, int c, float reach, boolean veil, boolean echo, float t) {
        int l = line.ordinal();
        reach(c);
        if (effT[l][c] == t) { // one effect per line and column per frame: keep the larger reach
            effVeil[l][c] |= veil;
            if (reach <= effReach[l][c]) return false;
            effReach[l][c] = reach;
            effEcho[l][c] = echo;
            return true;
        }
        effT[l][c] = t;
        effReach[l][c] = reach;
        effVeil[l][c] = veil;
        effEcho[l][c] = echo;
        awake = true;
        return true;
    }

    /** {@link #drain(GameEngine, int, Line, float)} of no particular TIDE STREAM. */
    void drain(Line line, float now) {
        drain(eng, -1, line, now);
    }

    /**
     * TIDE STREAM {@code note} of {@code line} broke: its level drains back to the line over 150 ms, unless another
     * running one keeps it up (over separate lanes on each column it spans that no other running one spans).
     */
    void drain(GameEngine e, int note, Line line, float now) {
        if (line == null || !apart && e != null && e.tideRunning(line)) return;
        int l = line.ordinal();
        if (apart) markRunning(e, note);
        for (int k = 0, n = columns(e, note); k < n; k++) {
            int c = spanCols[k];
            if (apart && running[l][c] || level[l][c] <= 0.001f) continue;
            awake = true;
            reach(c);
            drainT[l][c] = now;
            drainH[l][c] = level[l][c] * LEVEL_REACH;
            drainA[l][c] = levelAlpha(l, c, now);
            level[l][c] = 0f;
        }
    }

    /**
     * Puts into {@link #spanCols} the columns the effects of TIDE {@code note} go to (after {@link #fit}): 0, the
     * window, unless the lanes are separate; then the columns it spans this frame, as its pieces are drawn
     * ({@link NoteRenderer}): its listed lanes (none for one on a sea), else (or for note −1) every column, only active
     * ones with a width.
     *
     * @return how many
     */
    int columns(GameEngine e, int note) {
        fit(e);
        if (!apart || e == null) {
            spanCols[0] = 0;
            return 1;
        }
        LaneLayout lay = e.layout();
        Chart chart = e.chart();
        Note n = note >= 0 && chart != null ? chart.note(note) : null;
        if (n != null && n.sea() != null) return 0;
        boolean listed = n != null && n.spanCount() > 0;
        int count = 0;
        for (int k = 0; k < (listed ? n.spanCount() : cols); k++) {
            int i = k;
            if (listed) {
                if (n.spanSea(k)) continue;
                i = chart.laneIndexOf(n.spanValue(k));
            }
            if (i < 0 || i >= cols || !lay.active(i) || !(lay.columnWidth(i) > 0f)) continue;
            if (count == spanCols.length) spanCols = java.util.Arrays.copyOf(spanCols, 2 * count);
            spanCols[count++] = i;
        }
        return count;
    }

    /** @return column k of those {@link #columns} found last */
    int column(int k) {
        return spanCols[k];
    }

    /** Reads whether {@code e}'s lanes are separate and makes room for as many columns as it has. */
    private void fit(GameEngine e) {
        if (e == null) return;
        LaneLayout lay = e.layout();
        boolean was = apart;
        int had = cols;
        apart = lay.separate();
        cols = apart ? Math.max(1, lay.count()) : 1;
        if (apart != was || cols != had) whole = true;
        int have = effT[0].length;
        if (cols <= have) return;
        int n = Math.max(cols, 2 * have);
        for (int l = 0; l < Line.COUNT; l++) {
            effT[l] = grow(effT[l], n, -100f);
            effReach[l] = grow(effReach[l], n, 0f);
            effVeil[l] = java.util.Arrays.copyOf(effVeil[l], n);
            effEcho[l] = java.util.Arrays.copyOf(effEcho[l], n);
            level[l] = grow(level[l], n, 0f);
            drainT[l] = grow(drainT[l], n, -100f);
            drainH[l] = grow(drainH[l], n, 0f);
            drainA[l] = grow(drainA[l], n, 0f);
            running[l] = java.util.Arrays.copyOf(running[l], n);
        }
    }

    private static float[] grow(float[] a, int n, float fill) {
        float[] b = java.util.Arrays.copyOf(a, n);
        java.util.Arrays.fill(b, a.length, n, fill);
        return b;
    }

    /** Marks {@link #running} the line and columns of every running TIDE STREAM but {@code except}'s. */
    private void markRunning(GameEngine e, int except) {
        fit(e);
        if (marked) { // none marked since they were cleared: all clear still
            for (int l = 0; l < Line.COUNT; l++) java.util.Arrays.fill(running[l], false);
            marked = false;
        }
        if (e == null) return;
        if (!apart) {
            for (int l = 0; l < Line.COUNT; l++) {
                running[l][0] = e.tideRunning(Line.of(l));
                if (running[l][0]) marked = awake = true;
            }
            return;
        }
        Chart chart = e.chart();
        for (int k = 0; chart != null && k < e.activeHoldCount(); k++) {
            int i = e.activeHold(k);
            Note n = chart.note(i);
            if (i == except || !n.isTideStream() || n.line() == null) continue;
            boolean[] r = running[n.line().ordinal()];
            for (int j = 0, m = columns(e, i); j < m; j++) {
                r[spanCols[j]] = true;
                marked = awake = true;
                reach(spanCols[j]);
            }
        }
    }

    // ------------------------------------------------------------------ update

    /**
     * Per frame, after the events of the frame: eases each line's (column's) tide level toward "a TIDE
     * STREAM of this line runs (over it)" and keeps one band emitter per running TIDE STREAM.
     *
     * @param dt  run delta (0 while paused)
     * @param now run seconds
     */
    void update(float dt, GameEngine e, float now) {
        if (now < this.now) awake = whole = true;
        this.now = now;
        eng = e;
        songMs = e.judgeMs();
        markRunning(e, -1);
        int from = from();
        int to = to();
        first = Integer.MAX_VALUE; // drawn in to the columns not at rest, and those under a band
        last = -1;
        whole = false;
        boolean rest = true;
        for (int l = 0; awake && l < Line.COUNT; l++) {
            for (int c = from; c <= to; c++) {
                if (running[l][c]) {
                    level[l][c] = Math.min(1f, level[l][c] + dt / LEVEL_RISE_SEC);
                    drainT[l][c] = -100f;
                } else if (level[l][c] > 0f) {
                    level[l][c] = Math.max(0f, level[l][c] - dt / LEVEL_FALL_SEC);
                }
                // at rest: nothing on it now, and no effect or drain timed after now
                boolean still = !running[l][c] && !(level[l][c] > 0f) && !(now - effT[l][c] < END_SEC)
                    && !(now - drainT[l][c] < DRAIN_SEC);
                if (!still) reach(c);
                rest &= still;
            }
        }
        if (rest) awake = false;
        updateEmitters(e);
        stamp++;
        for (int s = 0; apart && s < MAX_EMITTERS; s++) { // the columns each emitter's bands go over this frame
            emColN[s] = 0;
            if (!emActive[s]) continue;
            if (emCol[s].length < cols) emCol[s] = java.util.Arrays.copyOf(emCol[s], cols);
            emColN[s] = columns(e, emNote[s]);
            for (int j = 0; j < emColN[s]; j++) {
                emCol[s][spanCols[j]] = stamp;
                reach(spanCols[j]);
            }
        }
    }

    /** Widens the columns something may be going on over to take in column c. */
    private void reach(int c) {
        if (c < first) first = c;
        if (c > last) last = c;
    }

    /** @return the first column a frame's pass goes over: {@link #first}, or column 0 (one window; {@link #whole}) */
    private int from() {
        return whole || !apart ? 0 : Math.max(0, first);
    }

    /** @return the last column a frame's pass goes over (less than {@link #from} when there is none) */
    private int to() {
        return whole || !apart ? cols - 1 : Math.min(cols - 1, last);
    }

    private void updateEmitters(GameEngine e) {
        for (int s = 0; s < MAX_EMITTERS; s++) emSeen[s] = false;
        Chart chart = e.chart();
        if (chart != null) {
            for (int k = 0; k < e.activeHoldCount(); k++) {
                int i = e.activeHold(k);
                Note n = chart.note(i);
                if (!n.isTideStream()) continue;
                int s = emitting(i);
                if (s < 0 && rate > 0f) {
                    float head = e.noteResolvedMs(i);
                    double origin = Float.isNaN(head) ? songMs : head;
                    double from = songMs - origin > LATE_START_MS ? songMs : Double.NEGATIVE_INFINITY;
                    s = segment(i, n.line().ordinal(), e.noteJudgement(i) == Judgement.ECHO, origin, from);
                }
                if (s >= 0) emSeen[s] = true;
            }
        }
        for (int s = 0; s < MAX_EMITTERS; s++) {
            if (!emActive[s]) continue;
            if (emEnd[s] == Double.POSITIVE_INFINITY && !emSeen[s]) {
                // the stream ended (completed or broke): emission stops at its end time
                float end = chart != null ? e.noteResolvedMs(emNote[s]) : Float.NaN;
                emEnd[s] = Float.isNaN(end) ? songMs : Math.min(songMs, end);
            }
            if (emEnd[s] != Double.POSITIVE_INFINITY && songMs - emEnd[s] >= STREAM_LIFE_MS) emActive[s] = false;
        }
    }

    /** Slot of the emitting segment of note {@code i}, or −1. */
    private int emitting(int i) {
        for (int s = 0; s < MAX_EMITTERS; s++) {
            if (emActive[s] && emNote[s] == i && emEnd[s] == Double.POSITIVE_INFINITY) return s;
        }
        return -1;
    }

    /**
     * Starts an emitting segment in a free slot, else in the ended segment that ended first
     * (its last bands vanish early); −1 when every slot emits.
     */
    private int segment(int note, int line, boolean echo, double origin, double from) {
        int slot = -1;
        double first = Double.POSITIVE_INFINITY;
        for (int s = 0; s < MAX_EMITTERS; s++) {
            if (!emActive[s]) {
                slot = s;
                break;
            }
            if (emEnd[s] < first) {
                first = emEnd[s];
                slot = s;
            }
        }
        if (slot < 0) return -1;
        emActive[slot] = true;
        emNote[slot] = note;
        emLine[slot] = line;
        emEcho[slot] = echo;
        emOrigin[slot] = origin;
        emPeriod[slot] = 1000.0 / rate;
        emFrom[slot] = from;
        emEnd[slot] = Double.POSITIVE_INFINITY;
        return slot;
    }

    // ------------------------------------------------------------------ queries

    /** @return true when nothing is drawn this frame. */
    boolean idle() {
        for (int l = 0; awake && l < Line.COUNT; l++) {
            for (int c = from(), to = to(); c <= to; c++) {
                if (effActive(l, c) || level[l][c] > 0f || drainActive(l, c)) return false;
            }
        }
        if (seaActive()) return false;
        for (int s = 0; s < MAX_EMITTERS; s++) {
            if (emActive[s]) return false;
        }
        return true;
    }

    private boolean effActive(int l, int c) {
        float t = now - effT[l][c];
        return t >= 0f && t < END_SEC;
    }

    private boolean drainActive(int l, int c) {
        float t = now - drainT[l][c];
        return t >= 0f && t < DRAIN_SEC;
    }

    /** @return true when emitter s's bands go over column c ({@link #update}; the window always) */
    private boolean emits(int s, int c) {
        return !apart || c < emCol[s].length && emCol[s][c] == stamp;
    }

    /**
     * @return upper bound of the quads {@link #draw} submits this frame (call after
     *         {@link #update} and {@link #setStyle}); feeds the trail budget, since block A can
     *         share a flush with block B
     */
    int quadsBound() {
        int sq = apart ? BOX_STRIP_QUADS : STRIP_QUADS;
        int n = 0;
        for (int l = 0; awake && l < Line.COUNT; l++) {
            for (int c = from(), to = to(); c <= to; c++) {
                if (effActive(l, c)) n += 5 * sq + (apart ? BOX_BAND_QUADS : BAND_QUADS); // water, veil, band
                if (drainActive(l, c)) n += 5 * sq; // level, veil
                else if (level[l][c] > 0f) n += 2 * sq;
            }
        }
        if (seaActive()) n += WATER_QUADS + BAND_QUADS;
        for (int s = 0; s < MAX_EMITTERS; s++) {
            if (!emActive[s] || !apart && duplicate(s, 0)) continue;
            int bands = (int) Math.max(0L, bandLast(s) - bandFirst(s) + 1);
            n += apart ? BOX_BAND_QUADS * bands * emColN[s] : BAND_QUADS * bands;
        }
        return n;
    }

    private float levelAlpha(int l, int c, float t) {
        return (LEVEL_A + LEVEL_BREATH * MathUtils.sin(MathUtils.PI2 * LEVEL_HZ * t)) * level[l][c];
    }

    /** Index of the oldest band of segment {@code s} still in flight (greater than {@link #bandLast} when none). */
    private long bandFirst(int s) {
        double lo = Math.max(songMs - STREAM_LIFE_MS, emFrom[s]);
        return Math.max(0L, (long) Math.floor((lo - emOrigin[s]) / emPeriod[s]) + 1);
    }

    /** Index of the newest band of segment {@code s} born so far (−1 when none). */
    private long bandLast(int s) {
        double hi = Math.min(songMs, emEnd[s]);
        if (hi < emOrigin[s]) return -1;
        return (long) Math.floor((hi - emOrigin[s]) / emPeriod[s]);
    }

    /**
     * True for the second emitter of one TIDE group on one line (over column c): its bands coincide, so it draws
     * nothing there.
     */
    private boolean duplicate(int s, int c) {
        for (int o = 0; o < s; o++) {
            if (emActive[o] && emLine[o] == emLine[s] && emOrigin[o] == emOrigin[s] && emPeriod[o] == emPeriod[s]
                && emFrom[o] == emFrom[s] && emEnd[o] == emEnd[s] && emEcho[o] == emEcho[s] && emits(o, c)) {
                return true;
            }
        }
        return false;
    }

    /** RESONANCE: {@code tide} (lower line) or {@code skyTide} (upper line); ECHO: {@code echo}. */
    static Color colour(Line line, boolean echo) {
        if (echo) return Theme.ECHO;
        return line == Line.UPPER ? Theme.SKY_TIDE : Theme.TIDE;
    }

    private static final Color DRAW_TIDE = additiveEquivalent(Theme.TIDE);
    private static final Color DRAW_SKY_TIDE = additiveEquivalent(Theme.SKY_TIDE);
    private static final Color DRAW_ECHO = additiveEquivalent(Theme.ECHO);

    /** The colour the bands, water and level of {@link #colour} are drawn in (at α × {@link #ADD_GAIN}). */
    static Color drawColour(Line line, boolean echo) {
        if (echo) return DRAW_ECHO;
        return line == Line.UPPER ? DRAW_SKY_TIDE : DRAW_TIDE;
    }

    /**
     * {@link #FIELD} + c / {@link #ADD_GAIN} per channel, opaque: drawn with the normal blend at
     * α × {@code ADD_GAIN} over {@code FIELD} it gives {@code FIELD} + c × α, the additive result.
     */
    static Color additiveEquivalent(Color c) {
        return new Color(Math.min(1f, FIELD.r + c.r / ADD_GAIN), Math.min(1f, FIELD.g + c.g / ADD_GAIN),
            Math.min(1f, FIELD.b + c.b / ADD_GAIN), 1f);
    }

    // ------------------------------------------------------------------ drawing

    /**
     * Draws the levels, drains, stream bands and hit effects of both lines, then their veils
     * (normal block A, after the lane field, before the HUD shapes). The batch colour is left
     * unchanged.
     */
    void draw(GameEngine e) {
        if (idle()) return;
        // α factor of every additive part: reduceFlashing halves it, the normal-blend draw scales it
        float am0 = (reduce ? 0.5f : 1f) * ADD_GAIN;
        boolean widen = quality != HitFx.QUALITY_OFF;
        for (int l = 0; l < Line.COUNT; l++) {
            Line line = Line.of(l);
            Color tide = drawColour(line, false);
            for (int c = from(), to = to(); c <= to; c++) {
                if (!busy(l, c) || !column(e, c, line)) continue;
                float am = box ? am0 * FACE_K : am0;
                float ly = colY;
                float gap = colGap;
                float dir = colDir;
                // tide level of a running TIDE STREAM, or its drain after a break
                float lh = 0f, la = 0f;
                if (drainActive(l, c)) {
                    float p = (now - drainT[l][c]) / DRAIN_SEC;
                    lh = drainH[l][c] * gap * (1f - Anim.POW2_IN.apply(p));
                    la = drainA[l][c] * (1f - p) * am;
                } else if (level[l][c] > 0f) {
                    lh = level[l][c] * LEVEL_REACH * gap;
                    la = levelAlpha(l, c, now) * am;
                }
                levelWater(ly, dir, lh, la, tide);
                // light bands of the running (and just ended) TIDE STREAMs, over the level
                for (int s = 0; s < MAX_EMITTERS; s++) {
                    if (emActive[s] && emLine[s] == l && emits(s, c) && !duplicate(s, c)) {
                        streamBands(s, ly, dir, gap, am, lh, la);
                    }
                }
                // the hit: lifted water, then the band
                if (effActive(l, c)) {
                    hitShape(ly, dir, gap, now - effT[l][c], effReach[l][c], effEcho[l][c], line, am, widen);
                }
                columnEnd();
            }
        }
        if (seaActive() && column(e, 0, null)) seaHit(e, am0, widen);
        if (reduce) return;
        // veils last, so a veil also dims the other line's band beneath it
        for (int l = 0; l < Line.COUNT; l++) {
            for (int c = from(), to = to(); c <= to; c++) {
                float v = veilAlpha(l, c);
                if (v <= 0.002f || !column(e, c, Line.of(l))) continue;
                veil(colY, colDir, colGap, box ? v * FACE_K : v);
                columnEnd();
            }
        }
    }

    /** @return true when line l's column c has something to draw this frame */
    private boolean busy(int l, int c) {
        if (effActive(l, c) || level[l][c] > 0f || drainActive(l, c)) return true;
        for (int s = 0; s < MAX_EMITTERS; s++) {
            if (emActive[s] && emLine[s] == l && emits(s, c)) return true;
        }
        return false;
    }

    /**
     * Sets up where the parts drawn next go: {@code line == null} or the lanes not separate, across the window (soft
     * ends inside its inset) from that line toward the other; else across lane c's column from its own line toward its
     * other line, in 3D on its box ({@link #face}), through its frame (as {@link FieldRenderer} poses it).
     *
     * @return false when nothing of it shows
     */
    private boolean column(GameEngine e, int c, Line line) {
        LaneLayout lay = e.layout();
        box = false;
        soft = !apart || line == null;
        if (line != null) colDir = line == Line.UPPER ? -1f : 1f;
        if (soft) {
            float x0 = lay.windowLeft() + INSET;
            float x1 = lay.windowRight() - INSET;
            float w = x1 - x0;
            if (!(w > 8f)) return false;
            float f = Math.min(END_FEATHER, w * 0.25f);
            xa = x0;
            xb = x0 + f;
            xc = x1 - f;
            xd = x1;
            if (line != null) {
                colY = e.lineY(line);
                colGap = gap(e, line);
            }
            return true;
        }
        if (c >= lay.count() || !lay.active(c) || !(lay.columnWidth(c) > 0f)) return false;
        if (space != null && !space.laneSeen(c)) return false;
        float w = lay.columnWidth(c);
        Line other = line == Line.UPPER ? Line.LOWER : Line.UPPER;
        float ky = Field.ky();
        xa = xb = boxL = lay.columnLeft(c);
        xc = xd = boxR = boxL + w;
        colY = e.lineY(line) + lay.lift(c, line) * ky;
        colGap = Math.max(Field.dist(MIN_GAP), Math.abs(e.lineY(other) + lay.lift(c, other) * ky - colY));
        if (space == null) return true;
        int f = space.laneFrame(c);
        pose.set(f >= 0 ? space.frameCombined(f, 0f) : space.combined());
        boxZ = space.worldZ(lay.length(c));
        box = boxZ != 0f;
        if (!box) batch.setProjectionMatrix(pose);
        return true;
    }

    /** Ends {@link #column}: the batch draws through the view again. */
    private void columnEnd() {
        if (!soft && space != null) batch.setProjectionMatrix(space.combined());
    }

    /**
     * Sets the batch to draw on face {@code f} of the column's box: 0 its front, 1 its back, 2 and 3 its left and right
     * sides (x 0 → 1 from its front to its back), 4 a sheet across it at height {@code y} (y 0 → 1 front to back).
     */
    private void face(int f, float y) {
        float[] m = faceM.idt().val;
        if (f == 1) {
            m[Matrix4.M23] = boxZ;
        } else if (f == 2 || f == 3) {
            m[Matrix4.M00] = 0f;
            m[Matrix4.M20] = boxZ;
            m[Matrix4.M03] = f == 2 ? boxL : boxR;
        } else if (f == 4) {
            m[Matrix4.M11] = 0f;
            m[Matrix4.M21] = boxZ;
            m[Matrix4.M13] = y;
        }
        batch.setProjectionMatrix(faceP.set(pose).mul(faceM));
    }

    /** A hit {@code t} seconds in, from {@code ly} toward {@code dir}: the lifted water, then the band. */
    private void hitShape(float ly, float dir, float gap, float t, float reach, boolean echo, Line line, float am,
                          boolean widen) {
        float peak = (reduce ? Math.min(reach, REACH_REDUCED) : reach) * gap;
        Color c = drawColour(line, echo);
        float in = Math.min(1f, t / BAND_IN_SEC);
        float top;
        float wa;
        if (t < RECEDE_FROM_SEC) {
            top = peak * Anim.POW2_OUT.apply(t / RISE_SEC);
            wa = WATER_A * in;
        } else {
            float p = (t - RECEDE_FROM_SEC) / (END_SEC - RECEDE_FROM_SEC);
            top = peak * (1f - Anim.POW2_IN.apply(p));
            wa = WATER_A * (1f - p);
        }
        float ek = echo ? ECHO_K : 1f;
        hitWater(ly, dir, top, wa * am * ek, c);
        if (t < DISSOLVE_TO_SEC) {
            float centre = peak * Anim.POW2_OUT.apply(Math.min(1f, t / RISE_SEC));
            float sigma = BAND_SIGMA;
            float a = BAND_A * in;
            if (t > DISSOLVE_FROM_SEC) {
                float p = (t - DISSOLVE_FROM_SEC) / (DISSOLVE_TO_SEC - DISSOLVE_FROM_SEC);
                if (widen) sigma *= 1f + (DISSOLVE_WIDEN - 1f) * p;
                a *= 1f - p;
            }
            // over the lifted water: see over()
            band(ly + dir * centre, sigma, over(a * am * ek, waterAt(centre, top, wa * am * ek)), c);
        }
    }

    /**
     * The hit of a TIDE on {@link #sea}: drawn as on a line through the sea's middle, over the sea's span (within the
     * window), turned about that middle with the sea's lean, so it lies along the sea (GameEngine#seaY); in 3D on a
     * turned sea level along its front, through the sea's frame (Kelvin 2026-11-09 00:13).
     */
    private void seaHit(GameEngine e, float am, boolean widen) {
        LaneLayout lay = e.layout();
        float beat = e.visualBeat();
        float a = lay.freeX(sea.xMin(beat));
        float b = lay.freeX(sea.xMax(beat));
        float l = Math.max(Math.min(a, b), lay.windowLeft()) + INSET;
        float r = Math.min(Math.max(a, b), lay.windowRight()) - INSET;
        if (!(r - l > 8f)) return;
        float mid = 0.5f * (a + b);
        int sf = space != null ? space.seaFrame(e.chart().seas().indexOf(sea)) : -1;
        float my = sf >= 0 ? Field.y(sea.yAt(beat)) : GameEngine.seaY(sea, lay, beat, mid);
        float deg = sf >= 0 ? 0f : sea.leanDeg(beat);
        if (sf >= 0) batch.setProjectionMatrix(space.frameCombined(sf, sea.zMin(beat)));
        float k = 1f / Math.max(0.2f, Math.abs(MathUtils.cosDeg(deg))); // window x to x along the turned sea
        float sa = xa, sb = xb, sc = xc, sd = xd;
        float f = Math.min(END_FEATHER, (r - l) * k * 0.25f);
        xa = mid + (l - mid) * k;
        xd = mid + (r - mid) * k;
        xb = xa + f;
        xc = xd - f;
        seaSaved.set(batch.getTransformMatrix());
        seaTurn.set(seaSaved).translate(mid, my, 0f).rotate(0f, 0f, 1f, deg).translate(-mid, -my, 0f);
        batch.setTransformMatrix(seaTurn);
        hitShape(my, seaLine == Line.UPPER ? -1f : 1f, gap(e, seaLine), now - seaT, seaReach, seaEcho, seaLine, am,
            widen);
        batch.setTransformMatrix(seaSaved);
        if (sf >= 0) batch.setProjectionMatrix(space.combined());
        xa = sa;
        xb = sb;
        xc = sc;
        xd = sd;
    }

    /** Veil α of line {@code l}'s column c now: the hit's (not a completion's) and a drain's, the larger. */
    private float veilAlpha(int l, int c) {
        float v = 0f;
        if (effActive(l, c) && effVeil[l][c]) {
            float t = now - effT[l][c];
            if (t > VEIL_FROM_SEC && t < VEIL_END_SEC) {
                v = t < VEIL_PEAK_SEC
                    ? VEIL_A * (t - VEIL_FROM_SEC) / (VEIL_PEAK_SEC - VEIL_FROM_SEC)
                    : VEIL_A * (VEIL_END_SEC - t) / (VEIL_END_SEC - VEIL_PEAK_SEC);
            }
        }
        if (drainActive(l, c)) {
            float p = (now - drainT[l][c]) / DRAIN_SEC;
            v = Math.max(v, DRAIN_VEIL_A * (p < 0.3f ? p / 0.3f : (1f - p) / 0.7f));
        }
        return v;
    }

    private static float gap(GameEngine e, Line line) {
        float ly = e.lineY(line);
        return Math.max(Field.dist(MIN_GAP), Math.abs(e.lineY(line == Line.UPPER ? Line.LOWER : Line.UPPER) - ly));
    }

    /**
     * Drawn α of a band that lies on a wash part of drawn α {@code under} at its centre. The
     * normal blend covers {@code under} by the band's own α, which the design's additive band
     * does not; dividing by (1 − under) restores the sum at the band's centre, so the stack adds
     * up as the additive design does there.
     */
    static float over(float a, float under) {
        return a / (1f - MathUtils.clamp(under, 0f, 0.8f));
    }

    /**
     * Drawn α of the lifted water at height {@code h} above the line (the profile of
     * {@link #hitWater}): {@code a} × (.35 → 1) from the line to {@code top}, then the soft edge.
     */
    static float waterAt(float h, float top, float a) {
        if (a <= 0.002f || h < 0f) return 0f;
        if (top > 0.5f && h <= top) return a * (WATER_LINE_K + (1f - WATER_LINE_K) * h / top);
        float base = Math.max(0f, top);
        float edge = top > 0.5f ? a : WATER_LINE_K * a;
        float e = (h - base) / WATER_EDGE;
        return e >= 1f ? 0f : edge * (1f - e);
    }

    /** Drawn α of the tide level at height {@code h} (the profile of {@link #levelWater}). */
    static float levelAt(float h, float lh, float a) {
        if (!(lh > 0.5f) || a <= 0.002f || h < 0f || h >= lh) return 0f;
        float hm = 0.5f * lh;
        return h <= hm ? a * (1f - 0.3f * h / hm) : 0.7f * a * (lh - h) / hm;
    }

    /** The low tide level: α {@code a} at the line easing to 0 at height {@code h}. */
    private void levelWater(float ly, float dir, float h, float a, Color c) {
        if (!(h > 0.5f) || a <= 0.002f) return;
        float hm = 0.5f * h;
        strip(ly, ly + dir * hm, c, a, 0.7f * a, wu, wv, wv);
        strip(ly + dir * hm, ly + dir * h, c, 0.7f * a, 0f, wu, wv, wv);
    }

    /** Lifted water: .35 → 1 of {@code a} from the line up to {@code top}, then the soft edge above it. */
    private void hitWater(float ly, float dir, float top, float a, Color c) {
        if (a <= 0.002f) return;
        float edge = WATER_LINE_K * a;
        if (top > 0.5f) {
            strip(ly, ly + dir * top, c, WATER_LINE_K * a, a, wu, wv, wv);
            edge = a;
        }
        float base = Math.max(0f, top);
        strip(ly + dir * base, ly + dir * (base + WATER_EDGE), c, edge, 0f, wu, wv, wv);
    }

    /**
     * A soft band of profile exp(−(d/σ)²) centred at y with peak α {@code a} ({@code glow_v}); on a column's box also a
     * sheet of α {@code a} across it at y.
     */
    private void band(float y, float sigma, float a, Color c) {
        if (a <= 0.002f) return;
        float hh = 0.5f * GLOW_V_PER_SIGMA * sigma;
        strip(y - hh, y + hh, c, a, a, gu, gv1, gv0);
        if (!box) return;
        face(4, y);
        float k = Color.toFloatBits(c.r, c.g, c.b, MathUtils.clamp(a, 0f, 1f));
        quad(xa, 0f, k, xa, 1f, k, xd, 1f, k, xd, 0f, k, wu, wv, wv);
    }

    /**
     * The bands in flight of segment {@code s}: born at origin + k·period, 25 % of the gap in 600 ms,
     * over the line's level (height {@code lh}, drawn α {@code la} at the line).
     */
    private void streamBands(int s, float ly, float dir, float gap, float am, float lh, float la) {
        long k1 = bandLast(s);
        Color c = drawColour(Line.of(emLine[s]), emEcho[s]);
        for (long k = bandFirst(s); k <= k1; k++) {
            double born = emOrigin[s] + k * emPeriod[s];
            float p = (float) ((songMs - born) / STREAM_LIFE_MS);
            if (p < 0f || p >= 1f) continue;
            float d = STREAM_TRAVEL * gap * Anim.POW2_OUT.apply(p);
            band(ly + dir * d, STREAM_SIGMA, over(STREAM_A * (1f - p) * am, levelAt(d, lh, la)), c);
        }
    }

    /** The veil over the gap: {@code v} on the hit half, {@link #VEIL_FAR_K} of it on the far half. */
    private void veil(float ly, float dir, float gap, float v) {
        Color d = Theme.ABYSS_BLACK;
        float m = 0.5f * gap;
        float s = Math.min(VEIL_STEP, 0.25f * gap);
        strip(ly, ly + dir * (m - s), d, v, v, wu, wv, wv);
        strip(ly + dir * (m - s), ly + dir * (m + s), d, v, VEIL_FAR_K * v, wu, wv, wv);
        strip(ly + dir * (m + s), ly + dir * gap, d, VEIL_FAR_K * v, VEIL_FAR_K * v, wu, wv, wv);
    }

    /**
     * One horizontal strip across the window from {@code yNear} to {@code yFar}: α {@code aNear}
     * → {@code aFar} across it, soft over {@link #END_FEATHER} at both window ends (three quads);
     * texture column u, v {@code vNear} → {@code vFar}. On a lane's column one quad across it, in 3D on each upright
     * face of its box.
     */
    private void strip(float yNear, float yFar, Color c, float aNear, float aFar, float u, float vNear, float vFar) {
        float cn = Color.toFloatBits(c.r, c.g, c.b, MathUtils.clamp(aNear, 0f, 1f));
        float cf = Color.toFloatBits(c.r, c.g, c.b, MathUtils.clamp(aFar, 0f, 1f));
        if (!soft) {
            for (int f = 0; f < (box ? 4 : 1); f++) {
                float l = xa;
                float r = xd;
                if (box) face(f, 0f);
                if (f >= 2) { // a side: from the box's front to its back
                    l = 0f;
                    r = 1f;
                }
                quad(l, yNear, cn, l, yFar, cf, r, yFar, cf, r, yNear, cn, u, vNear, vFar);
            }
            return;
        }
        float z = Color.toFloatBits(c.r, c.g, c.b, 0f);
        quad(xa, yNear, z, xa, yFar, z, xb, yFar, cf, xb, yNear, cn, u, vNear, vFar);
        quad(xb, yNear, cn, xb, yFar, cf, xc, yFar, cf, xc, yNear, cn, u, vNear, vFar);
        quad(xc, yNear, cn, xc, yFar, cf, xd, yFar, z, xd, yNear, z, u, vNear, vFar);
    }

    /**
     * One quad: corners 1–4 in order (left near, left far, right far, right near), with texture
     * coordinate u and v {@code vNear} at corners 1 and 4, {@code vFar} at corners 2 and 3.
     */
    private void quad(float x1, float y1, float c1, float x2, float y2, float c2, float x3, float y3, float c3,
                      float x4, float y4, float c4, float u, float vNear, float vFar) {
        float[] v = q;
        v[0] = x1; v[1] = y1; v[2] = c1; v[3] = u; v[4] = vNear;
        v[5] = x2; v[6] = y2; v[7] = c2; v[8] = u; v[9] = vFar;
        v[10] = x3; v[11] = y3; v[12] = c3; v[13] = u; v[14] = vFar;
        v[15] = x4; v[16] = y4; v[17] = c4; v[18] = u; v[19] = vNear;
        batch.draw(tex, v, 0, 20);
    }

    // ------------------------------------------------------------------ diagnostics (tests)

    /** @return hit and completion triggers so far, merged ones included (tests). */
    long triggers() {
        return triggers;
    }

    /** @return line swells requested so far (tests). */
    long swells() {
        return swells;
    }

    /** @return the tide level of {@code line} (0..1; over separate lanes its highest column's). */
    float level(Line line) {
        float v = 0f;
        for (int c = 0; c < cols; c++) v = Math.max(v, level[line.ordinal()][c]);
        return v;
    }

    /** @return band emitters (segments) alive, emitting or finishing. */
    int emitters() {
        int n = 0;
        for (int s = 0; s < MAX_EMITTERS; s++) {
            if (emActive[s]) n++;
        }
        return n;
    }

    /** @return the stream band rate of this frame (bands per second). */
    float rate() {
        return rate;
    }
}
