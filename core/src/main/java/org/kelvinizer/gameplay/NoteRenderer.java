package org.kelvinizer.gameplay;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.NinePatch;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Matrix4;
import org.kelvinizer.elements.Chart;
import org.kelvinizer.elements.LaneLayout;
import org.kelvinizer.elements.Line;
import org.kelvinizer.elements.Note;
import org.kelvinizer.elements.NoteDistortion;
import org.kelvinizer.elements.NoteGlitch;
import org.kelvinizer.elements.NoteType;
import org.kelvinizer.elements.Sea;
import org.kelvinizer.profile.Settings;
import org.kelvinizer.ui.Anim;
import org.kelvinizer.ui.Draw;
import org.kelvinizer.ui.GlitchText;
import org.kelvinizer.ui.NoteSkin;
import org.kelvinizer.ui.Theme;
import org.kelvinizer.ui.Ui;

/**
 * 音符渲染器：画 DROP、STREAM、MINE、轨道水雷、TIDE（T4：天键珍珠串、地键滚浪）和潮汐，并收集它们的发光。
 * 与别的音符同一拍的音符带同步珍珠（DROP、STREAM 头上三颗金色并排，水雷三颗红色，TIDE 金色珍珠）；轨道水雷的柱子画在条带层，不会盖住另一条判定线。
 * 有材质包（{@link NoteSkin}）时，键头、水雷、drag 用包里的图画。
 *
 * <p>Note renderer (DESIGN §5.8 notes, §5.15 mines and TIDE notes, §19.1 TIDE STREAM, §20.2
 * LANE MINE, §21.6–21.7, and Kelvin's decisions of 2026-10-12).
 *
 * <p>Every note lives in a local frame whose origin is the centre of its leading edge (the edge
 * facing its line) and whose +y points away from the line: rotation is the note's
 * {@code angleAt(beat)}, +180° for sky notes. Lane notes are {@code note_9p} tinted with the line
 * colour; size follows the lane's <em>current</em> width ({@code laneWidth × noteSize} ×
 * {@code 40 × noteSize}). STREAM ribbons follow DESIGN §21.7 (see
 * {@link NoteShapes}): sky 56 % of the lane, ground 82 %, fill fading head → tail, a tail cap in
 * the ribbon's colour, and where a ground ribbon overlaps a sky ribbon of the same lane the ground
 * fill leaves a hole under it. Missed notes turn grey, jitter for two frames and fade; broken holds
 * fade to grey. Notes glitch only where the chart asks for it. With a texture pack ({@link NoteSkin}) the lane-note
 * heads, MINEs and DRAGs it gives images for are drawn from them ({@link #paintSkinned}).
 *
 * <p><b>Chart glitches</b> (CHART_FORMAT_v4 §6.9, Kelvin 2026-10-14): while a note's glitch segment is
 * active ({@link NoteGlitch#activeAt}), its sprites go to a {@link GlitchCapture} instead of the
 * atlas batch and are replayed cut into sideways-moving strips, with a red and a blue copy and an
 * occasional dim flicker; "reduce flashing" turns the flicker off and halves the pattern rate.
 * Its glows (sync frame, glow) tear along the same strips in the additive pass, without the colour
 * split. A TIDE group shows the glitch of the note that draws its head.
 *
 * <p><b>Distortion</b> (CHART_FORMAT_v4 §6.11, Kelvin 2026-10-23 16:57 / 17:01): while a note's distortion strength is
 * above 0 ({@link NoteDistortion#strengthAt}, 0 outside its segments) its sprites are recorded the same way and
 * {@link GlitchCapture#bend} moves them with the veils' water wobble about the note's head, so the waves ride with
 * the note (a turned TIDE bends in its own turned frame); then they tear as above or go to the batch as they are.
 * Its glows and a ground TIDE's line glow bend with it. Trails do not bend. Only a look: judgement never sees it.
 *
 * <p><b>Sync pearls</b> (Kelvin 2026-10-12 12:33, 12:39 「同一时刻都带」, 12:42 gold; they replace the gold
 * square): a note that shares its beat with any other note ({@link Note#sharesBeat()})
 * carries pearls while it is pending or held ({@link NoteShapes#showsPearl}): three gold pearls
 * {@link NoteShapes#PEARL_D} × noteSize across side by side across the middle of a DROP or STREAM
 * head (16:07, 「不是1个珍珠而是3个珍珠并排」), half a pearl apart, turning with the note at the head's
 * alpha (each a {@code SYNC_PEARL_RIM} rim, the {@code SYNC_PEARL} body, a soft
 * {@code SYNC_PEARL_LUSTRE} lustre and a white highlight toward the upper left of the screen); three
 * red pearls 0.7× as big the same way across a MINE or LANE MINE head; gold pearls instead of white on a sky
 * TIDE's thread, with gold glows; a row of gold pearls, large and small in turn like the sky thread's,
 * strung on a ground TIDE's wave line (a TIDE STREAM head alike). A note's own glows leave its
 * pearls out (an octagonal hole each), so the pearls stay true gold and red.
 *
 * <p>Mines turn with {@code angleAt} like lane notes (Kelvin 2026-10-12 03:03). A LANE MINE (DESIGN §20.2) is
 * drawn in two layers: its body in {@link #drawBands} (beneath trails, lane notes and mines): an
 * inset column of pale {@code mine} with fine slanted lines drifting toward the line and thin rims, and no
 * head (2026-12-11). The column leaves a gap around the <em>other</em> judgement line, so that line, its
 * ripples and ticks stay as bright as elsewhere (Kelvin 2026-10-12 02:58). While it is on its line, its line
 * segment glows (additive): the keys of its lane are judged strictly there. It fades over 120 ms after its end.
 *
 * <p>TIDE drops use the T4 look (Kelvin 2026-10-12 04:36): a string of pearls on the sky line, a rolling wave on
 * the ground line (again since 2026-10-29) whose crest slides by the note's {@code waveSpeed} (still at 0), the
 * pearls moving with it. TIDE heads draw first in the note pass, so lane notes and mines read on top of them (a
 * joint DROP stays visible on its TIDE's wave or pearls). A TIDE STREAM's head is its line's TIDE drop (Kelvin
 * 2026-10-22: the pearl string on the sky line, the wave on the ground line) with a band behind it (§19.1): window-wide
 * (sky inset by {@link NoteShapes#SKY_TIDE_STREAM_INSET}), fill α .14 at the head → .08 at the
 * tail, 2 px rails at α .6 and a 4 px tail cap at α .75 in the band's colour (the sky note colour on the
 * sky line, the ground note colour on the ground line, as the drops since 2026-12-11), two faint ripple
 * lines scrolling toward the line; in the rows where a ground band overlaps a sky band it draws nothing under
 * the sky band. While held the head pins to the line and the band is α × 1.6; a broken one fades to the
 * missed grey over 200 ms like a hold. {@link #drawBands} draws, in this order, the TIDE STREAM bands, the
 * LANE MINE veils and columns, then every band's tail cap (a cap inside an overlap still shows).
 *
 * <p>{@link #prepare} culls (a suffix minimum of each note's first drawable beat replaces any
 * fixed look-ahead, so notes with long approach events never pop in late) and feeds the approach
 * glows; {@link #draw} draws the normal pass and collects the additive glows that
 * {@link #drawGlows} draws in the additive block. Everything shares the atlas batch: no extra
 * draw call, no allocation after {@link #begin}.
 *
 * <p>A note that spawns beyond the 16:9 frame but whose body would show inside the screen there
 * (with the field stretched to the screen, a turned note's corner on any screen) slides
 * in from the screen edge instead ({@link EdgeEntry}, DESIGN §5.4): its position, pose, culling
 * and window follow the slide, and it does not fade in.
 *
 * <p>Positions are stretched with the field ({@link Field}): lane spans and line y come stretched from the
 * engine, a note's distance from its line and its tail length are multiplied by {@code ky} after the
 * {@link Note#HIDDEN_POSITION} test on the raw value ({@code drawPos}, {@link #tailDraw}); body thickness,
 * pearls, glows and rotation are not stretched. The player's VISUAL HIT POINT ({@link #setHitPoint}) then moves every
 * note the same distance along its path ({@link #hitShift()}), so a key's midline crosses its line where the player
 * sees the hit (Kelvin 2026-10-20 03:20).
 *
 * <p>The sprite work of each note type lives in the {@code paint*} methods, which
 * {@link TrailRenderer} also uses for afterimage copies (ARCHITECTURE §17: "same sprites as the
 * live note"); the live-only extras (sync pearls, glows, jitter, the LANE MINE's stripes, studs,
 * veil and line glow, band knock-outs) stay in the {@code draw*} methods.
 */
final class NoteRenderer {
    /** Note body height at note size 1 (Kelvin 2026-12-11 「改回36px那时候的样式」: 40, then this). */
    static final float NOTE_H = 36f;
    /** MINE body height at note size 1.0 (Kelvin 2026-12-10: just under a key, was 32). */
    static final float MINE_H = 33f;
    private static final int GLOW_MAX = 1024;
    /** Most octagonal holes the glows of one frame leave around sync pearls. */
    private static final int GLOW_HOLE_MAX = 1024;
    /** An octagon of apothem a cuts a × (2 − √2) off each corner of its a-box. */
    private static final float OCT_CUT = 0.58578644f;
    private static final byte G_NOTE = 0;
    private static final byte G_V = 1;
    private static final byte G_DOT = 2;
    /** Sync highlight halo round a box ({@link #frameGlow}): gw × gh is the box, {@link #gpad} the halo's width. */
    private static final byte G_FRAME = 3;
    /** Solid band round a box ({@link #drawFrame} with the disc's fall-off): the sync highlight's border. */
    private static final byte G_BAND = 4;
    /** Solid disc ({@code disc}): the border round a highlighted sky TIDE pearl. */
    private static final byte G_DISC = 5;
    /** A texture pack's halo ({@link #drawHalo}): gw × gh is the note's box, {@link #gpad} the halo's reach. */
    private static final byte G_SKIN = 6;
    /** Most ground TIDE line glows in one frame (two sides each), and most points along them. */
    private static final int CREST_MAX = 128, CREST_PTS = 8192;
    /**
     * Sync highlight (Kelvin 2026-10-13; 12:02 「高亮还可以再明显一点」; 12:05 the border about half as thick as the old
     * high-opacity glow's, which reached 16 beyond the body): the solid border's width beyond the body, the soft
     * halo's width, how far both start inside the body's edge, and their strengths. The border is 4 beyond the body
     * since the sync link (2026-11-27 「连线」 with a thin frame; was 8).
     */
    private static final float HL_BAND = 4f, HL_PAD = 40f, HL_INSET = 3f, HL_BAND_A = 0.9f, HL_HALO_A = 0.6f;
    /** A mine's light-red highlight is kept very dim (Kelvin 13:57 「红区的sync弄得很暗就行了」): scales its border and halo. */
    private static final float HL_MINE_K = 0.3f;
    /**
     * Sky notes are white, so their border is a deeper gold, drawn full strength over a weaker halo: added over
     * the dark field it stays gold instead of washing out to pale yellow next to the white body (Kelvin 13:57).
     */
    private static final float HL_SKY_BAND_A = 1f, HL_SKY_HALO_A = 0.3f;
    /** Highlighted sky TIDE pearl: its solid border's and soft halo's width beyond the pearl. */
    private static final float HL_PEARL_BAND = 6f, HL_DOT_PAD = 28f;
    /**
     * Sync rim (Kelvin 2026-11-27 11:52 「现在的双押外框也很丑」: the rim of mock-up B instead of the solid border):
     * a thin rounded outline standing off the key. The gap between key and rim, the rim's thickness, its outer
     * corner radius and opacity, the width of the soft halo outside it and the halo's strength on the ground and
     * the sky line. A rimmed key's own glow stays inside its rim.
     */
    private static final float RIM_GAP = 5f, RIM_W = 3.4f, RIM_RADIUS = 12.5f, RIM_A = 0.95f, RIM_GLOW = 22f,
        RIM_GLOW_A = 0.5f, RIM_SKY_GLOW_A = 0.4f;
    /** How far inside a rounded body's edge its halo starts, so no dark notch shows at the corners. */
    private static final float GLOW_INSET = 3f;
    /** How far a sync rim's outer edge stands beyond its key. */
    private static final float RIM_REACH = RIM_GAP + RIM_W;
    /** Texel stroke of {@code chip_stroke2_9p} drawn at corner radius 1 (2 texels of its 12-texel corner). */
    private static final float RIM_STROKE = 2f / 12f;
    private static final float APPROACH_MS = 250f;
    /** Fade-in time (ms) of a note that appears on screen, counted from its first event. */
    private static final float FADE_IN_MS = 150f;
    /** Longest hold tail drawn (world units): more than any visible world height plus the line offset. */
    static final float MAX_TAIL_DRAW = 4000f;
    /** TIDE head and band inset from the window ends. */
    static final float TIDE_INSET = 12f;
    /**
     * Stacked ground TIDE drops ({@link #tideStack}): how many make the wave line twice as thick, palest and brightest,
     * how far toward white two of them and that many are, and the glow opacity at the line's edges for one drop and
     * for that many.
     */
    private static final int STACK_FULL = 8;
    private static final float STACK_WHITE = 0.45f, STACK_PALE = 0.6f, DROP_GLOW_A = 0.45f, STACK_GLOW_A = 0.7f;
    /** Wave line width of two stacked drops and of {@link #STACK_FULL}, in one drop's (2026-12-11). */
    private static final float STACK_W2 = 2f, STACK_WFULL = 2.6f;
    /** The pale cyan stacked drops turn toward (2026-12-11), not plain white. */
    private static final Color STACK_TO = new Color(216 / 255f, 1f, 1f, 1f);
    /**
     * Gap (world units, at {@link #NEAR_HALF} from the pivot) under which two TIDE drops of a group start to merge
     * ({@link #near}).
     */
    private static final float NEAR_GAP = 48f, NEAR_HALF = 960f;
    /** Fade of a missed note (ms, DESIGN §5.8). */
    private static final float MISS_FADE_MS = 200f;
    /** Grey-out of a missed DROP or TIDE drop (ms). */
    private static final float MISS_GREY_MS = 60f;
    /** Jitter time of a missed note, a touched mine and a LANE MINE contact (two frames). */
    private static final float JITTER_MS = 34f;
    /** Jitter offset. */
    private static final float JITTER = 3f;
    /** Corner radius of a MINE body. */
    private static final float MINE_RADIUS = 8f;
    /** Corner size of the {@code chip_9p} nine-slice in texels (its corner radius). */
    private static final float CHIP_SPLIT = 12f;
    /** Radius of the {@code disc} sprite as a share of its size ({@code Draw.disc}). */
    static final float DISC_R = 0.484f;
    /** Most sky STREAM ribbons and sky TIDE STREAM bands collected per frame for the knock-outs. */
    private static final int MAX_SKY = 64;

    private final Draw draw;
    /** The shared atlas batch. */
    private final Batch atlas;
    /** Where note sprites go: {@link #atlas}, or {@link #glitch} while a glitching note draws. */
    private Batch batch;
    private final GlitchCapture glitch = new GlitchCapture();
    private int glitchSeed;
    private float glitchIntensity;
    private float glitchSplit;
    private float glitchSlice;
    private float glitchFlicker;
    private int glitchQuads;
    private int glitchedNotes;
    /** First glow the glitching note added (its glows replay with its glitch in {@link #drawGlows}). */
    private int glowMark;
    /** The note being recorded tears (an active glitch) and / or bends (an active distortion). */
    private boolean tearing, bending;
    /** Distortion strength of the note being recorded, and its head: where its waves are anchored (world). */
    private float bendStrength, bendX, bendY;
    /** Second of the water wobble's loop in this frame ({@link VeilRenderer#loopTime}). */
    private float bendT;
    private final NinePatch nine;
    private final TextureRegion core;
    private final TextureRegion edgeL;
    private final TextureRegion edgeR;
    private final TextureRegion chip;
    private final TextureRegion chipStroke;
    /** The active texture pack (null: the built-in look). */
    private final NoteSkin skin;
    private final TextureRegion disc;
    private final TextureRegion dot;
    private final Color col = new Color();
    private final Color colDeep = new Color();
    private final Color col2 = new Color();
    private final Color col3 = new Color();
    private final float[] bandQuad = new float[20];
    /** Rotated nine-slice and polygon quads. */
    private final float[] verts = new float[9 * 20];
    private final float coreU;
    private final float coreV;

    private Note[] notes = new Note[0];
    private int count;
    /** Indices of the notes on a tether (2026-12-10: DRAGs and a chain's DROP / STREAM / TIDE start), in chart order. */
    private int[] tethered = new int[0];
    private int tetherCount;
    private final float[] tetherA = new float[2];
    private final float[] tetherB = new float[2];
    private final float[] tetherC = new float[2];
    private final float[] tetherT = new float[2];
    /** Link bars (2026-12-10): the pending keys of link groups this frame, their group, head centre, half width, sky. */
    private static final int LINK_MAX = 256;
    private static final float LINK_W = 5f, LINK_A = 0.9f, LINK_GLOW = 16f, LINK_GLOW_A = 0.45f;
    private final int[] linkGroup = new int[LINK_MAX];
    private final float[] linkX = new float[LINK_MAX];
    private final float[] linkY = new float[LINK_MAX];
    private final float[] linkHalf = new float[LINK_MAX];
    private final float[] linkHalfH = new float[LINK_MAX];
    private final float[] linkA = new float[LINK_MAX];
    private final boolean[] linkSky = new boolean[LINK_MAX];
    private int links;
    private float[] suffixVis = new float[0];
    private float[] spawnPos = new float[0];
    /** The chart being drawn, for beat spans in ms (its tempo may change). */
    private Chart timing;
    /** Visual beat of the frame being prepared / drawn (for the fade-in). */
    private float fadeBeat;
    /** Notes that slide in from the screen edge (DESIGN §5.4). */
    private final EdgeEntry entry = new EdgeEntry();
    private int start;
    private int end;
    private float noteSize = 1f;
    /** {@link Settings#hitPointPx} of this frame (0 = its line through a key's middle at the judgement time). */
    private float hitPoint = Settings.HIT_POINT_DEFAULT;
    private boolean high;
    /** How notes that share their beat are marked ({@link Settings#syncHint}). */
    private int syncHint = Settings.SYNC_HINT_HIGHLIGHT;
    /**
     * soft_dot's and disc's fall-off from the centre up (one texel wide) and their upper-right quarters: the soft
     * halos and the solid borders of the sync highlight.
     */
    private TextureRegion dotSlice, dotQuarter, discSlice, discQuarter, gaussSlice;

    private final float[] gx = new float[GLOW_MAX];
    private final float[] gy = new float[GLOW_MAX];
    private final float[] gw = new float[GLOW_MAX];
    private final float[] gh = new float[GLOW_MAX];
    private final float[] grot = new float[GLOW_MAX];
    private final float[] gcol = new float[GLOW_MAX];
    /** Halo width of a {@link #G_FRAME} glow. */
    private final float[] gpad = new float[GLOW_MAX];
    /**
     * Sides of the ground TIDE line glows ({@link #lineGlow}): first point, point count, packed colour, reach,
     * normal.
     */
    private final int[] crestAt = new int[CREST_MAX];
    private final int[] crestN = new int[CREST_MAX];
    private final float[] crestCol = new float[CREST_MAX];
    private final float[] crestPad = new float[CREST_MAX];
    private final float[] crestNx = new float[CREST_MAX];
    private final float[] crestNy = new float[CREST_MAX];
    private final float[] cpx = new float[CREST_PTS];
    private final float[] cpy = new float[CREST_PTS];
    /**
     * How far the TIDE being painted has flowed, in waves ({@link Note#waveSpeed()} × beat; 0 outside
     * {@link #drawTide} and trail copies); {@link #beadShift} is the same for the pearls, in pearl steps.
     */
    float wavePhase;
    /**
     * Paints the TIDE shapes ({@link #paintTideT4}, {@link #paintTideBand}, {@link #paintTideCap}) in the mine red:
     * set only around the paint calls of a TIDE MINE or TIDE STREAM MINE and their afterimage copies.
     */
    boolean mineTint;
    /**
     * Paints {@link #paintTideT4} as an ordinary TIDE drop's head (Kelvin 2026-12-11
     * 「普通的单点浪花改成蓝色，普通的天键单点浪花改成青色，二者都稍微发一点光」): the ground wave in {@link Theme#GROUND_NOTE},
     * the sky pearls in {@link Theme#SKY_NOTE}; set only around the paint calls of a drop or TIDE STREAM that is no
     * mine and its afterimage copies (a TIDE STREAM's head and band too, Kelvin 2026-12-11
     * 「潮汐也改成对应的颜色」).
     */
    boolean tideDrop;
    /** How many stacked ground TIDE drops the head being painted stands for ({@link #paintTideT4}; else 1). */
    float tideStack = 1f;
    private float beadShift;

    // a TIDE drawn turned about its pivot, between tideTurn and tideTurnEnd (Kelvin 2026-10-16)
    private boolean tideTurned;
    private float ttDeg;
    private float ttCos;
    private float ttSin;
    private float ttPx;
    private float ttPy;
    /** ky / kx of the turned frame: it turns through the field's stretch ({@link #tideTurn}); 1 in the 16 : 10 box. */
    private float ttR = 1f;
    /** How much the glow added last was lengthened along its axis by a stretched turn ({@link #addGlow}). */
    private float glowAxisK = 1f;
    /** Span map of the turned TIDE: window x is drawn at local {@code tmA + x·tmK} ({@link #tideX}). */
    private float tmA;
    private float tmK = 1f;
    private final Matrix4 ttSaved = new Matrix4();
    private final Matrix4 ttTurn = new Matrix4();
    /** Angle of the TIDE {@link #seaTide} found last. */
    private float seaDeg;
    /** Scratch pivot of {@link #seaPoint}. */
    private final float[] seaPiv = new float[2];
    private int crests;
    private int crestPts;
    /** First hole of each glow in {@link #hlx} / {@link #hly} / {@link #hla}. */
    private final int[] gholeAt = new int[GLOW_MAX];
    /** Holes of each glow (the sync pearls it leaves out), 0 for a plain one-quad glow. */
    private final int[] gholes = new int[GLOW_MAX];
    /** Glow holes: centre in the glow's own frame (from its centre) and apothem. */
    private final float[] hlx = new float[GLOW_HOLE_MAX];
    private final float[] hly = new float[GLOW_HOLE_MAX];
    private final float[] hla = new float[GLOW_HOLE_MAX];
    private int glowHoles;
    /** Spans beside a knock-out ({@link NoteShapes#spansBeside}). */
    private final float[] span = new float[4];
    /** Scratch quad of a glow with a hole. */
    private final float[] glowQuad = new float[20];
    private final byte[] greg = new byte[GLOW_MAX];
    /** The texture pack look of a {@link #G_SKIN} glow, and its image (the piece's halo or sync halo). */
    private final NoteSkin.Piece[] gpiece = new NoteSkin.Piece[GLOW_MAX];
    private final NoteSkin.Halo[] ghalo = new NoteSkin.Halo[GLOW_MAX];
    /** Set while {@link #drawLaneNote} paints a key the texture pack marks as sharing its beat (its sync layers). */
    private boolean syncNow;
    // the glitch of the note that added each glow (gglitch false: none); see glitchEnd()
    private final boolean[] gglitch = new boolean[GLOW_MAX];
    private final int[] gseed = new int[GLOW_MAX];
    private final float[] gfx = new float[GLOW_MAX * 6];
    // the distortion of the note that added each glow: strength (0: none) and anchor; see glitchEnd()
    private final float[] gbend = new float[GLOW_MAX * 3];
    private int glows;

    // scratch geometry of the last computed note (see geometry())
    private float sx;
    private float sy;
    private float sw;
    private float sh;
    private float srot;
    // the local frame of the last painted note (see frame())
    private float fcos = 1f;
    private float fsin;

    // knock-outs of the body being painted (0 holes for afterimage copies)
    private int holes;
    private final float[] holeLo = new float[NoteShapes.MAX_HOLES];
    private final float[] holeHi = new float[NoteShapes.MAX_HOLES];
    private float holeX0;
    private float holeX1;
    private final float[] segLo = new float[2 * NoteShapes.MAX_HOLES + 1];
    private final float[] segHi = new float[2 * NoteShapes.MAX_HOLES + 1];
    private final boolean[] segHole = new boolean[2 * NoteShapes.MAX_HOLES + 1];
    private int segs;
    private final float[] ov = new float[2];

    // sky bodies of this frame (world rows), for the ground knock-outs
    private int skyRibs;
    private final int[] skyRibLane = new int[MAX_SKY];
    private final float[] skyRibLo = new float[MAX_SKY];
    private final float[] skyRibHi = new float[MAX_SKY];
    private final float[] skyRibCx = new float[MAX_SKY];
    private final float[] skyRibW = new float[MAX_SKY];
    private int skyBands;
    private final float[] skyBandLo = new float[MAX_SKY];
    private final float[] skyBandHi = new float[MAX_SKY];

    // rotated nine-slice grid and the LANE MINE polygons (local and world stages)
    private final float[] gxs = new float[4];
    private final float[] gys = new float[4];
    private final float[] gcs = new float[4];
    private final float[] gus = new float[4];
    private final float[] gvs = new float[4];
    private final float[] pa = new float[16];
    private final float[] pb = new float[16];
    private final float[] pc = new float[16];
    private final float[] pd = new float[16];
    private float gapLo = Float.NaN;
    private float gapHi = Float.NaN;
    private float visLo;
    private float visHi;

    /** Creates the renderer over the shared atlas. */
    NoteRenderer(Draw draw) {
        this.draw = draw;
        this.atlas = draw.batch();
        this.batch = atlas;
        this.nine = draw.note9();
        core = new TextureRegion(draw.white(), 1, 1, 2, 2);
        edgeL = new TextureRegion(draw.holdEdge());
        edgeR = new TextureRegion(draw.holdEdge());
        edgeR.flip(true, false);
        chip = draw.region(Draw.CHIP_9P);
        chipStroke = draw.region(Draw.CHIP_STROKE2_9P);
        skin = draw.skin();
        disc = draw.disc();
        dot = draw.softDot();
        coreU = 0.5f * (core.getU() + core.getU2());
        coreV = 0.5f * (core.getV() + core.getV2());
    }

    /**
     * Prepares a chart: culling tables, spawn positions and the edge entries for the current
     * visible extent (load time, may allocate).
     */
    void begin(Chart chart) {
        notes = chart.notes();
        count = notes.length;
        timing = chart;
        if (suffixVis.length < count) {
            suffixVis = new float[count];
            spawnPos = new float[count];
        }
        for (int i = count - 1; i >= 0; i--) {
            Note n = notes[i];
            spawnPos[i] = n.positionAt(n.visibleFrom());
        }
        tetherCount = 0;
        for (int i = 0; i < count; i++) if (notes[i].tether() > 0) tetherCount++;
        if (tethered.length < tetherCount) tethered = new int[tetherCount];
        for (int i = 0, k = 0; i < count; i++) if (notes[i].tether() > 0) tethered[k++] = i;
        entry.begin(chart);
        entry.update(Ui.bottom(), Ui.top(), Ui.worldW(), noteSize);
        windowTable();
        start = 0;
        end = 0;
        glows = 0;
        crests = 0;
        crestPts = 0;
    }

    /** Culling table: suffix minimum of each note's first drawable beat ({@link EdgeEntry#drawFrom}). */
    private void windowTable() {
        float min = Float.POSITIVE_INFINITY;
        for (int i = count - 1; i >= 0; i--) {
            min = Math.min(min, entry.drawFrom(i));
            suffixVis[i] = min;
        }
    }

    /** @return the edge entries of the chart in play (trails follow them; the screen starts the run before them). */
    EdgeEntry entry() {
        return entry;
    }

    /** Sets the note size setting (0.75–1.25) and the effect quality for this frame. */
    void setStyle(float noteSizeScale, boolean highQuality) {
        noteSize = MathUtils.clamp(noteSizeScale, 0.75f, 1.25f);
        high = highQuality;
    }

    /** Sets the VISUAL HIT POINT for this frame ({@link Settings#hitPointPx}; not set: the default, 0). */
    void setHitPoint(float px) {
        hitPoint = MathUtils.clamp(px, Settings.HIT_POINT_MIN, Settings.HIT_POINT_MAX);
    }

    /**
     * @return how far every note is drawn along its path toward its line (negative: back from it) for the VISUAL HIT
     *         POINT: positions are measured to a key's edge, so half a size-1.0 key less the setting, scaled with the
     *         key, puts a TAP or HOLD key's midline {@code hitPointPx × size} from its line at the judgement time (the
     *         midline travels the distance itself, 1080 to 0 at the default 0); 0 at a setting of 20 (the edge on
     *         the line)
     */
    float hitShift() {
        return (NOTE_H * 0.5f - hitPoint) * noteSize;
    }

    /**
     * @return {@link #hitShift()} for a TIDE or TIDE MINE: half its bar ({@link #tideHeight}) less the setting, so its
     *         bar's midline crosses its line where a key's does, and a key bound to it is centred on its bar (Kelvin
     *         2026-12-04 「结尾的旋转十字有着极其微小的偏差」: half a key, 11 more at size 1, left the bar that far nearer
     *         the line than its keys' midline, so two 浪花 crossing at the same height turned about points that far
     *         apart from where their keys land)
     */
    float tideShift() {
        return tideHeight() * 0.5f - hitPoint * noteSize;
    }

    /**
     * @return {@link #hitShift()} for key n; for a key on a 浪花 of the other line (a sky key bound to a ground 浪花,
     *         or the other way round) the setting's part turned to the 浪花's side, so the key stays centred on its
     *         bar whatever the VISUAL HIT POINT (Kelvin 2026-12-06: 「my soul 开头部分的按键又错位了」: at a setting of
     *         65 the sky key of each cross in My Soul's opening sat 2 × 65 px off its 浪花, sideways once turned, while
     *         the DRAG on the same spot moved with its own)
     */
    float keyShift(Note n) {
        Sea sea = n.sea();
        if (sea == null || sea.tide().isUpper() == n.isUpper()) return hitShift();
        return (NOTE_H * 0.5f + hitPoint) * noteSize;
    }

    /** @return how far note n is drawn along its path toward its line: {@link #tideShift} or {@link #keyShift}. */
    float shiftFor(Note n) {
        return n.type().inLane() ? keyShift(n) : tideShift();
    }

    /**
     * Sets how notes that share their beat are marked (Kelvin 2026-10-13): {@link Settings#SYNC_HINT_HIGHLIGHT} a
     * border and halo (white; deep gold on sky notes; light red on mines; round each pearl of a sky TIDE; a ground
     * TIDE's wave line turns white instead),
     * {@link Settings#SYNC_HINT_PEARLS} the halo and the sync pearls (no longer offered, Kelvin 2026-11-27
     * 「原来的珍珠增强不要了」: {@link Settings} loads it as the highlight), {@link Settings#SYNC_HINT_OFF} neither.
     */
    void setSyncHint(int mode) {
        syncHint = mode;
    }

    /** @return true when a note that shares its beat gets the halo. */
    private boolean syncHalo() {
        return syncHint != Settings.SYNC_HINT_OFF;
    }

    /** @return true when a note that shares its beat gets its sync pearls. */
    private boolean syncPearls() {
        return syncHint == Settings.SYNC_HINT_PEARLS;
    }

    /** @return note body height in world units for the current size setting. */
    float noteHeight() {
        return NOTE_H * noteSize;
    }

    /** @return the note size setting of this frame (0.75–1.25). */
    float noteSize() {
        return noteSize;
    }

    /** @return head width of a lane note in a lane {@code laneWidth} wide (DESIGN §5.8 size rule). */
    float headWidth(float laneWidth) {
        return laneWidth * noteSize;
    }

    /** @return the batch the notes draw with (the shared atlas batch). */
    Batch batch() {
        return atlas;
    }

    /**
     * Starts recording note i's sprites when one of its glitch segments is active at {@code beat} with some intensity
     * (CHART_FORMAT_v4 §6.9) or it is distorted there (§6.11).
     *
     * @return true when the note glitches or bends; then {@link #glitchEnd()} must follow its drawing
     */
    private boolean glitchBegin(GameEngine e, int i, Note n, float beat) {
        tearing = tearAt(i, n, beat);
        bendStrength = n.distortions().isEmpty() ? 0f
            : NoteDistortion.strengthAt(n.distortions(), beat, NoteDistortion.NOTE_BASE);
        bending = bendStrength > 0.001f;
        if (!tearing && !bending) return false;
        if (bending) bendAnchor(e, i, n, beat);
        glitch.begin(atlas);
        batch = glitch;
        glowMark = glows;
        return true;
    }

    /** @return true when a glitch segment of note i is active at {@code beat} with some intensity (then set up). */
    private boolean tearAt(int i, Note n, float beat) {
        if (n.glitches().isEmpty()) return false;
        NoteGlitch g = NoteGlitch.activeAt(n.glitches(), beat);
        if (g == null) return false;
        float intensity = g.intensityAt(beat);
        if (!(intensity > 0.001f)) return false;
        boolean reduce = GlitchText.reduceFlashing();
        glitchSeed = GlitchCapture.seed(i, g.step(beat, reduce ? 0.5f : 1f), Float.floatToIntBits(g.from()));
        glitchIntensity = intensity;
        glitchSplit = g.split();
        glitchSlice = g.slice();
        glitchFlicker = reduce ? 0f : g.flicker();
        return true;
    }

    /**
     * Anchors the waves of a bending note at its head: its lane's centre (the window's for a TIDE) where its leading
     * edge crosses that lane, upright. A turned TIDE records in its own frame (the batch is turned), so this is its
     * head in that frame too; its glows turn the anchor with them ({@link #glitchEnd}).
     */
    private void bendAnchor(GameEngine e, int i, Note n, float beat) {
        LaneLayout lay = e.layout();
        int lane = n.laneIndex();
        float look = entry.look(i, beat);
        bendX = n.type() == NoteType.UNIVERSAL || lane < 0 || lane >= lay.count()
            ? 0.5f * (tideLeft(lay, n, look) + tideRight(lay, n, look))
            : lay.keyCentre(n) + n.offsetXAt(entry.look(i, beat)) * Field.kx();
        float pos = drawPos(i, n, beat);
        if (Float.isNaN(pos)) pos = 0f;
        float lineY = e.landY(n);
        bendY = n.isUpper() ? lineY - pos : lineY + pos;
        if (n.orbit() != null) { // a key on its orbit bends where it is drawn
            float lb = entry.look(i, beat);
            boolean mine = n.type() == NoteType.MINE;
            float rot = n.angleAt(lb) + (n.isUpper() ? 180f : 0f);
            float h = mine ? mineHeight() : noteHeight();
            float x = NoteShapes.anchorX(n, lb, bendX, bendY, pos, mine ? MINE_H : NOTE_H, h, rot);
            bendY = NoteShapes.anchorY(n, lb, bendX, bendY, pos, mine ? MINE_H : NOTE_H, h, rot);
            bendX = x;
        }
    }

    /** Replays the recorded note, bent and with its glitch, into the atlas batch. */
    private void glitchEnd() {
        batch = atlas;
        boolean drew = glitch.recorded() > 0;
        if (bending) glitch.bend(bendX, bendY, bendStrength, bendT, Field.shapeScale());
        if (tearing) {
            if (drew) glitchedNotes++;
            glitchQuads += glitch.emit(glitchSeed, glitchIntensity, glitchSplit, glitchSlice, glitchFlicker);
        } else {
            glitch.emitPlain();
        }
        if (!drew) return;
        // its glows (sync frame, glow) bend with the same waves and tear along the same strips in the additive pass
        float ax = bendX;
        float ay = bendY;
        if (tideTurned) { // they are collected turned (addGlow)
            float tx = turnedX(ax, ay);
            ay = turnedY(ax, ay);
            ax = tx;
        }
        for (int k = glowMark; k < glows; k++) {
            int b = k * 3;
            gbend[b] = bending ? bendStrength : 0f;
            gbend[b + 1] = ax;
            gbend[b + 2] = ay;
            gglitch[k] = tearing;
            if (!tearing) continue;
            gseed[k] = glitchSeed;
            int o = k * 6;
            gfx[o] = glitchIntensity;
            gfx[o + 1] = glitchSplit;
            gfx[o + 2] = glitchSlice;
            gfx[o + 3] = glitchFlicker;
            gfx[o + 4] = glitch.boxLo();
            gfx[o + 5] = glitch.boxHi();
        }
    }

    /** @return notes drawn glitched since the last {@link #drawBands} (diagnostics). */
    int glitchedNotes() {
        return glitchedNotes;
    }

    /** @return quads the glitched notes submitted since the last {@link #drawBands} (diagnostics). */
    int glitchQuads() {
        return glitchQuads;
    }

    /**
     * Advances the culling window and feeds the approach glows of the next 250 ms (DESIGN §5.7
     * approach glow, §5.15 mine warning and TIDE approach) when {@code approach} is on.
     */
    void prepare(GameEngine e, FieldRenderer field, boolean approach) {
        double vis = e.visualMs();
        float beat = e.visualBeat();
        fadeBeat = beat;
        if (entry.update(Ui.bottom(), Ui.top(), Ui.worldW(), noteSize)) windowTable(); // a resize, a new note size
        if (start > count) start = 0;
        while (start < count && done(e, start, vis)) start++;
        end = start;
        while (end < count && suffixVis[end] <= beat) end++;
        if (!approach) return;
        for (int i = start; i < end; i++) {
            if (e.noteState(i) != GameEngine.STATE_PENDING) continue;
            Note n = notes[i];
            if (n.fake()) continue; // a decoration lights no lane
            double dt = n.judgementMs() - vis;
            if (dt <= 0.0 || dt > APPROACH_MS) continue;
            float k = 1f - (float) dt / APPROACH_MS;
            if (n.isTideMine()) continue;
            if (n.type() == NoteType.UNIVERSAL) field.tideApproach(n.line(), k);
            else if (n.type() == NoteType.MINE) field.approach(n.line(), n.laneIndex(), 0.20f * k, true);
            else field.approach(n.line(), n.laneIndex(), 0.25f * k, false);
        }
    }

    /**
     * Quads {@link #draw} adds beyond its paint to a pending DROP, STREAM, MINE or LANE MINE head
     * that shares its beat: its {@link NoteShapes#HEAD_PEARLS} sync pearls (each a rim, body, lustre and highlight).
     */
    static final int SYNC_QUADS = NoteShapes.HEAD_PEARLS * NoteShapes.PEARL_QUADS;

    /** Below this opacity a note (or an afterimage copy) is not drawn. */
    static final float MIN_ALPHA = 0.004f;
    /** Cull margin of a lane note: beyond its far end (rotation) and toward its line. */
    static final float LANE_CULL = 60f;
    /** Cull margin of a MINE or TIDE bar toward its line. */
    static final float FLAT_CULL = 20f;

    /**
     * Upper bound of the quads {@link #drawBands} and {@link #draw} submit this frame (call after
     * {@link #prepare} and {@link #setStyle}): every note of the prepared window that they do not
     * cull (gone, hidden at {@link Note#HIDDEN_POSITION}, in an inactive lane, off screen with the
     * draw margins, or transparent by its events and fade-in), at its type's quad bound; a LANE
     * MINE's body is counted exactly (a dry run of its column). A note that is in the window only
     * because an early event made it "visible" is therefore not counted while it is parked off
     * screen. The trail budget keeps the copies within the room the shared batch has left, so
     * trails never force an extra flush (ARCHITECTURE §17). No allocation.
     */
    int quadsBound(GameEngine e) {
        float beat = e.visualBeat();
        LaneLayout lay = e.layout();
        int lanes = lay.count();
        int pattern = lay.patternLanes();
        int q = 0;
        int groundHolds = 0;
        int skyHolds = 0;
        int groundBands = 0;
        int skyBandCount = 0;
        for (int i = start; i < end; i++) {
            Note n = notes[i];
            if (entry.drawFrom(i) > beat) continue;
            float lb = entry.look(i, beat);
            byte st = e.noteState(i);
            boolean up = n.isUpper();
            int nq;
            float far;
            float near;
            boolean holdBody = false;
            boolean bandBody = false;
            switch (n.type()) {
                case MINE: {
                    int lane = n.laneIndex();
                    if (lane < 0 || lane >= lanes || !lay.active(lane)) continue;
                    if (n.isLaneMine()) q += laneMineBody(e, i, n, beat, 0, true);
                    nq = MINE_QUADS + (NoteShapes.showsPearl(n, st) ? SYNC_QUADS : 0);
                    float pad = 0.5f * lay.keyWidth(n) * GameEngine.MINE_BOX; // any rotation
                    far = mineHeight() + pad;
                    // as drawMine: a body turned toward its line also reaches its height
                    near = FLAT_CULL + pad + turnReach(up, n.angleAt(lb) + (up ? 180f : 0f) + e.tiltDeg(n), 0f, mineHeight());
                    break;
                }
                case UNIVERSAL:
                case TIDE_MINE: {
                    if (st == GameEngine.STATE_HIT || st == GameEngine.STATE_COMPLETED) continue;
                    boolean stream = n.hasTideBand();
                    boolean bar = tideBar(i, n, st, beat);
                    if (!bar && !stream) continue;
                    if (lay.windowRight() - lay.windowLeft() <= 2f * TIDE_INSET) continue;
                    float tail = stream ? tailDraw(n, lb) : 0f;
                    if (stream && st != GameEngine.STATE_PENDING && tail <= 0f && beat > n.endBeat()) continue;
                    bandBody = stream && tail > 0f;
                    nq = (bar && stacked(e, i, beat) > 1 ? 2 : 1) // as drawTide: a stacked head twice at most
                        * ((bar ? (up ? NoteShapes.t4Quads(pattern, true)
                        : NoteShapes.waveStrips(pattern, waveSpan(lay, n), lay.patternWidth())) : 0)
                        + (bar && NoteShapes.showsPearl(n, st) ? NoteShapes.t4PearlQuads(pattern, up) : 0))
                        + (bandBody ? BAND_QUADS : 0);
                    if (nq == 0) continue;
                    far = Math.max(tideReach(), tail);
                    near = FLAT_CULL;
                    break;
                }
                default: {
                    if (st == GameEngine.STATE_HIT || st == GameEngine.STATE_COMPLETED) continue;
                    int lane = n.laneIndex();
                    if (lane < 0 || lane >= lanes || lay.keyWidth(n) < LaneLayout.MIN_ACTIVE_WIDTH) continue;
                    boolean hold = n.type() == NoteType.HOLD;
                    boolean drag = n.type() == NoteType.DRAG;
                    float tail = hold ? tailDraw(n, lb) : 0f;
                    if (hold && st != GameEngine.STATE_PENDING && tail <= 0f && beat > n.endBeat()) continue;
                    holdBody = hold && tail > 0f;
                    nq = (hold ? HOLD_QUADS : drag ? DRAG_QUADS : TAP_QUADS)
                        + (NoteShapes.showsPearl(n, st) ? SYNC_QUADS : 0);
                    far = noteHeight() + tail + LANE_CULL;
                    near = LANE_CULL;
                    if (entry.entering(i)) { // as drawLaneNote: a slide keeps what its turned body reaches
                        float rot = n.angleAt(lb) + (up ? 180f : 0f) + e.tiltDeg(n);
                        float w = headWidth(lay.keyWidth(n));
                        far += rotPad(rot, w);
                        near += turnReach(up, rot, w, noteHeight() + tail);
                    }
                    break;
                }
            }
            float pos = drawPos(i, n, beat);
            if (Float.isNaN(pos)) continue;
            float lineY = e.landY(n);
            float y = up ? lineY - pos : lineY + pos;
            if (n.type().inLane()) { // where drawLaneNote and drawMine put it
                boolean mine = n.type() == NoteType.MINE;
                y = NoteShapes.anchorY(n, lb, lay.keyCentre(n) + n.offsetXAt(lb) * Field.kx(), y, pos,
                    mine ? MINE_H : NOTE_H, mine ? mineHeight() : noteHeight(), n.angleAt(lb) + (up ? 180f : 0f) + e.tiltDeg(n));
            }
            // as drawTide and drawBand: a turned TIDE is not culled
            boolean turnedTide = !n.type().inLane() && NoteShapes.turned(n.angleAt(lb)) || seaTide(n, beat) != null;
            if (!turnedTide && offScreen(up, y, far, near)) continue;
            if (n.shownOpacityAt(lb) * fadeIn(i, lineY, up) <= MIN_ALPHA) continue;
            q += nq;
            if (holdBody) {
                if (up) skyHolds++;
                else groundHolds++;
            }
            if (bandBody) {
                if (up) skyBandCount++;
                else groundBands++;
            }
        }
        // knock-outs: every ground body may be split around up to MAX_HOLES sky bodies
        q += groundHolds * RIBBON_HOLE_QUADS * Math.min(skyHolds, NoteShapes.MAX_HOLES);
        q += groundBands * BAND_HOLE_QUADS * Math.min(skyBandCount, NoteShapes.MAX_HOLES);
        return q;
    }

    /**
     * @return true when a note whose leading edge is at {@code y} lies entirely off screen: it
     *         reaches {@code far} away from its line and {@code near} toward it (the draw cull)
     */
    static boolean offScreen(boolean up, float y, float far, float near) {
        return up ? (y - far > Ui.top() || y + near < Ui.bottom()) : (y + far < Ui.bottom() || y - near > Ui.top());
    }

    /** @return extra cull margin of a body {@code w} wide turned by {@code rot} degrees. */
    static float rotPad(float rot, float w) {
        return Math.abs(MathUtils.sinDeg(rot)) * w * 0.5f;
    }

    /**
     * @return how far a lane-note body {@code w} wide and {@code len} long (head and tail), drawn
     *         turned by {@code rot} (a sky note's 180° included), reaches toward its line beyond
     *         its leading edge: its corners when turned sideways, its length when turned toward
     *         the line
     */
    static float turnReach(boolean up, float rot, float w, float len) {
        float back = up ? MathUtils.cosDeg(rot) : -MathUtils.cosDeg(rot);
        return rotPad(rot, w) + Math.max(0f, back) * len;
    }

    /** @return MINE body height for the current size setting. */
    float mineHeight() {
        return MINE_H * noteSize;
    }

    /** @return thickness of a TIDE's notional bar (its pivot's origin sits halfway up it) at the size setting. */
    float tideHeight() {
        return 18f * noteSize;
    }

    /** @return how far a TIDE head (the T4 shape of a drop or TIDE STREAM) reaches behind its leading edge. */
    float tideReach() {
        return NoteShapes.T4_REACH * noteSize;
    }

    /**
     * @return true when TIDE note i draws a head in state {@code st} at {@code beat}: a pending group
     *         (same line and beat) draws one head per look ({@link #tideHead}); a TIDE STREAM that runs
     *         or broke draws its own (pinned) head; a missed drop group keeps its heads; a decoration
     *         ({@link Note#fake()}) always draws its own
     */
    private boolean tideBar(int i, Note n, byte st, float beat) {
        if (n.isTideMine()) return true; // a TIDE MINE is never part of a TIDE group
        if (st == GameEngine.STATE_PENDING) return tideHead(i, n, beat);
        return n.isTideStream() || tideHead(i, n, beat);
    }

    /**
     * @return true when TIDE note i draws its own head at {@code beat}: it heads its group (same line
     *         and beat), is a decoration, or the member before it is not drawn yet (its window opens
     *         later) or looks different now (position, angle, pivot, length, opacity or wave; Kelvin 2026-11-02:
     *         lightning lines); members that look alike draw one head
     */
    private boolean tideHead(int i, Note n, float beat) {
        if (i == 0 || n.fake()) return true; // a decorative TIDE is drawn on its own (Kelvin 2026-11-02)
        Note p = notes[i - 1];
        if (!(p.type() == NoteType.UNIVERSAL && p.line() == n.line() && p.judgement() == n.judgement())) return true;
        if (entry.drawFrom(i - 1) > beat) return true;
        float lp = entry.look(i - 1, beat);
        float ln = entry.look(i, beat);
        return entry.position(i - 1, p, beat) != entry.position(i, n, beat) || p.angleAt(lp) != n.angleAt(ln)
            || p.pivotX() != n.pivotX() || p.pivotY() != n.pivotY() || p.waveSpeed() != n.waveSpeed()
            || p.spanX() != n.spanX() || p.spanWidth() != n.spanWidth() || p.offsetXAt(lp) != n.offsetXAt(ln)
            || p.shownOpacityAt(lp) != n.shownOpacityAt(ln);
    }

    /**
     * @return how many TIDEs head {@code i} stands for: itself and each one after it that looks alike and draws no head
     *         of its own ({@link #tideHead}). Stacked TIDEs keep the look they had while they did not quite overlap
     *         (Kelvin 2026-12-11: 「两个浪花叠在一起应该是…加粗的」): a ground drop grows bolder with the count
     *         ({@link #paintTideT4}), any other head is drawn twice
     */
    private float stacked(GameEngine e, int i, float beat) {
        float c = 1f;
        for (int j = i + 1; j < notes.length && notes[j].type() == NoteType.UNIVERSAL; j++, c++) {
            byte st = e.noteState(j);
            if (st == GameEngine.STATE_HIT || st == GameEngine.STATE_COMPLETED) break;
            if (tideBar(j, notes[j], st, beat)) {
                c += near(e, j, notes[j], beat); // the share of a nearly alike TIDE that is still drawn on its own
                break;
            }
        }
        return c;
    }

    /**
     * @return how nearly TIDE drop i lies on the one before it of its group, 0 (apart by {@link #NEAR_GAP} or more, or
     *         not alike otherwise) to 1 (alike, {@link #tideHead}). A nearly alike drop fades into the head before it as
     *         that head grows bolder ({@link #stacked}), so two TIDEs closing in on each other merge smoothly
     *         (Kelvin 2026-12-11: 「my soul medium410拍附近的浪花重叠的瞬间总是会有瞬间变化」)
     */
    private float near(GameEngine e, int i, Note n, float beat) {
        if (i == 0 || n.fake() || n.isTideMine() || n.isTideStream()) return 0f;
        Note p = notes[i - 1];
        if (!(p.type() == NoteType.UNIVERSAL && p.line() == n.line() && p.judgement() == n.judgement())
            || p.isTideMine() || p.isTideStream() || entry.drawFrom(i - 1) > beat) return 0f;
        byte st = e.noteState(i - 1);
        if (st == GameEngine.STATE_HIT || st == GameEngine.STATE_COMPLETED) return 0f;
        float lp = entry.look(i - 1, beat);
        float ln = entry.look(i, beat);
        if (p.pivotX() != n.pivotX() || p.pivotY() != n.pivotY() || p.waveSpeed() != n.waveSpeed()
            || p.spanX() != n.spanX() || p.spanWidth() != n.spanWidth() || p.offsetXAt(lp) != n.offsetXAt(ln)
            || p.shownOpacityAt(lp) != n.shownOpacityAt(ln)) return 0f;
        float gap = Math.abs(entry.position(i - 1, p, beat) - entry.position(i, n, beat))
            + NEAR_HALF * Math.abs(MathUtils.tanDeg(p.angleAt(lp)) - MathUtils.tanDeg(n.angleAt(ln)));
        return 1f - Math.min(gap / NEAR_GAP, 1f);
    }

    private boolean done(GameEngine e, int i, double vis) {
        if (notes[i].fake()) return vis > notes[i].endMs() + 500.0; // never judged: gone after its end
        byte st = e.noteState(i);
        if (st == GameEngine.STATE_PENDING || st == GameEngine.STATE_HOLDING) return false;
        float at = e.noteResolvedMs(i);
        Note n = notes[i];
        return !Float.isNaN(at) && vis > at + 500.0 && vis > n.endMs() + 500.0;
    }

    // ================================================================== normal pass

    /**
     * Draws the notes in the normal blend (block B): the TIDE heads, then the lane notes and mines,
     * each nearest note on top, and collects the additive glows. The batch colour is restored to
     * white.
     */
    /** Tether colour (2026-12-10): pale yellow, of the DRAG's family. */
    private static final Color TETHER = new Color(255 / 255f, 236 / 255f, 150 / 255f, 1f);
    /** Tether core width, glow width and head size in the 1920 × 1200 frame. */
    private static final float TETHER_W = 10f;
    private static final float TETHER_GLOW_W = 34f;
    private static final float TETHER_HEAD = 40f;

    /**
     * Draws the tethers (2026-12-10: 「用淡黄色的线连起来，有点类似于arcaea的蛇」), beneath the notes: a pale yellow line
     * with a soft glow and a thin white core from each tethered DRAG to the next one of its chain, both where they are
     * drawn now, while either of them is on screen (an end not out yet runs on along the way its note comes in). Once the first
     * of the two is judged, the line keeps the slant it had then (2026-12-11: 「刚刚判定完的
     * 按键和下一个即将判定的按键之间的tether角度会变化，看着有点怪」) and starts where it crosses the hit point's height,
     * at a head marked by a small white glowing dot that slides along the judgement line to the next DRAG; the line is
     * gone once the next DRAG is judged.
     */
    void drawTethers(GameEngine e) {
        if (tetherCount == 0) return;
        float beat = e.visualBeat();
        float k = Field.shapeScale();
        for (int t = 0; t < tetherCount; t++) {
            int a = tethered[t];
            int b = e.tetherNext(a);
            if (b < 0 || e.noteState(b) != GameEngine.STATE_PENDING) continue;
            Note na = notes[a];
            Note nb = notes[b];
            byte sa = e.noteState(a);
            boolean holdA = na.type() == NoteType.HOLD;
            boolean running = holdA && sa == GameEngine.STATE_HOLDING; // a STREAM start still held
            boolean judged = sa != GameEngine.STATE_PENDING && !running;
            // drawn while either end is on screen (2026-12-11): an end not out yet is held where it comes in
            if (sa == GameEngine.STATE_PENDING && entry.drawFrom(a) > beat && entry.drawFrom(b) > beat) continue;
            float bb = tetherAt(b, beat);
            if (!tetherEnd(e, b, beat, 0f, false, tetherB)) continue;
            float alpha = nb.shownOpacityAt(entry.look(b, bb));
            float ax, ay;
            if (judged) {
                // the head slides from where the start was hit (a STREAM: where it ended) to the next DRAG
                float from = holdA ? Math.min(na.endBeat(), nb.judgement()) : na.judgement();
                if (!startPoint(e, na, from, tetherB[0], tetherA)) continue;
                float dx0 = 0f, dy0 = 0f; // from the hit point to the next DRAG when the start was hit
                if (tetherEnd(e, b, from, 0f, false, tetherC)) {
                    dx0 = tetherC[0] - tetherA[0];
                    dy0 = tetherC[1] - tetherA[1];
                }
                if (Math.abs(dy0) > 1f) {   // what is left of that gap, the line cut there with the same slant
                    float r = (tetherB[1] - tetherA[1]) / dy0;
                    r = r < 0f ? 0f : r > 1f ? 1f : r;
                    ax = tetherB[0] - dx0 * r;
                    ay = tetherB[1] - dy0 * r;
                } else {                    // no height between them: slide by time, as before
                    float span = nb.judgement() - from;
                    float f = span > 0f ? (beat - from) / span : 1f;
                    f = f < 0f ? 0f : f > 1f ? 1f : f;
                    ax = tetherA[0] + (tetherB[0] - tetherA[0]) * f;
                    ay = tetherA[1] + (tetherB[1] - tetherA[1]) * f;
                }
            } else {
                float ab = tetherAt(a, beat);
                if (!tetherEnd(e, a, beat, tetherB[0], true, tetherA)) continue;
                ax = tetherA[0];
                ay = tetherA[1];
                if (!running) alpha = Math.min(alpha, na.shownOpacityAt(entry.look(a, ab)));
            }
            if (alpha <= MIN_ALPHA) continue;
            float dx = tetherB[0] - ax;
            float dy = tetherB[1] - ay;
            float len = (float) Math.sqrt(dx * dx + dy * dy);
            if (len > TETHER_MAX) { // an end far off screen: keep the direction, cut the length
                float c = TETHER_MAX / len;
                if (bb > beat) {
                    tetherB[0] = ax + dx * c;
                    tetherB[1] = ay + dy * c;
                } else {
                    ax = tetherB[0] - dx * c;
                    ay = tetherB[1] - dy * c;
                }
                dx *= c;
                dy *= c;
                len = TETHER_MAX;
            }
            if (len > 0.5f) {
                float cx = (ax + tetherB[0]) * 0.5f;
                float cy = (ay + tetherB[1]) * 0.5f;
                float deg = MathUtils.atan2(dy, dx) * MathUtils.radiansToDegrees;
                draw.sprite(draw.glowV(), cx, cy, len, TETHER_GLOW_W * k, deg, TETHER, 0.45f * alpha);
                draw.sprite(core, cx, cy, len, TETHER_W * k, deg, TETHER, 0.9f * alpha);
                draw.sprite(core, cx, cy, len, 0.3f * TETHER_W * k, deg, Color.WHITE, 0.8f * alpha);
            }
            if (judged) {
                draw.sprite(draw.softDot(), ax, ay, TETHER_HEAD * k, TETHER_HEAD * k, TETHER, 0.8f * alpha);
                draw.sprite(draw.softDot(), ax, ay, 0.45f * TETHER_HEAD * k, 0.45f * TETHER_HEAD * k, Color.WHITE,
                    alpha);
            }
        }
    }

    /**
     * @return {@code beat}, or the first beat note i is drawn at while it is not out yet: where a tether end waits for
     *         its note, at the edge it comes in from (2026-12-11: 「只要在屏幕内就画出来」)
     */
    private float tetherAt(int i, float beat) {
        float f = entry.drawFrom(i);
        return f > beat ? f : beat;
    }

    /** Beats between the two points a tether end not out yet is extended from. */
    private static final float TETHER_STEP = 0.25f;
    /** Longest tether drawn (world): enough to leave any screen. */
    private static final float TETHER_MAX = 6000f;

    /**
     * Where a tether end is at {@code beat} (2026-12-11): note i's point ({@link #startPoint} for the start of a
     * tether, else {@link #effectPoint}); while the note is not out yet, its path carried on backwards from where it
     * comes in, at the speed it comes in with, so the line runs on straight past the screen's edge (「屏幕边缘折了」).
     *
     * @return false when the note has no point
     */
    private boolean tetherEnd(GameEngine e, int i, float beat, float toX, boolean start, float[] out) {
        Note n = notes[i];
        float f = entry.drawFrom(i);
        if (!(f > beat)) return start ? startPoint(e, n, beat, toX, out) : effectPoint(e, n, beat, out);
        if (!(start ? startPoint(e, n, f, toX, out) : effectPoint(e, n, f, out))) return false;
        if (!(start ? startPoint(e, n, f + TETHER_STEP, toX, tetherT) : effectPoint(e, n, f + TETHER_STEP, tetherT))) {
            return true;
        }
        float r = (f - beat) / TETHER_STEP;
        float dx = (out[0] - tetherT[0]) * r, dy = (out[1] - tetherT[1]) * r;
        float d = (float) Math.sqrt(dx * dx + dy * dy);
        if (d > TETHER_MAX) {
            dx *= TETHER_MAX / d;
            dy *= TETHER_MAX / d;
        }
        out[0] += dx;
        out[1] += dy;
        return true;
    }

    /**
     * Where a tether leaves its note at {@code beat} (2026-12-10): a DRAG or DROP from its hit point
     * ({@link #effectPoint}); a STREAM from the end of its tail, so the line goes on from where the STREAM ends (the
     * line, once it has ended); a TIDE from its bar, at the x of the next DRAG ({@code toX}) kept within the bar.
     *
     * @param out receives x, y
     * @return false when the note is not drawn at {@code beat}
     */
    private boolean startPoint(GameEngine e, Note n, float beat, float toX, float[] out) {
        if (n.type() == NoteType.UNIVERSAL) {
            float pos = drawPos(n, beat);
            if (Float.isNaN(pos)) return false;
            LaneLayout lay = e.layout();
            float lb = entry.look(n, beat);
            float lineY = e.landY(n);
            out[0] = MathUtils.clamp(toX, tideLeft(lay, n, lb), tideRight(lay, n, lb));
            out[1] = n.isUpper() ? lineY - pos : lineY + pos;
            return true;
        }
        if (n.type() != NoteType.HOLD) return effectPoint(e, n, beat, out);
        if (!geometry(e, n, beat)) return effectPoint(e, n, n.judgement(), out);
        float tail = beat >= n.endBeat() ? 0f : Math.max(0f, tailDraw(n, entry.look(n, beat)));
        float d = tail > 0f ? tail : keyShift(n); // the top of the ribbon, or the hit point once it is used up
        out[0] = sx - MathUtils.sinDeg(srot) * d;
        out[1] = sy + MathUtils.cosDeg(srot) * d;
        seaPoint(e, n, beat, out);
        return true;
    }

    /** Collects a pending key of a link group (2026-12-10) for {@link #drawLinkBars}: its head centre and width. */
    private void addLinkKey(int group, Note n, float cx, float cy, float w, float h, float a) {
        if (links >= LINK_MAX) return;
        if (tideTurned) { // drawn later, without the turned batch: turn it here (a key on a turned TIDE)
            float tx = turnedX(cx, cy);
            cy = turnedY(cx, cy);
            cx = tx;
        }
        int k = links++;
        linkGroup[k] = group;
        linkX[k] = cx;
        linkY[k] = cy;
        linkHalf[k] = w * 0.5f;
        linkHalfH[k] = h * 0.5f;
        linkA[k] = a;
        linkSky[k] = n.isUpper();
    }

    /**
     * Draws the link bars (2026-12-10, the look of the sync links taken out in §8.44): each pending key of a link
     * group is joined to the nearest key of its group to its right (keys stacked on one spot share one bar), a
     * straight bar edge to edge with a soft glow, in the key colour of each end: a sky and a ground key are joined
     * half in each colour.
     */
    private void drawLinkBars() {
        for (int i = 0; i < links; i++) {
            int j = -1;
            boolean twin = false;
            for (int k = 0; k < links; k++) {
                if (k == i || linkGroup[k] != linkGroup[i]) continue;
                if (linkX[k] == linkX[i]) {
                    if (k < i) twin = true;
                } else if (linkX[k] > linkX[i] && (j < 0 || linkX[k] < linkX[j])) {
                    j = k;
                }
            }
            if (j < 0 || twin) continue;
            float dx = linkX[j] - linkX[i];
            float dy = linkY[j] - linkY[i];
            float len = (float) Math.sqrt(dx * dx + dy * dy);
            float ux = dx / len;
            float uy = dy / len;
            // from the edge of one key to the edge of the other, along the line through their centres
            float ri = edgeReach(linkHalf[i], linkHalfH[i], ux, uy);
            float rj = edgeReach(linkHalf[j], linkHalfH[j], ux, uy);
            if (len - ri - rj <= 1f) continue;
            float ax = linkX[i] + ux * ri;
            float ay = linkY[i] + uy * ri;
            float bx = linkX[j] - ux * rj;
            float by = linkY[j] - uy * rj;
            float a = Math.min(linkA[i], linkA[j]);
            Color ci = linkSky[i] ? Theme.SKY_NOTE : Theme.GROUND_NOTE;
            Color cj = linkSky[j] ? Theme.SKY_NOTE : Theme.GROUND_NOTE;
            if (linkSky[i] == linkSky[j]) {
                linkBar(ax, ay, bx, by, ci, a);
            } else {
                float mx = (ax + bx) * 0.5f;
                float my = (ay + by) * 0.5f;
                linkBar(ax, ay, mx, my, ci, a);
                linkBar(mx, my, bx, by, cj, a);
            }
        }
    }

    /** @return how far from a key's centre the direction (ux, uy) leaves its box of half sizes hw × hh */
    private static float edgeReach(float hw, float hh, float ux, float uy) {
        float ax = Math.abs(ux);
        float ay = Math.abs(uy);
        float tx = ax > 1e-4f ? hw / ax : Float.MAX_VALUE;
        float ty = ay > 1e-4f ? hh / ay : Float.MAX_VALUE;
        return Math.min(tx, ty);
    }

    /** One straight piece of a link bar from (ax, ay) to (bx, by) in colour c, with its glow. */
    private void linkBar(float ax, float ay, float bx, float by, Color c, float a) {
        float dx = bx - ax;
        float dy = by - ay;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len <= 0.01f) return;
        float hw = LINK_W * Field.shapeScale() * 0.5f;
        float nx = -dy / len * hw;
        float ny = dx / len * hw;
        flatQuad(ax - nx, ay - ny, bx - nx, by - ny, bx + nx, by + ny, ax + nx, ay + ny,
            Color.toFloatBits(c.r, c.g, c.b, LINK_A * a));
        int k = glows;
        addGlow(G_FRAME, (ax + bx) * 0.5f, (ay + by) * 0.5f, len, 2f * hw,
            MathUtils.atan2(dy, dx) * MathUtils.radiansToDegrees, c, LINK_GLOW_A * a);
        if (glows > k) gpad[k] = LINK_GLOW;
    }

    void draw(GameEngine e, float now) {
        glows = 0;
        links = 0;
        glowHoles = 0;
        crests = 0;
        crestPts = 0;
        float beat = e.visualBeat();
        fadeBeat = beat;
        bendT = VeilRenderer.loopTime(now);
        int frame = (int) (now * 60f);
        collectSkyRibbons(e, beat);
        // TIDE heads first (T4 drops and TIDE STREAM heads): lane notes and mines read on top of them
        for (int i = end - 1; i >= start; i--) {
            Note n = notes[i];
            if (n.type().inLane() || entry.drawFrom(i) > beat) continue;
            boolean g = glitchBegin(e, i, n, beat);
            drawTide(e, i, n, beat, frame);
            if (g) glitchEnd();
            tideTurnEnd();
        }
        for (int i = end - 1; i >= start; i--) {
            Note n = notes[i];
            if (entry.drawFrom(i) > beat || !n.type().inLane()) continue;
            boolean g = glitchBegin(e, i, n, beat);
            seaTurn(e, n, beat); // a key on a turned TIDE is drawn in its frame (undone below)
            if (n.type() == NoteType.MINE) drawMine(e, i, n, beat, now, frame);
            else drawLaneNote(e, i, n, beat, now, frame);
            if (g) glitchEnd();
            tideTurnEnd();
        }
        drawLinkBars();
        batch.setColor(Color.WHITE);
    }

    /**
     * Opacity factor of an unjudged DROP or TIDE past its time (Kelvin 2026-10-27): 1 at its judgement, falling
     * linearly to 0 at {@link GameEngine#TIER2_MS} late, the moment it is judged LOST.
     */
    static float lateFade(GameEngine e, Note n) {
        float late = (float) (e.judgeMs() - n.judgementMs());
        return late <= 0f ? 1f : 1f - MathUtils.clamp(late / GameEngine.TIER2_MS, 0f, 1f);
    }

    /**
     * Raw position of a note at {@code beat}: taps, mines and TIDE drops slide on past the line
     * after their judgement ({@link Note#positionPastJudgement}); STREAMs, TIDE STREAMs and LANE
     * MINEs stop at it ({@link Note#isSustained}).
     */
    static float position(Note n, float beat) {
        if (n.isSustained()) {
            float p = n.positionAt(beat);
            return beat > n.judgement() ? Math.max(0f, p) : p;
        }
        return beat > n.judgement() ? n.positionPastJudgement(beat) : n.positionAt(beat);
    }

    /**
     * World distance of note i from its line at {@code beat} ({@link EdgeEntry#position} stretched by
     * {@link Field#dist}, less {@link #hitShift()}), or NaN while it is parked at {@link Note#HIDDEN_POSITION} (tested
     * on the raw value).
     */
    private float drawPos(int i, Note n, float beat) {
        float p = entry.position(i, n, beat);
        return parked(n, p) ? Float.NaN : Field.dist(p) - shiftFor(n);
    }

    /** {@link #drawPos(int, Note, float)} by the note's chart index. */
    private float drawPos(Note n, float beat) {
        float p = entry.position(n, beat);
        return parked(n, p) ? Float.NaN : Field.dist(p) - shiftFor(n);
    }

    /**
     * @return true while note n is parked off screen at raw distance {@code p} ({@link Note#HIDDEN_POSITION}): a TIDE
     *         with its own length ({@link Note#spanned}) only at that very value, so a turned one can slide along itself
     *         any distance past its line (Kelvin 2026-12-02, the skewers of My Soul's opening: 「从对应的方向生出一个两倍屏幕
     *         长度的红色浪花，像烤串一样平行于按键插入按键」); any other note from that distance on
     */
    static boolean parked(Note n, float p) {
        return n.spanned() ? p == Note.HIDDEN_POSITION : Math.abs(p) >= Note.HIDDEN_POSITION - 1f;
    }

    /**
     * @return the drawn length (world) of a note's hold ribbon, TIDE STREAM band or LANE MINE column at the look
     *         beat {@code lb}: its tail stretched by {@link Field#dist}, at most {@link #MAX_TAIL_DRAW}
     */
    static float tailDraw(Note n, float lb) {
        return Math.min(Field.dist(n.tailHeightAt(lb)), MAX_TAIL_DRAW);
    }

    /**
     * Fade-in factor over the first 150 ms after the note's first event when its spawn point is on
     * screen; 1 for a note that slides in from the screen edge.
     */
    private float fadeIn(int i, float lineY, boolean up) {
        if (entry.entering(i)) return 1f;
        return fadeInFrom(spawnPos[i], (float) timing.msBetween(notes[i].visibleFrom(), fadeBeat), lineY, up);
    }

    /**
     * Fade-in factor (DESIGN §5.4) for a note spawning at raw distance {@code sp} (reference units)
     * from a line at {@code lineY}, {@code sinceMs} after its first event: 1 unless the spawn point is
     * on screen; else over 150 ms. Time, not travel, so a note that hovers where it appears, or moves
     * away from its line, still shows.
     */
    static float fadeInFrom(float sp, float sinceMs, float lineY, boolean up) {
        if (!(sp > 0f) || sp >= Note.HIDDEN_POSITION - 1f) return 1f;
        float spw = Field.dist(sp);
        float spawnY = up ? lineY - spw : lineY + spw;
        if (spawnY <= Ui.bottom() || spawnY >= Ui.top()) return 1f;
        return MathUtils.clamp(sinceMs / FADE_IN_MS, 0f, 1f);
    }

    /**
     * Computes the geometry of lane note i into the scratch fields: {@code sx, sy} leading-edge
     * centre, {@code sw × sh} body, {@code srot} rotation.
     *
     * @return false when it is not drawable (hidden, inactive lane)
     */
    private boolean geometry(GameEngine e, Note n, float beat) {
        LaneLayout lay = e.layout();
        int lane = n.laneIndex();
        if (lane < 0 || lane >= lay.count()) return false;
        float lw = lay.keyWidth(n);
        if (lw < LaneLayout.MIN_ACTIVE_WIDTH) return false;
        float pos = drawPos(n, beat);
        if (Float.isNaN(pos)) return false;
        boolean up = n.isUpper();
        float lineY = e.landY(n);
        float lb = entry.look(n, beat);
        sx = lay.keyCentre(n) + n.offsetXAt(lb) * Field.kx();
        sy = up ? lineY - pos : lineY + pos;
        sw = lw * noteSize;
        sh = NOTE_H * noteSize;
        srot = n.angleAt(lb) + (up ? 180f : 0f) + e.tiltDeg(n);
        float x = NoteShapes.anchorX(n, lb, sx, sy, pos, NOTE_H, sh, srot);
        sy = NoteShapes.anchorY(n, lb, sx, sy, pos, NOTE_H, sh, srot);
        sx = x;
        return true;
    }

    /**
     * The point a STREAM's hit effects start from at {@code beat} (DESIGN §5.9, Kelvin 2026-10-26 13:25): the point of
     * its key that crosses the line at the judgement ({@link #hitShift()} in from the leading edge, along the key),
     * wherever the base is drawn: its lane, its line, its distance from the line after the head and its turn.
     *
     * @param out receives x, y
     * @return false when the note is not drawn at {@code beat} (hidden, inactive lane); {@code out} is unchanged
     */
    boolean effectPoint(GameEngine e, Note n, float beat, float[] out) {
        if (!geometry(e, n, beat)) return false;
        float shift = keyShift(n);
        out[0] = sx - MathUtils.sinDeg(srot) * shift;
        out[1] = sy + MathUtils.cosDeg(srot) * shift;
        seaPoint(e, n, beat, out); // on a turned TIDE: where it is drawn
        return true;
    }

    /**
     * Collects the sky STREAM ribbons this frame draws upright (world rows, lane, centre, width),
     * for the ground ribbons' knock-out (DESIGN §21.7). A turned ribbon knocks nothing out.
     */
    private void collectSkyRibbons(GameEngine e, float beat) {
        skyRibs = 0;
        LaneLayout lay = e.layout();
        for (int i = start; i < end && skyRibs < MAX_SKY; i++) {
            Note n = notes[i];
            if (n.type() != NoteType.HOLD || !n.isUpper() || entry.drawFrom(i) > beat) continue;
            if (n.fake() && beat >= n.endBeat()) continue; // as drawLaneNote
            if (seaTide(n, beat) != null) continue; // turned with its TIDE: knocks nothing out
            byte st = e.noteState(i);
            if (st == GameEngine.STATE_HIT || st == GameEngine.STATE_COMPLETED) continue;
            int lane = n.laneIndex();
            if (lane < 0 || lane >= lay.count() || lay.keyWidth(n) < LaneLayout.MIN_ACTIVE_WIDTH) continue;
            float lb = entry.look(i, beat);
            float tail = tailDraw(n, lb);
            if (!(tail > 0f)) continue;
            float pos = drawPos(i, n, beat);
            if (Float.isNaN(pos)) continue;
            float rot = n.angleAt(lb) + 180f;
            if (Math.abs(MathUtils.sinDeg(rot)) > NoteShapes.UPRIGHT_SIN) continue;
            float lineY = e.landY(n);
            if (n.shownOpacityAt(lb) * fadeIn(i, lineY, true) <= MIN_ALPHA) continue;
            float bx = lay.keyCentre(n) + n.offsetXAt(lb) * Field.kx();
            float y = NoteShapes.anchorY(n, lb, bx, lineY - pos, pos, NOTE_H, noteHeight(), rot);
            float y2 = y + MathUtils.cosDeg(rot) * tail;
            int k = skyRibs++;
            skyRibLane[k] = lane;
            skyRibLo[k] = Math.min(y, y2);
            skyRibHi[k] = Math.max(y, y2);
            skyRibCx[k] = NoteShapes.anchorX(n, lb, bx, lineY - pos, pos, NOTE_H, noteHeight(), rot);
            skyRibW[k] = NoteShapes.ribbonWidth(lay.keyWidth(n), true);
        }
    }

    /**
     * Sets the knock-outs of a ground ribbon (leading edge {@code (x, y)}, turned {@code rot},
     * {@code tail} long): the rows where a sky ribbon of its lane overlaps it, and the hole's
     * local x span (the sky ribbon plus {@link NoteShapes#SKY_HOLE_PAD} on each side).
     */
    private void ribbonHoles(Note n, float x, float y, float rot, float tail) {
        holes = 0;
        if (skyRibs == 0 || !(tail > 0f) || tideTurned) return; // a key on a turned TIDE is not knocked out
        if (Math.abs(MathUtils.sinDeg(rot)) > NoteShapes.UPRIGHT_SIN) return;
        float dir = MathUtils.cosDeg(rot) > 0f ? 1f : -1f;
        int lane = n.laneIndex();
        for (int k = 0; k < skyRibs && holes < NoteShapes.MAX_HOLES; k++) {
            if (skyRibLane[k] != lane) continue;
            if (!NoteShapes.overlapRows(y, dir, tail, skyRibLo[k], skyRibHi[k], ov)) continue;
            holeLo[holes] = ov[0];
            holeHi[holes] = ov[1];
            holes++;
            float half = NoteShapes.holeHalf(skyRibW[k], NoteShapes.SKY_HOLE_PAD);
            float cx = (skyRibCx[k] - x) * dir; // local x of the sky ribbon's centre
            holeX0 = cx - half;
            holeX1 = cx + half;
        }
    }

    private void drawLaneNote(GameEngine e, int i, Note n, float beat, float now, int frame) {
        byte st = e.noteState(i);
        if (st == GameEngine.STATE_HIT || st == GameEngine.STATE_COMPLETED) return;
        if (n.fake() && beat >= n.endBeat()) return; // a decoration is gone at its end (Kelvin 2026-11-02)
        if (!geometry(e, n, beat)) return;
        boolean up = n.isUpper();
        boolean hold = n.type() == NoteType.HOLD;
        boolean drag = n.type() == NoteType.DRAG;
        float lineY = e.landY(n);
        float lb = entry.look(i, beat);
        // Tails longer than any screen (Abyss has 100000-unit holds) are drawn screen-sized.
        float tail = hold ? tailDraw(n, lb) : 0f;
        if (hold && st != GameEngine.STATE_PENDING && tail <= 0f && beat > n.endBeat()) return;
        // cull (generous margin for rotation); a note sliding in from the screen edge also keeps
        // what its turned body reaches, as its slide starts beyond that
        float far = sh + tail + LANE_CULL;
        float near = LANE_CULL;
        if (entry.entering(i)) {
            far += rotPad(srot, sw);
            near += turnReach(up, srot, sw, sh + tail);
        }
        if (!tideTurned && offScreen(up, sy, far, near)) return; // a key on a turned TIDE is not culled
        float alpha = n.shownOpacityAt(lb) * fadeIn(i, lineY, up);
        if (alpha <= MIN_ALPHA) return;
        Color base = drag ? Theme.DRAG : up ? Theme.SKY_NOTE : Theme.GROUND_NOTE;
        Color deep = up ? Theme.SKY_NOTE_DEEP : Theme.GROUND_NOTE_DEEP;
        float x = sx;
        float headMul = 1f;
        boolean heldNow = hold && e.isHoldHeld(i);
        float ribHead = NoteShapes.ribbonHeadAlpha(heldNow);
        float ribTail = NoteShapes.ribbonTailAlpha(heldNow);
        boolean lost = st == GameEngine.STATE_LOST;
        if (!hold) {
            if (lost) return; // a missed DROP has faded out by its LOST
            alpha *= lateFade(e, n);
            if (alpha <= MIN_ALPHA) return;
        }
        if (lost) {
            float age = (float) (e.judgeMs() - e.noteResolvedMs(i));
            if (Float.isNaN(age)) age = 0f;
            float k = MathUtils.clamp(age / MISS_FADE_MS, 0f, 1f);
            Theme.mix(base, Theme.MISSED, k, col);
            Theme.mix(deep, Theme.MISSED, k, colDeep);
            headMul = 1f - 0.70f * k;
            ribHead += (NoteShapes.RIBBON_BROKEN_HEAD_A - ribHead) * k;
            ribTail += (NoteShapes.RIBBON_BROKEN_TAIL_A - ribTail) * k;
            if (age < JITTER_MS) x += Anim.hash01(i, frame) < 0.5f ? -JITTER : JITTER;
        } else {
            col.set(base);
            colDeep.set(deep);
        }
        float rot = srot;
        float y = sy;
        float w = sw;
        float h = sh;
        float rw = hold ? NoteShapes.ribbonWidth(e.layout().keyWidth(n), up) : 0f;
        if (hold && !up) ribbonHoles(n, x, y, rot, tail);
        boolean sync = NoteShapes.showsPearl(n, st);
        boolean rimmed = sync && syncHalo() && !drag; // a DRAG: no rim round it
        // the texture pack's own sync look (Kelvin 2026-12-06: the keys are no longer plain rectangles)
        NoteSkin.Piece kp = skin != null && !drag ? skin.key : null;
        boolean packSync = rimmed && kp != null && kp.marksSync();
        if (drag) {
            paintDrag(up, x, y, w, h, rot, col, alpha);
        } else {
            syncNow = packSync;
            paintLaneNote(up, x, y, w, h, rot, col, colDeep, alpha, headMul, ribHead, ribTail, tail, rw,
                NoteShapes.ribbonEdge(rw, up), lost);
            syncNow = false;
        }
        holes = 0;
        float cos = fcos;
        float sin = fsin;
        float a = alpha * headMul;
        boolean pearl = sync && syncPearls() && !drag;
        if (pearl) syncPearl(x, y, w, h, a);
        // glows (additive block)
        float gcx = x - sin * h * 0.5f;
        float gcy = y + cos * h * 0.5f;
        float ring = -1f; // a sync frame's reach: the key's own halo stays inside it
        if (rimmed) {
            ring = packSync ? syncMarks(kp, gcx, gcy, w, h, rot, n.isUpper(), a) : RIM_REACH;
            if (!packSync) syncFrame(x, y, gcx, gcy, w, h, rot, n.isUpper(), a);
            if (ring <= 0f) ring = -1f;
        }
        if (st == GameEngine.STATE_PENDING && !drag) { // a key of a link group (2026-12-10): joined by a bar
            int lg = e.linkGroup(i);
            if (lg >= 0) addLinkKey(lg, n, gcx, gcy, w + 2f * Math.max(0f, ring), h + 2f * Math.max(0f, ring), a);
        }
        float pr = NoteShapes.headPearlRadius(NoteShapes.pearlRadius(noteSize), w);
        if (heldNow) {
            int k = glows;
            addGlow(G_NOTE, gcx, gcy, w + 56f, h + 40f, rot, col, 0.40f * alpha);
            if (pearl && glows > k) rowGlowHoles(pr);
        } else if (drag) {
            // a soft halo from the pill's edge outward, so the pill keeps its colour
            float bh = DRAG_BAR * h;
            int k = glows;
            NoteSkin.Piece sp = skin != null ? skin.drag : null;
            if (sp != null && sp.halo != null) {
                skinHalo(sp, gcx, gcy, w, h, rot, Theme.DRAG_GLOW, sp.glow * DRAG_GLOW_A * alpha, -1f);
            } else {
                float gi = glowInset(sp, h);
                float in = 2f * gi;
                addGlow(G_FRAME, gcx, gcy, w - in, bh - in, rot, Theme.DRAG_GLOW, glowK(sp) * DRAG_GLOW_A * alpha);
                if (glows > k) gpad[k] = gi + DRAG_GLOW_PAD;
            }
        } else if (!lost) {
            // a soft halo from the head's edge outward, so the body keeps its colour; at every effect quality
            int k = glows;
            // (it starts a little inside the edge, under the rounded corners; a rimmed key's stays inside its rim)
            NoteSkin.Piece sp = skin != null ? skin.key : null;
            if (sp != null && sp.halo != null) { // the pack's own halo, its reach squeezed inside a rim
                skinHalo(sp, gcx, gcy, w, h, rot, col, sp.glow * NOTE_GLOW_A * alpha, ring);
            } else {
                float gi = glowInset(sp, h);
                float in = 2f * gi;
                addGlow(G_FRAME, gcx, gcy, w - in, h - in, rot, col, glowK(sp) * NOTE_GLOW_A * alpha);
                if (glows > k) gpad[k] = gi + (ring > 0f ? ring : NOTE_GLOW_PAD);
            }
        }
    }

    /**
     * Adds a texture pack's halo ({@link #G_SKIN}) round the box {@code w × h} centred at {@code (cx, cy)}: its reach
     * the pack's pad at this size, or {@code reach} when that is ≥ 0 (inside a sync rim).
     */
    private void skinHalo(NoteSkin.Piece p, float cx, float cy, float w, float h, float rot, Color c, float a,
                          float reach) {
        int k = glows;
        addGlow(G_SKIN, cx, cy, w, h, rot, c, a);
        if (glows == k) return;
        NoteSkin.Halo hl = p.halo;
        gpiece[k] = p;
        ghalo[k] = hl;
        gpad[k] = reach >= 0f ? reach : hl.pad * h / (hl.height - 2f * hl.pad);
    }

    /**
     * The texture pack's marks of a key sharing its beat, box {@code w × h} centred at {@code (cx, cy)}: its frame
     * (normal blend, drawn now) and its sync halo (collected), both in the line's sync colour.
     *
     * @return the frame's reach beyond the box (0 without a frame)
     */
    private float syncMarks(NoteSkin.Piece p, float cx, float cy, float w, float h, float rot, boolean sky, float a) {
        Color c = sky && p.syncColorSky != null ? p.syncColorSky
            : p.syncColor != null ? p.syncColor : (sky ? Theme.SYNC_HIGHLIGHT_SKY : Theme.SYNC_HIGHLIGHT);
        float reach = 0f;
        NoteSkin.Halo f = p.syncFrame;
        if (f != null) {
            reach = f.pad * h / (f.height - 2f * f.pad);
            sliceDraw(p, f, cx, cy, w, h, reach, rot, Color.toFloatBits(c.r, c.g, c.b, c.a * RIM_A * a));
        }
        NoteSkin.Halo hl = p.syncHalo;
        if (hl != null) {
            int k = glows;
            addGlow(G_SKIN, cx, cy, w, h, rot, c, p.syncGlow * (sky ? RIM_SKY_GLOW_A : RIM_GLOW_A) * a);
            if (glows > k) {
                gpiece[k] = p;
                ghalo[k] = hl;
                gpad[k] = hl.pad * h / (hl.height - 2f * hl.pad);
            }
        }
        return reach;
    }

    /** How far inside the edge of a box {@code h} high a note's halo starts: the texture pack's, else {@link #GLOW_INSET}. */
    private static float glowInset(NoteSkin.Piece p, float h) {
        return p == null || p.glowInset < 0f ? GLOW_INSET : p.glowInset * h / p.height;
    }

    /** The texture pack's halo strength factor of a look (1 for the built-in one). */
    private static float glowK(NoteSkin.Piece p) {
        return p == null ? 1f : p.glow;
    }

    /** Corner radius of a lane note's head. */
    static final float NOTE_RADIUS = 7f;
    /** The white line of a lane note's head: its α, its gap from the sides and from the leading edge. */
    static final float NOTE_EDGE_A = 0.9f;
    static final float NOTE_EDGE_INSET = 5f;
    static final float NOTE_EDGE_LIFT = 1.5f;
    /** A lane note's glow (additive): how far it reaches beyond the head, and its α at the head's edge. */
    static final float NOTE_GLOW_PAD = 30f;
    static final float NOTE_GLOW_A = 0.95f;

    /** Quads of {@link #paintLaneNote} a knock-out adds to a ground ribbon (a plain piece and two side strips). */
    static final int RIBBON_HOLE_QUADS = 3;

    /**
     * Paints a lane note (DROP / STREAM; DESIGN §5.8, §21.7) in its local frame: the hold ribbon
     * when {@code tail > 0} (fill fading head → tail, split around the knock-outs set by
     * {@link #ribbonHoles}, {@code hold_edge} sides, a tail cap in the ribbon colour), then the head: a solid
     * rounded body running from {@code deep} at its leading edge to {@code c} at the far one, and a white line
     * just inside the leading edge (the look of the mock-up, Kelvin 2026-11-27 11:46: 「效果图的更饱满」). Normal
     * blend; leaves the batch colour changed and the local frame set to {@code rot}.
     *
     * @param x       leading-edge centre x
     * @param y       leading-edge centre y
     * @param w       head width
     * @param h       head height
     * @param rot     rotation in degrees (+180 for sky notes)
     * @param c       body colour (line colour, or mixed toward the missed grey)
     * @param deep    the head's colour at its leading edge (likewise)
     * @param alpha   note opacity
     * @param headMul head opacity factor (a broken hold fades its head)
     * @param ribHead ribbon opacity at the head ({@link NoteShapes#ribbonHeadAlpha})
     * @param ribTail ribbon opacity at the tail end
     * @param tail    ribbon length (0 = no ribbon)
     * @param rw      ribbon width ({@link NoteShapes#ribbonWidth})
     * @param ew      ribbon edge width ({@link NoteShapes#ribbonEdge})
     * @param lost    missed look (dimmer edges and cap)
     * @return quads submitted
     */
    int paintLaneNote(float x, float y, float w, float h, float rot, Color c, Color deep, float alpha,
                      float headMul, float ribHead, float ribTail, float tail, float rw, float ew, boolean lost) {
        // a head turned over is taken for a sky head (only a texture pack's sky layers differ)
        return paintLaneNote(MathUtils.cosDeg(rot) < 0f, x, y, w, h, rot, c, deep, alpha, headMul, ribHead, ribTail,
            tail, rw, ew, lost);
    }

    /**
     * {@link #paintLaneNote(float, float, float, float, float, Color, Color, float, float, float, float, float, float,
     * float, boolean)} of a note on the sky line ({@code up}) or the ground line: with a texture pack's {@code key}
     * look the head is drawn from its images ({@link #paintSkinned}, the sky layers for {@code up}) instead of the
     * built-in body and white line.
     */
    int paintLaneNote(boolean up, float x, float y, float w, float h, float rot, Color c, Color deep, float alpha,
                      float headMul, float ribHead, float ribTail, float tail, float rw, float ew, boolean lost) {
        frame(rot);
        int quads = 0;
        if (tail > 0f && rw > 0f) {
            float hr = rw * 0.5f;
            float aH = ribHead * alpha;
            float aT = ribTail * alpha;
            segs = holes > 0 ? NoteShapes.rowSegments(tail, holes, holeLo, holeHi, segLo, segHi, segHole) : 0;
            float hx0 = MathUtils.clamp(holeX0, -hr, hr);
            float hx1 = MathUtils.clamp(holeX1, -hr, hr);
            if (segs == 0 || hx1 <= hx0) {
                localRect(x, y, -hr, 0f, hr, tail, c, aH, aT);
                quads++;
            } else {
                for (int s = 0; s < segs; s++) {
                    float r0 = segLo[s];
                    float r1 = segHi[s];
                    float a0 = aH + (aT - aH) * (r0 / tail);
                    float a1 = aH + (aT - aH) * (r1 / tail);
                    if (!segHole[s]) {
                        localRect(x, y, -hr, r0, hr, r1, c, a0, a1);
                        quads++;
                    } else {
                        // the ground fill leaves a hole under the sky ribbon; the edges stay
                        int n = NoteShapes.spansBeside(-hr, hr, hx0, hx1, span);
                        for (int k = 0; k < n; k++) localRect(x, y, span[2 * k], r0, span[2 * k + 1], r1, c, a0, a1);
                        quads += n;
                    }
                }
            }
            float dim = lost ? 0.5f : 1f;
            batch.setColor(c.r, c.g, c.b, 0.9f * alpha * dim);
            local(edgeL, x, y, -hr, 0f, ew, tail);
            local(edgeR, x, y, hr - ew, 0f, ew, tail);
            float capH = Math.min(NoteShapes.RIBBON_CAP, tail);
            batch.setColor(c.r, c.g, c.b, NoteShapes.RIBBON_CAP_A * alpha * dim);
            local(core, x, y, -hr, tail - capH, rw, capH);
            quads += 3;
        }
        float a = alpha * headMul;
        if (skin != null && skin.key != null) {
            return quads + paintSkinned(skin.key, up, x, y, w, h, c, deep, a, lost, syncNow);
        }
        if (w >= 24f) {
            rotChip(chip, x, y, -w * 0.5f, 0f, w, h, NOTE_RADIUS, deep, c, a);
            quads += 9;
        } else {
            batch.setColor(c.r, c.g, c.b, 0.8f * a);
            local(core, x, y, -w * 0.5f, 0f, w, h);
            quads++;
        }
        if (w > 16f) {
            batch.setColor(1f, 1f, 1f, NOTE_EDGE_A * a * (lost ? 0.4f : 1f));
            local(core, x, y, -w * 0.5f + NOTE_EDGE_INSET, NOTE_EDGE_LIFT, w - 2f * NOTE_EDGE_INSET, 3f);
            quads++;
        }
        return quads;
    }

    /**
     * Paints a DRAG (Kelvin 2026-11-27: 「浅紫色的drag」, the look of the mock-up, 10:33 「按照效果图的样子做」) in its
     * local frame, the box of a DROP: a pill {@link #DRAG_BAR} of the height across the middle, light purple and
     * paler on its far half, and a small white square diamond {@link #DRAG_DIAMOND} of the height across with a
     * purple rim. Normal blend; leaves the batch colour changed and the local frame set to {@code rot}.
     *
     * @param x     leading-edge centre x
     * @param y     leading-edge centre y
     * @param w     box width (a DROP's head width)
     * @param h     box height
     * @param rot   rotation in degrees (+180 for sky notes)
     * @param c     pill colour ({@link Theme#DRAG}, or mixed toward the missed grey)
     * @param alpha note opacity
     * @return quads submitted ({@link #DRAG_QUADS} at most)
     */
    int paintDrag(float x, float y, float w, float h, float rot, Color c, float alpha) {
        return paintDrag(MathUtils.cosDeg(rot) < 0f, x, y, w, h, rot, c, alpha); // turned over: as a sky DRAG
    }

    /**
     * {@link #paintDrag(float, float, float, float, float, Color, float)} of a DRAG on the sky line ({@code up}) or the
     * ground line: with a texture pack's {@code drag} look it is drawn from the pack's images instead
     * ({@link #paintSkinned}); the diamond is {@link Theme#DRAG_DIAMOND}.
     */
    int paintDrag(boolean up, float x, float y, float w, float h, float rot, Color c, float alpha) {
        frame(rot);
        if (skin != null && skin.drag != null) {
            return paintSkinned(skin.drag, up, x, y, w, h, c, Theme.DRAG_DEEP, alpha, false, false);
        }
        float bh = DRAG_BAR * h;
        float by = 0.5f * (h - bh);
        rotChip(x, y, -0.5f * w, by, w, bh, 0.5f * bh, c, alpha);
        // the far half paler, as the mock-up's top-to-bottom shade
        dragPale.set(c.r + (1f - c.r) * DRAG_PALE, c.g + (1f - c.g) * DRAG_PALE, c.b + (1f - c.b) * DRAG_PALE, 1f);
        float ph = 0.5f * bh;
        rotChip(x, y, -0.5f * w + 2f, by + bh - ph - 1f, w - 4f, ph, 0.5f * ph, dragPale, 0.9f * alpha);
        float hh = 0.5f * h;
        float d = 0.5f * DRAG_DIAMOND * h;
        float rim = Math.max(2f, 0.07f * h);
        Color rc = Theme.DRAG_DEEP;
        float rimBits = Color.toFloatBits(rc.r, rc.g, rc.b, alpha);
        diamond(x, y, hh, d + rim, d + rim, rimBits, rimBits, rimBits);
        Color dc = Theme.DRAG_DIAMOND;
        float white = Color.toFloatBits(dc.r, dc.g, dc.b, alpha);
        diamond(x, y, hh, d, d, white, white, white);
        return DRAG_QUADS;
    }

    private final Color dragPale = new Color();
    /** Height of a DRAG's pill as a share of the box height (14 of 30 in the mock-up). */
    static final float DRAG_BAR = 0.47f;
    /** A DRAG's diamond, tip to tip, as a share of the box height (26 of 30). */
    static final float DRAG_DIAMOND = 0.87f;
    /** How far a DRAG's far half is mixed toward white. */
    static final float DRAG_PALE = 0.62f;
    /** Quads of one {@link #paintDrag}: two nine-slice pills and two diamonds. */
    static final int DRAG_QUADS = 20;
    /** A DRAG's glow (additive): how far it reaches beyond the pill, and its α at the pill's edge. */
    static final float DRAG_GLOW_PAD = 26f;
    static final float DRAG_GLOW_A = 0.75f;

    /**
     * One diamond in the current local frame, centred {@code cy} from the leading edge: half width {@code hw}, half
     * height {@code hh}; colour {@code near} at the tip facing the line, {@code mid} at the sides, {@code far} at the
     * far tip (one vertex quad).
     */
    private void diamond(float ox, float oy, float cy, float hw, float hh, float near, float mid, float far) {
        int k = vert(0, ox, oy, 0f, cy - hh, near, coreU, coreV);
        k = vert(k, ox, oy, -hw, cy, mid, coreU, coreV);
        k = vert(k, ox, oy, 0f, cy + hh, far, coreU, coreV);
        vert(k, ox, oy, hw, cy, mid, coreU, coreV);
        batch.draw(core.getTexture(), verts, 0, 20);
    }

    /** Sets the local frame (rotation in degrees) of the next {@code local*} calls. */
    private void frame(float rot) {
        srot = rot;
        fcos = MathUtils.cosDeg(rot);
        fsin = MathUtils.sinDeg(rot);
    }

    /** Draws region r in the note's local frame: rect (lx, ly, w, h) rotated about the origin. */
    private void local(TextureRegion r, float ox, float oy, float lx, float ly, float w, float h) {
        batch.draw(r, ox + lx, oy + ly, -lx, -ly, w, h, 1f, 1f, srot);
    }

    /**
     * Draws the local rect {@code [lx0, lx1] × [ly0, ly1]} in colour c with opacity {@code a0}
     * along {@code ly0} and {@code a1} along {@code ly1} (one vertex quad in the local frame).
     */
    private void localRect(float ox, float oy, float lx0, float ly0, float lx1, float ly1, Color c, float a0,
                           float a1) {
        float c0 = Color.toFloatBits(c.r, c.g, c.b, a0);
        float c1 = Color.toFloatBits(c.r, c.g, c.b, a1);
        int k = vert(0, ox, oy, lx0, ly0, c0, coreU, coreV);
        k = vert(k, ox, oy, lx0, ly1, c1, coreU, coreV);
        k = vert(k, ox, oy, lx1, ly1, c1, coreU, coreV);
        vert(k, ox, oy, lx1, ly0, c0, coreU, coreV);
        batch.draw(core.getTexture(), verts, 0, 20);
    }

    /** Writes one vertex of local point (lx, ly) into {@link #verts} at k; @return k + 5. */
    private int vert(int k, float ox, float oy, float lx, float ly, float c, float u, float v) {
        float[] q = verts;
        q[k] = ox + lx * fcos - ly * fsin;
        q[k + 1] = oy + lx * fsin + ly * fcos;
        q[k + 2] = c;
        q[k + 3] = u;
        q[k + 4] = v;
        return k + 5;
    }

    /**
     * The sync pearls of a DROP or STREAM head (Kelvin 2026-10-12 12:33, 「把中间的"黄色方块"换成黄色圆形，像珍珠一样」;
     * gold, 12:42; three side by side, 16:07): {@link NoteShapes#HEAD_PEARLS} gold pearls
     * {@link NoteShapes#PEARL_D} × noteSize across in a row across the middle of the head, centred,
     * {@link NoteShapes#PEARL_STEP} diameters apart (smaller on a head too narrow for them,
     * {@link NoteShapes#headPearlRadius}), turning with it at the head's alpha; call right after
     * {@link #paintLaneNote} (its local frame).
     *
     * @param w head width
     * @param h head height
     * @return quads submitted ({@link #SYNC_QUADS})
     */
    int syncPearl(float x, float y, float w, float h, float a) {
        return pearlRow(x, y, h * 0.5f, NoteShapes.headPearlRadius(NoteShapes.pearlRadius(noteSize), w),
            Theme.SYNC_PEARL, Theme.SYNC_PEARL_RIM, Theme.SYNC_PEARL_LUSTRE, a);
    }

    /**
     * Paints the row of {@link NoteShapes#HEAD_PEARLS} pearls of radius {@code r} across a head whose
     * leading-edge centre is {@code (x, y)}, at {@code d} behind it, in the current local frame.
     *
     * @return quads submitted ({@link #SYNC_QUADS})
     */
    private int pearlRow(float x, float y, float d, float r, Color body, Color rimColor, Color lustre, float a) {
        int q = 0;
        for (int i = 0; i < NoteShapes.HEAD_PEARLS; i++) {
            float lx = NoteShapes.headPearlOffset(i, r);
            q += pearl(x + lx * fcos - d * fsin, y + lx * fsin + d * fcos, r, NoteShapes.PEARL_RIM, body, rimColor,
                lustre, a);
        }
        return q;
    }

    /** Leaves the row of head pearls of radius {@code r} out of the glow added last (centred on the row's middle). */
    private void rowGlowHoles(float r) {
        for (int i = 0; i < NoteShapes.HEAD_PEARLS; i++) glowHole(NoteShapes.headPearlOffset(i, r), 0f, r);
    }

    /**
     * Paints a pearl of radius {@code r} centred at {@code (cx, cy)} from the {@code disc} and
     * {@code soft_dot} sprites (same atlas page as the notes, so no extra draw call): the rim disc
     * in {@code rimColor}, the {@code body} disc inside it ({@code rim} = rim width as a share of
     * r), a soft {@code lustre} (null for none) and a small white highlight, both toward the upper
     * left of the screen, so sky and ground pearls are lit alike whatever their turn. Normal blend;
     * leaves the batch colour changed.
     *
     * @return quads submitted ({@link NoteShapes#PEARL_QUADS} with a lustre, else
     *         {@link NoteShapes#ROW_PEARL_QUADS})
     */
    private int pearl(float cx, float cy, float r, float rim, Color body, Color rimColor, Color lustre, float a) {
        float s = r / DISC_R;
        batch.setColor(rimColor.r, rimColor.g, rimColor.b, a);
        batch.draw(disc, cx - s * 0.5f, cy - s * 0.5f, s, s);
        float b = r * (1f - rim);
        s = b / DISC_R;
        batch.setColor(body.r, body.g, body.b, a);
        batch.draw(disc, cx - s * 0.5f, cy - s * 0.5f, s, s);
        int q = 2;
        if (lustre != null) {
            // soft_dot is α (1 − d)²: a sheen fading out before the rim
            float ls = 2f * NoteShapes.LUSTRE_R * b;
            float lo = NoteShapes.LUSTRE_OFF * b;
            batch.setColor(lustre.r, lustre.g, lustre.b, NoteShapes.LUSTRE_A * a);
            batch.draw(dot, cx - lo - ls * 0.5f, cy + lo - ls * 0.5f, ls, ls);
            q++;
        }
        s = NoteShapes.SHINE_R * b / DISC_R;
        float so = NoteShapes.SHINE_OFF * b;
        batch.setColor(1f, 1f, 1f, NoteShapes.SHINE_A * a);
        batch.draw(disc, cx - so - s * 0.5f, cy + so - s * 0.5f, s, s);
        return q + 1;
    }

    // ================================================================== mines

    /** @return ±3 for two frames after LANE MINE i's latest contact, else 0. */
    private float contactJitter(GameEngine e, int i, int frame) {
        float at = e.mineLastContactMs(i);
        if (Float.isNaN(at)) return 0f;
        double age = e.judgeMs() - at;
        if (age < 0.0 || age >= JITTER_MS) return 0f;
        return Anim.hash01(i, frame) < 0.5f ? -JITTER : JITTER;
    }

    private void drawMine(GameEngine e, int i, Note n, float beat, float now, int frame) {
        byte st = e.noteState(i);
        if (n.fake() && beat >= n.endBeat()) return; // a decoration is gone at its end (Kelvin 2026-11-02)
        LaneLayout lay = e.layout();
        int lane = n.laneIndex();
        if (lane < 0 || lane >= lay.count() || !lay.active(lane)) return;
        boolean up = n.isUpper();
        boolean laneMine = n.isLaneMine();
        float lineY = e.landY(n);
        // its lane's centre and width, or its spot between two lanes (Kelvin 2026-12-04), as a key there
        float cx = lay.keyCentre(n);
        float lw = lay.keyWidth(n);
        if (laneMine && !n.fake()) {
            // the closed lane reads at a glance: its line segment glows while it blocks
            float b = NoteShapes.blockLook(e.judgeMs(), n.judgementMs(), n.endMs(), GameEngine.LANE_MINE_LEAD_MS);
            if (b > 0f) {
                addGlow(G_V, cx, lineY, lw, NoteShapes.LANE_MINE_LINE_GLOW_H, 0f, Theme.MINE,
                    NoteShapes.LANE_MINE_LINE_GLOW_A * b);
            }
        }
        if (laneMine) return; // a LANE MINE is its pale column alone, no red head (Kelvin 2026-12-11)
        float pos = drawPos(i, n, beat);
        if (Float.isNaN(pos)) return;
        float lb = entry.look(i, beat);
        float mw = lw * GameEngine.MINE_BOX;
        float mh = mineHeight();
        float rot = n.angleAt(lb) + (up ? 180f : 0f) + e.tiltDeg(n);
        float bx = cx + n.offsetXAt(lb) * Field.kx();
        float by = up ? lineY - pos : lineY + pos;
        float y = NoteShapes.anchorY(n, lb, bx, by, pos, MINE_H, mh, rot);
        float pad = rotPad(rot, mw);
        // toward the line it reaches its turned corners, and its height when turned toward the line
        if (offScreen(up, y, mh + pad, FLAT_CULL + turnReach(up, rot, mw, mh))) return;
        float alpha = n.shownOpacityAt(lb) * fadeIn(i, lineY, up);
        float x = NoteShapes.anchorX(n, lb, bx, by, pos, MINE_H, mh, rot);
        boolean live;
        if (laneMine) {
            alpha *= NoteShapes.endFade(e.judgeMs(), n.endMs());
            x += contactJitter(e, i, frame);
            live = e.judgeMs() < n.endMs();
        } else {
            live = st == GameEngine.STATE_PENDING;
            if (st == GameEngine.STATE_MINE_PASSED || st == GameEngine.STATE_MINE_TOUCHED) {
                float age = (float) (e.judgeMs() - e.noteResolvedMs(i));
                if (Float.isNaN(age)) age = 0f;
                boolean touched = st == GameEngine.STATE_MINE_TOUCHED;
                alpha *= 1f - MathUtils.clamp(age / (touched ? 160f : 120f), 0f, 1f);
                if (touched && age < JITTER_MS) x += Anim.hash01(i, frame) < 0.5f ? -JITTER : JITTER;
            }
        }
        if (alpha <= MIN_ALPHA) return;
        paintMine(up, x, y, mw, mh, rot, alpha);
        // a MINE or untouched LANE MINE that shares its beat: a light-red halo, three red pearls across its bar
        boolean sync = NoteShapes.showsPearl(n, st);
        boolean pearl = sync && syncPearls();
        float pr = NoteShapes.headPearlRadius(NoteShapes.minePearlRadius(noteSize), mw);
        if (sync && syncHalo()) {
            frameGlow(x - fsin * mh * 0.5f, y + fcos * mh * 0.5f, mw, mh, rot, Theme.MINE_HIGHLIGHT,
                HL_MINE_K * HL_BAND_A * alpha, HL_MINE_K * HL_HALO_A * alpha);
        }
        if (pearl) {
            pearlRow(x, y, mh * 0.5f, pr, Theme.MINE_PEARL, Theme.MINE_PEARL_RIM, Theme.MINE_PEARL_LUSTRE, alpha);
        }
        if (live) {
            NoteSkin.Piece sp = skin != null ? skin.mine : null;
            float pulse = (0.26f + 0.08f * MathUtils.sin(now * MathUtils.PI2 * 2f)) * glowK(sp);
            int k = glows;
            if (sp != null && sp.halo != null) { // the pack's halo leaves the body (and its pearls) out
                skinHalo(sp, x - fsin * mh * 0.5f, y + fcos * mh * 0.5f, mw, mh, rot, Theme.MINE, pulse * alpha, -1f);
            } else {
                addGlow(G_NOTE, x - fsin * mh * 0.5f, y + fcos * mh * 0.5f, mw + 48f, mh + 40f, rot, Theme.MINE,
                    pulse * alpha);
                // the red pulse leaves the pearls out, so they keep their coral bodies
                if (pearl && glows > k) rowGlowHoles(pr);
            }
        }
    }

    /**
     * Paints a MINE body (DESIGN §5.15) in its local frame: rounded {@code mine} rim,
     * {@code mineCore} fill and three studs on each long edge, turned by {@code rot} about the
     * leading-edge centre {@code (x, y)} (Kelvin 2026-10-12 03:03: mines turn like DROP and STREAM). Also the
     * head cap of a LANE MINE. Leaves the local frame set to {@code rot}.
     *
     * @return quads submitted (at most {@link #MINE_QUADS})
     */
    int paintMine(float x, float y, float mw, float mh, float rot, float alpha) {
        return paintMine(MathUtils.cosDeg(rot) < 0f, x, y, mw, mh, rot, alpha); // turned over: as a sky mine
    }

    /**
     * {@link #paintMine(float, float, float, float, float, float)} of a mine on the sky line ({@code up}) or the ground
     * line: with a texture pack's {@code mine} look it is drawn from the pack's images instead ({@link #paintSkinned}).
     */
    int paintMine(boolean up, float x, float y, float mw, float mh, float rot, float alpha) {
        frame(rot);
        if (skin != null && skin.mine != null) {
            return paintSkinned(skin.mine, up, x, y, mw, mh, Theme.MINE, Theme.MINE, alpha, false, false);
        }
        float r = Math.min(MINE_RADIUS, Math.min(mw, mh) * 0.5f);
        float lx = -mw * 0.5f;
        rotChip(x, y, lx, 0f, mw, mh, r, Theme.MINE, alpha);
        if (mw > 8f && mh > 8f) {
            rotChip(x, y, lx + 3f, 3f, mw - 6f, mh - 6f, Math.max(1f, r - 3f), Theme.MINE_CORE, 0.92f * alpha);
        }
        // studs on both long edges at 1/4, 1/2, 3/4
        Color m = Theme.MINE;
        batch.setColor(m.r, m.g, m.b, m.a * alpha);
        for (int k = 1; k <= 3; k++) {
            float cx = lx + mw * k * 0.25f;
            local(core, x, y, cx - 3f, -3f, 6f, 6f);
            local(core, x, y, cx - 3f, mh - 3f, 6f, 6f);
        }
        return MINE_QUADS;
    }

    /**
     * A texture pack's look ({@link NoteSkin.Piece}) over the box {@code [−w/2, w/2] × [0, h]} of the current local
     * frame, origin {@code (x, y)}: each layer one vertex draw of three quads, the image's bottom row at the leading
     * edge, its end caps scaled with the box height (squeezed when the box is narrower than both) and its middle
     * stretched across. Tints: {@code note} runs from {@code deep} at the leading edge to {@code c} at the far one,
     * {@code base} is {@code c}, {@code deep} is {@code deep}; the others are the image's own colours, the mine
     * colours, the line's sync colour or a fixed colour; a key sharing its beat ({@code sync}) uses the piece's sync
     * layers when it has them. Normal blend; the atlas texture, so it shares the notes' flush.
     *
     * @return quads submitted (three a layer)
     */
    private int paintSkinned(NoteSkin.Piece p, boolean up, float x, float y, float w, float h, Color c, Color deep,
                             float alpha, boolean lost, boolean sync) {
        if (w <= 0f || h <= 0f) return 0;
        float k = h / p.height;
        float cl = p.capL * k;
        float cr = p.capR * k;
        if (cl + cr > w) {
            float f = w / (cl + cr);
            cl *= f;
            cr *= f;
        }
        gxs[0] = -0.5f * w;
        gxs[1] = gxs[0] + cl;
        gxs[3] = 0.5f * w;
        gxs[2] = gxs[3] - cr;
        int quads = 0;
        for (NoteSkin.Layer l : p.layers(up, sync)) {
            float a = alpha * l.alpha * (lost ? l.lostAlpha : 1f);
            if (a <= 0f) continue;
            Color near;
            Color far;
            switch (l.tint) {
                case NoteSkin.TINT_NOTE: near = deep; far = c; break;
                case NoteSkin.TINT_BASE: near = c; far = c; break;
                case NoteSkin.TINT_DEEP: near = deep; far = deep; break;
                case NoteSkin.TINT_MINE: near = Theme.MINE; far = near; break;
                case NoteSkin.TINT_MINE_CORE: near = Theme.MINE_CORE; far = near; break;
                case NoteSkin.TINT_SYNC: near = up ? Theme.SYNC_HIGHLIGHT_SKY : Theme.SYNC_HIGHLIGHT; far = near; break;
                default: near = l.color; far = near; // the image's own colours (white) or a fixed colour
            }
            float c0 = Color.toFloatBits(near.r, near.g, near.b, near.a * a);
            float c1 = Color.toFloatBits(far.r, far.g, far.b, far.a * a);
            TextureRegion r = l.region;
            float u0 = r.getU();
            float u3 = r.getU2();
            float du = (u3 - u0) / p.width;
            gus[0] = u0;
            gus[1] = u0 + p.capL * du;
            gus[2] = u3 - p.capR * du;
            gus[3] = u3;
            float vTop = r.getV();
            float vBot = r.getV2();
            int q = 0;
            for (int i = 0; i < 3; i++) {
                if (gxs[i + 1] <= gxs[i]) continue;
                q = vert(q, x, y, gxs[i], 0f, c0, gus[i], vBot);
                q = vert(q, x, y, gxs[i], h, c1, gus[i], vTop);
                q = vert(q, x, y, gxs[i + 1], h, c1, gus[i + 1], vTop);
                q = vert(q, x, y, gxs[i + 1], 0f, c0, gus[i + 1], vBot);
            }
            if (q > 0) {
                batch.draw(r.getTexture(), verts, 0, q);
                quads += q / 20;
            }
        }
        return quads;
    }

    /**
     * A {@code chip_9p} rounded rect {@code (lx, ly, w, h)} with corner radius {@code radius} in
     * the current local frame (as {@code Draw.roundRect}, turned): one vertex draw of ≤ 9 quads.
     */
    private void rotChip(float ox, float oy, float lx, float ly, float w, float h, float radius, Color c, float alpha) {
        rotChip(chip, ox, oy, lx, ly, w, h, radius, c, c, alpha);
    }

    /**
     * {@link #rotChip} of the nine-slice {@code reg} ({@code chip_9p} or its outline {@code chip_stroke2_9p}),
     * running from colour {@code c0} along {@code ly} to {@code c1} along {@code ly + h}.
     */
    private void rotChip(TextureRegion reg, float ox, float oy, float lx, float ly, float w, float h, float radius,
                         Color c0, Color c1, float alpha) {
        if (w <= 0f || h <= 0f) return;
        float r = Math.min(radius, Math.min(w, h) * 0.5f);
        if (r < 0.5f) r = Math.min(0.5f, Math.min(w, h) * 0.5f);
        float u0 = reg.getU();
        float u3 = reg.getU2();
        float vTop = reg.getV();
        float vBot = reg.getV2();
        float us = (u3 - u0) * (CHIP_SPLIT / reg.getRegionWidth());
        float vs = (vBot - vTop) * (CHIP_SPLIT / reg.getRegionHeight());
        gxs[0] = lx;
        gxs[1] = lx + r;
        gxs[2] = lx + w - r;
        gxs[3] = lx + w;
        gys[0] = ly;
        gys[1] = ly + r;
        gys[2] = ly + h - r;
        gys[3] = ly + h;
        gus[0] = u0;
        gus[1] = u0 + us;
        gus[2] = u3 - us;
        gus[3] = u3;
        gvs[0] = vBot;
        gvs[1] = vBot - vs;
        gvs[2] = vTop + vs;
        gvs[3] = vTop;
        for (int j = 0; j < 4; j++) {
            float t = (gys[j] - ly) / h;
            gcs[j] = Color.toFloatBits(c0.r + (c1.r - c0.r) * t, c0.g + (c1.g - c0.g) * t,
                c0.b + (c1.b - c0.b) * t, (c0.a + (c1.a - c0.a) * t) * alpha);
        }
        int k = 0;
        for (int j = 0; j < 3; j++) {
            if (gys[j + 1] <= gys[j]) continue;
            for (int i = 0; i < 3; i++) {
                if (gxs[i + 1] <= gxs[i]) continue;
                k = vert(k, ox, oy, gxs[i], gys[j], gcs[j], gus[i], gvs[j]);
                k = vert(k, ox, oy, gxs[i], gys[j + 1], gcs[j + 1], gus[i], gvs[j + 1]);
                k = vert(k, ox, oy, gxs[i + 1], gys[j + 1], gcs[j + 1], gus[i + 1], gvs[j + 1]);
                k = vert(k, ox, oy, gxs[i + 1], gys[j], gcs[j], gus[i + 1], gvs[j]);
            }
        }
        if (k > 0) batch.draw(reg.getTexture(), verts, 0, k);
    }

    /** Upper bound of the quads of one {@link #paintMine} (two nine-slices and six studs). */
    static final int MINE_QUADS = 24;
    /** Upper bound of the quads of one {@link #paintLaneNote} without a ribbon. */
    static final int TAP_QUADS = 10;
    /** Upper bound of the quads of one {@link #paintLaneNote} with a ribbon and no knock-out. */
    static final int HOLD_QUADS = 14;
    /**
     * Upper bound of the quads of a LANE MINE afterimage copy: its column without stripes and
     * studs (fill, two rims, tail cap; each split at most in two around the other line) and the
     * head cap.
     */
    static final int LANE_MINE_COPY_QUADS = 4 * 4 + MINE_QUADS;

    /**
     * LANE MINE body in the band layer (DESIGN §20.2): the blocking veil over its lane's part of
     * its zone (not for a fake one, which blocks nothing), then the column. With {@code dry} it only counts (the quad
     * bound).
     *
     * @return quads submitted (or that would be)
     */
    private int laneMineBody(GameEngine e, int i, Note n, float beat, int frame, boolean dry) {
        LaneLayout lay = e.layout();
        int lane = n.laneIndex();
        if (lane < 0 || lane >= lay.count() || !lay.active(lane)) return 0;
        boolean up = n.isUpper();
        float lineY = e.landY(n);
        float cx = lay.keyCentre(n); // its lane, or its spot between two lanes
        float lw = lay.keyWidth(n);
        int q = 0;
        // a fake LANE MINE is decoration: no veil, as no line glow (Kelvin 2026-12-04 「轨道水雷直接就判定了」)
        // it blocks nothing any more (2026-12-11, GameEngine): no veil
        float b = 0f;
        if (b > 0f) {
            if (!dry) {
                Color m = Theme.MINE;
                batch.setColor(m.r, m.g, m.b, NoteShapes.LANE_MINE_VEIL_A * b);
                batch.draw(core, cx - lw * 0.5f, lineY - Field.zoneHalf(), lw, 2f * Field.zoneHalf());
            }
            q++;
        }
        float pos = drawPos(i, n, beat);
        if (Float.isNaN(pos)) return q;
        float lb = entry.look(i, beat);
        float tail = tailDraw(n, lb);
        if (!(tail > 0f)) return q;
        float alpha = n.shownOpacityAt(lb) * fadeIn(i, lineY, up) * NoteShapes.endFade(e.judgeMs(), n.endMs());
        if (alpha <= MIN_ALPHA) return q;
        float rot = n.angleAt(lb) + (up ? 180f : 0f);
        float mh = mineHeight();
        float bx = cx + n.offsetXAt(lb) * Field.kx();
        float by = up ? lineY - pos : lineY + pos;
        float y = NoteShapes.anchorY(n, lb, bx, by, pos, MINE_H, mh, rot);
        float x = NoteShapes.anchorX(n, lb, bx, by, pos, MINE_H, mh, rot) + (dry ? 0f : contactJitter(e, i, frame));
        return q + paintLaneMineColumn(x, y, rot, lw, tail, alpha, NoteShapes.songSeconds(e),
            e.lineY(n.line().other()), true, dry);
    }

    /**
     * Paints a LANE MINE column (DESIGN §20.2) in its local frame from the leading edge
     * {@code (ox, oy)} for {@code tail} away from its line, turned by {@code rot}: a pale {@code mine}
     * fill (α .16) over the lane inset 6 each side, fine 45° {@code mine} lines (2.5 wide every 32, α .45)
     * drifting toward the line at 40 /s of song time and 2 px rims (α .6); no studs, caps or head (2026-12-11).
     * Only the rows on screen are drawn, and nothing within
     * {@link NoteShapes#OTHER_LINE_GAP} of {@code otherY}, the other judgement line, which stays as
     * bright across the column as elsewhere (Kelvin 2026-10-12 02:58). Afterimage copies pass
     * {@code detail = false} (no stripes, no studs). Leaves the local frame set to {@code rot}.
     *
     * @param seconds song seconds of the stripe phase
     * @param dry     count only, draw nothing
     * @return quads submitted (or that would be)
     */
    /**
     * LANE MINE column (Kelvin 2026-12-11: 「纹理改淡一点，就淡红色的一条然后细细的纹路就行了」, of three looks
     * she picked A, fine slanted lines): {@code mine} fill α, 45° line spacing and width, line α, rim width and α.
     */
    private static final float LM_FILL_A = 0.16f, LM_LINE_PERIOD = 32f, LM_LINE_W = 2.5f, LM_LINE_A = 0.45f,
        LM_RIM = 2f, LM_RIM_A = 0.6f;

    int paintLaneMineColumn(float ox, float oy, float rot, float lw, float tail, float alpha, float seconds,
                            float otherY, boolean detail, boolean dry) {
        float hw = NoteShapes.laneMineHalfWidth(lw);
        if (hw <= NoteShapes.LANE_MINE_RIM || !(tail > 0f)) return 0;
        frame(rot);
        if (!visibleRows(ox, oy, hw + NoteShapes.STUD, tail)) return 0;
        float lo = visLo;
        float hi = visHi;
        gapLo = otherY - NoteShapes.OTHER_LINE_GAP;
        gapHi = otherY + NoteShapes.OTHER_LINE_GAP;
        Color m = Theme.MINE;
        float cFill = Color.toFloatBits(m.r, m.g, m.b, LM_FILL_A * alpha);
        float cMine = Color.toFloatBits(m.r, m.g, m.b, LM_RIM_A * alpha);
        int q = rectPoly(ox, oy, -hw, lo, hw, hi, cFill, dry);
        if (detail) {
            float cStripe = Color.toFloatBits(m.r, m.g, m.b, LM_LINE_A * alpha);
            float p = LM_LINE_PERIOD * (float) Math.sqrt(2.0);
            float sw = LM_LINE_W * (float) Math.sqrt(2.0);
            float off = (-NoteShapes.STRIPE_SPEED * seconds) % p;
            if (off < 0f) off += p;
            // stripe k lies between the 45° lines y = x + c and y = x + c + sw, c = off + k·p
            int k0 = (int) Math.ceil((lo - hw - sw - off) / p);
            int k1 = (int) Math.floor((hi + hw - off) / p);
            for (int k = k0; k <= k1; k++) {
                float c = off + k * p;
                pa[0] = -hw;
                pa[1] = -hw + c;
                pa[2] = hw;
                pa[3] = hw + c;
                pa[4] = hw;
                pa[5] = hw + c + sw;
                pa[6] = -hw;
                pa[7] = -hw + c + sw;
                int nv = clip(pa, 4, pb, 0f, -1f, -lo); // keep y ≥ lo
                nv = clip(pb, nv, pa, 0f, 1f, hi);      // keep y ≤ hi
                q += emitLocal(pa, nv, ox, oy, cStripe, dry);
            }
        }
        float rim = LM_RIM;
        q += rectPoly(ox, oy, -hw, lo, -hw + rim, hi, cMine, dry);
        q += rectPoly(ox, oy, hw - rim, lo, hw, hi, cMine, dry);
        return q;
    }

    /**
     * Sets {@code [visLo, visHi]}: the rows of {@code [0, tail]} of a body in the current local
     * frame from {@code (ox, oy)} whose centre line passes within {@code m} of the screen.
     *
     * @return false when none does
     */
    private boolean visibleRows(float ox, float oy, float m, float tail) {
        float lo = 0f;
        float hi = tail;
        float b = Ui.bottom() - m;
        float t = Ui.top() + m;
        if (Math.abs(fcos) > 1e-4f) {
            float a1 = (b - oy) / fcos;
            float a2 = (t - oy) / fcos;
            lo = Math.max(lo, Math.min(a1, a2));
            hi = Math.min(hi, Math.max(a1, a2));
        } else if (oy < b || oy > t) {
            return false;
        }
        float l = Ui.left() - m;
        float r = Ui.right() + m;
        if (Math.abs(fsin) > 1e-4f) {
            float a1 = (ox - l) / fsin;
            float a2 = (ox - r) / fsin;
            lo = Math.max(lo, Math.min(a1, a2));
            hi = Math.min(hi, Math.max(a1, a2));
        } else if (ox < l || ox > r) {
            return false;
        }
        visLo = lo;
        visHi = hi;
        return hi > lo;
    }

    /** Emits the local rect {@code [lx0, lx1] × [ly0, ly1]} (see {@link #emitLocal}). */
    private int rectPoly(float ox, float oy, float lx0, float ly0, float lx1, float ly1, float c, boolean dry) {
        if (lx1 <= lx0 || ly1 <= ly0) return 0;
        pa[0] = lx0;
        pa[1] = ly0;
        pa[2] = lx1;
        pa[3] = ly0;
        pa[4] = lx1;
        pa[5] = ly1;
        pa[6] = lx0;
        pa[7] = ly1;
        return emitLocal(pa, 4, ox, oy, c, dry);
    }

    /**
     * Emits a convex local polygon of {@code n} vertices: turned into world space, split around
     * the other line's gap {@code [gapLo, gapHi]} when it crosses it, and drawn as quads.
     *
     * @return quads submitted (or that would be)
     */
    private int emitLocal(float[] p, int n, float ox, float oy, float c, boolean dry) {
        if (n < 3) return 0;
        float ymin = Float.POSITIVE_INFINITY;
        float ymax = Float.NEGATIVE_INFINITY;
        for (int v = 0; v < n; v++) {
            float lx = p[2 * v];
            float ly = p[2 * v + 1];
            float wy = oy + lx * fsin + ly * fcos;
            pc[2 * v] = ox + lx * fcos - ly * fsin;
            pc[2 * v + 1] = wy;
            if (wy < ymin) ymin = wy;
            if (wy > ymax) ymax = wy;
        }
        if (!(ymax > gapLo && ymin < gapHi)) return emitWorld(pc, n, c, dry);
        int m = clip(pc, n, pd, 0f, 1f, gapLo);    // the part below the gap
        int q = emitWorld(pd, m, c, dry);
        m = clip(pc, n, pd, 0f, -1f, -gapHi);      // the part above it
        return q + emitWorld(pd, m, c, dry);
    }

    /** Draws a convex world polygon as a fan of quads (a triangle as a quad with a repeated vertex). */
    private int emitWorld(float[] p, int n, float c, boolean dry) {
        if (n < 3) return 0;
        int quads = 0;
        for (int i = 1; i + 1 < n; i += 2) {
            int i3 = Math.min(i + 2, n - 1);
            if (!dry) {
                worldVert(0, p, 0, c);
                worldVert(5, p, i, c);
                worldVert(10, p, i + 1, c);
                worldVert(15, p, i3, c);
                batch.draw(core.getTexture(), verts, 0, 20);
            }
            quads++;
        }
        return quads;
    }

    private void worldVert(int k, float[] p, int v, float c) {
        float[] q = verts;
        q[k] = p[2 * v];
        q[k + 1] = p[2 * v + 1];
        q[k + 2] = c;
        q[k + 3] = coreU;
        q[k + 4] = coreV;
    }

    /**
     * Clips a convex polygon to the half plane {@code a·x + b·y ≤ c} (Sutherland–Hodgman).
     *
     * @return the vertex count written to {@code dst} (≤ n + 1)
     */
    private static int clip(float[] src, int n, float[] dst, float a, float b, float c) {
        if (n < 3) return 0;
        int m = 0;
        float px = src[2 * (n - 1)];
        float py = src[2 * (n - 1) + 1];
        float pdist = a * px + b * py - c;
        for (int i = 0; i < n; i++) {
            float qx = src[2 * i];
            float qy = src[2 * i + 1];
            float qdist = a * qx + b * qy - c;
            if (qdist <= 0f) {
                if (pdist > 0f) {
                    float t = pdist / (pdist - qdist);
                    dst[2 * m] = px + (qx - px) * t;
                    dst[2 * m + 1] = py + (qy - py) * t;
                    m++;
                }
                dst[2 * m] = qx;
                dst[2 * m + 1] = qy;
                m++;
            } else if (pdist <= 0f) {
                float t = pdist / (pdist - qdist);
                dst[2 * m] = px + (qx - px) * t;
                dst[2 * m + 1] = py + (qy - py) * t;
                m++;
            }
            px = qx;
            py = qy;
            pdist = qdist;
        }
        return m;
    }

    // ================================================================== TIDE

    /**
     * Paints a TIDE drop or TIDE STREAM head in the T4 look (Kelvin 2026-10-12 04:36; {@link NoteShapes}) across
     * {@code [x0, x1]}
     * with its leading edge at {@code y}. Sky: a 2u {@code skySig} thread at α .45 7u behind the
     * leading edge and {@code 3 × lanes} pearls on it, radius 11u / 7u alternating. Ground: one
     * {@link NoteShapes#WAVE_LINE} {@code tide} wave line (Kelvin 2026-11-01: no band, no base line) at
     * {@code 20u + 9u·sin(phase)} behind the leading edge, from {@code 8 × lanes} vertical strips.
     * {@code u} is the note size; the phase moves with {@link #wavePhase} ({@code seconds} is unused). With
     * {@code glow} it also collects the soft glows (live notes only). Normal blend; leaves the
     * batch colour changed. No sync pearls (afterimage copies and the guide).
     *
     * @param grey 0..1 toward the missed grey
     * @param jx   horizontal jitter of the missed look (0 for none)
     * @return quads submitted (at most {@link NoteShapes#t4Quads}; on the ground line of a TIDE longer than the window,
     *         {@link NoteShapes#waveStrips(int, float, float)})
     */
    int paintTideT4(float x0, float x1, float y, boolean up, float grey, float jx, float alpha, LaneLayout lay,
                    float seconds, boolean glow) {
        return paintTideT4(x0, x1, y, up, grey, jx, alpha, lay, seconds, glow, false);
    }

    /**
     * {@link #paintTideT4(float, float, float, boolean, float, float, float, LaneLayout, float, boolean)}
     * with the sync pearls of a live TIDE that shares its beat when {@code gold}: on the sky line
     * the pearls on the thread turn gold (rim, body, lustre, highlight) and so do their glows,
     * which leave the pearls out; on the ground line a row of {@link NoteShapes#beadCount} gold
     * pearls, large and small in turn ({@link NoteShapes#rowPearlRadius}), strung on the wave line.
     * The thread and the wave are unchanged.
     *
     * @return quads submitted (at most {@link NoteShapes#t4Quads}, or the longer line's
     *         {@link NoteShapes#waveStrips(int, float, float)}, plus, with {@code gold}, {@link NoteShapes#t4PearlQuads})
     */
    int paintTideT4(float x0, float x1, float y, boolean up, float grey, float jx, float alpha, LaneLayout lay,
                    float seconds, boolean glow, boolean gold) {
        return paintTideT4(x0, x1, y, up, grey, jx, alpha, lay, seconds, glow, gold, false);
    }

    /**
     * {@link #paintTideT4(float, float, float, boolean, float, float, float, LaneLayout, float, boolean, boolean)}
     * with the sync highlight when {@code halo} (Kelvin 2026-10-13: 「珍珠的surface tide每一个珍珠高亮而不是整一个大矩形框起来，
     * bottom tide沿着轮廓高亮」): on the sky line a deep gold halo and outline round each pearl; on the ground line the
     * wave line turns white, {@link NoteShapes#WAVE_LINE_MULTI} thick, with a stronger glow (2026-11-01).
     */
    int paintTideT4(float x0, float x1, float y, boolean up, float grey, float jx, float alpha, LaneLayout lay,
                    float seconds, boolean glow, boolean gold, boolean halo) {
        if (x1 <= x0) return 0;
        float u = noteSize;
        int lanes = lay.patternLanes();
        float dir = up ? -1f : 1f;
        float ax0 = x0 + jx;
        float ax1 = x1 + jx;
        if (up) {
            // a drop cyan; inside the multi-press halo the old TIDE mint (Kelvin 2026-12-11 「改为过去地键浪花的颜色」)
            Color sig = mineTint ? Theme.MINE : !tideDrop ? Theme.SKY_SIG : halo ? Theme.TIDE : Theme.SKY_NOTE;
            Color pc = grey > 0f ? Theme.mix(sig, Theme.MISSED, grey, col2) : sig;
            float ty = y + dir * NoteShapes.T4_THREAD_BEHIND * u;
            float th = NoteShapes.T4_THREAD * u;
            batch.setColor(pc.r, pc.g, pc.b, NoteShapes.T4_THREAD_A * alpha);
            batch.draw(core, ax0, ty - th * 0.5f, ax1 - ax0, th);
            int n = NoteShapes.beadCount(lanes);
            float bs = beadStep(lay, x0, x1);
            beadRange(lay, x0, x1, bs, n);
            batch.setColor(pc.r, pc.g, pc.b, alpha);
            // the glows leave a gold pearl, and a drop's mint one in its halo, out: they keep their colour
            boolean keep = gold || tideDrop && halo;
            int q = 1;
            for (int i = beadFirst; i <= beadLast; i++) {
                float cx = beadX(lay, i, n, x0, x1, bs) + jx;
                float r = NoteShapes.beadRadius(i, u);
                if (gold) {
                    q += pearl(cx, ty, r, NoteShapes.PEARL_RIM, Theme.SYNC_PEARL, Theme.SYNC_PEARL_RIM,
                        Theme.SYNC_PEARL_LUSTRE, alpha);
                } else {
                    float s = r / DISC_R;
                    batch.draw(disc, cx - s * 0.5f, ty - s * 0.5f, s, s);
                    q++;
                }
                if (glow) {
                    float gs = NoteShapes.T4_BEAD_GLOW * r;
                    int k = glows;
                    addGlow(G_DOT, cx, ty, gs, gs, 0f, gold ? Theme.SYNC_PEARL : sig,
                        NoteShapes.T4_BEAD_GLOW_A * alpha);
                    if (keep && glows > k) glowHole(0f, 0f, r);
                }
                if (halo) {
                    // a soft halo and a solid border round the pearl; a gold pearl is left out of both
                    float hs = 2f * (r + HL_DOT_PAD);
                    int k = glows;
                    addGlow(G_DOT, cx, ty, hs, hs, 0f, Theme.SYNC_HIGHLIGHT_SKY, HL_SKY_HALO_A * alpha);
                    if (keep && glows > k) glowHole(0f, 0f, r);
                    float ds = 2f * (r + HL_PEARL_BAND) / (2f * DISC_R);
                    k = glows;
                    addGlow(G_DISC, cx, ty, ds, ds, 0f, Theme.SYNC_HIGHLIGHT_SKY, HL_SKY_BAND_A * alpha);
                    if (keep && glows > k) glowHole(0f, 0f, r);
                }
            }
            return q;
        }
        // one wave line (Kelvin 2026-11-01): white and thicker on a multi-press, red on a mine
        Color lc = mineTint ? Theme.MINE : halo ? Theme.SYNC_HIGHLIGHT : Theme.TIDE;
        float lw = halo && !mineTint ? NoteShapes.WAVE_LINE_MULTI : NoteShapes.WAVE_LINE;
        float ga = halo ? NoteShapes.WAVE_GLOW_MULTI_A : NoteShapes.WAVE_GLOW_A;
        float reach = lw * NoteShapes.WAVE_GLOW;
        if (tideDrop && !mineTint) {
            // a drop blue with a soft glow; stacked drops bolder, paler and brighter the more they are, twice as thick
            // and pale blue at 8, the glow as wide as one drop's (Kelvin 2026-12-11 「随着越叠越多，越来越厚，叠8个差不多
            // 就是2倍厚，然后也越来越白越来越亮」; of four looks she picked 「C 浅蓝」)
            // (a count between whole ones while two drops merge, {@link #near}: the look goes there smoothly)
            float t = Math.min(tideStack - 1f, STACK_FULL - 1) / (STACK_FULL - 1);
            float t2 = Math.max(0f, Math.min(tideStack - 2f, STACK_FULL - 2)) / (STACK_FULL - 2);
            float one = Math.min(tideStack - 1f, 1f); // 0 for one drop, 1 from two on
            lc = t > 0f
                ? Theme.mix(Theme.GROUND_NOTE, STACK_TO, STACK_WHITE * one + (STACK_PALE - STACK_WHITE) * t2, col3)
                : Theme.GROUND_NOTE;
            // two of them already twice as thick, with a white streak (Kelvin 2026-12-11: 「两根判定线叠在一起应该是这个效果」)
            float wk = 1f + (STACK_W2 - 1f) * one + (STACK_WFULL - STACK_W2) * t2;
            lw = NoteShapes.WAVE_LINE * wk; // from one drop's width, multi-press or not
            reach = NoteShapes.WAVE_LINE * NoteShapes.WAVE_GLOW * (float) Math.sqrt(wk);
            ga = DROP_GLOW_A + (STACK_GLOW_A - DROP_GLOW_A) * t;
        }
        if (grey > 0f) lc = Theme.mix(lc, Theme.MISSED, grey, col);
        lw *= u;
        float cLine = Color.toFloatBits(lc.r, lc.g, lc.b, alpha);
        float half = lw * 0.5f;
        float wo = lay.patternOrigin() + waveShift;
        float mlw = lay.patternWidth();
        int strips = NoteShapes.waveStrips(lanes, Math.abs(tideWin(x1) - tideWin(x0)), mlw);
        float xa = ax0;
        float ca = NoteShapes.waveCrest(tideWin(x0) - wo, mlw, wavePhase, u);
        for (int k = 1; k <= strips; k++) {
            float xr = x0 + (x1 - x0) * k / strips;
            float xb = xr + jx;
            float cb = NoteShapes.waveCrest(tideWin(xr) - wo, mlw, wavePhase, u);
            flatQuad(xa, y + dir * (ca - half), xa, y + dir * (ca + half), xb, y + dir * (cb + half),
                xb, y + dir * (cb - half), cLine);
            xa = xb;
            ca = cb;
        }
        if (glow || halo) lineGlow(x0, x1, y, jx, lay, half, reach * u, lc, ga * alpha, strips);
        int q = strips;
        if (gold) {
            // the gold row strung on the wave line
            int n = NoteShapes.beadCount(lanes);
            float bs = beadStep(lay, x0, x1);
            beadRange(lay, x0, x1, bs, n);
            for (int i = beadFirst; i <= beadLast; i++) {
                float px = beadX(lay, i, n, x0, x1, bs);
                float py = y + dir * NoteShapes.wavePearlDistance(tideWin(px) - wo, mlw, wavePhase, u);
                float r = NoteShapes.rowPearlRadius(i, u);
                q += pearl(px + jx, py, r, NoteShapes.ROW_PEARL_RIM, Theme.SYNC_PEARL, Theme.SYNC_PEARL_RIM, null,
                    alpha);
            }
        }
        return q;
    }

    /**
     * Collects the soft glow along a ground TIDE's wave line ({@link #paintTideT4}): the line's points, for
     * {@link #drawGlows} to draw on each side of it a gaussian fall-off from its edge ({@code half} from its middle)
     * at {@code a} out to {@code reach}, in the line's colour.
     */
    private void lineGlow(float x0, float x1, float y, float jx, LaneLayout lay, float half, float reach, Color c,
                          float a, int strips) {
        if (crests + 2 > CREST_MAX || crestPts + 2 * (strips + 1) > CREST_PTS || a <= 0.003f) return;
        float u = noteSize;
        float wo = lay.patternOrigin() + waveShift;
        float mlw = lay.patternWidth();
        float packed = Color.toFloatBits(c.r, c.g, c.b, Math.min(1f, a));
        float tnx = -ttR * ttSin; // a turned bar's normal, through the stretch (tideTurn)
        float tny = ttCos;
        if (ttR != 1f) {
            float l = (float) Math.sqrt(tnx * tnx + tny * tny);
            tnx /= l;
            tny /= l;
        }
        for (int i = 0; i < 2; i++) {
            float s = i == 0 ? 1f : -1f;
            int c0 = crests++;
            crestAt[c0] = crestPts;
            crestN[c0] = strips + 1;
            crestPad[c0] = reach;
            crestCol[c0] = packed;
            crestNx[c0] = s * (tideTurned ? tnx : 0f);
            crestNy[c0] = s * (tideTurned ? tny : 1f);
            for (int k = 0; k <= strips; k++) {
                float xr = x0 + (x1 - x0) * k / strips;
                float px = xr + jx;
                float py = y + NoteShapes.waveCrest(tideWin(xr) - wo, mlw, wavePhase, u) + s * half;
                if (bending) { // the glow bends with its wave (glitchEnd), in the wave's own frame
                    float sc = Field.shapeScale();
                    float lx = (px - bendX) / sc;
                    float ly = (py - bendY) / sc;
                    px -= bendStrength * sc * VeilRenderer.wobbleX(lx, ly, bendT);
                    py -= bendStrength * sc * VeilRenderer.wobbleY(lx, ly, bendT);
                }
                if (tideTurned) { // drawn later, without the turned batch
                    float tx = turnedX(px, py);
                    py = turnedY(px, py);
                    px = tx;
                }
                cpx[crestPts] = px;
                cpy[crestPts] = py;
                crestPts++;
            }
        }
    }

    /**
     * Adds the sync highlight round a {@code w × h} body centred at {@code (cx, cy)}, turned {@code rot}: a soft
     * {@link #G_FRAME} halo {@link #HL_PAD} wide and a solid {@link #G_BAND} border reaching {@link #HL_BAND}
     * beyond the body, both starting {@link #HL_INSET} inside its edge, so the edge lights up while the body keeps
     * its colour.
     */
    private void frameGlow(float cx, float cy, float w, float h, float rot, Color c, float bandA, float haloA) {
        float iw = Math.max(0f, w - 2f * HL_INSET);
        float ih = Math.max(0f, h - 2f * HL_INSET);
        int k = glows;
        addGlow(G_FRAME, cx, cy, iw, ih, rot, c, haloA);
        if (glows > k) gpad[k] = HL_PAD;
        k = glows;
        addGlow(G_BAND, cx, cy, iw, ih, rot, c, bandA);
        if (glows > k) gpad[k] = HL_INSET + HL_BAND;
    }

    /**
     * The sync rim of a key whose leading edge is centred at {@code (x, y)} and whose body at {@code (cx, cy)}:
     * a thin rounded outline {@link #RIM_GAP} off the body (normal blend, drawn now) and a soft halo outside it
     * (collected); white on the ground line, deep gold on the sky line.
     */
    private void syncFrame(float x, float y, float cx, float cy, float w, float h, float rot, boolean sky, float a) {
        Color c = sky ? Theme.SYNC_HIGHLIGHT_SKY : Theme.SYNC_HIGHLIGHT;
        frame(rot);
        // the outline texture's stroke is thinner than the rim: nested outlines, each overlapping the last
        float e = RIM_REACH;
        float r = RIM_RADIUS;
        float left = RIM_W;
        while (left > 0.05f) {
            rotChip(chipStroke, x, y, -0.5f * w - e, -e, w + 2f * e, h + 2f * e, r, c, c, RIM_A * a);
            float step = Math.min(left, 0.8f * RIM_STROKE * r);
            left -= RIM_STROKE * r;
            e -= step;
            r -= step;
        }
        int k = glows;
        float out = 2f * (RIM_REACH - GLOW_INSET);
        addGlow(G_FRAME, cx, cy, w + out, h + out, rot, c, (sky ? RIM_SKY_GLOW_A : RIM_GLOW_A) * a);
        if (glows > k) gpad[k] = GLOW_INSET + RIM_GLOW;
    }

    /** One world quad (four corners in order) in packed colour c. */
    private void flatQuad(float x1, float y1, float x2, float y2, float x3, float y3, float x4, float y4, float c) {
        float[] q = verts;
        q[0] = x1;
        q[1] = y1;
        q[2] = c;
        q[3] = coreU;
        q[4] = coreV;
        q[5] = x2;
        q[6] = y2;
        q[7] = c;
        q[8] = coreU;
        q[9] = coreV;
        q[10] = x3;
        q[11] = y3;
        q[12] = c;
        q[13] = coreU;
        q[14] = coreV;
        q[15] = x4;
        q[16] = y4;
        q[17] = c;
        q[18] = coreU;
        q[19] = coreV;
        batch.draw(core.getTexture(), q, 0, 20);
    }

    /**
     * Turns the atlas batch {@code deg} degrees about a TIDE's pivot (Kelvin 2026-10-16: a TIDE or TIDE STREAM turns
     * like the other notes; 「对于无限长的东西（tide），默认原点就是屏幕内的按键的中点」): the origin is the middle of the
     * on-screen part of its bar {@code [x0, x1]} (world), half the bar ({@link #tideHeight}) behind its leading
     * edge {@code y}; the pivot lies {@code (px, py)} reference units from it in the note's frame (stretched by
     * kx, ky; turned 180° on the sky line, so + y points away from the line). The TIDE is drawn as if infinitely
     * long: the span map ({@link #tideX}) stretches its bar so that, turned, it still crosses {@code [x0, x1]}
     * (up to {@link NoteShapes#TIDE_TURN_MIN_COS}) with each lane's pearls, wave and diamonds above that lane.
     * Its glows turn as they are collected ({@link #addGlow}). Upright ({@link NoteShapes#turned}) nothing happens.
     *
     * @return true when turned: {@link #tideTurnEnd} must follow (after the note's glitch replay)
     */
    boolean tideTurn(float deg, float px, float py, float y, boolean up, float x0, float x1) {
        return tideTurn(deg, px, py, y, up, x0, x1, false);
    }

    /**
     * As {@link #tideTurn(float, float, float, float, boolean, float, float)}; a TIDE with its own length
     * ({@code span}, {@link Note#spanned}) turns as a whole bar about the middle of {@code [x0, x1]}, not stretched.
     */
    boolean tideTurn(float deg, float px, float py, float y, boolean up, float x0, float x1, boolean span) {
        if (tideTurned || !NoteShapes.turned(deg)) return false;
        tidePivot(px, py, y, up, x0, x1, span, seaPiv);
        float oy = up ? y - tideHeight() * 0.5f : y + tideHeight() * 0.5f;
        ttPx = seaPiv[0];
        ttPy = seaPiv[1];
        ttDeg = deg;
        ttCos = MathUtils.cosDeg(deg);
        ttSin = MathUtils.sinDeg(deg);
        // a screen taller than 16 : 10 stretches the field's coordinates (ky > kx): the frame turns through that
        // stretch, S·R·S⁻¹ with S = diag(1, r), so what the chart turned together (other TIDEs about the same point,
        // the keys on them) stays together (Kelvin 2026-12-06: 「平板不要直接拉伸，做坐标变换」)
        ttR = Field.ky() / Field.kx();
        // local x where the turned bar's middle line crosses window x: Px + (x − Px + sin / r·(oy − Py)) / cos
        float c = Math.abs(ttCos) >= NoteShapes.TIDE_TURN_MIN_COS ? ttCos
            : ttCos < 0f ? -NoteShapes.TIDE_TURN_MIN_COS : NoteShapes.TIDE_TURN_MIN_COS;
        tmK = span ? 1f : 1f / c;
        tmA = span ? 0f : ttPx + (ttSin / ttR * (oy - ttPy) - ttPx) * tmK;
        tideTurned = true;
        ttSaved.set(atlas.getTransformMatrix());
        ttTurn.set(ttSaved).translate(ttPx, ttPy, 0f);
        if (ttR == 1f) ttTurn.rotate(0f, 0f, 1f, deg);
        else ttTurn.scale(1f, ttR, 1f).rotate(0f, 0f, 1f, deg).scale(1f, 1f / ttR, 1f);
        ttTurn.translate(-ttPx, -ttPy, 0f);
        atlas.setTransformMatrix(ttTurn);
        return true;
    }

    /**
     * @return x of world point (x, y) turned with the TIDE ({@link #tideTurn}): about its pivot, through the stretch
     */
    private float turnedX(float x, float y) {
        return ttPx + ttCos * (x - ttPx) - ttSin / ttR * (y - ttPy);
    }

    /** @return y of world point (x, y) turned with the TIDE (see {@link #turnedX}). */
    private float turnedY(float x, float y) {
        return ttPy + ttR * ttSin * (x - ttPx) + ttCos * (y - ttPy);
    }

    /** Undoes {@link #tideTurn} (nothing when the TIDE was upright). */
    void tideTurnEnd() {
        if (!tideTurned) return;
        tideTurned = false;
        tmA = 0f;
        tmK = 1f;
        ttR = 1f;
        atlas.setTransformMatrix(ttSaved);
    }

    /** @return where window x is drawn along a turned TIDE's bar ({@link #tideTurn}); x itself when upright. */
    float tideX(float x) {
        return tmA + x * tmK;
    }

    /** @return the window x a turned TIDE's local x stands for (inverse of {@link #tideX}). */
    float tideWin(float lx) {
        return (lx - tmA) / tmK;
    }

    /** @return the left end of window span {@code [x0, x1]} as drawn ({@link #tideX}). */
    float tideLo(float x0, float x1) {
        return Math.min(tideX(x0), tideX(x1));
    }

    /** @return the right end of window span {@code [x0, x1]} as drawn ({@link #tideX}). */
    float tideHi(float x0, float x1) {
        return Math.max(tideX(x0), tideX(x1));
    }

    /**
     * The point a TIDE turns about ({@link #tideTurn}): the middle of the on-screen part of its bar {@code [x0, x1]},
     * half the bar behind its leading edge {@code y}, moved by its pivot {@code (px, py)}; into {@code out}.
     */
    private void tidePivot(float px, float py, float y, boolean up, float x0, float x1, boolean span, float[] out) {
        float l = span ? x0 : Math.max(x0, Ui.left());
        float r = span ? x1 : Math.min(x1, Ui.right());
        float ox = l < r ? 0.5f * (l + r) : 0.5f * (x0 + x1);
        float oy = up ? y - tideHeight() * 0.5f : y + tideHeight() * 0.5f;
        float vx = px * Field.kx();
        float vy = py * Field.ky();
        out[0] = up ? ox - vx : ox + vx;
        out[1] = up ? oy - vy : oy + vy;
    }

    /**
     * @return the TIDE of key n's sea when it is turned at {@code beat} (its angle in {@link #seaDeg}), else null
     *         (a key in a lane, or on an upright TIDE)
     */
    private Note seaTide(Note n, float beat) {
        Sea sea = n.sea();
        if (sea == null) return null;
        beat = n.seaBeat(beat); // past its end: turned as it was judged
        Note t = sea.tide();
        float deg = t.angleAt(entry.look(t, beat));
        if (!NoteShapes.turned(deg)) return null;
        seaDeg = deg;
        return t;
    }

    /**
     * Turns the atlas batch for key n on a turned TIDE (Kelvin 2026-12-02: 「如果说我把一些按键绑定在了浪花上，浪花的旋转事件
     * 就消失了」): the key is drawn as on its sea upright, and the whole of it (where it lands, the way it comes, its
     * own angle) turns with the TIDE about the TIDE's pivot, as {@link #tideTurn} turns the TIDE itself. Its glows and
     * sync link turn as they are collected.
     *
     * @return true when turned: {@link #tideTurnEnd} must follow (after the note's glitch replay)
     */
    private boolean seaTurn(GameEngine e, Note n, float beat) {
        Note t = seaTide(n, beat);
        if (t == null) return false;
        beat = n.seaBeat(beat);
        LaneLayout lay = e.layout();
        float lb = entry.look(t, beat);
        return tideTurn(seaDeg, t.pivotX(), t.pivotY(), seaEdge(e, t, beat), t.isUpper(), tideLeft(lay, t, lb),
            tideRight(lay, t, lb), t.spanned());
    }

    /**
     * @return the y TIDE t's leading edge is drawn at ({@link #drawTide}), which it turns about with half its bar: a
     *         key on it turns about the very same point, so it lands on the wave line turned as upright (Kelvin
     *         2026-12-02: 「重合的时候和判定线本身偏了一点点」; its sea's height alone was {@link #hitShift} off); its
     *         line's while it is parked. Half the bar behind it is where its keys' midlines land ({@link #tideShift}),
     *         so 浪花 at the same height turn about the same point whatever their angles (Kelvin 2026-12-04)
     */
    private float seaEdge(GameEngine e, Note t, float beat) {
        float pos = drawPos(t, beat);
        if (Float.isNaN(pos)) pos = -tideShift();
        float ly = e.landY(t);
        return t.isUpper() ? ly - pos : ly + pos;
    }

    /**
     * Turns world point {@code xy} of key n with its TIDE at {@code beat}, as {@link #seaTurn} draws it: where a hit
     * effect of a key on a turned TIDE goes.
     *
     * @return true when turned; false (xy unchanged) for a key in a lane or on an upright TIDE
     */
    boolean seaPoint(GameEngine e, Note n, float beat, float[] xy) {
        Note t = seaTide(n, beat);
        if (t == null) return false;
        beat = n.seaBeat(beat);
        LaneLayout lay = e.layout();
        float lb = entry.look(t, beat);
        tidePivot(t.pivotX(), t.pivotY(), seaEdge(e, t, beat), t.isUpper(), tideLeft(lay, t, lb),
            tideRight(lay, t, lb), t.spanned(), seaPiv);
        float c = MathUtils.cosDeg(seaDeg);
        float s = MathUtils.sinDeg(seaDeg);
        float r = Field.ky() / Field.kx(); // through the field's stretch, as tideTurn
        float dx = xy[0] - seaPiv[0];
        float dy = xy[1] - seaPiv[1];
        xy[0] = seaPiv[0] + c * dx - s / r * dy;
        xy[1] = seaPiv[1] + r * s * dx + c * dy;
        return true;
    }

    /**
     * @return world x of the left end of TIDE n's bar at look beat {@code lb}: its own length about its x, slid by
     *         its offset, when it has one ({@link Note#spanned}, Kelvin 2026-12-02: 「4个轨道长的红色浪花判定线」), else
     *         across the window
     */
    static float tideLeft(LaneLayout lay, Note n, float lb) {
        return n.spanned() ? lay.axis() + (n.spanX() + n.offsetXAt(lb) - 0.5f * n.spanWidth()) * Field.kx()
            : lay.windowLeft() + TIDE_INSET;
    }

    /**
     * @return how long TIDE n's wave line runs in window x, for its strip count ({@link NoteShapes#waveStrips(int,
     *         float, float)}): its own length when it has one, else the window (a turned TIDE is stretched, its waves
     *         with it, so it keeps the window's count)
     */
    static float waveSpan(LaneLayout lay, Note n) {
        return n.spanned() ? n.spanWidth() * Field.kx() : lay.windowRight() - lay.windowLeft();
    }

    /** @return world x of the right end of TIDE n's bar at look beat {@code lb} ({@link #tideLeft}). */
    static float tideRight(LaneLayout lay, Note n, float lb) {
        return n.spanned() ? lay.axis() + (n.spanX() + n.offsetXAt(lb) + 0.5f * n.spanWidth()) * Field.kx()
            : lay.windowRight() - TIDE_INSET;
    }

    private void drawTide(GameEngine e, int i, Note n, float beat, int frame) {
        byte st = e.noteState(i);
        if (st == GameEngine.STATE_HIT || st == GameEngine.STATE_COMPLETED) return;
        if (n.fake() && beat >= n.endBeat()) return; // a decoration is gone at its end (Kelvin 2026-11-02)
        // a pending TIDE group draws one head per look (tideHead); a running TIDE STREAM its own
        if (!tideBar(i, n, st, beat)) return;
        boolean mine = n.isTideMine();
        boolean block = n.isBlockMine();
        LaneLayout lay = e.layout();
        if (block && !n.fake()) {
            // as a LANE MINE's lane: the closed line glows across the window while it blocks (a fake one blocks nothing)
            float b = NoteShapes.blockLook(e.judgeMs(), n.judgementMs(), n.endMs(), GameEngine.LANE_MINE_LEAD_MS);
            if (b > 0f) {
                addGlow(G_V, (lay.windowLeft() + lay.windowRight()) * 0.5f, e.landY(n),
                    lay.windowRight() - lay.windowLeft(), NoteShapes.LANE_MINE_LINE_GLOW_H, 0f, Theme.MINE,
                    NoteShapes.LANE_MINE_LINE_GLOW_A * b);
            }
        }
        boolean stream = n.isTideStream();
        if (stream && st != GameEngine.STATE_PENDING && beat > n.endBeat()
            && n.tailHeightAt(beat) <= 0f) return;
        float pos = drawPos(i, n, beat);
        if (Float.isNaN(pos)) return;
        boolean up = n.isUpper();
        float lineY = e.landY(n);
        float y = up ? lineY - pos : lineY + pos;
        float lb = entry.look(i, beat);
        float deg = n.angleAt(lb);
        // a turned TIDE crosses the screen slanted: no cull (it is rare, and drawn only while on its way)
        if (!NoteShapes.turned(deg) && offScreen(up, y, tideReach(), FLAT_CULL)) return;
        float x0 = tideLeft(lay, n, lb);
        float x1 = tideRight(lay, n, lb);
        if (x1 <= x0) return;
        float alpha = n.shownOpacityAt(lb) * fadeIn(i, lineY, up);
        boolean lost = st == GameEngine.STATE_LOST;
        float jx = 0f;
        if (block) {
            // as a LANE MINE: fades out at its end, shakes at each contact
            alpha *= NoteShapes.endFade(e.judgeMs(), n.endMs());
            jx = contactJitter(e, i, frame);
        } else if (mine) {
            // as a MINE: passes the line, fades once passed (120 ms) or touched (160 ms, with a shake)
            if (st == GameEngine.STATE_MINE_PASSED || st == GameEngine.STATE_MINE_TOUCHED) {
                float age = (float) (e.judgeMs() - e.noteResolvedMs(i));
                if (Float.isNaN(age)) age = 0f;
                boolean touched = st == GameEngine.STATE_MINE_TOUCHED;
                alpha *= 1f - MathUtils.clamp(age / (touched ? 160f : 120f), 0f, 1f);
                if (touched && age < JITTER_MS) jx = Anim.hash01(i, frame) < 0.5f ? -JITTER : JITTER;
            }
        } else if (!stream) {
            if (lost) return; // a missed TIDE has faded out by its LOST
            alpha *= lateFade(e, n);
            if (alpha <= MIN_ALPHA) return;
        }
        float grey = 0f;
        if (lost) {
            float age = (float) (e.judgeMs() - e.noteResolvedMs(i));
            if (Float.isNaN(age)) age = 0f;
            // a TIDE STREAM's head fades to .30 like a broken hold's
            float k = MathUtils.clamp(age / MISS_FADE_MS, 0f, 1f);
            alpha *= 1f - 0.70f * k;
            grey = MathUtils.clamp(age / MISS_GREY_MS, 0f, 1f);
            if (age < JITTER_MS) jx = Anim.hash01(i, frame) < 0.5f ? -JITTER : JITTER;
        }
        if (!stream && !mine) alpha *= 1f - near(e, i, n, beat); // a drop nearly on the head before it fades into it
        if (alpha <= MIN_ALPHA) return;
        boolean sync = !mine && NoteShapes.showsPearl(n, st);
        boolean pearls = sync && syncPearls();
        boolean halo = sync && syncHalo();
        if (tideTurn(deg, n.pivotX(), n.pivotY(), y, up, x0, x1, n.spanned())) { // undone by the caller (tideTurnEnd)
            float a = tideLo(x0, x1);
            x1 = tideHi(x0, x1);
            x0 = a;
        }
        // a TIDE STREAM's head is its line's TIDE drop (Kelvin 2026-10-22), the band behind it drawn in drawBands
        wavePhase = n.waveSpeed() * beat;
        // its waves and pearls ride with the bar as it slides: still at a wave speed of 0 (Kelvin 2026-12-11: 「天线浪花
        // 判定线横移的时候，怎么感觉天线浪花在往下移动啊？地线当时感觉也在波动，尽管选择的波速是0」)
        waveShift = n.spanned() ? n.offsetXAt(lb) * Field.kx() : 0f;
        mineTint = mine;
        tideDrop = !mine; // a TIDE STREAM's head in the drop's colours too (Kelvin 2026-12-11)
        float count = stacked(e, i, beat);
        float sec = NoteShapes.songSeconds(e);
        if (tideDrop && !up) {
            // a ground drop: one head for the stack, a multi-press one drop more, glowing at any effect quality
            tideStack = halo ? count + 1f : count; // a multi-press as bold as one more drop
            paintTideT4(x0, x1, y, up, grey, jx, alpha, lay, sec, !lost, pearls, halo);
        } else {
            // a sky drop glows at any effect quality too, unless marked as a multi-press; stacked alike TIDEs draw one
            // head, twice: as bold as two that do not quite overlap (Kelvin 2026-12-11)
            boolean shine = !lost && (high || tideDrop && !halo);
            paintTideT4(x0, x1, y, up, grey, jx, alpha, lay, sec, shine, pearls, halo);
            if (count > 1f) {
                paintTideT4(x0, x1, y, up, grey, jx, alpha * Math.min(count - 1f, 1f), lay, sec, shine, pearls, halo);
            }
        }
        tideStack = 1f;
        tideDrop = false;
        mineTint = false;
        wavePhase = 0f;
        waveShift = 0f;
    }

    /** How far the TIDE being drawn has slid its bar (window x): its waves and pearls are laid out from there. */
    private float waveShift;

    /** First and last pearl index of the row {@link #beadRange} set last. */
    private int beadFirst, beadLast;

    /**
     * @return spacing of a pearl row over {@code [a, b]}: {@code (b − a) / (beadCount)} at
     *         {@link LaneLayout#patternWidth} lanes' worth across the window, so on tiled lanes it
     *         follows the global lane scale (Kelvin 2026-10-13) and equals the shared-window spacing
     *         at the default layout
     */
    private static float beadStep(LaneLayout lay, float a, float b) {
        float span = lay.windowRight() - lay.windowLeft();
        return (b - a) * lay.patternWidth() / (span * NoteShapes.T4_BEADS_PER_LANE);
    }

    /**
     * Sets {@link #beadFirst}..{@link #beadLast}: all {@code n} pearls when the lanes share the
     * window; on tiled lanes the pearls {@code s} apart about {@link LaneLayout#patternOrigin}
     * that fall inside {@code [a, b]}, at most {@code n}, so the row slides with the scale and
     * pearls come and go at its ends.
     */
    private void beadRange(LaneLayout lay, float a, float b, float s, int n) {
        beadShift = 2f * (wavePhase - MathUtils.floor(wavePhase)); // two pearls a wave, in pearl steps [0, 2)
        if (!lay.tiled()) {
            beadFirst = 0;
            beadLast = n - 1;
        } else if (!(s > 0f) || !(b > a)) {
            beadFirst = 0;
            beadLast = -1;
        } else {
            // one pair to the left covers the shift
            float o = tideX(lay.patternOrigin() + waveShift) + (beadShift - 2f) * s;
            beadFirst = (int) Math.ceil((a - o) / s - 0.5f);
            beadLast = Math.min((int) Math.floor((b - o) / s - 0.5f), beadFirst + n - 1);
        }
    }

    /** @return centre x of pearl i of a row over {@code [a, b]} ({@link #beadRange}). */
    private float beadX(LaneLayout lay, int i, int n, float a, float b, float s) {
        if (lay.tiled()) return tideX(lay.patternOrigin() + waveShift) + (i + beadShift - 2f + 0.5f) * s;
        if (beadShift == 0f) return NoteShapes.beadX(i, n, a, b);
        float j = (i + beadShift) % n; // a row in a finite window wraps around
        return a + (b - a) * (j + 0.5f) / n;
    }

    // ================================================================== band layer

    /**
     * Quads of one plain {@link #paintTideBand} and {@link #paintTideCap} (fill, two rails, two ripple lines,
     * tail cap).
     */
    static final int BAND_QUADS = 6;
    /** Quads a knock-out adds to a ground band (a plain piece, two side strips, two rails). */
    static final int BAND_HOLE_QUADS = 5;
    /** Band opacity factor while a TIDE STREAM is held (DESIGN §19.1). */
    static final float BAND_HELD = 1.6f;
    /** Longest stretch of band (from the head) the two ripple lines travel through. */
    private static final float RIPPLE_SPAN = 720f;
    /** Seconds a ripple line takes over its span. */
    private static final float RIPPLE_SEC = 2.4f;

    /**
     * Normal block B, before the trails and the notes: the band layer, beneath lane notes, mines
     * and afterimages (DESIGN §19.1 layering): the TIDE STREAM bands, the LANE MINE veils and
     * columns, then every band's tail cap (on top, also inside an overlap). No allocation.
     */
    void drawBands(GameEngine e, float now) {
        float beat = e.visualBeat();
        fadeBeat = beat;
        bendT = VeilRenderer.loopTime(now);
        glitchQuads = 0;
        glitchedNotes = 0;
        collectSkyBands(e, beat);
        for (int i = end - 1; i >= start; i--) {
            Note n = notes[i];
            if (!n.hasTideBand() || entry.drawFrom(i) > beat) continue;
            boolean g = glitchBegin(e, i, n, beat);
            drawBand(e, i, n, beat, now, false);
            if (g) glitchEnd();
            tideTurnEnd();
        }
        int frame = (int) (now * 60f);
        for (int i = end - 1; i >= start; i--) {
            Note n = notes[i];
            if (!n.isLaneMine() || entry.drawFrom(i) > beat) continue;
            boolean g = glitchBegin(e, i, n, beat);
            laneMineBody(e, i, n, beat, frame, false);
            if (g) glitchEnd();
        }
        for (int i = end - 1; i >= start; i--) {
            Note n = notes[i];
            if (!n.hasTideBand() || entry.drawFrom(i) > beat) continue;
            boolean g = glitchBegin(e, i, n, beat);
            drawBand(e, i, n, beat, now, true);
            if (g) glitchEnd();
            tideTurnEnd();
        }
        batch.setColor(Color.WHITE);
    }

    /** Collects the world rows of this frame's sky TIDE STREAM bands, for the ground bands' knock-out. */
    private void collectSkyBands(GameEngine e, float beat) {
        skyBands = 0;
        for (int i = start; i < end && skyBands < MAX_SKY; i++) {
            Note n = notes[i];
            if (!n.hasTideBand() || !n.isUpper() || entry.drawFrom(i) > beat) continue;
            if (n.fake() && beat >= n.endBeat()) continue; // as drawBand
            byte st = e.noteState(i);
            if (st == GameEngine.STATE_HIT || st == GameEngine.STATE_COMPLETED) continue;
            float pos = drawPos(i, n, beat);
            if (Float.isNaN(pos)) continue;
            float lb = entry.look(i, beat);
            float tail = tailDraw(n, lb);
            if (!(tail > 0f) || NoteShapes.turned(n.angleAt(lb))) continue; // a turned band knocks nothing out
            float lineY = e.landY(n);
            if (n.shownOpacityAt(lb) * fadeIn(i, lineY, true) <= MIN_ALPHA) continue;
            float y = lineY - pos;
            skyBandLo[skyBands] = y - tail;
            skyBandHi[skyBands] = y;
            skyBands++;
        }
    }

    private void drawBand(GameEngine e, int i, Note n, float beat, float now, boolean cap) {
        byte st = e.noteState(i);
        if (st == GameEngine.STATE_HIT || st == GameEngine.STATE_COMPLETED) return;
        if (n.fake() && beat >= n.endBeat()) return; // a decoration is gone at its end
        LaneLayout lay = e.layout();
        float lb = entry.look(i, beat);
        float x0 = tideLeft(lay, n, lb);
        float x1 = tideRight(lay, n, lb);
        if (x1 <= x0) return;
        float pos = drawPos(i, n, beat);
        if (Float.isNaN(pos)) return;
        float tail = tailDraw(n, lb);
        if (!(tail > 0f)) return;
        boolean up = n.isUpper();
        float lineY = e.landY(n);
        float y = up ? lineY - pos : lineY + pos;
        float deg = n.angleAt(lb);
        boolean turned = NoteShapes.turned(deg);
        if (!turned && offScreen(up, y, tail, FLAT_CULL)) return;
        float alpha = n.shownOpacityAt(lb) * fadeIn(i, lineY, up);
        if (alpha <= MIN_ALPHA) return;
        float grey = 0f;
        if (st == GameEngine.STATE_LOST) {
            float age = (float) (e.judgeMs() - e.noteResolvedMs(i));
            grey = Float.isNaN(age) ? 1f : MathUtils.clamp(age / MISS_FADE_MS, 0f, 1f);
        }
        float sx0 = NoteShapes.skyBandLeft(x0, x1, NoteShapes.SKY_TIDE_STREAM_INSET);
        float sx1 = NoteShapes.skyBandRight(x0, x1, NoteShapes.SKY_TIDE_STREAM_INSET);
        // turned with its head about the same pivot (undone by the caller, tideTurnEnd)
        tideTurn(deg, n.pivotX(), n.pivotY(), y, up, x0, x1, n.spanned());
        if (up) {
            x0 = sx0;
            x1 = sx1;
        }
        float a = tideLo(x0, x1);
        x1 = tideHi(x0, x1);
        x0 = a;
        if (n.isBlockMine()) alpha *= NoteShapes.endFade(e.judgeMs(), n.endMs());
        mineTint = n.isTideMine();
        if (cap) {
            paintTideCap(x0, x1, y, tail, up, grey, alpha);
            mineTint = false;
            return;
        }
        holes = 0;
        if (!up && !turned) {
            for (int k = 0; k < skyBands && holes < NoteShapes.MAX_HOLES; k++) {
                if (!NoteShapes.overlapRows(y, 1f, tail, skyBandLo[k], skyBandHi[k], ov)) continue;
                holeLo[holes] = ov[0];
                holeHi[holes] = ov[1];
                holes++;
            }
            holeX0 = sx0;
            holeX1 = sx1;
        }
        boolean held = st == GameEngine.STATE_HOLDING && e.isHoldHeld(i);
        paintTideBand(x0, x1, y, tail, up, held ? BAND_HELD : 1f, grey, now, tideReach(), alpha);
        mineTint = false;
        holes = 0;
    }

    /**
     * Paints a TIDE STREAM band (DESIGN §19.1, §21.6–21.7) across {@code [x0, x1]} from the
     * head's leading edge at {@code y} for {@code len} away from the line, in the band colour
     * ({@link Theme#SKY_NOTE} on the sky line, {@link Theme#GROUND_NOTE} on the ground line): fill α .14 → .08, 2 px
     * rails at α .6 at both ends and, when {@code ripple} is not NaN, two 1 px ripple lines
     * ({@code @ .18}) scrolling toward the line. Where the knock-outs set by {@link #drawBand}
     * overlap (a sky band over this ground band) it draws nothing under the sky band
     * {@code [holeX0, holeX1]}: no fill, no ripple, and rails only when the side strips beside the
     * sky band hold them. The tail cap is {@link #paintTideCap}. Normal blend, axis-aligned;
     * leaves the batch colour changed.
     *
     * @param mul    band opacity factor (1, {@link #BAND_HELD} while held)
     * @param grey   0..1 toward the missed grey (a broken or missed TIDE STREAM; no ripples)
     * @param ripple run seconds for the ripple phase, NaN for none (afterimage copies)
     * @param head   how far the head reaches ({@link #tideReach}; the ripples start behind it)
     * @return quads submitted (at most {@link #BAND_QUADS} − 1 without a knock-out)
     */
    int paintTideBand(float x0, float x1, float y, float len, boolean up, float mul, float grey, float ripple,
                      float head, float alpha) {
        if (!(len > 0f) || x1 <= x0) return 0;
        Color c = col;
        Color base = mineTint ? Theme.MINE : up ? Theme.SKY_NOTE : Theme.GROUND_NOTE; // as its head (2026-12-11)
        if (grey > 0f) Theme.mix(base, Theme.MISSED, grey, c);
        else c.set(base);
        float w = x1 - x0;
        float dir = up ? -1f : 1f;
        float aHead = Math.min(1f, NoteShapes.BAND_HEAD_A * mul) * alpha;
        float aTail = Math.min(1f, NoteShapes.BAND_TAIL_A * mul) * alpha;
        float rail = NoteShapes.BAND_RAIL;
        float ra = Math.min(1f, NoteShapes.BAND_RAIL_A * mul) * alpha * (1f - 0.4f * grey);
        segs = holes > 0 ? NoteShapes.rowSegments(len, holes, holeLo, holeHi, segLo, segHi, segHole) : 0;
        int quads = 0;
        if (segs == 0) {
            quads += bandRows(x0, w, y, dir, 0f, len, len, c, aHead, aTail);
            float b0 = up ? y - len : y;
            batch.setColor(c.r, c.g, c.b, ra);
            batch.draw(core, x0, b0, rail, len);
            batch.draw(core, x1 - rail, b0, rail, len);
            quads += 2;
        } else {
            float hx0 = MathUtils.clamp(holeX0, x0, x1);
            float hx1 = MathUtils.clamp(holeX1, x0, x1);
            boolean through = NoteShapes.railsThroughOverlap(hx0 - x0) && NoteShapes.railsThroughOverlap(x1 - hx1);
            for (int s = 0; s < segs; s++) {
                float r0 = segLo[s];
                float r1 = segHi[s];
                if (!segHole[s]) {
                    quads += bandRows(x0, w, y, dir, r0, r1, len, c, aHead, aTail);
                    if (!through) {
                        float b0 = up ? y - r1 : y + r0;
                        batch.setColor(c.r, c.g, c.b, ra);
                        batch.draw(core, x0, b0, rail, r1 - r0);
                        batch.draw(core, x1 - rail, b0, rail, r1 - r0);
                        quads += 2;
                    }
                } else {
                    // nothing under the sky band; with an inset only the side strips beside it
                    int n = NoteShapes.spansBeside(x0, x1, hx0, hx1, span);
                    for (int k = 0; k < n; k++) {
                        quads += bandRows(span[2 * k], span[2 * k + 1] - span[2 * k], y, dir, r0, r1, len, c, aHead,
                            aTail);
                    }
                }
            }
            if (through) {
                float b0 = up ? y - len : y;
                batch.setColor(c.r, c.g, c.b, ra);
                batch.draw(core, x0, b0, rail, len);
                batch.draw(core, x1 - rail, b0, rail, len);
                quads += 2;
            }
        }
        if (Float.isNaN(ripple) || grey > 0f) return quads;
        // two ripple lines travelling from the band's far stretch toward the head
        float span = Math.min(len, RIPPLE_SPAN) - head;
        if (span <= 8f) return quads;
        for (int k = 0; k < 2; k++) {
            float ph = ripple / RIPPLE_SEC + 0.5f * k;
            ph -= (float) Math.floor(ph);
            float d = head + span * (1f - ph);
            if (inHoleRows(d)) continue;
            float a = 0.18f * Math.min(1f, mul) * alpha * MathUtils.sin(MathUtils.PI * ph);
            if (a <= MIN_ALPHA) continue;
            batch.setColor(c.r, c.g, c.b, a);
            batch.draw(core, x0 + rail, up ? y - d - 1f : y + d, w - 2f * rail, 1f);
            quads++;
        }
        return quads;
    }

    /** @return true when row d of the band being painted lies in one of its knock-outs. */
    private boolean inHoleRows(float d) {
        for (int s = 0; s < segs; s++) {
            if (segHole[s] && d >= segLo[s] && d <= segHi[s]) return true;
        }
        return false;
    }

    /** Band rows {@code [r0, r1]} over {@code [x, x + w]} with the head → tail fill gradient; @return 1. */
    private int bandRows(float x, float w, float y, float dir, float r0, float r1, float len, Color c, float aHead,
                         float aTail) {
        float a0 = aHead + (aTail - aHead) * (r0 / len);
        float a1 = aHead + (aTail - aHead) * (r1 / len);
        float c0 = Color.toFloatBits(c.r, c.g, c.b, a0);
        float c1 = Color.toFloatBits(c.r, c.g, c.b, a1);
        if (dir > 0f) bandFill(x, y + r0, w, r1 - r0, c0, c1);
        else bandFill(x, y - r1, w, r1 - r0, c1, c0);
        return 1;
    }

    /**
     * Paints a TIDE STREAM band's tail cap (DESIGN §21.7): 4 px in the band colour at α .75 at the
     * band's far end. Drawn after every band, so a cap inside an overlap still shows.
     *
     * @return quads submitted
     */
    int paintTideCap(float x0, float x1, float y, float len, boolean up, float grey, float alpha) {
        if (!(len > 0f) || x1 <= x0) return 0;
        Color c = col;
        Color base = mineTint ? Theme.MINE : up ? Theme.SKY_NOTE : Theme.GROUND_NOTE; // as its head (2026-12-11)
        if (grey > 0f) Theme.mix(base, Theme.MISSED, grey, c);
        else c.set(base);
        float h = Math.min(NoteShapes.BAND_CAP, len);
        batch.setColor(c.r, c.g, c.b, NoteShapes.BAND_CAP_A * alpha * (1f - 0.6f * grey));
        batch.draw(core, x0, up ? y - len : y + len - h, x1 - x0, h);
        return 1;
    }

    /** Fill quad of a band with a vertical gradient (packed colours at the bottom and the top). */
    private void bandFill(float x, float y, float w, float h, float bottom, float top) {
        float u = coreU;
        float v = coreV;
        float[] q = bandQuad;
        q[0] = x; q[1] = y; q[2] = bottom; q[3] = u; q[4] = v;
        q[5] = x; q[6] = y + h; q[7] = top; q[8] = u; q[9] = v;
        q[10] = x + w; q[11] = y + h; q[12] = top; q[13] = u; q[14] = v;
        q[15] = x + w; q[16] = y; q[17] = bottom; q[18] = u; q[19] = v;
        batch.draw(core.getTexture(), q, 0, 20);
    }

    private void addGlow(byte region, float x, float y, float w, float h, float rot, Color c, float a) {
        if (glows >= GLOW_MAX || a <= 0.003f) return;
        glowAxisK = 1f;
        if (tideTurned) { // drawn later, without the turned batch: turn it here
            float tx = turnedX(x, y);
            y = turnedY(x, y);
            x = tx;
            if (ttR == 1f) {
                rot += ttDeg;
            } else { // its axis through the stretch, as the body under it: turned there and lengthened
                float rc = MathUtils.cosDeg(rot);
                float rs = MathUtils.sinDeg(rot);
                float ux = ttCos * rc - ttSin / ttR * rs;
                float uy = ttR * ttSin * rc + ttCos * rs;
                rot = MathUtils.atan2(uy, ux) * MathUtils.radiansToDegrees;
                glowAxisK = (float) Math.sqrt(ux * ux + uy * uy);
                w *= glowAxisK;
            }
        }
        int k = glows++;
        greg[k] = region;
        gglitch[k] = false;
        gbend[k * 3] = 0f;
        gholes[k] = 0;
        gx[k] = x;
        gy[k] = y;
        gw[k] = w;
        gh[k] = h;
        grot[k] = rot;
        gcol[k] = Color.toFloatBits(c.r, c.g, c.b, Math.min(1f, c.a * a));
    }

    /**
     * Leaves an octagon of apothem {@code a} centred at {@code (lx, ly)} (in the frame of the glow
     * added last, from its centre) out of that glow, so the sync pearl under it keeps its colour.
     * One glow's holes come in ascending {@code lx}; a hole that overlaps the previous one along x,
     * reaches outside the glow, or finds the store full is skipped (the glow then covers that pearl).
     */
    private void glowHole(float lx, float ly, float a) {
        int k = glows - 1;
        if (k < 0 || glowHoles >= GLOW_HOLE_MAX || !(a > 0f)) return;
        lx *= glowAxisK; // along a glow a stretched turn lengthened (addGlow)
        float hw = gw[k] * 0.5f;
        float hh = gh[k] * 0.5f;
        if (!(lx - a >= -hw && lx + a <= hw && ly - a >= -hh && ly + a <= hh)) return;
        int m = gholes[k];
        if (m == 0) {
            gholeAt[k] = glowHoles;
        } else {
            int p = gholeAt[k] + m - 1;
            if (lx - a < hlx[p] + hla[p]) return;
        }
        hlx[glowHoles] = lx;
        hly[glowHoles] = ly;
        hla[glowHoles] = a;
        glowHoles++;
        gholes[k] = m + 1;
    }

    // ================================================================== additive pass

    /** Draws the glows collected by the last {@link #draw} (call inside the additive block). */
    void drawGlows() {
        TextureRegion ng = draw.noteGlow();
        TextureRegion gv = draw.glowV();
        TextureRegion gd = draw.softDot();
        if (dotSlice == null) {
            int sw2 = gd.getRegionWidth() / 2;
            int sh2 = gd.getRegionHeight() / 2;
            dotSlice = new TextureRegion(gd, sw2, 0, 1, sh2);
            dotQuarter = new TextureRegion(gd, sw2, 0, sw2, sh2);
            sw2 = disc.getRegionWidth() / 2;
            sh2 = disc.getRegionHeight() / 2;
            discSlice = new TextureRegion(disc, sw2, 0, 1, sh2);
            discQuarter = new TextureRegion(disc, sw2, 0, sw2, sh2);
            TextureRegion gg = draw.gaussDot();
            gaussSlice = new TextureRegion(gg, gg.getRegionWidth() / 2, 0, 1, gg.getRegionHeight() / 2);
        }
        float old = batch.getPackedColor();
        for (int k = 0; k < glows; k++) {
            float bs = gbend[k * 3];
            if (!gglitch[k] && !(bs > 0f)) {
                drawGlow(k, ng, gv, gd);
                continue;
            }
            glitch.begin(atlas);
            batch = glitch;
            drawGlow(k, ng, gv, gd);
            batch = atlas;
            if (bs > 0f) glitch.bend(gbend[k * 3 + 1], gbend[k * 3 + 2], bs, bendT, Field.shapeScale());
            if (!gglitch[k]) {
                glitch.emitPlain();
                continue;
            }
            int o = k * 6;
            // no colour split here: three additive copies would wash the frame out to white
            glitchQuads += glitch.emit(gseed[k], gfx[o], 0f, gfx[o + 2], gfx[o + 3], gfx[o + 4], gfx[o + 5]);
        }
        drawCrests();
        batch.setPackedColor(old);
    }

    /** Draws glow k of {@link #drawGlows} into {@link #batch}. */
    private void drawGlow(int k, TextureRegion ng, TextureRegion gv, TextureRegion gd) {
        byte g = greg[k];
        float w = gw[k];
        float h = gh[k];
        if (g == G_SKIN) {
            drawHalo(k);
            return;
        }
        if (g == G_FRAME || g == G_BAND) {
            boolean band = g == G_BAND;
            drawFrame(band ? discSlice : dotSlice, band ? discQuarter : dotQuarter, gx[k], gy[k], w * 0.5f,
                h * 0.5f, gpad[k], grot[k], gcol[k]);
            return;
        }
        TextureRegion r = g == G_NOTE ? ng : g == G_V ? gv : g == G_DISC ? disc : gd;
        if (gholes[k] > 0) {
            holedGlow(r, gx[k], gy[k], w, h, grot[k], gholeAt[k], gholes[k], gcol[k]);
            return;
        }
        batch.setPackedColor(gcol[k]);
        batch.draw(r, gx[k] - w * 0.5f, gy[k] - h * 0.5f, w * 0.5f, h * 0.5f, w, h, 1f, 1f, grot[k]);
    }

    private final float[] haloVerts = new float[15 * 20];
    private final float[] hxs = new float[6];
    private final float[] hus = new float[6];
    private final float[] hys = new float[4];
    private final float[] hvs = new float[4];

    /** Draws {@link #G_SKIN} glow k ({@link #sliceDraw} of its halo). */
    private void drawHalo(int k) {
        sliceDraw(gpiece[k], ghalo[k], gx[k], gy[k], gw[k], gh[k], gpad[k], grot[k], gcol[k]);
    }

    /**
     * Draws a texture pack image of a box plus a margin ({@link NoteSkin.Halo}: a halo or a sync frame) round the box
     * {@code bw × bh} centred at {@code (ox, oy)}, turned by {@code rot}: 5 × 3 pieces, its pad columns and rows on
     * {@code pad}, the note's end caps kept to their aspect as on the note ({@link #paintSkinned}) and the middle
     * stretched; the image's bottom row toward the leading edge. When {@code pad} is the image's own at this size and
     * the caps fit, all but the middle share one scale, so 3 pieces draw the same picture. One vertex draw in the
     * current blend.
     */
    private void sliceDraw(NoteSkin.Piece p, NoteSkin.Halo hl, float ox, float oy, float bw, float bh, float pad,
                           float rot, float col) {
        TextureRegion r = hl.region;
        float hw = bw * 0.5f;
        float hh = bh * 0.5f;
        float s = bh / p.height; // world units per key image pixel
        float cl = p.capL * s;
        float cr = p.capR * s;
        boolean squeezed = cl + cr > 2f * hw;
        if (squeezed) {
            float f = 2f * hw / (cl + cr);
            cl *= f;
            cr *= f;
        }
        float d = (hl.height - 2f * hl.pad) / p.height; // halo pixels per key image pixel
        float u0 = r.getU();
        float du = (r.getU2() - u0) / hl.width;
        float vb = r.getV2();
        float dv = (r.getV() - vb) / hl.height;
        int nx;
        int ny;
        if (squeezed || Math.abs(pad - hl.pad * bh / (hl.height - 2f * hl.pad)) > 0.01f) {
            hxs[0] = -hw - pad;
            hxs[1] = -hw;
            hxs[2] = -hw + cl;
            hxs[3] = hw - cr;
            hxs[4] = hw;
            hxs[5] = hw + pad;
            hus[0] = u0;
            hus[1] = u0 + hl.pad * du;
            hus[2] = u0 + (hl.pad + p.capL * d) * du;
            hus[3] = u0 + (hl.width - hl.pad - p.capR * d) * du;
            hus[4] = u0 + (hl.width - hl.pad) * du;
            hus[5] = r.getU2();
            hys[0] = -hh - pad;
            hys[1] = -hh;
            hys[2] = hh;
            hys[3] = hh + pad;
            hvs[0] = vb;
            hvs[1] = vb + hl.pad * dv;
            hvs[2] = vb + (hl.height - hl.pad) * dv;
            hvs[3] = r.getV();
            nx = 5;
            ny = 3;
        } else {
            // pad + cap, middle, cap + pad; full height
            hxs[0] = -hw - pad;
            hxs[1] = -hw + cl;
            hxs[2] = hw - cr;
            hxs[3] = hw + pad;
            hus[0] = u0;
            hus[1] = u0 + (hl.pad + p.capL * d) * du;
            hus[2] = u0 + (hl.width - hl.pad - p.capR * d) * du;
            hus[3] = r.getU2();
            hys[0] = -hh - pad;
            hys[1] = hh + pad;
            hvs[0] = vb;
            hvs[1] = r.getV();
            nx = 3;
            ny = 1;
        }
        float c = MathUtils.cosDeg(rot);
        float sn = MathUtils.sinDeg(rot);
        float[] q = haloVerts;
        int n = 0;
        for (int j = 0; j < ny; j++) {
            for (int i = 0; i < nx; i++) {
                if (hxs[i + 1] <= hxs[i] || hys[j + 1] <= hys[j]) continue;
                for (int m = 0; m < 4; m++) {
                    int ci = i + (m == 2 || m == 3 ? 1 : 0);
                    int rj = j + (m == 1 || m == 2 ? 1 : 0);
                    float lx = hxs[ci];
                    float ly = hys[rj];
                    q[n] = ox + lx * c - ly * sn;
                    q[n + 1] = oy + lx * sn + ly * c;
                    q[n + 2] = col;
                    q[n + 3] = hus[ci];
                    q[n + 4] = hvs[rj];
                    n += 5;
                }
            }
        }
        if (n > 0) batch.draw(r.getTexture(), q, 0, n);
    }

    /** Draws the line glows collected by {@link #lineGlow}: one strip of quads per side, sharing their corners. */
    private void drawCrests() {
        float[] q = glowQuad;
        for (int c = 0; c < crests; c++) {
            TextureRegion r = gaussSlice;
            float u = (r.getU() + r.getU2()) * 0.5f;
            float vb = r.getV2();
            float vt = r.getV();
            float col = crestCol[c];
            float p = crestPad[c];
            float nx = crestNx[c] * p;
            float ny = crestNy[c] * p;
            int last = crestAt[c] + crestN[c] - 1;
            for (int i = crestAt[c]; i < last; i++) {
                q[0] = cpx[i];
                q[1] = cpy[i];
                q[2] = col;
                q[3] = u;
                q[4] = vb;
                q[5] = cpx[i] + nx;
                q[6] = cpy[i] + ny;
                q[7] = col;
                q[8] = u;
                q[9] = vt;
                q[10] = cpx[i + 1] + nx;
                q[11] = cpy[i + 1] + ny;
                q[12] = col;
                q[13] = u;
                q[14] = vt;
                q[15] = cpx[i + 1];
                q[16] = cpy[i + 1];
                q[17] = col;
                q[18] = u;
                q[19] = vb;
                batch.draw(r.getTexture(), q, 0, 20);
            }
        }
    }

    /**
     * Draws a {@link #G_FRAME} halo or a {@link #G_BAND} border: {@code slice}'s fall-off (soft_dot's or the
     * disc's) from the box's edge to {@code p} out, along its four sides (box half sizes {@code hw × hh}, centred
     * at {@code (cx, cy)}, turned {@code rot}), and {@code quarter} round its four corners (8 quads).
     */
    private void drawFrame(TextureRegion slice, TextureRegion quarter, float cx, float cy, float hw, float hh, float p,
                           float rot, float col) {
        batch.setPackedColor(col);
        for (int s = 0; s < 4; s++) {
            boolean odd = (s & 1) == 1;
            float d = odd ? hw : hh;    // centre to this side
            float l = odd ? hh : hw;    // half the side, and the next corner's offset along it
            float th = rot + 90f * s;
            if (l > 0f) batch.draw(slice, cx - l, cy + d, l, -d, 2f * l, p, 1f, 1f, th);
            batch.draw(quarter, cx + l, cy + d, -l, -d, p, p, 1f, 1f, th);
        }
    }

    /**
     * Quads of a glow drawn around one hole: the slabs left and right of it, the rows below and
     * above it and its four corner triangles. Each further hole adds 7.
     */
    static final int HOLED_GLOW_QUADS = 8;

    // the glow being cut around its holes (see holedGlow)
    private float hgx;
    private float hgy;
    private float hgcos;
    private float hgsin;
    private float hgw;
    private float hgh;
    private float hgu;
    private float hgdu;
    private float hgv;
    private float hgdv;
    private float hgcol;
    private TextureRegion hgr;

    /**
     * Draws glow region {@code r} ({@code w × h} centred at {@code (cx, cy)}, turned {@code rot})
     * except its {@code n} holes from {@code h0} (octagons around sync pearls, ascending in x, see
     * {@link #glowHole}): the vertical slabs between and beside the holes, and for each hole the
     * rows below and above it and the four corners of its box outside the octagon. The pieces'
     * UVs follow their position, so the rest looks exactly like the one-quad glow
     * ({@code 1 + 7n} quads).
     */
    private void holedGlow(TextureRegion r, float cx, float cy, float w, float h, float rot, int h0, int n,
                           float col) {
        hgr = r;
        hgx = cx;
        hgy = cy;
        hgcos = MathUtils.cosDeg(rot);
        hgsin = MathUtils.sinDeg(rot);
        hgw = w;
        hgh = h;
        hgu = r.getU();
        hgdu = r.getU2() - hgu;
        hgv = r.getV2();
        hgdv = r.getV() - hgv;
        hgcol = col;
        float hh = h * 0.5f;
        float left = -w * 0.5f;
        for (int j = h0; j < h0 + n; j++) {
            float a = hla[j];
            float x0 = hlx[j] - a;
            float x1 = hlx[j] + a;
            float y0 = hly[j] - a;
            float y1 = hly[j] + a;
            float c = a * OCT_CUT;
            glowPiece(left, -hh, left, hh, x0, hh, x0, -hh);
            glowPiece(x0, -hh, x0, y0, x1, y0, x1, -hh);
            glowPiece(x0, y1, x0, hh, x1, hh, x1, y1);
            // the corners of the hole's box outside the octagon (triangles: one corner repeated)
            glowPiece(x0, y0, x0, y0 + c, x0 + c, y0, x0 + c, y0);
            glowPiece(x0, y1 - c, x0, y1, x0 + c, y1, x0 + c, y1);
            glowPiece(x1 - c, y1, x1, y1, x1, y1 - c, x1, y1 - c);
            glowPiece(x1 - c, y0, x1, y0 + c, x1, y0, x1, y0);
            left = x1;
        }
        glowPiece(left, -hh, left, hh, w * 0.5f, hh, w * 0.5f, -hh);
        hgr = null;
    }

    /** One piece of the glow being cut (four local corners); UVs follow the position. */
    private void glowPiece(float ax, float ay, float bx, float by, float cx, float cy, float dx, float dy) {
        float[] q = glowQuad;
        glowVert(q, 0, hgx, hgy, hgcos, hgsin, ax, ay, hgw, hgh, hgu, hgdu, hgv, hgdv, hgcol);
        glowVert(q, 5, hgx, hgy, hgcos, hgsin, bx, by, hgw, hgh, hgu, hgdu, hgv, hgdv, hgcol);
        glowVert(q, 10, hgx, hgy, hgcos, hgsin, cx, cy, hgw, hgh, hgu, hgdu, hgv, hgdv, hgcol);
        glowVert(q, 15, hgx, hgy, hgcos, hgsin, dx, dy, hgw, hgh, hgu, hgdu, hgv, hgdv, hgcol);
        batch.draw(hgr.getTexture(), q, 0, 20);
    }

    private static void glowVert(float[] q, int k, float cx, float cy, float cos, float sin, float lx, float ly,
                                 float w, float h, float u, float du, float v, float dv, float col) {
        q[k] = cx + lx * cos - ly * sin;
        q[k + 1] = cy + lx * sin + ly * cos;
        q[k + 2] = col;
        q[k + 3] = u + (lx / w + 0.5f) * du;
        q[k + 4] = v + (ly / h + 0.5f) * dv;
    }
}
