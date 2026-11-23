package org.kelvinizer.gameplay;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.PerspectiveCamera;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes.Usage;
import com.badlogic.gdx.graphics.glutils.ImmediateModeRenderer20;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.math.Vector3;
import org.kelvinizer.elements.Channels;
import org.kelvinizer.elements.Chart;
import org.kelvinizer.elements.Crew;
import org.kelvinizer.elements.Events;
import org.kelvinizer.elements.LaneLayout;
import org.kelvinizer.elements.Line;
import org.kelvinizer.elements.Note;
import org.kelvinizer.elements.NoteTrail;
import org.kelvinizer.elements.Sea;
import org.kelvinizer.fx.HitFx;
import org.kelvinizer.ui.Theme;

/**
 * 3D 视角：谱面顶层 {@code view} 的四个通道（偏航、俯仰、视场角、距离）按拍算出相机。平面画面画在 z = 0 上（柱体和键的
 * 正面），后面加上轨道柱体、每条轨道的母面和键的厚度。定轨谱默认就正对屏幕带一点透视；无限轨谱默认还是平面画面。
 * 正对时按下的点就是平面画面上的点，转过去以后沿视线找最前面的柱体。
 *
 * <p>The view (Kelvin 2026-11-07 06:35 「写成3D定轨形式」, 06:45 the design thread's 3D page, its default ⇄ 3D move).
 * The flat picture is the front of a 3D world: every lane is a column {@link #DEPTH} deep behind its column on the
 * screen ({@link LaneLayout#columnLeft}), every line a mother plane per column, every lane key a box as deep as the
 * column. The renderers keep drawing the flat picture, now on the plane z = 0 through {@link #combined()}; this class
 * draws what lies behind it first ({@link #drawBack}, {@link #drawBoxes}): nothing ever covers the front plane, so the
 * flat picture is drawn last over it. Finite lanes are always 3D (Kelvin 2026-11-07 15:34: 「默认的2D视角做成这个样子，
 * 两边的间距小一点就可以了，一点点3D感」): by default the camera faces the screen centre from the distance at which the
 * front plane is exactly the flat picture, so the columns' sides, the mother planes and the key boxes show a little.
 * Unlimited lanes keep the flat picture by default; their depth grows with the angle the camera has turned through
 * (whole at {@link #FULL_DEPTH_DEG}). Facing straight, a press lands where its ray crosses the front plane (the flat
 * picture's own judging); turned, it goes to the column its ray meets first (the front one wins), or in a gap or beside
 * the columns to the point it crosses the middle of the columns' depth (the nearer lane). The hit effects are spheres
 * round points of the plane through the point the camera looks at, facing it ({@link #project}; facing straight the
 * middle of the keys' depth). A turned lane or sea (Kelvin 2026-11-08 23:10 – 11-09 00:13,
 * {@link LaneLayout#turn}) is drawn as if it fell straight down, then turned about its origin: its column, boxes and
 * sheets here through its frame ({@link #laneFrame}, {@link #seaFrame}), its flat picture through
 * {@link #frameCombined}.
 */
public final class View3D implements HitFx.Projection {
    /**
     * Field of view of the default camera, degrees: from where the front plane fills the screen, the 240 depth shows as
     * much as on the 3D page's default view (its back faces 0.96 the size of the front; Kelvin 2026-11-07 15:34).
     */
    static final float DEFAULT_FOV = 11f;
    /** Depth of a column, a mother plane and a key box, reference units (the 3D page: 240). */
    static final float DEPTH = 240f;
    /**
     * How far the camera sees past the middle of the depth, in its distances to the front plane: a 240-wide key that
     * far is a quarter of a pixel, so a key far down a lane turned towards the player shrinks away instead of
     * vanishing (Kelvin 2026-11-09 16:06 「在测试一个位置1000000的键看看正不正常」; 20000 reference units before, where
     * a key still showed 57 wide at the default view). The near plane is 1/20 of that distance: the depth's
     * resolution where things are is as before.
     */
    static final float SEEN = 1000f;
    /** The camera angle (from straight on) at which the depth is whole, degrees. */
    static final float FULL_DEPTH_DEG = 15f;
    /** How much of a column's reach past a line fades out (the 3D page: 700), and in how many pieces. */
    private static final float COLUMN_FADE = 700f;
    static final int FADE_SEGMENTS = 4;
    private static final Color FACE = new Color(0x2a3a7aff), EDGE = new Color(0x9fb0ffff);
    private static final Color PLANE = new Color(0xc9d8ffff);
    /**
     * What a mine lane's column turns to, as red as it is ({@link LaneLayout#mine}; Kelvin 2026-11-10 23:01 「这些轨道会
     * 变红」): its faces, edges, face planes and their rims.
     */
    private static final Color MINE_FACE = new Color(0x8c1c2cff), MINE_PLANE = new Color(0xff7f8aff),
        MINE_LIGHT = new Color(0xff9aa3ff);
    /** This lane's colours ({@link #tint}). */
    private final Color face = new Color(FACE), edge = new Color(EDGE), plane = new Color(PLANE),
        rim = new Color(Color.WHITE);
    private static final float FACE_A = 0.18f, EDGE_A = 0.55f, PLANE_A = 0.55f, KEY_A = 0.85f;
    /** A veil's edges ({@link #drawVolumes}): the veil renderer's edge colour, a box's and an ellipsoid's rings. */
    private static final Color VOLUME_EDGE = new Color(128 / 255f, 194 / 255f, 250 / 255f, 1f);
    private static final float VOLUME_EDGE_A = 0.8f, VOLUME_RING_A = 0.5f;
    private static final int RING_STEPS = 48;
    private static final int MAX_VERTICES = 6000;

    private final PerspectiveCamera cam = new PerspectiveCamera();
    private final Matrix4 inverse = new Matrix4();
    private final Vector3 near = new Vector3();
    private final Vector3 far = new Vector3();
    private ImmediateModeRenderer20 shapes;
    private int primitive;
    /**
     * The columns kept from frame to frame (Kelvin 2026-11-20, weaker devices: My Soul Deep's graveyard stands still
     * while the camera flies through it): each lane's column as the vertices {@link #drawBack} made of it last
     * ({@code backTris}, {@code backLines}: x, y, z, packed colour, as the shapes renderer takes them) and the values
     * they were made from ({@code backKey}, {@link #BACK_KEY} a lane; {@code backAll} those every lane shares). A lane
     * whose values are the same bit for bit gets the same vertices, so they are copied instead of made again.
     */
    private float[][] backTris = new float[0][], backLines = new float[0][];
    private float[] backKey = new float[0];
    private final float[] backAll = new float[12], backNow = new float[12];
    private static final int BACK_KEY = 23;
    private final float[] keyNow = new float[BACK_KEY];
    /** Floats the kept columns hold, and at most (then the ones not drawn this frame are let go). */
    private int backHeld;
    private static final int BACK_HELD_MAX = 3_000_000;
    private int[] backDrawn = new int[0];
    /** The column {@link #makeBack} is making: its vertices' floats, and how many are written. */
    private float[] rec;
    private int recN;
    /**
     * The kept columns on their way to the GPU, whole lanes at a time, through meshes as the shapes renderer's; the
     * faces' one draws each quad's two triangles from its four corners (the renderer was given two of them twice).
     */
    private static final int TAPE = 4, TAPE_QUADS = 8191, TAPE_VERTICES = 4 * TAPE_QUADS;
    private Mesh tapeQuads, tapeLines;
    private float[] tapeBuf;
    private int tapeN;
    /** The lanes placed by the GPU where it can ({@link #gpuBack}), and the layout this frame's records are of. */
    private LaneMesh lanes;
    /** The key boxes' faces drawn by the GPU ({@link #boxMesh}); null until the first are drawn. */
    private BoxMesh boxFaces;
    /** The shared batch's shader for the LANE MINE columns' stripes ({@link #stripes}); null until asked for. */
    private MineStripes mineStripes;
    private LaneLayout lanesLay;
    private final float[] columnColours = new float[32];
    /**
     * The lanes' afterimages, glitches and distortions ({@link LaneFx}; Kelvin 2026-11-23): the afterimages' columns
     * made on the CPU ({@link #laneTrails}, a pair for each copy drawn), the records of the columns the GPU draws apart
     * from the rest ({@link LaneMesh#columnsOf}), the lanes drawn alone as one picture and where they show
     * ({@link #laneBox}, one lane's and all of them).
     */
    private final LaneFx laneFx = new LaneFx();
    private float[][] copyTris = new float[0][], copyLines = new float[0][];
    private float[] fxRecs = new float[0];
    private int[] fxPicture = new int[0];
    private final float[] fxBox = new float[4], fxOne = new float[4];
    /** The most afterimage copies of lanes drawn in a frame. */
    private static final int MAX_COPIES = 1024;
    /** (y, opacity) stops up a column ({@link #columnStops}). */
    private final float[] stops = new float[4 * FADE_SEGMENTS + 4];
    /** A moved column's own stops ({@link #column}), the stops the column being drawn uses and its front. */
    private final float[] laneStops = new float[4 * FADE_SEGMENTS + 4];
    private float[] cur = stops;
    private float front;
    /** The depth of the back of the column {@link #column} read last, view units (as {@link #front}). */
    private float back;
    private boolean active;
    /** True while the camera faces the screen straight (yaw and pitch 0): a press lands on the front plane. */
    private boolean straight;
    private float depth;
    private float shift;
    private float viewW;
    private float viewH;
    private float cx;
    private float cy;
    /** The point the camera looks at, world units: the hit effects' plane goes through it ({@link #project}). */
    private float lookX, lookY, lookZ;
    private float[] boxes = new float[0];
    private int boxCount;
    /** Boxes recorded this frame with a sync frame ({@link #box(float, float, float, float, float, Color, float,
     *  Color, float, float)}). */
    private int framed;
    /**
     * Floats a box takes in {@link #boxes}: x, y, w, len, rot, colour r g b, α, frame r g b, band α, halo α, its pose
     * ({@link #turn}): the front's depth (world z), the turns about the across and the along axis, the pivot, its
     * frame and depth; and its style ({@link #style}).
     */
    private static final int BOX_FLOATS = 21;
    /**
     * Box styles ({@link #style}): a key's box (its sides and back in its colour, the flat picture its front); a MINE's
     * (Kelvin 2026-11-09 17:24 「水雷要六面都有纹理」): all six faces as a mine's front reads, its front too; a LANE MINE
     * column's (2026-11-10 01:13 「四面都是那种红色斜线那种」): its long sides and back as the column's flat front reads
     * ({@link #columnFace}), its ends as a mine's front; a DRAG's (2026-11-20 02:59, the mock-up's A 「水晶片+宝石」): a
     * thin glass plate as wide and deep as the box over the flat bar's share of its length, the flat bar its front,
     * and a real octahedron gem in its middle ({@link #drawDrags}); a sky key's (2026-11-21 「天键的白色亮一点」): a
     * key's box, its faces lit as well where they look at the eye ({@link #skyShade}).
     */
    static final int BOX_PLAIN = 0, BOX_MINE = 1, BOX_COLUMN = 2, BOX_DRAG = 3, BOX_SKY = 4;
    /** The least a sky key's face is lit ({@link #skyShade}); a key's other faces are lit from 0.45 (its back). */
    private static final float SKY_SHADE = 0.7f;
    /** The style of the next box recorded ({@link #style}). */
    private int nextStyle = BOX_PLAIN;
    /** A mine face's rim and stud half side at most, world units (as the flat mine face's). */
    private static final float MINE_RIM = 3f;
    /** The pose the next boxes are recorded with ({@link #turn}). */
    private float turnZ, turnX, turnY, turnPivot, turnLen;
    /** The 3D corners of the box being drawn ({@link #corners}): the front's four, then the back's. */
    private final float[] p3 = new float[24];
    /** {@link #cornersSeen}: the clip x, y, w of {@link #p3}'s eight corners. */
    private final float[] clipX = new float[8], clipY = new float[8], clipW = new float[8];
    /** A corner counts as past a side of the view only this share of its clip values further (rounding). */
    private static final float CLIP_EPS = 1e-4f;
    /**
     * {@link #away}: pixels of slack for each pixel of a triangle's edges' reach, in screen pixels: a picture drawn
     * smaller than the screen ({@link RenderScale}, the chart editor's preview) still keeps several times the
     * rasteriser's snapping.
     */
    private static final double AWAY_PX = 1.0;
    /** {@link #away}: half the screen's size in pixels, set by {@link #drawBoxes}. */
    private double awayW, awayH;
    /**
     * A sync frame round a box's back and along its depth (Kelvin 2026-11-07 19:37 「双押的时候按键的3维外框都要高亮」):
     * half the width of its solid line and how far its soft edge reaches beyond, reference units, and its opacity in
     * the front frame's band (the flat frame round the front: an 11 wide band in a 40 wide halo).
     */
    static final float FRAME_LINE = 3f, FRAME_SOFT = 8f, FRAME_A = 0.8f;
    /** How far a sync frame's strips and mesh lines may lie from their box's corners' hull, with room to spare. */
    private static final float FRAME_REACH = 1.5f * (FRAME_LINE + FRAME_SOFT);
    /**
     * The hexagon mesh over a sync box's faces (Kelvin 2026-11-20 02:15 「双押的边框做成那种覆盖在表面上的网状结构，每一面
     * 都覆盖」, 02:19 「六边形吧」): cells across the key's width, a cell's circumradius in cell sizes (pointy hexagons),
     * the line's half width on a face turned to the camera and on one turned away, the soft edge's reach (turned
     * faces only), the line's opacity in the frame's band on each, the soft edge's in the frame's halo.
     */
    static final float MESH_CELLS = 5f, MESH_R = 0.58f, MESH_LINE = 1.2f, MESH_LINE_BACK = 0.6f, MESH_SOFT = 3f,
        MESH_A = 0.9f, MESH_BACK_A = 0.25f, MESH_SOFT_A = 0.35f;
    /** Most mesh segments on one face ({@link #hexMesh}); a bigger face gets bigger cells. */
    static final int MESH_MAX = 1500;
    /** Segments of the face being meshed ({@link #hexMesh}): x0, y0, x1, y1 from its middle. */
    private final float[] mesh = new float[4 * MESH_MAX];
    private final Vector3 edgeDir = new Vector3();
    private final Vector3 edgeSide = new Vector3();
    private final Vector3 edgeEye = new Vector3();
    private float[] sheets = new float[0];
    private int sheetCount;
    private static final int SHEET_FLOATS = 15;
    /** A sheet's lane ({@link #sheet}): every column it crosses; or a piece on a sea (its depths and frame given). */
    static final int SHEET_ACROSS = -1, SHEET_SEA = -2;
    private static final float SHEET_A = 0.35f, SEA_A = 0.5f, SEA_EDGE_A = 0.9f;
    /**
     * The heave of a sea and of a TIDE's sheet (Kelvin 2026-11-07 16:14 「我想做成2维的波状起伏」, 16:16 「海浪也这么处理」;
     * the design thread's 3D page): amplitude and wavelengths across and in depth (reference units), and the step of
     * the grid it is drawn on.
     */
    static final float HEAVE = 7f, HEAVE_X = 280f, HEAVE_Z = 260f, HEAVE_STEP = 40f;
    /** The sheet {@link #heaving} draws: its left end, middle depth, surface, turn, depth scale and time. */
    private float hl, hdm, hy, hslope, hmid, hpx, hpy, hcos = 1f, hsin, hzk, ht;
    /** True while that sheet is a sea's surface ({@link #seaHeave}). */
    private boolean hsea;
    /** Sheet points: x, y, z and, on a sea, how high the heave is there (0 trough – 1 crest). */
    private final float[] pa = new float[4], pb = new float[4], pc = new float[4], pd = new float[4];
    /**
     * A sea's heave against a TIDE's sheet (Kelvin 2026-11-08 19:34「海面再生动一点」, 20:17 picked A 起伏明暗): this many
     * times as high and as quick, with a third wave slanting across at {@link #SLANT_K} of the height so the crests
     * do not stand in rows.
     */
    static final float SEA_HEAVE_K = 1.7f, SEA_SPEED = 1.3f, SLANT_K = 0.6f, SLANT_L = 410f;
    /** A sea's troughs and crests: its fill goes from one to the other with the heave, more opaque on the crests. */
    private static final Color SEA_TROUGH = new Color(0x081A66ff), SEA_CREST = new Color(0x3C86FFff);
    private final Color crestC = new Color();
    /**
     * Where keys on a sea will land (Kelvin 2026-11-08 19:49「在逐渐接近判定面的时候在判定面上逐渐出现这个按键的投影」,
     * 「玩家好知道这个按键到底会落在哪里」; 20:17 picked 键色投影): recorded by {@link #landing}, drawn with the next
     * {@link #drawBoxes} beneath the keys, a fill and an edge in the key's colour, at their strongest these opacities.
     */
    private static final float LAND_FILL_A = 0.4f, LAND_EDGE_A = 1f;
    /** How far above its sea (reference units) a key's landing mark starts to show: a default fall. */
    static final float LAND_REACH = 1080f;
    private static final int LAND_FLOATS = 8;
    private float[] lands = new float[0];
    private Sea[] landSeas = new Sea[0];
    private int[] landIndex = new int[0];
    private int landCount;

    /**
     * @return the heave (reference units) at {@code x} from a sheet's left end and {@code d} from the middle of its
     *         depth at {@code t} seconds: a wave across and one in depth, as on the 3D page
     */
    static float heave(float x, float d, float t) {
        return HEAVE * (MathUtils.sin(MathUtils.PI2 * x / HEAVE_X - 2f * t)
            + MathUtils.sin(MathUtils.PI2 * d / HEAVE_Z - 1.4f * t + 0.004f * x));
    }

    /** @return {@link #heave} as a sea heaves ({@link #SEA_HEAVE_K}), also in the flat picture */
    static float seaHeave(float x, float d, float t) {
        return SEA_HEAVE_K * (heave(x, d, SEA_SPEED * t)
            + HEAVE * SLANT_K * MathUtils.sin(MathUtils.PI2 * (0.55f * x + 0.8f * d) / SLANT_L - 2.6f * t));
    }

    /** @return the distance (reference units) at which a lens of {@code fov} degrees shows the frame whole */
    public static float autoDist(float fov) {
        return Field.REF_H * 0.5f / (float) Math.tan(Math.toRadians(fov) * 0.5);
    }

    /** The chart editor's own turn on top of the chart's view (Kelvin 2026-11-08 01:00), degrees; 0, 0 in the game. */
    private float orbitYaw, orbitPitch;

    /**
     * Turns the camera by {@code yaw} and {@code pitch} degrees on top of the chart's view at every {@link #update}:
     * the chart editor's free look while editing (Kelvin 2026-11-08 01:00), back to the game's own view at 0, 0 (its
     * 「归位」). The game never calls it.
     */
    public void orbit(float yaw, float pitch) {
        orbitYaw = yaw;
        orbitPitch = pitch;
    }

    /** The chart editor's own eye in place of a chart format v7 chart's P ({@link #eye}); x NaN: P. */
    private float ownX = Float.NaN, ownY, ownZ;

    /**
     * Puts the camera of a chart format v7 chart at (x, y, z) (reference units, as its P) at every {@link #update}
     * in place of its P, still looking at the origin through its field of view (Kelvin 2026-11-09 18:44, item 7): the
     * chart editor's view while editing; x NaN gives P back. {@link #orbit} still turns it. The game never calls it.
     */
    public void eye(float x, float y, float z) {
        ownX = x;
        ownY = y;
        ownZ = z;
    }

    /** The chart editor's own move of the view ({@link #pan}), reference units along the chart's axes; 0 in game. */
    private float panX, panY, panZ;

    /**
     * Moves the camera and the point it looks at together by (x, y, z) (reference units along the chart's axes: x
     * right, y up, z inward, as P) at every {@link #update}, so the view keeps its direction: the chart editor's
     * Ctrl+Alt+arrows while editing (Kelvin 2026-11-10 20:26 「ctrl+alt+箭头可以前后左右移动camera位置」); 0, 0, 0
     * gives the chart's own view back. The game never calls it.
     */
    public void pan(float x, float y, float z) {
        panX = x;
        panY = y;
        panZ = z;
    }

    /**
     * Evaluates the chart's view at {@code beat} over the flat camera of the screen.
     *
     * @return true when the field is drawn in 3D, through {@link #combined()}: always for finite lanes, else off the
     *         default view
     */
    public boolean update(Chart chart, float beat, OrthographicCamera flat) {
        active = false;
        pressEpoch++;
        if (chart == null) return false;
        boolean solid = !chart.unlimitedLanes(); // finite lanes: 3D at the default too
        boolean orbiting = orbitYaw != 0f || orbitPitch != 0f;
        if (!solid && !chart.hasView() && !orbiting) return false;
        // motion events like any other (Kelvin 2026-11-07 16:04 「3Dcamera这些也都是运动类事件」): the default between
        float yaw = Events.calculateValue(chart.viewYaw(), beat, 0f);
        float pitch = Events.calculateValue(chart.viewPitch(), beat, 0f);
        float fov = Events.calculateValue(chart.viewFov(), beat, DEFAULT_FOV);
        float dist = Float.NaN;
        Channels at = chart.camera7();
        if (at != null) { // chart format v7: the camera at P looks at the origin (Kelvin 2026-11-09 18:44)
            boolean own = !Float.isNaN(ownX); // the chart editor's eye
            float px = own ? ownX : at.at(0, beat), py = own ? ownY : at.at(1, beat), pz = own ? ownZ : at.at(2, beat);
            float h = (float) Math.sqrt(px * px + pz * pz);
            yaw = h > 1e-3f ? (float) Math.toDegrees(Math.atan2(-px, -pz)) : 0f; // straight above or below: +z up
            pitch = (float) Math.toDegrees(Math.atan2(py, h));
            fov = chart.fov7() != null ? chart.fov7().at(beat) : DEFAULT_FOV; // 11° unless it says (22:28 「加视角」)
            if (!Float.isFinite(fov)) fov = DEFAULT_FOV;
            dist = (float) Math.sqrt(h * h + py * py) - DEPTH * 0.5f; // the origin is halfway into the columns
        }
        if (orbiting) { // the chart editor's free look on top (orbit)
            yaw += orbitYaw;
            pitch += orbitPitch;
        }
        pitch = MathUtils.clamp(pitch, -89f, 89f);
        fov = MathUtils.clamp(fov, 1f, 150f);
        float auto = autoDist(fov);
        if (at == null) dist = Events.calculateValue(chart.viewDist(), beat, auto);
        float cos = MathUtils.cosDeg(yaw) * MathUtils.cosDeg(pitch);
        float turned = (float) Math.toDegrees(Math.acos(MathUtils.clamp(cos, -1f, 1f)));
        float s = solid ? 1f : MathUtils.clamp(turned / FULL_DEPTH_DEG, 0f, 1f);
        if ((s <= 0f && Math.abs(dist - auto) < 0.5f) || !(dist > 1f)) return false;
        straight = yaw == 0f && pitch == 0f;
        float ky = Field.ky();
        depth = DEPTH * ky * s;
        shift = depth * 0.5f;
        viewW = flat.viewportWidth * flat.zoom;
        viewH = flat.viewportHeight * flat.zoom;
        cx = flat.position.x;
        cy = flat.position.y;
        float d = dist * ky;
        // dist is to the front plane when facing straight: the camera circles the middle of the depth at d + shift
        float r = d + shift;
        float cp = MathUtils.cosDeg(pitch);
        cam.viewportWidth = viewW;
        cam.viewportHeight = viewH;
        // a field fitted evenly ({@link Field#even}) leaves a screen narrower than 16 : 10 taller than the frame: the
        // camera sees that much more above and below, so the frame keeps its place and size on the front plane
        float tall = Field.even() ? viewH / (Field.REF_H * ky) : 1f;
        cam.fieldOfView = tall > 1.0001f
            ? (float) Math.toDegrees(2.0 * Math.atan(Math.tan(Math.toRadians(fov) * 0.5) * tall)) : fov;
        // as on the 3D page: a negative yaw swings the camera to the right, a positive pitch lifts it; it looks at the
        // screen centre halfway into the columns' depth
        float mx = panX * ky, my = panY * ky, mz = -panZ * depth / DEPTH; // the chart editor's move ({@link #pan})
        cam.position.set(cx + mx - r * cp * MathUtils.sinDeg(yaw), cy + my + r * MathUtils.sinDeg(pitch),
            -shift + mz + r * cp * MathUtils.cosDeg(yaw));
        cam.direction.set(0f, 0f, -1f);
        cam.up.set(0f, 1f, 0f);
        lookX = cx + mx;
        lookY = cy + my;
        lookZ = -shift + mz;
        cam.lookAt(lookX, lookY, lookZ);
        cam.near = Math.max(1f, d * 0.05f);
        cam.far = r + SEEN * d;
        cam.update();
        inverse.set(cam.combined).inv();
        active = true;
        return true;
    }

    /** @return true while the last {@link #update} drew the field in 3D */
    public boolean active() {
        return active;
    }

    /** @return true while the boxes behind the keys are drawn ({@link #drawBoxes}): in 3D, with depth */
    boolean boxed() {
        return active && depth > 0f;
    }

    /**
     * Where a face {@code z} deeper than the front plane shows (Kelvin 2026-11-07 22:54: a key's or a veil's
     * {@code z}, reference units, positive inward): the factor by which its offset from the eye ({@link #eyeX},
     * {@link #eyeY}) and its size shrink when it is drawn on the front plane where it shows, as the flat picture is;
     * with the eye behind that plane (turned past the side) too, where the ray from the eye through it meets the plane.
     *
     * @return the factor: 1 while flat or for z 0, 0 when the eye is between it and the plane
     */
    public float sink(float z) {
        return sinkTo(z, 0f);
    }

    private float sinkTo(float z, float plane) {
        float cz = cam.position.z + plane;
        if (!active || z == 0f || !(Math.abs(cz) > 1f)) return 1f;
        float d = cz + z * depth / DEPTH;
        return cz > 0f ? (d > 1f ? cz / d : 0f) : (d < -1f ? cz / d : 0f);
    }

    /** @return the x of the eye ({@link #sink}), world units */
    public float eyeX() {
        return cam.position.x;
    }

    /** @return the y of the eye ({@link #sink}), world units */
    public float eyeY() {
        return cam.position.y;
    }

    /** @return the z of the eye, world units ({@link Volumes7}) */
    public float eyeZ() {
        return cam.position.z;
    }

    /** @return how far in front of the eye the camera starts to see, world units */
    public float nearPlane() {
        return cam.near;
    }

    /**
     * The projection to the screen in world units of the flat camera (where presses land), for {@link Volumes7}:
     * into {@code out} the rows r0, r1, r2 (four numbers each), so that world point X (w 1) shows at
     * (r0·X / r2·X, r1·X / r2·X), r2·X being how far in front of the eye it is.
     */
    public void screenRows(float[] out) {
        float[] m = cam.combined.val;
        float hw = 0.5f * viewW, hh = 0.5f * viewH;
        out[0] = hw * m[Matrix4.M00] + cx * m[Matrix4.M30];
        out[1] = hw * m[Matrix4.M01] + cx * m[Matrix4.M31];
        out[2] = hw * m[Matrix4.M02] + cx * m[Matrix4.M32];
        out[3] = hw * m[Matrix4.M03] + cx * m[Matrix4.M33];
        out[4] = hh * m[Matrix4.M10] + cy * m[Matrix4.M30];
        out[5] = hh * m[Matrix4.M11] + cy * m[Matrix4.M31];
        out[6] = hh * m[Matrix4.M12] + cy * m[Matrix4.M32];
        out[7] = hh * m[Matrix4.M13] + cy * m[Matrix4.M33];
        out[8] = m[Matrix4.M30];
        out[9] = m[Matrix4.M31];
        out[10] = m[Matrix4.M32];
        out[11] = m[Matrix4.M33];
    }

    /** Into {@code out} the screen in world units of the flat camera: left, bottom, right, top. */
    public void screenBox(float[] out) {
        out[0] = cx - 0.5f * viewW;
        out[1] = cy - 0.5f * viewH;
        out[2] = cx + 0.5f * viewW;
        out[3] = cy + 0.5f * viewH;
    }

    /** @return the projection the field is drawn through while {@link #active()} */
    public Matrix4 combined() {
        return cam.combined;
    }

    /**
     * Where a hit effect's point shows (Kelvin 2026-11-07 17:04 「和原来的同心圆一样的东西只不过3维化」): the effects are
     * spheres round points of their plane, the plane through the point the camera looks at, facing the camera, its axes
     * the screen's (facing straight the flat picture at the middle of the keys' depth; Kelvin 2026-11-15 06:08
     * 「328拍粒子特效有纵深错位问题」: a camera turned 90° saw that middle edge on). The point (x, y) of that plane,
     * {@code dz} nearer (scaled with the depth), is projected to the screen, with the size one unit shows at there.
     */
    @Override
    public boolean project(float x, float y, float dz, float[] out) {
        float[] v = cam.view.val; // its rows: the screen's right, up and towards the eye in the world
        float a = x - lookX, b = y - lookY, c = dz * depth / (DEPTH * Field.ky());
        float wx = lookX + a * v[Matrix4.M00] + b * v[Matrix4.M10] + c * v[Matrix4.M20];
        float wy = lookY + a * v[Matrix4.M01] + b * v[Matrix4.M11] + c * v[Matrix4.M21];
        float wz = lookZ + a * v[Matrix4.M02] + b * v[Matrix4.M12] + c * v[Matrix4.M22];
        float[] m = cam.combined.val;
        float w = m[Matrix4.M30] * wx + m[Matrix4.M31] * wy + m[Matrix4.M32] * wz + m[Matrix4.M33];
        if (!(w > cam.near)) return false;
        float px = m[Matrix4.M00] * wx + m[Matrix4.M01] * wy + m[Matrix4.M02] * wz + m[Matrix4.M03];
        float py = m[Matrix4.M10] * wx + m[Matrix4.M11] * wy + m[Matrix4.M12] * wz + m[Matrix4.M13];
        out[0] = cx + 0.5f * viewW * px / w;
        out[1] = cy + 0.5f * viewH * py / w;
        out[2] = 0.5f * viewH * cam.projection.val[Matrix4.M11] / w;
        return true;
    }

    /** The direction (x, y, z) of the field as the camera sees it (x right, y up, z towards the eye). */
    @Override
    public void direction(float x, float y, float z, float[] out) {
        float[] v = cam.view.val;
        out[0] = v[Matrix4.M00] * x + v[Matrix4.M01] * y + v[Matrix4.M02] * z;
        out[1] = v[Matrix4.M10] * x + v[Matrix4.M11] * y + v[Matrix4.M12] * z;
        out[2] = v[Matrix4.M20] * x + v[Matrix4.M21] * y + v[Matrix4.M22] * z;
    }

    /** Which lanes a press goes to first ({@link #toField}): those with something to judge now. */
    public interface Awaits {
        /** @return true when a press on lane {@code i} would judge something now (a key, a running hold) */
        boolean awaits(int i);
    }

    /** {@link #toField(LaneLayout, float, float, Vector2, Awaits)} with no lane awaiting a press. */
    public void toField(LaneLayout lay, float x, float y, Vector2 out) {
        toField(lay, x, y, out, null);
    }

    /**
     * Maps a press at (x, y) of the flat picture (world units) to the field. Facing straight: where its ray crosses the
     * front plane (at the default view the point itself). Turned: where it meets a column (which one: below), else
     * where it crosses the middle of the columns' depth, so a press in a gap goes to the nearer lane. Columns are
     * the lanes' columns ({@link LaneLayout#columnLeft}), any height, where they are moved in depth (Kelvin 2026-11-07
     * 22:54; while lanes move, also facing straight). Of the columns it meets, the front one of a lane that
     * {@code awaits} a press wins, else the front one of a lane that shows, else the front one (Kelvin 2026-11-10 02:10
     * 「这些按键根本点不到」: a chart's scenery, or a hidden lane, in front of a key took the press). A press that meets
     * the column of no lane awaiting one, but lands on the screen no farther than {@link #PRESS_REACH} from where
     * one shows, counts as made on the nearest point of that column ({@link #beside}; Kelvin 2026-11-21 03:27
     * 「稍微放宽一点判定范围限制」): it is mapped again from there, so it is in the lanes' areas, and judged with them,
     * as any press on that point (Kelvin 2026-11-21 04:00 「要保证原来的那种"重合判定区间可同时判定"的思路不受影响」).
     */
    public void toField(LaneLayout lay, float x, float y, Vector2 out, Awaits awaits) {
        if (cast(lay, x, y, out, awaits, awaits != null, false) || sideCount == 0) return;
        if (beside(lay, awaits, x, y)) cast(lay, sideX, sideY, out, awaits, false, true);
    }

    /**
     * {@link #toField} for the press as it is at (x, y). While {@code wide} it notes the lanes the press passes
     * within its reach ({@link #nearLane}) and, of them, those it does not meet ({@link #side}); {@code again} it
     * looks at the lanes noted near only (a press within that reach of the one that noted them meets no other).
     *
     * @return true when it met the column of a lane awaiting a press
     */
    private boolean cast(LaneLayout lay, float x, float y, Vector2 out, Awaits awaits, boolean wide, boolean again) {
        float nx = (x - cx) / (viewW * 0.5f);
        float ny = (y - cy) / (viewH * 0.5f);
        near.set(nx, ny, -1f).prj(inverse);
        far.set(nx, ny, 1f).prj(inverse).sub(near);
        rayX = near.x;
        rayY = near.y;
        rayZ = near.z;
        rayDx = far.x;
        rayDy = far.y;
        rayDz = far.z;
        rayInv = 1.0 / (rayDx * rayDx + rayDy * rayDy + rayDz * rayDz);
        // slab() takes a ray that misses a column by a millionth of its length as meeting it
        raySlack = 1e-5 * (Math.abs(rayX) + Math.abs(rayY) + Math.abs(rayZ)) + 4e-6 / Math.sqrt(rayInv);
        rayKy = Field.ky();
        rayPad = Field.zoneHalf();
        rayWide = wide;
        float[] m = cam.combined.val;
        rayW0 = m[Matrix4.M30];
        rayW1 = m[Matrix4.M31];
        rayW2 = m[Matrix4.M32];
        rayW3 = m[Matrix4.M33];
        rayReach = 2.0 * PRESS_REACH / cam.projection.val[Matrix4.M11];
        rayAhead = rayW0 * rayX + rayW1 * rayY + rayW2 * rayZ + rayW3;
        rayAway = rayW0 * rayDx + rayW1 * rayDy + rayW2 * rayDz;
        rayFlat = rayDx * rayDx + rayDz * rayDz;
        rayFlatRoot = Math.sqrt(rayFlat);
        raySteep = rayReach * Math.abs(rayAway) / rayFlatRoot;
        rayUp = !(rayFlat > 1e-18) || !(raySteep < 0.5);
        sideCount = 0;
        if (!again) nearCount = 0;
        float bestAny = Float.POSITIVE_INFINITY, bestSeen = Float.POSITIVE_INFINITY, bestWant = Float.POSITIVE_INFINITY;
        int any = -1, seen = -1, want = -1;
        metCount = 0;
        boolean look = !straight || lay.moving();
        if (look) pressTable(lay);
        for (int q = 0; look && q < (again ? nearCount : lay.count()); q++) {
            int i = again ? nearLane[q] : q;
            byte kind = pressKind[i];
            if (kind == NONE) continue; // not active, no width, or its groups size it to nothing
            float w, t;
            if (kind == FLAT) { // an unturned, unsized column's press as before 7.236
                if (!again && !nearFlat(i)) continue; // no press within this one's reach meets it
                if (wide) noteNear(i);
                w = lay.columnWidth(i);
                float cf = frontOf(lay, i);
                t = slab(lay.columnLeft(i), lay.columnLeft(i) + w, cf, cf - thick(lay.length(i)),
                    Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY);
                if (t < Float.POSITIVE_INFINITY) {
                    hitAt.set(near.x + far.x * t, near.y + far.y * t, 0f);
                } else if (wide && lay.moveZ(i) != 0f) {
                    side(i); // moved in depth, it is no row's neighbour: a press just beside it may be its own
                }
            } else { // a turned lane: the ray in its frame, against its column there (Kelvin 2026-11-09 00:13)
                int how = kind == BALL ? passes(i) : MEETS;
                if (how == PAST) continue; // the ray passes its column's ball by: its column too
                if (wide) noteNear(i);
                if (how == BESIDE) {
                    side(i);
                    continue;
                }
                int f = laneFrame(i);
                w = lay.columnWidth(i);
                wNear.set(near);
                wFar.set(far);
                unframe(f, near, false);
                unframe(f, far, true);
                // its column as far as its zones reach; the press is on the ground line where the ray crosses it
                // inside (a lane falling toward the player: its square there), else on the sky line, else where it
                // enters
                float ky = Field.ky();
                float g = lineL + lay.lift(i, Line.LOWER) * ky;
                float u = lineU + lay.lift(i, Line.UPPER) * ky;
                float pad = Field.zoneHalf();
                t = slab(lay.columnLeft(i), lay.columnLeft(i) + w, 0f, -thick(lay.length(i)), Math.min(g, u) - pad,
                    Math.max(g, u) + pad);
                if (t < Float.POSITIVE_INFINITY) {
                    float y0 = near.y + far.y * t;
                    float y1 = near.y + far.y * slabOut;
                    float lo = Math.min(y0, y1);
                    float hi = Math.max(y0, y1);
                    hitAt.set(near.x + far.x * t, g >= lo && g <= hi ? g : u >= lo && u <= hi ? u : y0, 0f);
                }
                near.set(wNear);
                far.set(wFar);
                if (wide && !(t < Float.POSITIVE_INFINITY)) side(i);
            }
            if (!(t < Float.POSITIVE_INFINITY)) continue;
            met(i, t);
            if (t < bestAny) {
                bestAny = t;
                any = i;
                atAny.set(hitAt);
            }
            if (t < bestSeen && lay.opacity(i) > SEEN_A) {
                bestSeen = t;
                seen = i;
                atSeen.set(hitAt);
            }
            if (t < bestWant && awaits != null && awaits.awaits(i)) {
                bestWant = t;
                want = i;
                atWant.set(hitAt);
            }
        }
        hit = want >= 0 ? want : seen >= 0 ? seen : any;
        float th = want >= 0 ? bestWant : seen >= 0 ? bestSeen : bestAny;
        for (int k = 0; k < metCount; k++) { // a side wall only where it is the hit column's own face too
            metJoint[k] = !metSide[k] || Math.abs(metT[k] - th) * far.len() <= 1f;
        }
        if (hit >= 0) {
            hitAt.set(want >= 0 ? atWant : seen >= 0 ? atSeen : atAny);
            out.set(hitAt.x, hitAt.y);
            return want >= 0;
        }
        float plane = straight ? 0f : -shift;
        float best = Math.abs(far.z) > 1e-6f ? (plane - near.z) / far.z : 0f;
        out.set(near.x + far.x * best, near.y + far.y * best);
        return false;
    }

    /**
     * How far from where the column of a lane awaiting a press shows a press still counts as on it ({@link #beside}),
     * as a part of the picture's height: about a fingertip's half width on a phone (Kelvin 2026-11-21 03:27
     * 「稍微放宽一点判定范围限制」, after playing My Soul Deep on a phone: the columns of its far lanes show a few
     * millimetres wide, and a press had to land inside one).
     */
    public static final float PRESS_REACH = 0.04f;

    /**
     * The ray {@link #cast} looks along, in the world, for {@link #passes}: where it starts, its direction, 1 over
     * that squared, what a ball's reach gets over for the size of its numbers and for {@link #slab}'s own allowance,
     * and the field's ky and the zone's half height.
     */
    private double rayX, rayY, rayZ, rayDx, rayDy, rayDz, rayInv, raySlack;
    private float rayKy, rayPad;
    /**
     * For the lanes a press passes within its reach, while {@code rayWide}: how far in front of the eye a world point
     * is (w0·x + w1·y + w2·z + w3), how far a ray {@link #PRESS_REACH} aside on the screen is from this one for each
     * unit of that, how far in front of the eye this ray starts and how much farther it gets each unit along.
     */
    private boolean rayWide;
    private double rayW0, rayW1, rayW2, rayW3, rayReach, rayAhead, rayAway;
    /**
     * A ball round each turned lane's column as {@link #cast} looks at it, in the world ({@link #passes}): its
     * centre's x, y, z and its radius (NaN: none), four floats a lane; kept while what it was made of stays: the
     * lane's frame ({@link #frameGen}), its pose ({@link LaneLayout#poseStamp}) and, in {@code ballOf} (five floats
     * a lane), its column's left, width and depth, the zone's half height and the field's ky.
     */
    private float[] ball = new float[0], ballOf = new float[0];
    private long[] ballFrame = new long[0], ballPose = new long[0];
    /** {@link #passes}: the ray may meet the column; only a ray within a press's reach of it may; neither. */
    private static final int MEETS = 0, BESIDE = 1, PAST = 2;

    /**
     * What {@link #cast} needs of each lane, worked out once for all the presses on one picture ({@link #pressTable};
     * Kelvin 2026-11-21 「最多同时移动5000轨道，轨道上限15000」: every press and every move of a finger asked each of
     * 15 000 lanes for its column and looked whether its ball still held, a few times a frame): the lane's kind and,
     * of an unturned one's column seen from above, its middle's x and depth and half its diagonal (three a lane); a
     * turned one's ball is in {@link #ball}.
     */
    private byte[] pressKind = new byte[0];
    private double[] pressAt = new double[0];
    /** {@link #pressKind}: nothing to press, an unturned column, a turned one with a ball, a turned one without. */
    private static final byte NONE = 0, FLAT = 1, BALL = 2, OPEN = 3;
    /**
     * What the table was made from: the layout and its count ({@link LaneLayout#generation}), this view's
     * ({@code pressEpoch}: each {@link #update} and {@link #poseFrames}), the zone's half height and the field's ky.
     */
    private LaneLayout pressLay;
    private long pressGen, pressMade = -1, pressEpoch;
    private float pressPad, pressKy;
    private final Crew.Job pressJob = new Crew.Job() {
        @Override
        public void run(int from, int to, int hand) {
            for (int i = from; i < to; i++) pressRow(pressLay, i);
        }
    };
    /** As many lanes or more are shared out among the hands ({@link Crew}), this many at a time. */
    private static final int PRESS_WIDE = 1024, PRESS_BLOCK = 128;
    /**
     * The ray of {@link #cast} seen from above, for {@link #nearFlat}: its direction's length squared and that
     * length, the reach a press gains for each unit farther off along it, and whether it runs up the columns (or so
     * nearly that this cannot tell).
     */
    private double rayFlat, rayFlatRoot, raySteep;
    private boolean rayUp;

    /**
     * Makes the press table for {@code lay} unless it holds: the layout, this view and the zone as they were when it
     * was made. A lane's row is its own ({@link #pressRow}), so the rows are shared out among the hands.
     */
    private void pressTable(LaneLayout lay) {
        long gen = lay.generation();
        if (lay == pressLay && gen == pressGen && pressMade == pressEpoch && same(rayPad, pressPad)
            && same(rayKy, pressKy)) {
            return;
        }
        int n = lay.count();
        if (pressKind.length < n) {
            pressKind = new byte[n];
            pressAt = new double[3 * n];
        }
        if (lay == frameLay && ballPose.length < laneFrameCount) {
            ball = new float[4 * laneFrameCount];
            ballOf = new float[5 * laneFrameCount];
            ballFrame = new long[laneFrameCount];
            ballPose = new long[laneFrameCount];
        }
        pressLay = lay;
        pressGen = gen;
        pressMade = pressEpoch;
        pressPad = rayPad;
        pressKy = rayKy;
        if (n >= PRESS_WIDE) {
            Crew.shared().run(pressJob, n, PRESS_BLOCK);
        } else {
            for (int i = 0; i < n; i++) pressRow(lay, i);
        }
    }

    /**
     * Lane i's row of the press table (it writes what is lane i's alone): its kind; an unturned column's place seen
     * from above; a turned one's ball, made again when what it was made of has changed (the lane's frame, its pose,
     * its column, the zone). Another layout's lanes than the frames' get no ball: it cannot tell.
     */
    private void pressRow(LaneLayout lay, int i) {
        float w = lay.columnWidth(i);
        if (!lay.active(i) || w <= 0f || !(lay.scale(i) > 0f)) { // or its groups size it to nothing
            pressKind[i] = NONE;
            return;
        }
        int f = lay.turned(i) || lay.scale(i) != 1f ? laneFrame(i) : -1;
        if (f < 0) {
            double deep = thick(lay.length(i));
            int o = 3 * i;
            pressAt[o] = lay.columnLeft(i) + 0.5 * w;
            pressAt[o + 1] = frontOf(lay, i) - 0.5 * deep;
            pressAt[o + 2] = 0.5 * Math.sqrt((double) w * w + deep * deep);
            pressKind[i] = FLAT;
            return;
        }
        if (lay != frameLay) {
            pressKind[i] = OPEN;
            return;
        }
        float cl = lay.columnLeft(i), th = thick(lay.length(i));
        long pose = lay.poseStamp(i);
        int q = 5 * i;
        if (ballFrame[i] != frameGen[i] || ballPose[i] != pose || !same(cl, ballOf[q]) || !same(w, ballOf[q + 1])
            || !same(th, ballOf[q + 2]) || !same(rayPad, ballOf[q + 3]) || !same(rayKy, ballOf[q + 4])) {
            ballFrame[i] = frameGen[i];
            ballPose[i] = pose;
            ballOf[q] = cl;
            ballOf[q + 1] = w;
            ballOf[q + 2] = th;
            ballOf[q + 3] = rayPad;
            ballOf[q + 4] = rayKy;
            makeBall(lay, i, f, cl, w, th);
        }
        pressKind[i] = BALL;
    }

    /**
     * @return {@link #PAST} when neither the ray of {@link #cast} nor, while {@code rayWide}, a ray within a press's
     *         reach of it can meet turned lane i's column: it passes the ball round that column by. A press then
     *         leaves the lane out without taking its ray into the lane's frame (Kelvin 2026-11-21, weaker devices:
     *         every press and every move of a finger went through all of My Soul Deep's 7 693 lanes that way, nearly
     *         all of them far from the finger). {@link #BESIDE} when only a ray within that reach can,
     *         {@link #MEETS} when this ray may or the ball cannot tell (a number that is not finite).
     */
    private int passes(int i) {
        int o = 4 * i;
        double dx = ball[o] - rayX, dy = ball[o + 1] - rayY, dz = ball[o + 2] - rayZ;
        double along = dx * rayDx + dy * rayDy + dz * rayDz;
        double by = dx * dx + dy * dy + dz * dz - along * along * rayInv; // the ray's line from the centre, squared
        double reach = ball[o + 3] + raySlack;
        if (!(by > reach * reach)) return MEETS; // also with a NaN
        if (!rayWide) return PAST;
        // a ray a press's reach aside on the screen is rayReach off for each unit in front of the eye: at most
        // this much where it is in the ball
        double ahead = rayW0 * ball[o] + rayW1 * ball[o + 1] + rayW2 * ball[o + 2] + rayW3 + ball[o + 3];
        reach += 1.001 * rayReach * Math.max(ahead, 0.0);
        return by > reach * reach ? PAST : BESIDE;
    }

    /**
     * @return false when no ray within a press's reach of the ray of {@link #cast} can meet unturned lane i's column
     *         (any height): seen from above, this ray's line passes the column's middle by farther than the column's
     *         corner and what that reach comes to where it passes; this ray then does not meet it either, nor does
     *         the press {@link #beside} moves it to. True also where this cannot tell.
     */
    private boolean nearFlat(int i) {
        if (rayUp) return true;
        int o = 3 * i;
        double dx = pressAt[o] - rayX, dz = pressAt[o + 1] - rayZ;
        double ahead = rayAhead + rayAway * (dx * rayDx + dz * rayDz) / rayFlat; // in front of the eye where it passes
        double round = pressAt[o + 2] + rayReach * Math.max(ahead, 0.0);
        double by = (dz * rayDx - dx * rayDz) / rayFlatRoot;
        return !(Math.abs(by) > round / (1.0 - raySteep) * 1.001 + raySlack);
    }

    /** Notes lane i as one a press within the reach of this one may meet ({@link #cast}, again). */
    private void noteNear(int i) {
        if (nearCount == nearLane.length) nearLane = java.util.Arrays.copyOf(nearLane, nearCount * 2);
        nearLane[nearCount++] = i;
    }

    /** Notes lane i as one this press does not meet but one within its reach may, for {@link #beside}. */
    private void side(int i) {
        if (sideCount == sideLane.length) sideLane = java.util.Arrays.copyOf(sideLane, sideCount * 2);
        sideLane[sideCount++] = i;
    }

    /** The lanes the last wide {@link #cast} noted ({@link #noteNear}, {@link #side}), in their order. */
    private int[] nearLane = new int[256], sideLane = new int[64];
    private int nearCount, sideCount;
    /** {@link #beside}: the point of the screen the press counts as made at. */
    private float sideX, sideY;
    /** {@link #beside} looks this many steps out, this many ways round ({@link #SPOKE}: each way's x and y). */
    private static final int RINGS = 4, SPOKES = 16;
    private static final float[] SPOKE = new float[2 * SPOKES];

    static {
        for (int a = 0; a < SPOKES; a++) {
            SPOKE[2 * a] = (float) Math.cos(2.0 * Math.PI * a / SPOKES);
            SPOKE[2 * a + 1] = (float) Math.sin(2.0 * Math.PI * a / SPOKES);
        }
    }

    /**
     * The point of the screen a press at (x, y) that met the column of no lane awaiting one counts as made at
     * ({@link #toField}; Kelvin 2026-11-21 03:27 「稍微放宽一点判定范围限制」): the nearest point where a press meets
     * the column of a lane awaiting one that this press does not meet ({@link #side}), no farther than
     * {@link #PRESS_REACH}, looked for ring by ring round the press and then along the way it was found: into
     * {@link #sideX}, {@link #sideY}. A press there meets that column itself, so the reach lays no lane's area over
     * another's: lanes are judged together only where their own areas overlap (Kelvin 2026-11-21 04:00
     * 「应该要利用这个特性的就利用，不利用的就要避开」).
     *
     * @return false when there is none
     */
    private boolean beside(LaneLayout lay, Awaits awaits, float x, float y) {
        int n = 0;
        for (int k = 0; k < sideCount; k++) {
            if (awaits.awaits(sideLane[k])) sideLane[n++] = sideLane[k];
        }
        float step = PRESS_REACH * viewH / RINGS, best = Float.POSITIVE_INFINITY;
        for (int j = 1; n > 0 && j <= RINGS && best == Float.POSITIVE_INFINITY; j++) {
            for (int a = 0; a < SPOKES; a++) {
                float ux = SPOKE[2 * a], uy = SPOKE[2 * a + 1], hi = step * j;
                aim(x + hi * ux, y + hi * uy);
                int lane = -1;
                for (int k = 0; k < n && lane < 0; k++) {
                    if (meets(lay, sideLane[k])) lane = sideLane[k];
                }
                if (lane < 0) continue;
                float lo = hi - step; // the ring before met none: where that lane's area begins this way
                for (int q = 0; q < 5; q++) {
                    float mid = 0.5f * (lo + hi);
                    aim(x + mid * ux, y + mid * uy);
                    if (meets(lay, lane)) {
                        hi = mid;
                    } else {
                        lo = mid;
                    }
                }
                if (hi < best) {
                    best = hi;
                    sideX = x + hi * ux;
                    sideY = y + hi * uy;
                }
            }
        }
        return best < Float.POSITIVE_INFINITY;
    }

    /** Sets {@link #near} and {@link #far} to the ray of a press at (x, y), as {@link #cast} does. */
    private void aim(float x, float y) {
        float nx = (x - cx) / (viewW * 0.5f);
        float ny = (y - cy) / (viewH * 0.5f);
        near.set(nx, ny, -1f).prj(inverse);
        far.set(nx, ny, 1f).prj(inverse).sub(near);
    }

    /** @return true when the ray {@link #near}, {@link #far} meets lane i's column, as {@link #cast} tells it */
    private boolean meets(LaneLayout lay, int i) {
        float w = lay.columnWidth(i);
        int f = lay.turned(i) || lay.scale(i) != 1f ? laneFrame(i) : -1;
        if (f < 0) {
            float cf = frontOf(lay, i);
            return slab(lay.columnLeft(i), lay.columnLeft(i) + w, cf, cf - thick(lay.length(i)),
                Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY) < Float.POSITIVE_INFINITY;
        }
        wNear.set(near);
        wFar.set(far);
        unframe(f, near, false);
        unframe(f, far, true);
        float g = lineL + lay.lift(i, Line.LOWER) * rayKy;
        float u = lineU + lay.lift(i, Line.UPPER) * rayKy;
        boolean in = slab(lay.columnLeft(i), lay.columnLeft(i) + w, 0f, -thick(lay.length(i)),
            Math.min(g, u) - rayPad, Math.max(g, u) + rayPad) < Float.POSITIVE_INFINITY;
        near.set(wNear);
        far.set(wFar);
        return in;
    }

    /**
     * Sets lane i's ball ({@link #ball}): round the column {@link #toField} gives its slab, [cl, cl + w] across, the
     * zone past each of its lines up and down, th deep from its front, taken through its frame f into the world, and
     * a little over (1, a hundredth of it, and what the rounding of large numbers may come to). None (NaN) for a
     * frame that is not a turn times a size: {@link #unframe} takes the ray back as through one.
     */
    private void makeBall(LaneLayout lay, int i, int f, float cl, float w, float th) {
        int o = 4 * i, p = f * FRAME_FLOATS;
        float g = lineL + lay.lift(i, Line.LOWER) * rayKy;
        float u = lineU + lay.lift(i, Line.UPPER) * rayKy;
        double x0 = cl, x1 = cl + w, y0 = Math.min(g, u) - rayPad, y1 = Math.max(g, u) + rayPad;
        double xc = 0.5 * (x0 + x1), yc = 0.5 * (y0 + y1), zc = -0.5 * th;
        double hx = 0.5 * Math.abs(x1 - x0), hy = 0.5 * Math.abs(y1 - y0), hz = 0.5 * Math.abs((double) th);
        double m0 = frames[p], m1 = frames[p + 1], m2 = frames[p + 2], m3 = frames[p + 3], m4 = frames[p + 4];
        double m5 = frames[p + 5], m6 = frames[p + 6], m7 = frames[p + 7], m8 = frames[p + 8];
        double k = frameK[f], kk = k * k, tol = 1e-5 * kk;
        // a turn times k: its columns k long and square to one another
        boolean turn = Math.abs(m0 * m0 + m3 * m3 + m6 * m6 - kk) <= tol
            && Math.abs(m1 * m1 + m4 * m4 + m7 * m7 - kk) <= tol && Math.abs(m2 * m2 + m5 * m5 + m8 * m8 - kk) <= tol
            && Math.abs(m0 * m1 + m3 * m4 + m6 * m7) <= tol && Math.abs(m0 * m2 + m3 * m5 + m6 * m8) <= tol
            && Math.abs(m1 * m2 + m4 * m5 + m7 * m8) <= tol;
        if (!turn) {
            ball[o + 3] = Float.NaN;
            return;
        }
        double cx = m0 * xc + m1 * yc + m2 * zc + frames[p + 9];
        double cy = m3 * xc + m4 * yc + m5 * zc + frames[p + 10];
        double cz = m6 * xc + m7 * yc + m8 * zc + frames[p + 11];
        double ak = Math.abs(k);
        double r = ak * Math.sqrt(hx * hx + hy * hy + hz * hz);
        double over = 1.0 + 0.01 * r + 4e-5 * ak * (Math.sqrt(xc * xc + yc * yc + zc * zc) + hx + hy + hz)
            + 1e-5 * (Math.abs(cx) + Math.abs(cy) + Math.abs(cz));
        ball[o] = (float) cx;
        ball[o + 1] = (float) cy;
        ball[o + 2] = (float) cz;
        ball[o + 3] = (float) ((r + over) * 1.000001);
    }

    /** Notes lane i, whose column the ray entered at {@link #hitAt}, t along it ({@link #slabSide}: how). */
    private void met(int i, float t) {
        if (metCount == metLane.length) {
            metLane = java.util.Arrays.copyOf(metLane, metCount * 2);
            metX = java.util.Arrays.copyOf(metX, metCount * 2);
            metY = java.util.Arrays.copyOf(metY, metCount * 2);
            metT = java.util.Arrays.copyOf(metT, metCount * 2);
            metSide = java.util.Arrays.copyOf(metSide, metCount * 2);
            metJoint = java.util.Arrays.copyOf(metJoint, metCount * 2);
        }
        metLane[metCount] = i;
        metX[metCount] = hitAt.x;
        metY[metCount] = hitAt.y;
        metT[metCount] = t;
        metSide[metCount] = slabSide;
        metCount++;
    }

    /**
     * @return how many lanes' columns the last {@link #toField} met: the lanes whose areas on the screen hold the
     *         press (Kelvin 2026-11-10 02:19 「映射在二维的一个判定区域里面」), {@link #hitLane} among them
     */
    public int metCount() {
        return metCount;
    }

    /** @return the k-th lane the last {@link #toField} met ({@link #metCount}) */
    public int metLane(int k) {
        return metLane[k];
    }

    /** @return where the last {@link #toField} met the k-th lane's column, x, as drawn before the lane's turn */
    public float metX(int k) {
        return metX[k];
    }

    /** @return where the last {@link #toField} met the k-th lane's column, y, as drawn before the lane's turn */
    public float metY(int k) {
        return metY[k];
    }

    /**
     * @return true when the k-th lane the last {@link #toField} met is one whose area the press is in to judge its
     *         keys with the hit lane's: its column entered through its front, back or ends, not a side wall (in a row
     *         of columns side by side, a column's side wall shows through its neighbour's front in perspective),
     *         unless where the ray enters the hit lane's column too (columns on one another)
     */
    public boolean metJoint(int k) {
        return metJoint[k];
    }

    /** The lanes the last {@link #toField} met, where, how far along the ray and how ({@link #metCount}). */
    private int metCount;
    private int[] metLane = new int[16];
    private float[] metX = new float[16], metY = new float[16], metT = new float[16];
    private boolean[] metSide = new boolean[16], metJoint = new boolean[16];

    /** Lane opacity at or under which a column takes a press only when no shown one meets it ({@link #toField}). */
    private static final float SEEN_A = 0.002f;
    /** Where {@link #toField}'s ray meets the front column of any lane, of a shown one, of one awaiting a press. */
    private final Vector3 atAny = new Vector3(), atSeen = new Vector3(), atWant = new Vector3();

    /**
     * Where lane i's column, the one a press meets ({@link #toField}), shows on the flat picture, for a tool to show
     * where a press counts (Kelvin 2026-11-21 13:44 「显示判定区间，也就是这个三维轨道投影到二维平面上可供点击的区间」;
     * the game itself shows none of it): into {@code out} the x and y of its eight corners, 16 floats; the outline
     * round them is the area. An unturned column stands at any height: its corners are given as far up and down as
     * it stays in front of the eye, no farther than 64 times the picture's height from the middle of the chart's
     * lines.
     *
     * @return false when the lane takes no press this way (not active, no width, a flat field, whose lanes take a
     *         press by its x) or its column is not in front of the eye
     */
    public boolean pressArea(LaneLayout lay, int i, float[] out) {
        float w = lay.columnWidth(i);
        if (straight && !lay.moving() || !lay.active(i) || w <= 0f || !(lay.scale(i) > 0f)) return false;
        int f = lay.turned(i) || lay.scale(i) != 1f ? laneFrame(i) : -1;
        float l = lay.columnLeft(i), deep = thick(lay.length(i)), front = f < 0 ? frontOf(lay, i) : 0f;
        float[] m = cam.combined.val;
        float y0, y1;
        if (f >= 0) { // a turned lane's column as cast() takes it: as far as its zones reach
            float g = lineL + lay.lift(i, Line.LOWER) * Field.ky();
            float u = lineU + lay.lift(i, Line.UPPER) * Field.ky();
            y0 = Math.min(g, u) - Field.zoneHalf();
            y1 = Math.max(g, u) + Field.zoneHalf();
        } else {
            y0 = 0.5f * (lineL + lineU) - 64f * viewH;
            y1 = 0.5f * (lineL + lineU) + 64f * viewH;
            // each unit up is this much farther in front of the eye; the least its four edges are at height 0
            float up = m[Matrix4.M31];
            float least = m[Matrix4.M30] * l + m[Matrix4.M32] * (front - deep) + m[Matrix4.M33]
                + Math.min(m[Matrix4.M30] * w, 0f) + Math.min(m[Matrix4.M32] * deep, 0f);
            if (up > 0f) y0 = Math.max(y0, (1.01f * cam.near - least) / up);
            if (up < 0f) y1 = Math.min(y1, (1.01f * cam.near - least) / up);
            if (!(y0 < y1)) return false;
        }
        for (int c = 0; c < 8; c++) {
            framePoint(f, (c & 1) == 0 ? l : l + w, (c & 2) == 0 ? y0 : y1, (c & 4) == 0 ? front - deep : front,
                areaPt);
            float px = areaPt[0], py = areaPt[1], pz = areaPt[2];
            float pw = m[Matrix4.M30] * px + m[Matrix4.M31] * py + m[Matrix4.M32] * pz + m[Matrix4.M33];
            if (!(pw > cam.near)) return false;
            out[2 * c] = cx + 0.5f * viewW * (m[Matrix4.M00] * px + m[Matrix4.M01] * py + m[Matrix4.M02] * pz
                + m[Matrix4.M03]) / pw;
            out[2 * c + 1] = cy + 0.5f * viewH * (m[Matrix4.M10] * px + m[Matrix4.M11] * py + m[Matrix4.M12] * pz
                + m[Matrix4.M13]) / pw;
        }
        return true;
    }

    /**
     * @return true when a press that lands no farther than {@link #PRESS_REACH} of the picture's height from lane
     *         i's area ({@link #pressArea}) still counts as on it while the lane awaits one: a lane turned, sized
     *         or moved in depth (a lane of the row takes its neighbour's press by the engine's own rule)
     */
    public boolean pressReaches(LaneLayout lay, int i) {
        return lay.turned(i) || lay.scale(i) != 1f || lay.moveZ(i) != 0f;
    }

    private final float[] areaPt = new float[3];

    /**
     * @return the lane whose column the last {@link #toField} met (its point is then on that column as drawn before
     *         the lane's turn), or −1 when it met none
     */
    public int hitLane() {
        return hit;
    }

    /**
     * The ray of a press at (x, y) of the flat picture for keys on a sea (Kelvin 2026-11-08 19:43 「我目前的这些出现都要能
     * 靠垂直判定判定到」): a key there is judged where the ray is at the key's own depth, at any height, so one nearer or
     * deeper on a turned sea is met where it lands. {@code out[0]}: the ray's x where {@link #toField} meets the field
     * with no column (facing straight the front plane, turned the middle of the keys' depth); {@code out[1]}: how far
     * that x moves per reference unit a key lies deeper ({@link #sink}'s z). A key z deep: out[0] + out[1]·z.
     */
    public void seaRay(float x, float y, float[] out) {
        float nx = (x - cx) / (viewW * 0.5f);
        float ny = (y - cy) / (viewH * 0.5f);
        near.set(nx, ny, -1f).prj(inverse);
        far.set(nx, ny, 1f).prj(inverse).sub(near);
        if (!(Math.abs(far.z) > 1e-6f)) {
            out[0] = near.x;
            out[1] = 0f;
            return;
        }
        float plane = straight ? 0f : -shift;
        out[0] = near.x + far.x * (plane - near.z) / far.z;
        out[1] = -far.x / far.z * depth / DEPTH;
    }

    /** The lane {@link #toField} met last, where, and the ray in world units while it looks in a lane's frame. */
    private int hit = -1;
    private final Vector3 hitAt = new Vector3(), wNear = new Vector3(), wFar = new Vector3();

    /**
     * @return where the ray {@link #near} + t·{@link #far} enters the column over [l, r] × [y0, y1] × [b, f], or +∞;
     *         where it leaves it in {@link #slabOut}, whether it enters through a side wall (x = l or r) in
     *         {@link #slabSide}
     */
    private float slab(float l, float r, float f, float b, float y0, float y1) {
        float lo = 0f;
        float hi = Float.POSITIVE_INFINITY;
        boolean side = false;
        if (y1 < Float.POSITIVE_INFINITY || y0 > Float.NEGATIVE_INFINITY) {
            if (Math.abs(far.y) < 1e-6f) {
                if (near.y < y0 || near.y > y1) return Float.POSITIVE_INFINITY;
            } else {
                float a = (y0 - near.y) / far.y;
                float c = (y1 - near.y) / far.y;
                lo = Math.max(lo, Math.min(a, c));
                hi = Math.min(hi, Math.max(a, c));
            }
        }
        if (Math.abs(far.x) < 1e-6f) {
            if (near.x < l || near.x > r) return Float.POSITIVE_INFINITY;
        } else {
            float a = (l - near.x) / far.x;
            float c = (r - near.x) / far.x;
            side = Math.min(a, c) > lo;
            lo = Math.max(lo, Math.min(a, c));
            hi = Math.min(hi, Math.max(a, c));
        }
        if (Math.abs(far.z) < 1e-6f) {
            if (near.z < b || near.z > f) return Float.POSITIVE_INFINITY;
        } else {
            float a = (b - near.z) / far.z;
            float c = (f - near.z) / far.z;
            if (Math.min(a, c) > lo) side = false;
            lo = Math.max(lo, Math.min(a, c));
            hi = Math.min(hi, Math.max(a, c));
        }
        slabOut = hi;
        slabSide = side;
        return lo <= hi + 1e-6f ? lo : Float.POSITIVE_INFINITY;
    }

    /** Where the ray leaves the column {@link #slab} met last (+∞: never). */
    private float slabOut;
    /** True when the ray enters the column {@link #slab} met last through a side wall. */
    private boolean slabSide;

    // ================================================================== frames

    /**
     * The turned lanes' and seas' frames this frame ({@link #poseFrames}; Kelvin 2026-11-08 23:10 – 11-09 00:13):
     * {@link #FRAME_FLOATS} each, the turn by rows and the shift a world point of the lane or sea as drawn unturned
     * moves by: p' = R·p + t. A lane's puts its column's front (drawn at depth 0) back to its depth and turns it about
     * its origin (the middle of its box); a sea's turns its level surface about its origin.
     */
    private float[] frames = new float[0];
    private int frameCount;
    private static final int FRAME_FLOATS = 12;
    /** Each frame's size factor ({@link #addFrame}): its turn is that times a turn's. */
    private float[] frameK = new float[0];
    /** Each lane's and each sea's frame this frame, −1 while it has none ({@link #ownFrame}, a sea not turned). */
    private int[] laneFrames = new int[0];
    private int[] seaFrames = new int[0];
    private int laneFrameCount, seaFrameCount;
    /** What the lanes' frames were made with ({@link #poseFrames}): the layout, its lanes, the lines, the depth … */
    private LaneLayout frameLay;
    private int frameLanes;
    private float frameYl, frameYu, frameKy, frameDepth;
    /** … and each lane's pose's count ({@link LaneLayout#poseStamp}) and centre. */
    private long[] framePose = new long[0];
    private float[] frameX = new float[0];
    /** Which making of a frame each lane's is ({@link #frameMade} then; never 0): another one, another frame. */
    private long[] frameGen = new long[0];
    private long frameMade;
    /** The frame the vertices, boxes and sheets go through next ({@link #frame(int)}; −1: none). */
    private int curFrame = -1;
    private final float[] axes = new float[9];
    /** The chart's lines this frame ({@link #poseFrames}), world y. */
    private float lineL, lineU;
    private final Matrix4 frameProj = new Matrix4();
    private final Matrix4 frameTmp = new Matrix4();
    /**
     * {@link #frameCombined} of each frame at depth 0, kept (16 floats a frame, {@code keptGen} the camera it was made
     * with) while the frame and the camera's projection stay as they are: the field asks for a lane's some eight
     * times a frame (Kelvin 2026-11-20, weaker devices). {@code camKept} is the projection {@code camGen} counts.
     */
    private float[] keptProj = new float[0];
    private int[] keptGen = new int[0];
    private final float[] camKept = new float[16];
    private int camGen = 1;

    /**
     * @return true when lane i is drawn through a frame of its own: turned ({@link LaneLayout#turned}), moved in
     *         depth ({@link LaneLayout#moveZ}) or sized by its groups ({@link LaneLayout#scale}). An unturned one moved
     *         in depth was drawn shrunk onto the front plane until 7.236, its lines' and glows' sizes not: huge with
     *         the eye near that plane (Kelvin 2026-11-10 20:56)
     */
    static boolean ownFrame(LaneLayout lay, int i) {
        return lay.turned(i) || lay.moveZ(i) != 0f || lay.scale(i) != 1f;
    }

    private static boolean same(float a, float b) {
        return Float.floatToRawIntBits(a) == Float.floatToRawIntBits(b);
    }

    /** Sets this frame's frames: one for each lane with a frame of its own ({@link #ownFrame}) and each turned sea. */
    private void poseFrames(GameEngine e) {
        LaneLayout lay = e.layout();
        Chart chart = e.chart();
        laneFrameCount = lay.count();
        seaFrameCount = chart != null ? chart.seas().size() : 0;
        if (laneFrames.length < laneFrameCount) laneFrames = new int[laneFrameCount];
        if (seaFrames.length < seaFrameCount) seaFrames = new int[seaFrameCount];
        stamp++;
        pressEpoch++;
        float ky = Field.ky();
        float yl = e.lineY(Line.LOWER);
        float yu = e.lineY(Line.UPPER);
        lineL = yl;
        lineU = yu;
        // lane i's frame is frame i, kept while it stays as it is (Kelvin 2026-11-20, weaker devices: My Soul Deep's
        // graveyard stands still): the layout, the lines and the depth the same, its pose not made again and its
        // centre where it was
        boolean all = lay != frameLay || laneFrameCount != frameLanes || !same(yl, frameYl) || !same(yu, frameYu)
            || !same(ky, frameKy) || !same(depth, frameDepth);
        frameLay = lay;
        frameLanes = laneFrameCount;
        frameYl = yl;
        frameYu = yu;
        frameKy = ky;
        frameDepth = depth;
        if (framePose.length < laneFrameCount) {
            framePose = new long[laneFrameCount];
            frameX = new float[laneFrameCount];
            frameGen = new long[laneFrameCount];
            all = true;
        }
        if (depth > 0f) frameRoom(laneFrameCount);
        frameAll = all;
        if (laneFrameCount >= BACK_WIDE) Crew.shared().run(frameJob, laneFrameCount, BACK_BLOCK);
        else frameJob.run(0, laneFrameCount, 0);
        for (int i = 0; i < laneFrameCount; i++) { // the makings counted in the lanes' order
            if (frameGen[i] == 0) frameGen[i] = ++frameMade;
        }
        frameCount = laneFrameCount; // the seas' and the frozen lanes' frames come after the lanes'
        float beat = lay.beat();
        for (int j = 0; j < seaFrameCount; j++) {
            Sea s = chart.seas().get(j);
            seaFrames[j] = -1;
            if (!(depth > 0f) || !s.turn(beat, axes)) continue;
            seaFrames[j] = addFrame(lay.freeX(s.at(Sea.ORIGIN_X, beat)), Field.y(s.yAt(beat)),
                -(Sea.MID_Z + s.at(Sea.ORIGIN_Z, beat)) * depth / DEPTH, 0f, 1f);
        }
    }

    /**
     * {@link #poseFrames} for the lanes of a block (Kelvin 2026-11-21 「最多同时移动5000轨道，轨道上限15000」, 11-22
     * 「即便发热也要达到至少45帧」: with thousands of lanes moving, what {@link #drawBack} works out for each lane was
     * half a frame on one thread): lane i's frame is frame i and all it reads and writes here is lane i's own, so the
     * hands share the lanes out ({@link Crew}) and the frames come out as one thread makes them. Which making each is
     * ({@link #frameGen}) is counted afterwards, in the lanes' order: 0 marks one made here.
     */
    private final Crew.Job frameJob = new Crew.Job() {
        @Override
        public void run(int from, int to, int hand) {
            LaneLayout lay = frameLay;
            float[] a = handAxes[hand];
            float yl = frameYl, yu = frameYu, ky = frameKy;
            boolean all = frameAll;
            for (int i = from; i < to; i++) {
                long pose = lay.poseStamp(i);
                float x = lay.centre(i);
                if (!all && pose == framePose[i] && same(x, frameX[i])) continue;
                framePose[i] = pose;
                frameX[i] = x;
                frameGen[i] = 0;
                laneFrames[i] = -1;
                if (!(depth > 0f) || !ownFrame(lay, i)) continue;
                lay.axes(i, a);
                float f = -lay.moveZ(i) * depth / DEPTH;
                float py = 0.5f * (yl + lay.lift(i, Line.LOWER) * ky + yu + lay.lift(i, Line.UPPER) * ky);
                // it turns about its origin as charted, whatever the key size draws it at
                putFrame(i, a, x, py, f - 0.5f * thick(lay.chartLength(i)), f, lay.scale(i));
                laneFrames[i] = i;
            }
        }
    };
    /** Whether {@link #frameJob} makes every lane's frame anew, and each hand's own axes to work in. */
    private boolean frameAll;
    private final float[][] handAxes = new float[Crew.HANDS][9];
    /** From this many lanes on {@link #drawBack}'s work for each lane is shared out, this many lanes at a time. */
    private static final int BACK_WIDE = 1024, BACK_BLOCK = 128;

    /** Makes room for n frames. */
    private void frameRoom(int n) {
        if (frames.length < n * FRAME_FLOATS) frames = java.util.Arrays.copyOf(frames, 2 * n * FRAME_FLOATS);
        if (frameK.length < n) frameK = java.util.Arrays.copyOf(frameK, 2 * n);
        if (keptGen.length < n) {
            keptGen = java.util.Arrays.copyOf(keptGen, 2 * n);
            keptProj = java.util.Arrays.copyOf(keptProj, 16 * keptGen.length);
        }
    }

    /**
     * Adds the frame turning by {@link #axes} (chart axes, z inward) and sizing by k about (px, py, pz) after a shift
     * dz in depth.
     */
    private int addFrame(float px, float py, float pz, float dz, float k) {
        frameRoom(frameCount + 1);
        putFrame(frameCount, axes, px, py, pz, dz, k);
        return frameCount++;
    }

    /** Sets frame {@code at} (there is room for it) as {@link #addFrame} adds one, turning by the axes {@code a}. */
    private void putFrame(int at, float[] a, float px, float py, float pz, float dz, float k) {
        int o = at * FRAME_FLOATS;
        keptGen[at] = 0; // a new frame in this place: its kept projection is the old one's
        frameK[at] = k;
        // in the view's axes (z towards the eye): z's sign changed on both sides
        frames[o] = a[0];
        frames[o + 1] = a[3];
        frames[o + 2] = -a[6];
        frames[o + 3] = a[1];
        frames[o + 4] = a[4];
        frames[o + 5] = -a[7];
        frames[o + 6] = -a[2];
        frames[o + 7] = -a[5];
        frames[o + 8] = a[8];
        for (int j = 0; k != 1f && j < 9; j++) frames[o + j] *= k;
        float qx = -px; // p' = R·(p + (0, 0, dz) − P) + P
        float qy = -py;
        float qz = dz - pz;
        frames[o + 9] = px + frames[o] * qx + frames[o + 1] * qy + frames[o + 2] * qz;
        frames[o + 10] = py + frames[o + 3] * qx + frames[o + 4] * qy + frames[o + 5] * qz;
        frames[o + 11] = pz + frames[o + 6] * qx + frames[o + 7] * qy + frames[o + 8] * qz;
    }

    /** @return lane i's frame this frame, or −1 while it has none ({@link #ownFrame}; or the field is flat) */
    public int laneFrame(int i) {
        return active && i >= 0 && i < laneFrameCount ? laneFrames[i] : -1;
    }

    /** @return sea j's frame this frame (index into {@link org.kelvinizer.elements.Chart#seas()}), as laneFrame */
    public int seaFrame(int j) {
        return active && j >= 0 && j < seaFrameCount ? seaFrames[j] : -1;
    }

    /**
     * @return the frame key n is drawn through this frame: its sea's ({@link #seaFrame}) or its lane's
     *         ({@link LaneLayout#keyLane}); a space key's (Kelvin 2026-11-08 23:20): none along its own path, else its
     *         lane's as frozen at its beat ({@link LaneLayout#freezeSpaceKeys}); −1 while that has none
     */
    public int keyFrame(LaneLayout lay, Note n) {
        if (n.spacePath()) return -1;
        if (n.spaceTrack() && n.sea() == null) return frozenFrame(lay, n);
        return n.sea() != null ? seaFrame(n.seaIndex()) : laneFrame(lay.keyLane(n));
    }

    /** Space keys' frozen lanes' frames by note index, and the {@link #stamp} each was made in. */
    private int[] spaceFrames = new int[0], spaceStamps = new int[0];
    /** Counts {@link #poseFrames}, so a frozen lane's frame is made once a frame. */
    private int stamp;

    /** @return the frame of space key n's lane frozen turned at its beat, made once this frame; else −1 */
    private int frozenFrame(LaneLayout lay, Note n) {
        int k = n.index();
        if (!active || !(depth > 0f) || k < 0 || !LaneLayout.frozenTurn(n, axes)) return -1;
        if (spaceFrames.length <= k) {
            spaceFrames = java.util.Arrays.copyOf(spaceFrames, 2 * k + 2);
            spaceStamps = java.util.Arrays.copyOf(spaceStamps, 2 * k + 2);
        }
        if (spaceStamps[k] == stamp) return spaceFrames[k];
        float ky = Field.ky();
        float py = 0.5f * (lineL + lay.keyLift(n, Line.LOWER) * ky + lineU + lay.keyLift(n, Line.UPPER) * ky);
        float f = -lay.keyMoveZ(n) * depth / DEPTH;
        spaceStamps[k] = stamp;
        float pz = f - 0.5f * thick(lay.keyChartLength(n));
        return spaceFrames[k] = addFrame(lay.keyCentre(n, lay.beat()), py, pz, f, 1f);
    }

    /**
     * @return the frame key n's lane had at an earlier moment, {@code past} (a layout at that moment) and the chart's
     *         lines then at world y {@code yl} and {@code yu} placing it as {@link #poseFrames} does: where an
     *         afterimage copy of a key moving with its lane shows (Kelvin 2026-11-10 02:17 「残影要加上」); made this
     *         frame, the last one again when it is the same; −1 while that lane had none ({@link #ownFrame})
     */
    public int pastFrame(LaneLayout past, Note n, float yl, float yu) {
        int i = past.keyLane(n);
        if (!active || !(depth > 0f) || i < 0) return -1;
        int k = lanePastFrame(past, i, yl, yu);
        if (k <= 0 || !sameAsLast(k)) return k;
        frameCount--;
        return k - 1;
    }

    /**
     * @return a frame for lane i of {@code past} (a layout at an earlier moment, the chart's lines then at world y
     *         {@code yl} and {@code yu}) as {@link #poseFrames} makes it, added this frame; −1 when it has none then
     *         ({@link #ownFrame})
     */
    private int lanePastFrame(LaneLayout past, int i, float yl, float yu) {
        if (!ownFrame(past, i)) return -1;
        past.axes(i, axes);
        float ky = Field.ky();
        float f = -past.moveZ(i) * depth / DEPTH;
        float py = 0.5f * (yl + past.lift(i, Line.LOWER) * ky + yu + past.lift(i, Line.UPPER) * ky);
        return addFrame(past.centre(i), py, f - 0.5f * thick(past.chartLength(i)), f, past.scale(i));
    }

    /** @return true when frame k turns and shifts as frame k − 1 does */
    private boolean sameAsLast(int k) {
        int o = k * FRAME_FLOATS;
        for (int j = 0; j < FRAME_FLOATS; j++) {
            if (frames[o + j] != frames[o - FRAME_FLOATS + j]) return false;
        }
        return true;
    }

    /**
     * Where the hit effect of a key at (x, y) of frame f (−1: none, the flat picture), {@code z} reference units deep
     * in it, shows: the middle of its depth through the frame, on the effects' plane ({@link #sinkPoint}) into
     * {@code out[0..1]}.
     *
     * @return the factor sizes shrink by there (0: not in front of the eye)
     */
    public float frameFx(int f, float x, float y, float z, float[] out) {
        framePoint(f, x, y, worldZ(z) - shift, fxTmp);
        float t = sinkPoint(fxTmp[0], fxTmp[1], fxTmp[2], out);
        return f >= 0 && frameK[f] != 1f ? t * frameK[f] : t; // a lane its groups size: its effects too
    }

    private final float[] fxTmp = new float[3];

    /**
     * How far round a column its field picture may reach past its edges and lines, world units, besides the zone and
     * the column glow ({@link #cull}): the separators' glow, the ticks, the line ripples and swells.
     */
    private static final float CULL_MARGIN = 64f;
    /**
     * Whether each lane's column or field picture may show this frame ({@link #laneSeen}): 0 not looked at yet, 1 it
     * may, 2 it lies outside the view; none culled past the count.
     */
    private byte[] laneSeen = new byte[0];
    private int laneSeenCount;
    /** The lanes that may draw something this frame, in order ({@link #seenLanes}): made once after {@link #cull}. */
    private int[] seenList = new int[0];
    /** Whether {@link #seenLanes} lists each lane: worked out a lane at a time ({@code seenJob}). */
    private boolean[] seenPick = new boolean[0];
    private int seenCount;
    private boolean seenMade;
    private float seenBeat;
    /** Each lane's {@link #laneScale}, worked out when first asked for after the {@link #cull} numbered so. */
    private float[] laneScales = new float[0];
    private int[] scaleAt = new int[0];
    private int cullStamp;
    /** Pixels a unit covers at clip w 1 at most, and how much a unit changes clip w at most ({@link #laneScale}). */
    private float scaleK, scaleW;
    /** What {@link #cull} was called with this frame, and the camera's projection then ({@link #seen}). */
    private LaneLayout cullLay;
    private int cullN;
    private float cullYl, cullYu, cullDown, cullUp, cullFade;
    private final float[] cullM = new float[16];
    /**
     * The six sides of the view {@link #cull} saw, four floats each: a point (x, y, z) of the world is not past a side
     * while a·x + b·y + c·z + d ≥ 0 ({@link #boxSeen}).
     */
    private final float[] cullSides = new float[24];

    /**
     * Where point (x, y) of frame f's flat picture (on its front, f −1: the front plane) shows in the flat picture:
     * the front plane's point on the eye's ray through it, into {@code out[0..1]} (itself while the view is flat).
     */
    public void frontPoint(int f, float x, float y, float[] out) {
        framePoint(f, x, y, 0f, fxTmp);
        out[0] = fxTmp[0];
        out[1] = fxTmp[1];
        float ez = cam.position.z;
        float d = fxTmp[2] - ez;
        if (!active || Math.abs(d) < 1f) return;
        float t = -ez / d;
        out[0] = cam.position.x + (fxTmp[0] - cam.position.x) * t;
        out[1] = cam.position.y + (fxTmp[1] - cam.position.y) * t;
    }

    /** Sets the frame the boxes and sheets recorded next, and the vertices drawn next, go through (−1: none). */
    void frame(int f) {
        curFrame = f;
    }

    /**
     * @return the projection frame f's flat picture is drawn through ({@link #combined()} after the frame), the
     *         picture {@code z} reference units deeper than its plane (a key's own depth); valid until the next call
     */
    public Matrix4 frameCombined(int f, float z) {
        boolean keep = Float.floatToRawIntBits(z) == 0; // +0 only: −0 may give other zeros
        if (keep) {
            float[] c = cam.combined.val;
            for (int j = 0; j < 16; j++) {
                if (Float.floatToRawIntBits(c[j]) != Float.floatToRawIntBits(camKept[j])) {
                    System.arraycopy(c, 0, camKept, 0, 16); // the camera moved (the chart editor swaps it in a frame)
                    camGen++;
                    break;
                }
            }
            if (keptGen[f] == camGen) {
                System.arraycopy(keptProj, 16 * f, frameProj.val, 0, 16);
                return frameProj;
            }
        }
        int o = f * FRAME_FLOATS;
        float dz = -z * depth / DEPTH;
        float[] m = frameTmp.val;
        m[Matrix4.M00] = frames[o];
        m[Matrix4.M01] = frames[o + 1];
        m[Matrix4.M02] = frames[o + 2];
        m[Matrix4.M03] = frames[o + 9] + frames[o + 2] * dz;
        m[Matrix4.M10] = frames[o + 3];
        m[Matrix4.M11] = frames[o + 4];
        m[Matrix4.M12] = frames[o + 5];
        m[Matrix4.M13] = frames[o + 10] + frames[o + 5] * dz;
        m[Matrix4.M20] = frames[o + 6];
        m[Matrix4.M21] = frames[o + 7];
        m[Matrix4.M22] = frames[o + 8];
        m[Matrix4.M23] = frames[o + 11] + frames[o + 8] * dz;
        m[Matrix4.M30] = m[Matrix4.M31] = m[Matrix4.M32] = 0f;
        m[Matrix4.M33] = 1f;
        frameProj.set(cam.combined).mul(frameTmp);
        if (keep) {
            System.arraycopy(frameProj.val, 0, keptProj, 16 * f, 16);
            keptGen[f] = camGen;
        }
        return frameProj;
    }

    /**
     * @return the projection the flat picture is drawn through {@code z} reference units deeper than the front plane
     *         (an unturned column's front moved in depth, {@link LaneLayout#moveZ}); valid until the next call
     */
    public Matrix4 combinedAt(float z) {
        return frameProj.set(cam.combined).translate(0f, 0f, -z * depth / DEPTH);
    }

    /** Puts into {@code out[0..2]} where world point (x, y, z) of frame f's lane or sea goes (f −1: itself). */
    public void framePoint(int f, float x, float y, float z, float[] out) {
        if (f < 0) {
            out[0] = x;
            out[1] = y;
            out[2] = z;
            return;
        }
        int o = f * FRAME_FLOATS;
        out[0] = frames[o] * x + frames[o + 1] * y + frames[o + 2] * z + frames[o + 9];
        out[1] = frames[o + 3] * x + frames[o + 4] * y + frames[o + 5] * z + frames[o + 10];
        out[2] = frames[o + 6] * x + frames[o + 7] * y + frames[o + 8] * z + frames[o + 11];
    }

    /** Takes world point or direction v back through frame f (the inverse of {@link #framePoint}). */
    private void unframe(int f, Vector3 v, boolean direction) {
        int o = f * FRAME_FLOATS;
        float x = v.x - (direction ? 0f : frames[o + 9]);
        float y = v.y - (direction ? 0f : frames[o + 10]);
        float z = v.z - (direction ? 0f : frames[o + 11]);
        v.set(frames[o] * x + frames[o + 3] * y + frames[o + 6] * z, frames[o + 1] * x + frames[o + 4] * y
            + frames[o + 7] * z, frames[o + 2] * x + frames[o + 5] * y + frames[o + 8] * z);
        float k = frameK[f];
        if (k != 1f) v.scl(1f / (k * k)); // its turn is k times a turn's
    }

    /** @return the world depth of reference depth z (a key's z: 0 the columns' front, positive inward) */
    public float worldZ(float z) {
        return -z * depth / DEPTH;
    }

    /**
     * Where world point (x, y, z) shows on the hit effects' plane ({@link #project}): into {@code out[0..1]} the point
     * of that plane on the eye's ray through it, in the plane's axes.
     *
     * @return the factor sizes shrink by there (1 on that plane); 0 when it is not in front of the eye, {@code out}
     *         then NaN, which {@link #project} never shows
     */
    public float sinkPoint(float x, float y, float z, float[] out) {
        out[0] = x;
        out[1] = y;
        if (!active) return 1f;
        float[] v = cam.view.val;
        Vector3 e = cam.position;
        float qx = x - e.x, qy = y - e.y, qz = z - e.z;
        float w = -(v[Matrix4.M20] * qx + v[Matrix4.M21] * qy + v[Matrix4.M22] * qz); // how far in front of the eye
        if (!(w > cam.near)) {
            out[0] = out[1] = Float.NaN;
            return 0f;
        }
        float lx = lookX - e.x, ly = lookY - e.y, lz = lookZ - e.z;
        float t = -(v[Matrix4.M20] * lx + v[Matrix4.M21] * ly + v[Matrix4.M22] * lz) / w;
        float px = qx * t - lx, py = qy * t - ly, pz = qz * t - lz; // from the look point
        out[0] = lookX + v[Matrix4.M00] * px + v[Matrix4.M01] * py + v[Matrix4.M02] * pz;
        out[1] = lookY + v[Matrix4.M10] * px + v[Matrix4.M11] * py + v[Matrix4.M12] * pz;
        return t;
    }

    // ================================================================== drawing

    /**
     * Draws the columns (sides reaching past the lines as the chart sets, {@link Chart#upperExtendAt}, and fading out;
     * edges) and every column's mother planes behind the flat picture, times {@code alpha} and how much the chart
     * shows its lanes; a moved column (Kelvin 2026-11-07 22:54) up, in depth and with its reach scaled. Call outside
     * the batch.
     */
    void drawBack(GameEngine e, float alpha) {
        poseFrames(e);
        laneSeenCount = 0;
        lanesLay = null;
        if (depth <= 0f) {
            boxCount = 0;
            framed = 0;
            return;
        }
        LaneLayout lay = e.layout();
        Chart chart = e.chart();
        float beat = lay.beat();
        float a = alpha * (chart != null ? chart.lanesShown(beat) : 1f);
        begin(GL20.GL_TRIANGLES);
        float ky = Field.ky();
        float yu = e.lineY(Line.UPPER);
        float yl = e.lineY(Line.LOWER);
        float up = (chart != null ? chart.upperExtendAt(beat) : Chart.DEFAULT_EXTEND) * ky;
        float down = (chart != null ? chart.lowerExtendAt(beat) : Chart.DEFAULT_EXTEND) * ky;
        float lo = Math.min(yu, yl);
        float hi = Math.max(yu, yl);
        float fade = COLUMN_FADE * ky;
        int n = columnStops(lo, hi, down, up, fade, stops);
        cull(lay, n, yl, yu, down, up, fade);
        laneFx.plan(chart, lay, beat, (float) (e.visualMs() / 1000.0));
        if (!gpuBack(lay, chart != null ? chart.lanesShown(beat) : 1f, a, n, yl, yu, down, up, fade, ky)) {
            cpuBack(e, lay, a, n, yl, yu, down, up, fade, ky);
        }
        tint(0f);
        front = 0f;
        end();
        boxCount = 0;
        framed = 0;
        sheetCount = 0;
    }

    /**
     * The lanes' columns placed by the GPU ({@link LaneMesh}): a record for each lane in view, which the field's
     * passes draw from too ({@link #lanes}), and the columns in two draws (their faces, their edges).
     *
     * @param shown how much the chart shows its lanes
     * @param a     the columns' opacity
     * @return false when that cannot be done here (no GLES 3.0): nothing is drawn, {@link #cpuBack} draws them
     */
    private boolean gpuBack(LaneLayout lay, float shown, float a, int n, float yl, float yu, float down, float up,
                            float fade, float ky) {
        if (!LaneMesh.usable()) return false;
        if (lanes == null) lanes = new LaneMesh();
        int[] seen = seenLanes(lay);
        int cnt = seen != null ? seenCount : 0;
        if (!lanes.begin(cnt)) return false;
        float[] d = lanes.data, fine = lanes.detail;
        if (recBits.length < cnt) recBits = new byte[Math.max(cnt, seen.length)];
        recData = d;
        recKy = ky;
        recA = a;
        recShown = shown;
        if (cnt >= BACK_WIDE) Crew.shared().run(recordJob, cnt, BACK_BLOCK);
        else recordJob.run(0, cnt, 0);
        recData = null;
        byte[] bits = recBits;
        int nf = 0, last = -1;
        for (int q = 0; q < cnt; q++) { // what goes over the lanes in order, by what the records' makers noted
            byte b = bits[q];
            if ((b & 1) != 0) last = seen[q];
            if ((b & 2) != 0) System.arraycopy(d, q * LaneMesh.REC, fine, nf++ * LaneMesh.REC, LaneMesh.REC);
        }
        lanes.end(cnt, nf);
        if (a > 0f) {
            float[] c = columnColours;
            put(c, 0, FACE, FACE_A);
            put(c, 4, EDGE, EDGE_A);
            put(c, 8, PLANE, PLANE_A);
            put(c, 12, Color.WHITE, 1f);
            put(c, 16, MINE_FACE, 0f);
            put(c, 20, Theme.MINE, 0f);
            put(c, 24, MINE_PLANE, 0f);
            put(c, 28, MINE_LIGHT, 0f);
            laneTrails(null, lay, a, n, yl, yu, down, up, fade, ky, true);
            lanes.columns(cam.combined, yl, yu, down, up, fade, a, c);
            laneAlone(null, lay, a, n, yl, yu, down, up, fade, ky, true);
        }
        if (last >= 0) column(lay, last, n, yl, yu, down, up, fade); // as the last lane drawn leaves them
        lanesLay = lay;
        return true;
    }

    /**
     * {@link #gpuBack}'s records for a block of the lanes in view: each is its lane's own, so the hands share them
     * out (as {@link #frameJob}). With each goes a note ({@code recBits}) of what {@link #gpuBack} asks of it going
     * over them in order, so that it reads no record for that: bit 0 the column shows at all, bit 1 it is large
     * enough on the screen for its ticks to show (its separators are fainter than those).
     */
    private final Crew.Job recordJob = new Crew.Job() {
        @Override
        public void run(int from, int to, int hand) {
            LaneLayout lay = cullLay;
            float[] d = recData;
            int[] seen = seenList;
            byte[] bits = recBits;
            float ky = recKy, a = recA, shown = recShown;
            for (int q = from; q < to; q++) {
                int i = seen[q], o = q * LaneMesh.REC;
                record(d, o, lay, i, laneFrame(i), ky);
                float op = d[o + 16], s = laneScale(lay, i), tick = op * shown;
                bits[q] = (byte) ((op * a > 0.002f ? 1 : 0)
                    | (tick > 0.01f && !(FieldRenderer.TICK_A * tick * 2f * s < FieldRenderer.FAINT) ? 2 : 0));
                if (laneFx.alone(i)) d[o + 21] = -1f - d[o + 21]; // drawn alone afterwards (laneAlone)
            }
        }
    };

    /**
     * Writes lane i's record as {@link LaneMesh} reads it to {@code d[o..]}: the rows of its frame f (−1: none), its
     * column's place, its lines' lifts, its opacities and red, its size on the screen, its depth and reaches and
     * which lane it is. Each hand of {@link #recordJob} writes its own lanes' records.
     */
    private void record(float[] d, int o, LaneLayout lay, int i, int f, float ky) {
        if (f >= 0) { // its frame by rows: turn, then shift
            int p = f * FRAME_FLOATS;
            d[o] = frames[p];
            d[o + 1] = frames[p + 1];
            d[o + 2] = frames[p + 2];
            d[o + 3] = frames[p + 9];
            d[o + 4] = frames[p + 3];
            d[o + 5] = frames[p + 4];
            d[o + 6] = frames[p + 5];
            d[o + 7] = frames[p + 10];
            d[o + 8] = frames[p + 6];
            d[o + 9] = frames[p + 7];
            d[o + 10] = frames[p + 8];
            d[o + 11] = frames[p + 11];
        } else {
            d[o] = d[o + 5] = d[o + 10] = 1f;
            d[o + 1] = d[o + 2] = d[o + 3] = d[o + 4] = d[o + 6] = d[o + 7] = d[o + 8] = d[o + 9] = 0f;
            d[o + 11] = 0f;
        }
        d[o + 12] = lay.columnLeft(i);
        d[o + 13] = lay.columnWidth(i);
        d[o + 14] = lay.lift(i, Line.LOWER) * ky;
        d[o + 15] = lay.lift(i, Line.UPPER) * ky;
        d[o + 16] = lay.opacity(i);
        d[o + 17] = lay.lineOpacity(i);
        d[o + 18] = lay.mine(i);
        d[o + 19] = Math.min(laneScale(lay, i), LaneMesh.SCALE_MAX);
        d[o + 20] = -thick(lay.length(i)); // its front is at depth 0: a lane moved in depth has a frame
        d[o + 21] = lay.reach(i);
        d[o + 22] = lay.reachSky(i);
        d[o + 23] = f >= 0 ? -(i + 1) : i + 1;
    }
    private float[] recData;
    private byte[] recBits = new byte[0];
    private float recKy, recA, recShown;

    private static void put(float[] out, int o, Color c, float a) {
        out[o] = c.r;
        out[o + 1] = c.g;
        out[o + 2] = c.b;
        out[o + 3] = a;
    }

    /**
     * @return the lanes as the GPU places them this frame: the records {@link #drawBack} made for {@code lay}'s lanes
     *         in view ({@link #seenLanes}), or null when it drew the columns on the CPU
     */
    LaneMesh lanes(LaneLayout lay) {
        return lay != null && lay == lanesLay ? lanes : null;
    }

    /**
     * Draws the lanes' afterimages ({@link LaneFx}; Kelvin 2026-11-23) under the columns: for each lane with any that
     * shows now, each copy a column as the lane was at the copy's moment (its place, turn, size, opacity and red; the
     * lines and reaches as now), the oldest first.
     *
     * @param e   the engine, for the columns made on the CPU (null with {@code gpu})
     * @param gpu true to draw them as {@link #gpuBack} draws the columns, else as {@link #cpuBack}
     */
    private void laneTrails(GameEngine e, LaneLayout lay, float a, int n, float yl, float yu, float down, float up,
                            float fade, float ky, boolean gpu) {
        int with = laneFx.trailCount();
        if (with == 0 || !(a > 0f)) return;
        float beat = lay.beat();
        int c = 0;
        for (int t = 0; t < with && c < MAX_COPIES; t++) {
            int i = laneFx.trailLane(t);
            float now = i < lay.count() && lay.active(i) ? lay.opacity(i) : 0f;
            if (!(now * a > 0.002f)) continue;
            for (NoteTrail tr : lay.lane(i).trails7()) {
                for (int k = tr.copies(); k >= 1 && c < MAX_COPIES; k--) {
                    float s = tr.momentOf(beat, k), ak = tr.alphaOf(k);
                    if (!tr.inWindow(s) || !(ak * a > 0.002f)) continue;
                    LaneLayout p = laneFx.past(lay, i, s);
                    float w = p.columnWidth(i);
                    float op = Math.min(ak * p.opacity(i), NoteTrail.READABILITY_CAP * now);
                    if (!p.active(i) || w <= 0f || !(op * a > 0.002f)) continue;
                    int f = lanePastFrame(p, i, yl, yu);
                    if (gpu) {
                        fxRoom(c + 1);
                        record(fxRecs, c * LaneMesh.REC, p, i, f, ky);
                        fxRecs[c * LaneMesh.REC + 16] = op;
                    } else {
                        if (copyTris.length <= c) {
                            copyTris = java.util.Arrays.copyOf(copyTris, 2 * c + 8);
                            copyLines = java.util.Arrays.copyOf(copyLines, 2 * c + 8);
                        }
                        makeBack(e, p, i, f, c, w, op * a, n, yl, yu, down, up, fade, ky);
                    }
                    c++;
                }
            }
        }
        if (c == 0) return;
        if (gpu) {
            lanes.columnsOf(fxRecs, c, cam.combined, yl, yu, down, up, fade, a, columnColours);
            return;
        }
        for (int q = 0; q < c; q++) tape(copyTris[q], GL20.GL_TRIANGLES);
        tapeFlush(GL20.GL_TRIANGLES);
        for (int q = 0; q < c; q++) tape(copyLines[q], GL20.GL_LINES);
        tapeFlush(GL20.GL_LINES);
    }

    /**
     * Draws the lanes that glitch or bend this frame ({@link LaneFx#plan}) over the columns, each picture of them
     * (a lane, or the lanes with the same glitches and distortions, {@link LaneFx#lead}) alone through the layer that
     * tears and bends it ({@link LaneFx#in}, {@link LaneFx#out}); without that layer, as the rest.
     *
     * @param e   the engine, for the columns made on the CPU (null with {@code gpu})
     * @param gpu true to draw them as {@link #gpuBack} draws the columns, else as {@link #cpuBack}
     */
    private void laneAlone(GameEngine e, LaneLayout lay, float a, int n, float yl, float yu, float down, float up,
                           float fade, float ky, boolean gpu) {
        int count = laneFx.aloneCount();
        if (count == 0 || !(a > 0f)) return;
        boolean layered = laneFx.open();
        if (fxPicture.length < count) fxPicture = new int[count];
        if (gpu) fxRoom(count);
        for (int k = 0; k < count; k++) {
            if (laneFx.lead(k) != k) continue; // drawn with the lane that leads it
            int c = 0;
            for (int q = k; q < count; q++) {
                if (laneFx.lead(q) != k) continue;
                int i = laneFx.aloneLane(q);
                float w = lay.columnWidth(i), op = lay.opacity(i) * a;
                if (!lay.active(i) || w <= 0f || op <= 0.002f || !laneSeen(i)) continue;
                if (layered) {
                    if (!laneBox(lay, i, n, yl, yu, down, up, fade, laneFx.viewW(), laneFx.viewH(), fxOne)) {
                        continue; // none of it in the view
                    }
                    if (c == 0) System.arraycopy(fxOne, 0, fxBox, 0, 4);
                    fxBox[0] = Math.min(fxBox[0], fxOne[0]);
                    fxBox[1] = Math.min(fxBox[1], fxOne[1]);
                    fxBox[2] = Math.max(fxBox[2], fxOne[2]);
                    fxBox[3] = Math.max(fxBox[3], fxOne[3]);
                }
                if (!gpu && !backKept(lay, i, w)) {
                    makeBack(e, lay, i, laneFrame(i), -1, w, op, n, yl, yu, down, up, fade, ky);
                }
                fxPicture[c++] = i;
            }
            if (c == 0) continue;
            if (layered) laneFx.in();
            if (gpu) {
                for (int q = 0; q < c; q++) {
                    record(fxRecs, q * LaneMesh.REC, lay, fxPicture[q], laneFrame(fxPicture[q]), ky);
                }
                lanes.columnsOf(fxRecs, c, cam.combined, yl, yu, down, up, fade, a, columnColours);
            } else {
                for (int q = 0; q < c; q++) tape(backTris[fxPicture[q]], GL20.GL_TRIANGLES);
                tapeFlush(GL20.GL_TRIANGLES);
                for (int q = 0; q < c; q++) tape(backLines[fxPicture[q]], GL20.GL_LINES);
                tapeFlush(GL20.GL_LINES);
            }
            if (layered) laneFx.out(k, fxBox);
        }
    }

    /** Makes {@link #fxRecs} room for n records and the block {@link LaneMesh#columnsOf} fills after them. */
    private void fxRoom(int n) {
        int need = (n + LaneMesh.BLOCK) * LaneMesh.REC;
        if (fxRecs.length < need) fxRecs = java.util.Arrays.copyOf(fxRecs, 2 * need);
    }

    /**
     * Where lane i's column shows ({@link #column}, through its frame): its bounds on the screen into {@code box}
     * (left, bottom, right, top; pixels of a viewport w × h), the whole viewport when a corner of it is not in front
     * of the eye.
     *
     * @return false when none of it is in the viewport
     */
    private boolean laneBox(LaneLayout lay, int i, int n, float yl, float yu, float down, float up, float fade,
                            float w, float h, float[] box) {
        int m = column(lay, i, n, yl, yu, down, up, fade);
        float l = lay.columnLeft(i), r = l + lay.columnWidth(i);
        float y0 = cur[0], y1 = cur[2 * (m - 1)];
        float[] v = cam.combined.val, at = cornerAt;
        float x0 = Float.POSITIVE_INFINITY, x1 = Float.NEGATIVE_INFINITY;
        float b0 = Float.POSITIVE_INFINITY, b1 = Float.NEGATIVE_INFINITY;
        frame(laneFrame(i));
        for (int c = 0; c < 8; c++) {
            corner((c & 1) == 0 ? l : r, (c & 2) == 0 ? y0 : y1, (c & 4) == 0 ? front : back, at, 0);
            float x = at[0], y = at[1], z = at[2];
            float cw = v[Matrix4.M30] * x + v[Matrix4.M31] * y + v[Matrix4.M32] * z + v[Matrix4.M33];
            if (!(cw > 1e-6f)) { // behind the eye: anywhere
                x0 = b0 = Float.NEGATIVE_INFINITY;
                x1 = b1 = Float.POSITIVE_INFINITY;
                break;
            }
            float px = (v[Matrix4.M00] * x + v[Matrix4.M01] * y + v[Matrix4.M02] * z + v[Matrix4.M03]) / cw;
            float py = (v[Matrix4.M10] * x + v[Matrix4.M11] * y + v[Matrix4.M12] * z + v[Matrix4.M13]) / cw;
            x0 = Math.min(x0, px);
            x1 = Math.max(x1, px);
            b0 = Math.min(b0, py);
            b1 = Math.max(b1, py);
        }
        frame(-1);
        box[0] = Math.max(0f, (x0 + 1f) * 0.5f * w);
        box[2] = Math.min(w, (x1 + 1f) * 0.5f * w);
        box[1] = Math.max(0f, (b0 + 1f) * 0.5f * h);
        box[3] = Math.min(h, (b1 + 1f) * 0.5f * h);
        return box[0] < box[2] && box[1] < box[3];
    }

    /** The lanes' columns made and drawn on the CPU, each kept while its lane stays as it is. */
    private void cpuBack(GameEngine e, LaneLayout lay, float a, int n, float yl, float yu, float down, float up,
                         float fade, float ky) {
        keepBack(lay.count(), a, yl, yu, down, up, fade, ky);
        laneTrails(e, lay, a, n, yl, yu, down, up, fade, ky, false);
        int[] seen = seenLanes(lay);
        int drawn = 0;
        for (int q = 0, cnt = seen != null ? seenCount : 0; a > 0f && q < cnt; q++) {
            int i = seen[q];
            float w = lay.columnWidth(i);
            float op = lay.opacity(i) * a;
            if (!lay.active(i) || w <= 0f || op <= 0.002f || !laneSeen(i) || laneFx.alone(i)) continue;
            if (!backKept(lay, i, w)) makeBack(e, lay, i, laneFrame(i), -1, w, op, n, yl, yu, down, up, fade, ky);
            tape(backTris[i], GL20.GL_TRIANGLES);
            backDrawn[drawn++] = i;
        }
        tapeFlush(GL20.GL_TRIANGLES);
        begin(GL20.GL_LINES);
        for (int q = 0; q < drawn; q++) tape(backLines[backDrawn[q]], GL20.GL_LINES);
        tapeFlush(GL20.GL_LINES);
        laneAlone(e, lay, a, n, yl, yu, down, up, fade, ky, false);
        if (drawn > 0) column(lay, backDrawn[drawn - 1], n, yl, yu, down, up, fade); // as the last lane leaves them
        if (backHeld > BACK_HELD_MAX) dropBack(drawn);
    }

    /**
     * Readies the kept columns for {@code count} lanes and this frame's shared values: when one of those is not what
     * the kept ones were made with, bit for bit, every lane's is made again.
     */
    private void keepBack(int count, float a, float yl, float yu, float down, float up, float fade, float ky) {
        if (backTris.length < count) {
            backTris = java.util.Arrays.copyOf(backTris, count);
            backLines = java.util.Arrays.copyOf(backLines, count);
            backKey = java.util.Arrays.copyOf(backKey, count * BACK_KEY);
            backDrawn = new int[count];
        }
        float[] g = backNow;
        g[0] = a;
        g[1] = yl;
        g[2] = yu;
        g[3] = down;
        g[4] = up;
        g[5] = fade;
        g[6] = ky;
        g[7] = depth;
        g[8] = Theme.MINE.r;
        g[9] = Theme.MINE.g;
        g[10] = Theme.MINE.b;
        g[11] = Theme.MINE.a;
        boolean same = true;
        for (int j = 0; same && j < g.length; j++) {
            same = Float.floatToRawIntBits(g[j]) == Float.floatToRawIntBits(backAll[j]);
        }
        if (same) return;
        System.arraycopy(g, 0, backAll, 0, g.length);
        java.util.Arrays.fill(backTris, null);
        java.util.Arrays.fill(backLines, null);
        backHeld = 0;
    }

    /**
     * @return true when lane i's kept column was made from the values it has this frame (its width {@code w}, opacity,
     *         place, mine red, lines, depth, length, reaches and frame), bit for bit; else they are noted for the one
     *         {@link #makeBack} makes next
     */
    private boolean backKept(LaneLayout lay, int i, float w) {
        float[] k = keyNow;
        k[0] = w;
        k[1] = lay.opacity(i);
        k[2] = lay.columnLeft(i);
        k[3] = lay.mine(i);
        k[4] = lay.lift(i, Line.LOWER);
        k[5] = lay.lift(i, Line.UPPER);
        k[6] = lay.moveZ(i);
        k[7] = lay.length(i);
        k[8] = lay.reach(i);
        k[9] = lay.reachSky(i);
        int f = laneFrame(i);
        k[10] = f >= 0 ? 1f : 0f;
        if (f >= 0) System.arraycopy(frames, f * FRAME_FLOATS, k, 11, FRAME_FLOATS);
        else java.util.Arrays.fill(k, 11, BACK_KEY, 0f);
        int o = i * BACK_KEY;
        boolean same = backTris[i] != null;
        for (int j = 0; same && j < BACK_KEY; j++) {
            same = Float.floatToRawIntBits(k[j]) == Float.floatToRawIntBits(backKey[o + j]);
        }
        if (!same) System.arraycopy(k, 0, backKey, o, BACK_KEY);
        return same;
    }

    /**
     * Makes lane i's column, as {@link #drawBack} drew it lane by lane, into {@code backTris} and {@code backLines};
     * or, for an afterimage ({@code copy} ≥ 0, {@code lay} the lane as it was then, {@code f} its frame then), into
     * {@code copyTris} and {@code copyLines} at {@code copy}.
     */
    private void makeBack(GameEngine e, LaneLayout lay, int i, int f, int copy, float w, float op, int n, float yl,
                          float yu, float down, float up, float fade, float ky) {
        float l = lay.columnLeft(i);
        float r = l + w;
        int m = column(lay, i, f, n, yl, yu, down, up, fade);
        frame(f);
        tint(lay.mine(i));
        // Every vertex of a column is one of its four corners at a stop or at a line: each corner is placed (through
        // the lane's frame, as vertex() places a point) and each colour packed once, then written out as the shapes
        // renderer would hold them (Kelvin 2026-11-20, weaker devices: while the shock wave of My Soul Deep's ending
        // throws some 2 200 lanes about, each column is made again every frame, 56 vertices from 8 corners).
        int rows = m + Line.COUNT;
        float[] at = cornerAt;
        for (int j = 0; j < rows; j++) {
            float y = j < m ? cur[2 * j] : e.lineY(Line.of(j - m)) + lay.lift(i, Line.of(j - m)) * ky;
            corner(l, y, front, at, 12 * j + LF);
            corner(l, y, back, at, 12 * j + LB);
            corner(r, y, front, at, 12 * j + RF);
            corner(r, y, back, at, 12 * j + RB);
            if (j < m) {
                faceBits[j] = bits(face, FACE_A * op * cur[2 * j + 1]);
                edgeBits[j] = bits(edge, EDGE_A * op * cur[2 * j + 1]);
            }
        }
        float planeBits = bits(plane, PLANE_A * op), rimBits = bits(rim, op);
        // the faces, a quad's corners as A, B, C, D (drawn as the triangles A B C and A C D)
        int need = Math.max(4 * TAPE * (4 * (m - 1) + Line.COUNT), TAPE * (8 * (m - 1) + 6 * Line.COUNT));
        if (rec == null || rec.length < need) rec = new float[Math.max(1024, need)];
        recN = 0;
        for (int k = 0; k + 1 < m; k++) {
            int p = 12 * k, q = p + 12;
            float c0 = faceBits[k], c1 = faceBits[k + 1];
            quad(at, p + LF, c0, p + LB, c0, q + LB, c1, q + LF, c1); // left side
            quad(at, p + RF, c0, p + RB, c0, q + RB, c1, q + RF, c1); // right side
            quad(at, p + LB, c0, p + RB, c0, q + RB, c1, q + LB, c1); // back
            quad(at, p + LF, c0, p + RF, c0, q + RF, c1, q + LF, c1); // front
        }
        for (int li = 0; li < Line.COUNT; li++) {
            int p = 12 * (m + li);
            quad(at, p + LF, planeBits, p + RF, planeBits, p + RB, planeBits, p + LB, planeBits);
        }
        if (copy < 0) backTris[i] = keep(backTris[i]);
        else copyTris[copy] = held(copyTris[copy]);
        // the edges
        recN = 0;
        for (int k = 0; k + 1 < m; k++) {
            int p = 12 * k, q = p + 12;
            float c0 = edgeBits[k], c1 = edgeBits[k + 1];
            put(at, p + LF, c0);
            put(at, q + LF, c1);
            put(at, p + RF, c0);
            put(at, q + RF, c1);
            put(at, p + LB, c0);
            put(at, q + LB, c1);
            put(at, p + RB, c0);
            put(at, q + RB, c1);
        }
        for (int li = 0; li < Line.COUNT; li++) {
            int p = 12 * (m + li);
            put(at, p + LB, rimBits);
            put(at, p + RB, rimBits);
            put(at, p + LF, rimBits);
            put(at, p + LB, rimBits);
            put(at, p + RF, rimBits);
            put(at, p + RB, rimBits);
        }
        if (copy < 0) backLines[i] = keep(backLines[i]);
        else copyLines[copy] = held(copyLines[copy]);
        frame(-1);
    }

    /** Where a column's corners lie in a row of {@link #cornerAt}: left or right, front or back. */
    private static final int LF = 0, LB = 3, RF = 6, RB = 9;
    /** The corners of the column being made ({@link #makeBack}): a row of four for each stop, then for each line. */
    private final float[] cornerAt = new float[12 * (2 * FADE_SEGMENTS + 2 + Line.COUNT)];
    /** The packed colours of its faces and of its edges at each stop. */
    private final float[] faceBits = new float[2 * FADE_SEGMENTS + 2], edgeBits = new float[2 * FADE_SEGMENTS + 2];

    /** Writes (x, y, z), through the frame {@link #vertex} would put it through, to {@code out[o..o+2]}. */
    private void corner(float x, float y, float z, float[] out, int o) {
        if (curFrame >= 0) {
            int f = curFrame * FRAME_FLOATS;
            float fx = frames[f] * x + frames[f + 1] * y + frames[f + 2] * z + frames[f + 9];
            float fy = frames[f + 3] * x + frames[f + 4] * y + frames[f + 5] * z + frames[f + 10];
            z = frames[f + 6] * x + frames[f + 7] * y + frames[f + 8] * z + frames[f + 11];
            x = fx;
            y = fy;
        }
        out[o] = x;
        out[o + 1] = y;
        out[o + 2] = z;
    }

    /** @return colour c at opacity a as {@link #vertex} packs it */
    private static float bits(Color c, float a) {
        return Color.toFloatBits(c.r, c.g, c.b, MathUtils.clamp(a, 0f, 1f));
    }

    /** Records the corner at {@code at[p..p+2]} in the packed colour c ({@link #rec}). */
    private void put(float[] at, int p, float c) {
        float[] o = rec;
        int k = recN;
        o[k] = at[p];
        o[k + 1] = at[p + 1];
        o[k + 2] = at[p + 2];
        o[k + 3] = c;
        recN = k + TAPE;
    }

    /** Records a quad: the corners at a, b, c and d of {@code at}, each in its packed colour. */
    private void quad(float[] at, int a, float ca, int b, float cb, int c, float cc, int d, float cd) {
        put(at, a, ca);
        put(at, b, cb);
        put(at, c, cc);
        put(at, d, cd);
    }

    /** @return the {@link #recN} floats recorded, in {@code old} when it is that long, else in an array of their own */
    private float[] keep(float[] old) {
        if (old != null) backHeld -= old.length;
        backHeld += recN;
        return held(old);
    }

    /** {@link #keep} for an afterimage's column, which is not counted in {@link #backHeld}. */
    private float[] held(float[] old) {
        float[] out = old != null && old.length == recN ? old : new float[recN];
        System.arraycopy(rec, 0, out, 0, recN);
        return out;
    }

    /** Lets go of the kept columns of the lanes not drawn this frame (the first {@code drawn} of {@code backDrawn}). */
    private void dropBack(int drawn) {
        backHeld = 0;
        int q = 0; // backDrawn is in the lanes' order
        for (int i = 0; i < backTris.length; i++) {
            if (q < drawn && backDrawn[q] == i) {
                backHeld += backTris[i].length + backLines[i].length;
                q++;
            } else {
                backTris[i] = null;
                backLines[i] = null;
            }
        }
    }

    /** Adds a kept lane's vertices to the tape, drawing it when full (whole quads or lines at a time). */
    private void tape(float[] src, int type) {
        if (tapeQuads == null) {
            VertexAttribute[] as = {new VertexAttribute(Usage.Position, 3, ShaderProgram.POSITION_ATTRIBUTE),
                new VertexAttribute(Usage.ColorPacked, 4, ShaderProgram.COLOR_ATTRIBUTE)};
            tapeQuads = new Mesh(false, TAPE_VERTICES, 6 * TAPE_QUADS, as);
            tapeLines = new Mesh(false, TAPE_VERTICES, 0, as);
            short[] indices = new short[6 * TAPE_QUADS];
            for (int k = 0, j = 0; k < indices.length; k += 6, j += 4) {
                indices[k] = (short) j;
                indices[k + 1] = (short) (j + 1);
                indices[k + 2] = (short) (j + 2);
                indices[k + 3] = (short) j;
                indices[k + 4] = (short) (j + 2);
                indices[k + 5] = (short) (j + 3);
            }
            tapeQuads.setIndices(indices);
            tapeBuf = new float[TAPE_VERTICES * TAPE];
        }
        int per = (type == GL20.GL_LINES ? 2 : 4) * TAPE;
        for (int at = 0; at < src.length; ) {
            int room = (tapeBuf.length - tapeN) / per * per;
            if (room == 0) {
                tapeFlush(type);
                continue;
            }
            int k = Math.min(room, src.length - at);
            System.arraycopy(src, at, tapeBuf, tapeN, k);
            tapeN += k;
            at += k;
        }
    }

    /** Draws the tape as the shapes renderer draws its vertices: its shader, the camera's projection. */
    private void tapeFlush(int type) {
        if (tapeN == 0) return;
        ShaderProgram shader = shapes.getShader();
        shader.bind();
        shader.setUniformMatrix("u_projModelView", cam.combined);
        if (type == GL20.GL_LINES) {
            tapeLines.setVertices(tapeBuf, 0, tapeN);
            tapeLines.render(shader, type);
        } else {
            tapeQuads.setVertices(tapeBuf, 0, tapeN);
            tapeQuads.render(shader, type, 0, tapeN / (4 * TAPE) * 6);
        }
        tapeN = 0;
    }

    /**
     * Lane i's column this frame (Kelvin 2026-11-07 22:54, 11-08 23:10): its stops ({@link #cur}: the shared {@code n}
     * of {@link #stops}, or its own when its lines lie apart from the chart's ({@link LaneLayout#lift}) or its reach is
     * scaled) and its front's depth ({@link #front}, view units: 0 the columns' front, negative inward; 0 for a lane
     * with a frame of its own, {@link #ownFrame}, which puts it back).
     *
     * @return the number of stops
     */
    private int column(LaneLayout lay, int i, int n, float yl, float yu, float down, float up, float fade) {
        return column(lay, i, laneFrame(i), n, yl, yu, down, up, fade);
    }

    /** {@link #column} for lane i of {@code lay} drawn through frame f (−1: none). */
    private int column(LaneLayout lay, int i, int f, int n, float yl, float yu, float down, float up, float fade) {
        float lg = lay.lift(i, Line.LOWER) * Field.ky();
        float ls = lay.lift(i, Line.UPPER) * Field.ky();
        front = f >= 0 ? 0f : frontOf(lay, i);
        back = front - thick(lay.length(i));
        float k = lay.reach(i);
        float ks = lay.reachSky(i); // a v7 lane's own past its sky face (Kelvin 2026-11-09 18:44)
        if (lg == 0f && ls == 0f && k == 1f && ks == 1f) {
            cur = stops;
            return n;
        }
        cur = laneStops;
        float a = yl + lg;
        float b = yu + ls;
        return columnStops(Math.min(a, b), Math.max(a, b), down * k, up * ks, fade, laneStops);
    }

    /**
     * Works out {@link #laneSeen} for this frame (Kelvin 2026-11-10 01:34 「想尽一切办法让弱一点的手机/平板也能正常游玩」;
     * My Soul Deep's graveyard has 1079 lanes): a lane is left out when its column, grown by its field picture's reach
     * (the zone round each of its lines, the column glow, {@link #CULL_MARGIN}), lies wholly outside the camera's view.
     */
    private void cull(LaneLayout lay, int n, float yl, float yu, float down, float up, float fade) {
        laneSeenCount = lay.count();
        if (laneSeen.length < laneSeenCount) laneSeen = new byte[laneSeenCount];
        java.util.Arrays.fill(laneSeen, 0, laneSeenCount, (byte) 0);
        if (scaleAt.length < laneSeenCount) { // before the hands ask for the lanes' (laneScale)
            scaleAt = new int[laneSeenCount];
            laneScales = new float[laneSeenCount];
        }
        cullLay = lay;
        cullN = n;
        cullYl = yl;
        cullYu = yu;
        cullDown = down;
        cullUp = up;
        cullFade = fade;
        System.arraycopy(cam.combined.val, 0, cullM, 0, 16);
        front = 0f;
        seenMade = false;
        cullStamp++;
        float[] m = cullM;
        for (int r = 0; r < 3; r++) { // clip x, y and z each between −w and w
            for (int c = 0; c < 4; c++) {
                float w = m[3 + 4 * c], v = m[r + 4 * c];
                cullSides[8 * r + c] = w + v;
                cullSides[8 * r + 4 + c] = w - v;
            }
        }
        float across = (float) Math.sqrt(m[Matrix4.M00] * m[Matrix4.M00] + m[Matrix4.M01] * m[Matrix4.M01]
            + m[Matrix4.M02] * m[Matrix4.M02]);
        float up2 = (float) Math.sqrt(m[Matrix4.M10] * m[Matrix4.M10] + m[Matrix4.M11] * m[Matrix4.M11]
            + m[Matrix4.M12] * m[Matrix4.M12]);
        scaleW = (float) Math.sqrt(m[Matrix4.M30] * m[Matrix4.M30] + m[Matrix4.M31] * m[Matrix4.M31]
            + m[Matrix4.M32] * m[Matrix4.M32]);
        scaleK = Math.max(0.5f * Gdx.graphics.getBackBufferWidth() * (across + scaleW),
            0.5f * Gdx.graphics.getBackBufferHeight() * (up2 + scaleW));
    }

    /**
     * @return at most how many screen pixels one unit of lane i's flat picture covers this frame: a bound, as if it
     *         faced the eye at its nearest point, from the camera's projection {@link #cull} saw (a point's pixels
     *         move by no more than the projection's rows allow for a step of one unit, the nearer the more); +∞ when
     *         that cannot be told (no lane culled, another layout, the lane at or behind the eye). The field leaves
     *         out the pieces of a lane too thin to show at that size (Kelvin 2026-11-20 「允许，肉眼看不出就行」: most of
     *         My Soul Deep's lanes in view are a few pixels across, their separators hundredths of a pixel).
     */
    public float laneScale(LaneLayout lay, int i) {
        if (i < 0 || i >= laneSeenCount || lay != cullLay) return Float.POSITIVE_INFINITY;
        if (scaleAt.length < laneSeenCount) {
            scaleAt = new int[laneSeenCount];
            laneScales = new float[laneSeenCount];
        }
        if (scaleAt[i] == cullStamp) return laneScales[i];
        int f = laneFrame(i);
        float ky = Field.ky();
        float w = lay.columnWidth(i);
        float x = lay.columnLeft(i) + 0.5f * w;
        float k = f >= 0 ? Math.abs(frameK[f]) : 1f;
        // the eye's distance (clip w) to the nearer end of its middle line, less what its width and depth may bring
        float near = Math.min(clipW(f, x, cullYl + lay.lift(i, Line.LOWER) * ky),
            clipW(f, x, cullYu + lay.lift(i, Line.UPPER) * ky))
            - scaleW * k * (0.5f * w + Math.abs(thick(lay.length(i))));
        float s = near > 1e-4f ? k * scaleK / near : Float.POSITIVE_INFINITY;
        if (!(s >= 0f)) s = Float.POSITIVE_INFINITY;
        scaleAt[i] = cullStamp;
        laneScales[i] = s;
        return s;
    }

    /** @return the clip w of point (x, y) of frame f's flat picture in the projection {@link #cull} saw */
    private float clipW(int f, float x, float y) {
        float px = x, py = y, pz = 0f;
        if (f >= 0) { // as framePoint, with nothing shared to work in: the hands ask too
            int o = f * FRAME_FLOATS;
            px = frames[o] * x + frames[o + 1] * y + frames[o + 2] * 0f + frames[o + 9];
            py = frames[o + 3] * x + frames[o + 4] * y + frames[o + 5] * 0f + frames[o + 10];
            pz = frames[o + 6] * x + frames[o + 7] * y + frames[o + 8] * 0f + frames[o + 11];
        }
        float[] m = cullM;
        return m[Matrix4.M30] * px + m[Matrix4.M31] * py + m[Matrix4.M32] * pz + m[Matrix4.M33];
    }

    /**
     * @return the lanes that may draw something of their own this frame, in order ({@link #seenCount} of them): active,
     *         with a width, not wholly transparent and in the view ({@link #laneSeen}); null while no lane is culled
     *         or {@code lay} is not the layout {@link #cull} saw. The field's loops go over these instead of every
     *         lane (Kelvin 2026-11-20, weaker devices: a fifth of My Soul Deep's 7 693 lanes at most); each still
     *         checks what it checked before.
     */
    public int[] seenLanes(LaneLayout lay) {
        if (laneSeenCount == 0 || lay != cullLay || lay.count() != laneSeenCount) return null;
        if (seenMade && Float.floatToRawIntBits(seenBeat) == Float.floatToRawIntBits(lay.beat())) return seenList;
        if (seenList.length < laneSeenCount) {
            seenList = new int[laneSeenCount];
            seenPick = new boolean[laneSeenCount];
        }
        // whether each is listed is its own to work out: by the hands, the list then made in order
        if (laneSeenCount >= BACK_WIDE) Crew.shared().run(seenJob, laneSeenCount, BACK_BLOCK);
        else seenJob.run(0, laneSeenCount, 0);
        int n = 0;
        for (int i = 0; i < laneSeenCount; i++) {
            if (seenPick[i]) seenList[n++] = i;
        }
        seenCount = n;
        seenMade = true;
        seenBeat = lay.beat();
        return seenList;
    }

    /** {@link #seenLanes}' question for a block of lanes, each lane's answer into {@link #seenPick}. */
    private final Crew.Job seenJob = new Crew.Job() {
        @Override
        public void run(int from, int to, int hand) {
            LaneLayout lay = cullLay;
            boolean[] pick = seenPick;
            for (int i = from; i < to; i++) {
                pick[i] = lay.active(i) && !(lay.columnWidth(i) <= 0f)
                    && !(lay.opacity(i) == 0f && lay.lineOpacity(i) == 0f) && laneSeen(i);
            }
        }
    };

    /** @return how many lanes {@link #seenLanes} lists */
    public int seenCount() {
        return seenCount;
    }

    /**
     * @return whether lane i's column, grown by its field picture's reach, may show in the view {@link #cull} was
     *         called in. Worked out when a lane is first asked about ({@link #laneSeen}): a lane that draws nothing
     *         (hidden, no width) is never asked (Kelvin 2026-11-20, weaker devices: of My Soul Deep's 7 692 lanes a
     *         quarter show at most).
     */
    private boolean seen(int i) {
        LaneLayout lay = cullLay;
        float w = lay.columnWidth(i);
        if (!(w > 0f)) return true;
        float ky = Field.ky();
        float reach = Math.max(Field.zoneHalf(), FieldRenderer.COLUMN_H) + CULL_MARGIN;
        int f = laneFrame(i);
        float lg = lay.lift(i, Line.LOWER) * ky;
        float ls = lay.lift(i, Line.UPPER) * ky;
        float gl = cullYl + lg;
        float gu = cullYu + ls;
        float lo = Math.min(gl, gu), hi = Math.max(gl, gu);
        float y0 = lo - reach;
        float y1 = hi + reach;
        // its column's two ends, as its first and last stop are ({@link #column}; the stops between are not needed)
        float k = lay.reach(i), ks = lay.reachSky(i);
        if (lg == 0f && ls == 0f && k == 1f && ks == 1f) {
            if (cullN > 0) {
                y0 = Math.min(y0, stops[0]);
                y1 = Math.max(y1, stops[2 * cullN - 2]);
            }
        } else {
            float below = cullDown * k, above = cullUp * ks;
            float fb = Math.min(cullFade, below), fa = Math.min(cullFade, above);
            float bottom = lo - below, top = hi + above;
            y0 = Math.min(y0, fb > 0f ? bottom : bottom + fb);
            y1 = Math.max(y1, fa > 0f ? top - fa + fa : top - fa);
        }
        float zf = f >= 0 ? 0f : frontOf(lay, i);
        float zb = zf - thick(lay.length(i));
        float l = lay.columnLeft(i);
        return boxSeen(f, l - CULL_MARGIN, l + w + CULL_MARGIN, y0 - CULL_MARGIN, y1 + CULL_MARGIN,
            Math.min(zb, zf), Math.max(zb, zf));
    }

    /**
     * @return false when lane i's column and its field picture lie wholly outside the camera's view this frame
     *         ({@link #cull}, worked out in {@link #drawBack}): nothing of them would reach the screen
     */
    public boolean laneSeen(int i) {
        if (i < 0 || i >= laneSeenCount) return true;
        byte s = laneSeen[i];
        if (s == 0) laneSeen[i] = s = seen(i) ? (byte) 1 : (byte) 2;
        return s == 1;
    }

    /**
     * @return false when the box [x0, x1] × [y0, y1] × [z0, z1] of frame f (−1: none) lies wholly past one side of the
     *         camera's view (all its corners outside the same clip plane), true when it may show
     */
    private boolean boxSeen(int f, float x0, float x1, float y0, float y1, float z0, float z1) {
        // the box's middle and, for each side of the view, how far towards the inside its corners reach from there:
        // all eight corners are past a side when the middle is further past it than that (as testing each corner)
        float hx = 0.5f * Math.abs(x1 - x0), hy = 0.5f * Math.abs(y1 - y0), hz = 0.5f * Math.abs(z1 - z0);
        float px = 0.5f * (x0 + x1), py = 0.5f * (y0 + y1), pz = 0.5f * (z0 + z1);
        if (f >= 0) { // as framePoint, with nothing shared to work in: the hands ask too
            int q = f * FRAME_FLOATS;
            float x = px, y = py, z = pz;
            px = frames[q] * x + frames[q + 1] * y + frames[q + 2] * z + frames[q + 9];
            py = frames[q + 3] * x + frames[q + 4] * y + frames[q + 5] * z + frames[q + 10];
            pz = frames[q + 6] * x + frames[q + 7] * y + frames[q + 8] * z + frames[q + 11];
        }
        // a side the middle is inside of cannot have every corner past it: the reach is worked out for the others
        float[] s = cullSides;
        if (f < 0) {
            for (int k = 0; k < 24; k += 4) {
                float a = s[k], b = s[k + 1], c = s[k + 2];
                float d = a * px + b * py + c * pz + s[k + 3];
                if (d >= 0f) continue;
                float r = hx * Math.abs(a) + hy * Math.abs(b) + hz * Math.abs(c);
                if (d + r < 0f) return false;
            }
            return true;
        }
        float[] m = frames;
        int o = f * FRAME_FLOATS;
        for (int k = 0; k < 24; k += 4) {
            float a = s[k], b = s[k + 1], c = s[k + 2];
            float d = a * px + b * py + c * pz + s[k + 3];
            if (d >= 0f) continue;
            float r = hx * Math.abs(a * m[o] + b * m[o + 3] + c * m[o + 6])
                + hy * Math.abs(a * m[o + 1] + b * m[o + 4] + c * m[o + 7])
                + hz * Math.abs(a * m[o + 2] + b * m[o + 5] + c * m[o + 8]);
            if (d + r < 0f) return false;
        }
        return true;
    }

    /**
     * @return how deep a column {@code len} reference units long is drawn this frame, view units (its base's length,
     *         Kelvin 2026-11-09 05:00; {@link #depth} for the default 240)
     */
    private float thick(float len) {
        return len == LaneLayout.DEFAULT_LENGTH ? depth : len * depth / DEPTH;
    }

    /**
     * @return the depth of lane i's column's front this frame, view units (0 unless its origin is moved in depth or
     *         its base is not 240 long)
     */
    private float frontOf(LaneLayout lay, int i) {
        float z = lay.moveZ(i);
        return z != 0f ? -z * depth / DEPTH : 0f;
    }

    /**
     * Fills {@code out} with (y, opacity) stops up a column, bottom first: from {@code below} under the ground line
     * {@code lo} to {@code above} over the sky line {@code hi}, solid between and fading out (smoothstep) over the
     * last {@code fade} of each reach; a reach of 0 ends the column solid at its line.
     *
     * @return the number of stops (pairs) written
     */
    static int columnStops(float lo, float hi, float below, float above, float fade, float[] out) {
        int n = 0;
        float fb = Math.min(fade, below);
        float fa = Math.min(fade, above);
        float bottom = lo - below;
        float top = hi + above;
        for (int k = 0; fb > 0f && k < FADE_SEGMENTS; k++) {
            float t = k / (float) FADE_SEGMENTS;
            out[n++] = bottom + fb * t;
            out[n++] = t * t * (3f - 2f * t);
        }
        out[n++] = bottom + fb;
        out[n++] = 1f;
        out[n++] = top - fa;
        out[n++] = 1f;
        for (int k = 1; fa > 0f && k <= FADE_SEGMENTS; k++) {
            float t = k / (float) FADE_SEGMENTS;
            out[n++] = top - fa + fa * t;
            out[n++] = 1f - t * t * (3f - 2f * t);
        }
        return n / 2;
    }

    /**
     * Records the box behind a key's front ({@link NoteRenderer#collectBoxes}): the rectangle {@code w} wide and
     * {@code len} long from the leading-edge centre (x, y) turned by {@code rot} degrees, in colour c at {@code a}.
     */
    void box(float x, float y, float w, float len, float rot, Color c, float a) {
        box(x, y, w, len, rot, c, a, null, 0f, 0f);
    }

    /**
     * {@link #box(float, float, float, float, float, Color, float)} with a sync frame (Kelvin 2026-11-07 19:37): the
     * edges of its back and along its depth glow in {@code frame} (null: none) like the flat picture's frame round its
     * front, a solid band at {@code bandA} in a soft halo at {@code haloA}: a thinner line ({@link #FRAME_LINE}).
     */
    void box(float x, float y, float w, float len, float rot, Color c, float a, Color frame, float bandA,
             float haloA) {
        int style = nextStyle;
        nextStyle = BOX_PLAIN;
        if (!(a > 0.002f) || !(w > 0f) || !(len > 0f)) return;
        int k = boxCount * BOX_FLOATS;
        if (boxes.length < k + BOX_FLOATS) {
            boxes = java.util.Arrays.copyOf(boxes, Math.max(10 * BOX_FLOATS, 2 * (k + BOX_FLOATS)));
        }
        boxes[k] = x;
        boxes[k + 1] = y;
        boxes[k + 2] = w;
        boxes[k + 3] = len;
        boxes[k + 4] = rot;
        boxes[k + 5] = c.r;
        boxes[k + 6] = c.g;
        boxes[k + 7] = c.b;
        boxes[k + 8] = a;
        boolean lit = frame != null && (bandA > 0.002f || haloA > 0.002f);
        boxes[k + 9] = lit ? frame.r : 0f;
        boxes[k + 10] = lit ? frame.g : 0f;
        boxes[k + 11] = lit ? frame.b : 0f;
        boxes[k + 12] = lit ? bandA : 0f;
        boxes[k + 13] = lit ? haloA : 0f;
        boxes[k + 14] = turnZ;
        boxes[k + 15] = turnX;
        boxes[k + 16] = turnY;
        boxes[k + 17] = turnPivot;
        boxes[k + 18] = curFrame;
        boxes[k + 19] = turnLen;
        boxes[k + 20] = style;
        if (lit) framed++;
        boxCount++;
    }

    /** Sets the style of the next box recorded ({@link #BOX_PLAIN}, {@link #BOX_MINE}); after it, plain again. */
    void style(int s) {
        nextStyle = s;
    }

    /**
     * Sets the pose of the boxes recorded next (a key's 3D motion, Kelvin 2026-11-07 22:54): its front {@code z} deeper
     * than the front plane (reference units), turned {@code rx} degrees about the key's across axis and {@code ry}
     * about its along axis, both through the point {@code pivot} (world units) along it from the leading edge on its
     * front, before its turn {@code rot}, {@code len} reference units deep (its column's base's length, Kelvin
     * 2026-11-09 05:00). All 0 (and 240) is the box as before.
     */
    void turn(float z, float rx, float ry, float pivot, float len) {
        turnLen = thick(len);
        turnZ = -z * depth / DEPTH;
        turnX = rx;
        turnY = ry;
        turnPivot = pivot;
    }

    /** Fills {@link #p3} with box k's corners in 3D: the front's four (counter-clockwise when unturned), the back's. */
    private void corners(int k) {
        corners(k, 0f, boxes[k + 3]);
    }

    /** {@link #corners(int)} of the part of box k from {@code y0} to {@code y1} along it (a DRAG's plate). */
    private void corners(int k, float y0, float y1) {
        float hw = boxes[k + 2] * 0.5f;
        for (int c = 0; c < 8; c++) {
            int f = c & 3;
            boxPoint(k, f == 0 || f == 3 ? -hw : hw, f < 2 ? y0 : y1, c < 4 ? 0f : -boxes[k + 19], p3, 3 * c);
        }
    }

    /**
     * Records a TIDE head ({@link NoteRenderer#collectBoxes}): over {@code [x0, x1]} at y on {@code line} it lies on
     * that line's mother planes as a sheet as deep as the columns (Kelvin 2026-11-07 06:35: one piece over each column
     * it spans, at that column's line and depth, through a turned lane's frame), in colour c at {@code a}; its wave or
     * pearl thread is the sheet's front edge in the flat picture. A turned TIDE is turned by {@code deg} about (px, py)
     * as it is drawn. {@code lane}: {@link #SHEET_ACROSS}, one lane's whole column (Kelvin 2026-11-09 00:01), or
     * {@link #SHEET_SEA}: one piece over [x0, x1] and depths [d0, d1] through {@code frame} (on a sea).
     */
    void sheet(float x0, float x1, float y, Color c, float a, float deg, float px, float py, Line line, int lane,
               float d0, float d1, int frame) {
        if (!(a > 0.002f) || !(x1 > x0)) return;
        int k = sheetCount * SHEET_FLOATS;
        if (sheets.length < k + SHEET_FLOATS) sheets = java.util.Arrays.copyOf(sheets, 2 * (k + SHEET_FLOATS));
        sheets[k] = x0;
        sheets[k + 1] = x1;
        sheets[k + 2] = y;
        sheets[k + 3] = c.r;
        sheets[k + 4] = c.g;
        sheets[k + 5] = c.b;
        sheets[k + 6] = a;
        sheets[k + 7] = deg;
        sheets[k + 8] = px;
        sheets[k + 9] = py;
        sheets[k + 10] = line.ordinal();
        sheets[k + 11] = d0;
        sheets[k + 12] = d1;
        sheets[k + 13] = frame;
        sheets[k + 14] = lane;
        sheetCount++;
    }

    /**
     * Draws the recorded TIDE sheets (one piece a column on gapped lanes), then the key boxes' sides and backs (only
     * the faces turned to the camera), times {@code alpha}.
     */
    void drawBoxes(LaneLayout lay, float alpha, float seconds) {
        if (depth > 0f) drawLandings(lay, alpha, seconds);
        landCount = 0;
        if (sheetCount > 0 && depth > 0f) {
            begin(GL20.GL_TRIANGLES);
            boolean gapped = lay.separate();
            // a base of its own length (Kelvin 2026-11-09 05:00): a piece over each column, as deep as it
            for (int i = 0; !gapped && lay.moving() && i < lay.count(); i++) {
                gapped = lay.length(i) != LaneLayout.DEFAULT_LENGTH;
            }
            float ky = Field.ky();
            for (int s = 0; s < sheetCount; s++) {
                int k = s * SHEET_FLOATS;
                tmp.set(sheets[k + 3], sheets[k + 4], sheets[k + 5], 1f);
                float a = SHEET_A * sheets[k + 6] * alpha;
                Line line = Line.of((int) sheets[k + 10]);
                int lane = (int) sheets[k + 14];
                boolean each = gapped || lane >= 0;
                for (int i = 0; i < (lane == SHEET_SEA ? 1 : each ? lay.count() : 1); i++) {
                    float l = sheets[k];
                    float r = sheets[k + 1];
                    float y = sheets[k + 2];
                    float d0 = 0f;
                    float d1 = DEPTH;
                    if (lane == SHEET_SEA) { // on a sea: its depths, through its frame
                        d0 = sheets[k + 11];
                        d1 = sheets[k + 12];
                        frame((int) sheets[k + 13]);
                    } else if (each) {
                        if (lane >= 0 && i != lane || !lay.active(i) || lay.columnWidth(i) <= 0f) continue;
                        float cl = lay.columnLeft(i);
                        float cr = cl + lay.columnWidth(i);
                        l = lane >= 0 ? cl : Math.max(l, cl);
                        r = lane >= 0 ? cr : Math.min(r, cr);
                        if (r <= l) continue;
                        y += lay.lift(i, line) * ky;   // its column's line
                        int f = laneFrame(i);
                        d1 = lay.length(i);            // its base's length
                        if (f >= 0) {
                            frame(f);
                        } else {
                            d0 += lay.moveZ(i);         // at its column's depth
                            d1 += lay.moveZ(i);
                        }
                    }
                    // each piece heaves on its own x and depth (16:16 「海浪也这么处理」)
                    heaveSheet(l, 0.5f * (d0 + d1), y, 0f, 0f, sheets[k + 7], sheets[k + 8], sheets[k + 9],
                        seconds, false);
                    if (line == Line.UPPER) pearlSheet(l, r, d0, d1, tmp, a);
                    else heaving(l, r, d0, d1, tmp, a, false, false);
                    frame(-1);
                }
            }
            end();
        }
        sheetCount = 0;
        if (boxCount == 0 || depth <= 0f) return;
        Gdx.gl.glEnable(GL20.GL_CULL_FACE);
        Gdx.gl.glCullFace(GL20.GL_BACK);
        begin(GL20.GL_TRIANGLES);
        float off = NoteShapes.stripeOffset(seconds); // a LANE MINE column's stripes, as its front's
        int drags = 0;
        BoxMesh gpu = boxMesh(); // the faces go to the GPU whole where it can take them, in the boxes' order
        awayW = 0.5 * Gdx.graphics.getBackBufferWidth();
        awayH = 0.5 * Gdx.graphics.getBackBufferHeight();
        for (int b = 0; b < boxCount; b++) {
            int k = b * BOX_FLOATS;
            float a = KEY_A * boxes[k + 8] * alpha;
            boolean mine = boxes[k + 20] == BOX_MINE;
            boolean column = boxes[k + 20] == BOX_COLUMN;
            boolean drag = boxes[k + 20] == BOX_DRAG;
            boolean sky = boxes[k + 20] == BOX_SKY;
            float hw = 0.5f * boxes[k + 2];
            float len = boxes[k + 3];
            float d = boxes[k + 19];
            if (drag) { // its glass plate: the flat bar's share of its length, see-through
                float half = 0.5f * NoteRenderer.DRAG_BAR * len;
                corners(k, 0.5f * len - half, 0.5f * len + half);
                a = DRAG_GLASS_A * boxes[k + 8] * alpha;
                drags++;
            } else {
                corners(k);
            }
            if (!cornersSeen(0f)) continue; // wholly out of the view: nothing of it reaches the screen
            for (int c = 0; c < 4; c++) {
                int n = (c + 1) % 4;
                // a face turned away is culled: not made at all (a red lane's hundreds of mines, six faces each)
                if (mine || column ? away(c, c + 4, n) : away(c, c + 4, n + 4) && away(c, n + 4, n)) continue;
                // outward normal (back − front) × (next − this); lit from above, a little from the left
                float ex = p3[3 * n] - p3[3 * c];
                float ey = p3[3 * n + 1] - p3[3 * c + 1];
                float ez = p3[3 * n + 2] - p3[3 * c + 2];
                float dx = p3[3 * c + 12] - p3[3 * c];
                float dy = p3[3 * c + 13] - p3[3 * c + 1];
                float dz = p3[3 * c + 14] - p3[3 * c + 2];
                float nx = dy * ez - dz * ey;
                float ny = dz * ex - dx * ez;
                float nl = (float) Math.sqrt(nx * nx + ny * ny + (dx * ey - dy * ex) * (dx * ey - dy * ex));
                float lit = nl > 0f ? (nx * -0.3f + ny * 0.95f) / nl : 0f;
                float shade = 0.55f + 0.45f * Math.max(0f, lit);
                if (sky) shade = skyShade(shade, c, n, c + 4, n + 4, nx, ny, dx * ey - dy * ex);
                float ca = boxes[k + 8] * alpha;
                if (column && c == 1) { // round the column from the front's right edge
                    if (gpu != null) gpu.column(p3, 1, 5, 2, hw, hw + d, 0f, len, shade, ca, off, cam.combined);
                    else columnFace(1, 5, 2, hw, hw + d, 0f, len, shade, ca, off);
                } else if (column && c == 3) { // and from its left edge the other way
                    if (gpu != null) gpu.column(p3, 3, 7, 0, -hw, -hw - d, len, 0f, shade, ca, off, cam.combined);
                    else columnFace(3, 7, 0, -hw, -hw - d, len, 0f, shade, ca, off);
                } else if (mine || column) {
                    if (gpu != null) gpu.mine(p3, c, c + 4, n, shade, a, MINE_RIM, cam.combined);
                    else mineFace(c, c + 4, n, shade, a);
                }
                if (mine || column) continue;
                tint(k, shade);
                if (drag) glass(shade);
                if (gpu != null) {
                    gpu.plain(p3, c, c + 4, n + 4, n, tmp, a, cam.combined);
                    continue;
                }
                corner(c, a);
                corner(c + 4, a);
                corner(n + 4, a);
                corner(c, a);
                corner(n + 4, a);
                corner(n, a);
            }
            if (column) {
                float ca = boxes[k + 8] * alpha;
                if (away(7, 6, 4)) continue;
                if (gpu != null) gpu.column(p3, 7, 6, 4, 3f * hw + d, hw + d, len, 0f, 0.45f, ca, off, cam.combined);
                else columnFace(7, 6, 4, 3f * hw + d, hw + d, len, 0f, 0.45f, ca, off);
                continue;
            }
            if (mine) {
                float fa = boxes[k + 8] * alpha; // its front, as the flat picture's
                if (gpu != null) {
                    if (!away(7, 6, 4)) gpu.mine(p3, 7, 6, 4, 0.45f, a, MINE_RIM, cam.combined);
                    if (!away(0, 1, 3)) gpu.mine(p3, 0, 1, 3, 1f, fa, MINE_RIM, cam.combined);
                    continue;
                }
                if (!away(7, 6, 4)) mineFace(7, 6, 4, 0.45f, a);
                if (!away(0, 1, 3)) mineFace(0, 1, 3, 1f, fa);
                continue;
            }
            if (away(7, 6, 5) && away(7, 5, 4)) continue;
            float back = 0.45f;
            if (sky) back = skyShade(back, 4, 5, 6, 7, p3[12] - p3[0], p3[13] - p3[1], p3[14] - p3[2]);
            tint(k, back);
            if (drag) glass(0.45f);
            if (gpu != null) {
                gpu.plain(p3, 7, 6, 5, 4, tmp, a, cam.combined);
                continue;
            }
            corner(7, a);
            corner(6, a);
            corner(5, a);
            corner(7, a);
            corner(5, a);
            corner(4, a);
        }
        if (gpu != null) gpu.flush(cam.combined);
        end();
        Gdx.gl.glDisable(GL20.GL_CULL_FACE);
        if (drags > 0) drawDrags(alpha);
        if (framed > 0) drawFrames(alpha);
        boxCount = 0;
        framed = 0;
    }

    /**
     * @return the GPU's hand for the key boxes' faces ({@link BoxMesh}), ready to take them, or null where they are
     *     made here as before (no GLES 3.0, or its shader did not compile)
     */
    private BoxMesh boxMesh() {
        if (!BoxMesh.usable()) return null;
        if (boxFaces == null) boxFaces = new BoxMesh();
        return boxFaces.begin() ? boxFaces : null;
    }

    /**
     * @return the shader the shared batch draws the LANE MINE columns' stripes and studs through as a pattern
     *     ({@link MineStripes}), or null where they are cut out one by one as before (no GLES 3.0, or it did not
     *     compile)
     */
    ShaderProgram stripes() {
        if (!MineStripes.usable()) return null;
        if (mineStripes == null) mineStripes = new MineStripes();
        return mineStripes.program();
    }

    /**
     * Whether any of the box whose corners {@link #p3} holds may reach the screen, grown by {@code reach} view units
     * all round (what is drawn about it: a sync frame's strips): false when its eight corners all lie past the same
     * side of the camera's view, by more than a rounding's worth. Leaves the corners' clip x, y and w in
     * {@link #clipX}, {@link #clipY}, {@link #clipW} for {@link #away} (Kelvin 2026-11-21 23:22 「在mate 9这种10年前的
     * 机型上能带动至少50帧」: where the lanes turn red most of the mines' boxes lie behind the camera or beside the
     * screen, and they were made all the same).
     */
    private boolean cornersSeen(float reach) {
        float[] m = cam.combined.val;
        float gx0 = 0f, gx1 = 0f, gy0 = 0f, gy1 = 0f, gz0 = 0f, gz1 = 0f;
        if (reach > 0f) { // how fast each side's distance grows along its steepest way, times the reach
            gx0 = reach * grade(m, Matrix4.M00, 1f);
            gx1 = reach * grade(m, Matrix4.M00, -1f);
            gy0 = reach * grade(m, Matrix4.M10, 1f);
            gy1 = reach * grade(m, Matrix4.M10, -1f);
            gz0 = reach * grade(m, Matrix4.M20, 1f);
            gz1 = reach * grade(m, Matrix4.M20, -1f);
        }
        int all = 0x3f;
        for (int c = 0; c < 8; c++) {
            float x = p3[3 * c], y = p3[3 * c + 1], z = p3[3 * c + 2];
            float px = m[Matrix4.M00] * x + m[Matrix4.M01] * y + m[Matrix4.M02] * z + m[Matrix4.M03];
            float py = m[Matrix4.M10] * x + m[Matrix4.M11] * y + m[Matrix4.M12] * z + m[Matrix4.M13];
            float pz = m[Matrix4.M20] * x + m[Matrix4.M21] * y + m[Matrix4.M22] * z + m[Matrix4.M23];
            float pw = m[Matrix4.M30] * x + m[Matrix4.M31] * y + m[Matrix4.M32] * z + m[Matrix4.M33];
            clipX[c] = px;
            clipY[c] = py;
            clipW[c] = pw;
            if (all == 0) continue;
            float aw = Math.abs(pw);
            float ex = CLIP_EPS * (Math.abs(px) + aw);
            float ey = CLIP_EPS * (Math.abs(py) + aw);
            float ez = CLIP_EPS * (Math.abs(pz) + aw);
            all &= (pw + px < -gx0 - ex ? 1 : 0) | (pw - px < -gx1 - ex ? 2 : 0) | (pw + py < -gy0 - ey ? 4 : 0)
                | (pw - py < -gy1 - ey ? 8 : 0) | (pw + pz < -gz0 - ez ? 16 : 0) | (pw - pz < -gz1 - ez ? 32 : 0);
        }
        return all == 0;
    }

    /** The length of the gradient of w + sign · (the row of m that starts at {@code row}) over x, y, z. */
    private static float grade(float[] m, int row, float sign) {
        float gx = m[Matrix4.M30] + sign * m[row];
        float gy = m[Matrix4.M31] + sign * m[row + 4];
        float gz = m[Matrix4.M32] + sign * m[row + 8];
        return (float) Math.sqrt(gx * gx + gy * gy + gz * gz);
    }

    /**
     * Whether the triangle of corners a, b, c ({@link #cornersSeen}'s, in the order they are drawn) is turned away from
     * the camera for certain, so that the back-face culling {@link #drawBoxes} draws under would drop it whole: all
     * three in front of the eye and clockwise on the screen by more than {@link #AWAY_PX} pixels for each pixel of
     * their edges' reach (the rasteriser snaps to a fraction of a pixel). One nearly edge on, or through the eye's
     * plane, is left to the GPU.
     */
    private boolean away(int a, int b, int c) {
        float aw = clipW[a], bw = clipW[b], cw = clipW[c];
        float near = cam.near;
        if (!(aw > near) || !(bw > near) || !(cw > near)) return false;
        double ax = clipX[a] / (double) aw * awayW, ay = clipY[a] / (double) aw * awayH;
        double e1x = clipX[b] / (double) bw * awayW - ax, e1y = clipY[b] / (double) bw * awayH - ay;
        double e2x = clipX[c] / (double) cw * awayW - ax, e2y = clipY[c] / (double) cw * awayH - ay;
        double twice = e1x * e2y - e2x * e1y; // twice its area, counter-clockwise positive
        return twice < -AWAY_PX * (Math.abs(e1x) + Math.abs(e1y) + Math.abs(e2x) + Math.abs(e2y));
    }

    /**
     * A sky key's face is lit as well where it looks at the eye (Kelvin 2026-11-21 「天键的白色亮一点。特别是朝我落的
     * 时候，太暗了根本看不清」: on a lane falling toward the player the face seen is one of the box's sides, lit from
     * above alone, its white drawn at little over half): at least {@link #SKY_SHADE}, in full where it faces the eye
     * squarely.
     *
     * @param shade the face's shade as lit from above
     * @param a     its four corners in {@link #p3}: a, b, c, d
     * @param nx    its outward normal, any length: nx, ny, nz
     * @return the shade to draw it at
     */
    private float skyShade(float shade, int a, int b, int c, int d, float nx, float ny, float nz) {
        float ex = cam.position.x - 0.25f * (p3[3 * a] + p3[3 * b] + p3[3 * c] + p3[3 * d]);
        float ey = cam.position.y - 0.25f * (p3[3 * a + 1] + p3[3 * b + 1] + p3[3 * c + 1] + p3[3 * d + 1]);
        float ez = cam.position.z - 0.25f * (p3[3 * a + 2] + p3[3 * b + 2] + p3[3 * c + 2] + p3[3 * d + 2]);
        double len = Math.sqrt((double) nx * nx + (double) ny * ny + (double) nz * nz)
            * Math.sqrt((double) ex * ex + (double) ey * ey + (double) ez * ez);
        float see = len > 0.0 ? (float) (((double) nx * ex + (double) ny * ey + (double) nz * ez) / len) : 0f;
        if (!(see > 0f)) return Math.max(shade, SKY_SHADE);
        return Math.max(shade, SKY_SHADE + (1f - SKY_SHADE) * Math.min(1f, see));
    }

    /**
     * The sync frames of the boxes recorded with one (Kelvin 2026-11-07 19:37 「双押的时候按键的3维外框都要高亮」): the
     * four edges of the back and the four along the depth, added over the faces; the front's four are the flat
     * picture's own frame. Over its four sides and its back a hexagon mesh ({@link #meshFace}; 2026-11-20 02:19), the
     * front's in the flat picture.
     */
    private void drawFrames(float alpha) {
        begin(GL20.GL_TRIANGLES);
        Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE);
        for (int b = 0; b < boxCount; b++) {
            int k = b * BOX_FLOATS;
            float band = FRAME_A * boxes[k + 12] * alpha;
            float soft = Math.max(0.5f * band, boxes[k + 13] * alpha);
            if (!(band > 0.002f)) continue;
            corners(k);
            if (!cornersSeen(FRAME_REACH)) continue; // out of the view with its strips
            tmp.set(boxes[k + 9], boxes[k + 10], boxes[k + 11], 1f);
            if (boxes[k + 20] == BOX_PLAIN || boxes[k + 20] == BOX_SKY) { // a key's: a mine keeps its own faces
                float cell = boxes[k + 2] / MESH_CELLS;
                for (int c = 0; c < 4; c++) meshFace(c, c + 4, (c + 1) % 4, cell, band, soft);
                meshFace(7, 6, 4, cell, band, soft);
            }
            for (int c = 0; c < 4; c++) {
                int b4 = 3 * (c + 4);
                int n4 = 3 * ((c + 1) % 4 + 4);
                frameEdge(p3[b4], p3[b4 + 1], p3[b4 + 2], p3[n4], p3[n4 + 1], p3[n4 + 2], band, soft);
                frameEdge(p3[3 * c], p3[3 * c + 1], p3[3 * c + 2], p3[b4], p3[b4 + 1], p3[b4 + 2], band, soft);
            }
        }
        end();
        Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
    }

    /**
     * One edge of a sync frame from a to b in colour {@link #tmp}: a strip turned to the camera, a solid line
     * {@link #FRAME_LINE} each side (as far past both ends, so the corners close) at {@code band}, its edges fading
     * from {@code soft} to nothing {@link #FRAME_SOFT} further out. An edge seen end on is a point and is left out.
     */
    private void frameEdge(float ax, float ay, float az, float bx, float by, float bz, float band, float soft) {
        edgeDir.set(bx - ax, by - ay, bz - az);
        float len = edgeDir.len();
        if (!(len > 1e-3f)) return;
        edgeDir.scl(1f / len);
        edgeEye.set(cam.position).sub(0.5f * (ax + bx), 0.5f * (ay + by), 0.5f * (az + bz));
        edgeSide.set(edgeDir).crs(edgeEye);
        float sl = edgeSide.len();
        if (!(sl > 1e-3f * edgeEye.len())) return;
        edgeSide.scl(1f / sl);
        float ex = edgeDir.x * FRAME_LINE;
        float ey = edgeDir.y * FRAME_LINE;
        float ez = edgeDir.z * FRAME_LINE;
        ax -= ex;
        ay -= ey;
        az -= ez;
        bx += ex;
        by += ey;
        bz += ez;
        strip(ax, ay, az, bx, by, bz, -FRAME_LINE, FRAME_LINE, band, band);
        strip(ax, ay, az, bx, by, bz, FRAME_LINE, FRAME_LINE + FRAME_SOFT, soft, 0f);
        strip(ax, ay, az, bx, by, bz, -FRAME_LINE, -FRAME_LINE - FRAME_SOFT, soft, 0f);
    }

    /**
     * The hexagon mesh over the face from corner A of {@link #p3} along to B and to D ({@link #MESH_CELLS}), in colour
     * {@link #tmp}: on a face turned to the camera a line at {@code band} in its soft edge at {@code soft}, on one
     * turned away (seen through the box) a thinner, fainter line.
     */
    private void meshFace(int A, int B, int D, float cell, float band, float soft) {
        float ux = p3[3 * B] - p3[3 * A];
        float uy = p3[3 * B + 1] - p3[3 * A + 1];
        float uz = p3[3 * B + 2] - p3[3 * A + 2];
        float vx = p3[3 * D] - p3[3 * A];
        float vy = p3[3 * D + 1] - p3[3 * A + 1];
        float vz = p3[3 * D + 2] - p3[3 * A + 2];
        float lu = (float) Math.sqrt(ux * ux + uy * uy + uz * uz);
        float lv = (float) Math.sqrt(vx * vx + vy * vy + vz * vz);
        if (!(lu > 1f) || !(lv > 1f)) return;
        // turned to the camera: its normal points the way the box's middle does not, toward the eye
        float nx = uy * vz - uz * vy;
        float ny = uz * vx - ux * vz;
        float nz = ux * vy - uy * vx;
        float mx = p3[3 * A] + 0.5f * (ux + vx);
        float my = p3[3 * A + 1] + 0.5f * (uy + vy);
        float mz = p3[3 * A + 2] + 0.5f * (uz + vz);
        float ox = 0f, oy = 0f, oz = 0f;
        for (int c = 0; c < 8; c++) {
            ox += p3[3 * c];
            oy += p3[3 * c + 1];
            oz += p3[3 * c + 2];
        }
        float out = nx * (mx - ox / 8f) + ny * (my - oy / 8f) + nz * (mz - oz / 8f);
        float eye = nx * (cam.position.x - mx) + ny * (cam.position.y - my) + nz * (cam.position.z - mz);
        boolean facing = out * eye > 0f;
        float line = facing ? MESH_LINE : MESH_LINE_BACK;
        float a = band * (facing ? MESH_A : MESH_BACK_A);
        float sa = facing ? soft * MESH_SOFT_A : 0f;
        int segs = hexMesh(lu, lv, cell, mesh);
        float iu = 1f / lu;
        float iv = 1f / lv;
        for (int j = 0; j < segs; j++) {
            float u0 = (mesh[4 * j] + 0.5f * lu) * iu, v0 = (mesh[4 * j + 1] + 0.5f * lv) * iv;
            float u1 = (mesh[4 * j + 2] + 0.5f * lu) * iu, v1 = (mesh[4 * j + 3] + 0.5f * lv) * iv;
            float ax = p3[3 * A] + u0 * ux + v0 * vx;
            float ay = p3[3 * A + 1] + u0 * uy + v0 * vy;
            float az = p3[3 * A + 2] + u0 * uz + v0 * vz;
            float bx = p3[3 * A] + u1 * ux + v1 * vx;
            float by = p3[3 * A + 1] + u1 * uy + v1 * vy;
            float bz = p3[3 * A + 2] + u1 * uz + v1 * vz;
            edgeDir.set(bx - ax, by - ay, bz - az);
            float len = edgeDir.len();
            if (!(len > 1e-3f)) continue;
            edgeDir.scl(1f / len);
            edgeEye.set(cam.position).sub(0.5f * (ax + bx), 0.5f * (ay + by), 0.5f * (az + bz));
            edgeSide.set(edgeDir).crs(edgeEye);
            float sl = edgeSide.len();
            if (!(sl > 1e-3f * edgeEye.len())) continue;
            edgeSide.scl(1f / sl);
            strip(ax, ay, az, bx, by, bz, -line, line, a, a);
            if (sa > 0.002f) {
                strip(ax, ay, az, bx, by, bz, line, line + MESH_SOFT, sa, 0f);
                strip(ax, ay, az, bx, by, bz, -line, -line - MESH_SOFT, sa, 0f);
            }
        }
    }

    /**
     * A pointy hexagon mesh over an {@code lu × lv} rectangle centred on its middle (one hexagon there), cells
     * {@code cell} apart across (larger when the face would take more than {@link #MESH_MAX} segments), every edge
     * once, cut to the rectangle: into {@code out} as x0, y0, x1, y1 from the middle, x along lu.
     *
     * @return the segments written
     */
    static int hexMesh(float lu, float lv, float cell, float[] out) {
        if (!(cell > 0f) || !(lu > 0f) || !(lv > 0f)) return 0;
        float r = cell * MESH_R;
        float dx = 1.7320508f * r;
        float dy = 1.5f * r;
        float cells = (lu / dx + 3f) * (lv / dy + 3f);
        int max = out.length / 4;
        if (3f * cells > max) { // grow the cells till the edges fit
            float k = (float) Math.sqrt(3f * cells / max) * 1.05f;
            r *= k;
            dx *= k;
            dy *= k;
        }
        float hu = 0.5f * lu;
        float hv = 0.5f * lv;
        int j0 = -(int) Math.ceil(hv / dy) - 1;
        int j1 = (int) Math.ceil(hv / dy) + 1;
        int i0 = -(int) Math.ceil(hu / dx) - 1;
        int i1 = (int) Math.ceil(hu / dx) + 1;
        float rc = 0.8660254f * r; // r cos 30°
        float rs = 0.5f * r;       // r sin 30°
        int n = 0;
        for (int j = j0; j <= j1; j++) {
            float cy = j * dy;
            float shift = (j & 1) != 0 ? 0.5f * dx : 0f;
            for (int i = i0; i <= i1 && n + 3 <= max; i++) {
                float cx = i * dx + shift;
                // its right side, its upper right and upper left edges: the rest are its neighbours'
                n = clipSeg(cx + rc, cy - rs, cx + rc, cy + rs, hu, hv, out, n);
                n = clipSeg(cx + rc, cy + rs, cx, cy + r, hu, hv, out, n);
                n = clipSeg(cx, cy + r, cx - rc, cy + rs, hu, hv, out, n);
            }
        }
        return n;
    }

    /** Segment (x0, y0)–(x1, y1) cut to [−hu, hu] × [−hv, hv] (Liang–Barsky) into out at segment n; the next n. */
    private static int clipSeg(float x0, float y0, float x1, float y1, float hu, float hv, float[] out, int n) {
        float dx = x1 - x0;
        float dy = y1 - y0;
        float t0 = 0f;
        float t1 = 1f;
        for (int k = 0; k < 4; k++) {
            float p = k == 0 ? -dx : k == 1 ? dx : k == 2 ? -dy : dy;
            float q = k == 0 ? x0 + hu : k == 1 ? hu - x0 : k == 2 ? y0 + hv : hv - y0;
            if (p == 0f) {
                if (q < 0f) return n;
                continue;
            }
            float t = q / p;
            if (p < 0f) {
                if (t > t1) return n;
                if (t > t0) t0 = t;
            } else {
                if (t < t0) return n;
                if (t < t1) t1 = t;
            }
        }
        if (!(t1 - t0 > 1e-4f)) return n;
        out[4 * n] = x0 + t0 * dx;
        out[4 * n + 1] = y0 + t0 * dy;
        out[4 * n + 2] = x0 + t1 * dx;
        out[4 * n + 3] = y0 + t1 * dy;
        return n + 1;
    }

    /** A DRAG's glass plate's α, of its key's (the mock-up's A, Kelvin 2026-11-20 02:59: 0.32). */
    static final float DRAG_GLASS_A = 0.32f;
    /** A DRAG plate's rim: its line and soft edge half widths (world units) and their α. */
    private static final float DRAG_RIM_LINE = 1f, DRAG_RIM_SOFT = 4.5f, DRAG_RIM_A = 0.8f, DRAG_RIM_SOFT_A = 0.25f;
    /** A DRAG's gem: its facets' α, its white edges' half width (world units) and α, its glint's α. */
    private static final float GEM_A = 0.97f, GEM_EDGE = 0.7f, GEM_EDGE_A = 0.6f, GLINT_A = 0.8f;
    /** The light the gems are shaded by: from above, a little from the left and the front (unit, as the mock-up's). */
    private static final float LIGHT_X = -0.2841f, LIGHT_Y = 0.8997f, LIGHT_Z = 0.3315f;
    /** A gem's six points ({@link #gemPoints}): its two tips along the key, then round its middle. */
    private final float[] gem = new float[18];
    /** Which of {@link #gem}'s facets are turned to the camera (its edges pass). */
    private final boolean[] gemShown = new boolean[8];
    private final Color gemCol = new Color();
    private final Color rimLine = new Color();
    private final Color rimSoft = new Color();

    /** {@link #tmp} (a box's colour shaded, {@link #tint}) as a DRAG's glass: 15 % toward {@link Theme#DRAG_LIGHT}. */
    private void glass(float shade) {
        tmp.r += (Theme.DRAG_LIGHT.r * shade - tmp.r) * 0.15f;
        tmp.g += (Theme.DRAG_LIGHT.g * shade - tmp.g) * 0.15f;
        tmp.b += (Theme.DRAG_LIGHT.b * shade - tmp.b) * 0.15f;
    }

    /**
     * The DRAG boxes' gems and rims (Kelvin 2026-11-20 02:59, the mock-up's A 「水晶片+宝石」), over their glass plates
     * ({@link #drawBoxes}): in the middle of each a real octahedron, its tips along the key past the plate, its facets
     * turned to the camera shaded by {@link #LIGHT_X} from {@link Theme#DRAG_DEEP} through its colour to
     * {@link Theme#DRAG_LIGHT}, a white glint on the brightest; then, added, the plate's twelve edges in lavender with
     * a soft purple glow and the gem's edges in white.
     */
    private void drawDrags(float alpha) {
        begin(GL20.GL_TRIANGLES);
        for (int b = 0; b < boxCount; b++) {
            int k = b * BOX_FLOATS;
            if (boxes[k + 20] != BOX_DRAG) continue;
            gemPoints(k);
            float a = boxes[k + 8] * alpha;
            int best = -1;
            float bestLit = 0.6f;
            for (int f = 0; f < 8; f++) {
                float lit = gemFacet(f);
                if (Float.isNaN(lit)) continue; // turned away
                gemColour(k, lit);
                gemTri(f, a * GEM_A);
                if (lit > bestLit) {
                    bestLit = lit;
                    best = f;
                }
            }
            if (best >= 0) gemGlint(best, GLINT_A * a);
        }
        end();
        begin(GL20.GL_TRIANGLES);
        Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE);
        for (int b = 0; b < boxCount; b++) {
            int k = b * BOX_FLOATS;
            if (boxes[k + 20] != BOX_DRAG) continue;
            float a = boxes[k + 8] * alpha;
            float len = boxes[k + 3];
            float half = 0.5f * NoteRenderer.DRAG_BAR * len;
            corners(k, 0.5f * len - half, 0.5f * len + half);
            rimSoft.set(boxes[k + 5], boxes[k + 6], boxes[k + 7], 1f);
            rimLine.set(rimSoft).lerp(Color.WHITE, 0.55f);
            for (int c = 0; c < 4; c++) {
                int n = (c + 1) % 4;
                glowEdge(p3, c, n, DRAG_RIM_LINE, DRAG_RIM_SOFT, DRAG_RIM_A * a, DRAG_RIM_SOFT_A * a);
                glowEdge(p3, c + 4, n + 4, DRAG_RIM_LINE, DRAG_RIM_SOFT, DRAG_RIM_A * a, DRAG_RIM_SOFT_A * a);
                glowEdge(p3, c, c + 4, DRAG_RIM_LINE, DRAG_RIM_SOFT, DRAG_RIM_A * a, DRAG_RIM_SOFT_A * a);
            }
            gemPoints(k);
            for (int f = 0; f < 8; f++) gemShown[f] = !Float.isNaN(gemFacet(f));
            rimLine.set(Color.WHITE);
            for (int i = 0; i < 4; i++) {
                int j = (i + 1) % 4;
                int p = (i + 3) % 4;
                // an edge shows when a facet beside it is turned to the camera: facets 0-3 round the first tip, 4-7
                if (shown(p) || shown(i)) glowEdge(gem, 0, 2 + i, GEM_EDGE, 0f, GEM_EDGE_A * a, 0f);
                if (shown(4 + p) || shown(4 + i)) glowEdge(gem, 1, 2 + i, GEM_EDGE, 0f, GEM_EDGE_A * a, 0f);
                if (shown(i) || shown(4 + i)) glowEdge(gem, 2 + i, 2 + j, GEM_EDGE, 0f, GEM_EDGE_A * a, 0f);
            }
        }
        end();
        Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
    }

    /**
     * Fills {@link #gem} with box k's gem: in the middle of the box, its tips along the key about 0.95 of its length
     * from the middle (at least a quarter of its width, at most a little past its plate), 0.17 of its width across and
     * as deep (with the view's depth, within the box).
     */
    private void gemPoints(int k) {
        float w = boxes[k + 2];
        float len = boxes[k + 3];
        float d = boxes[k + 19];
        float hh = MathUtils.clamp(0.95f * len, 0.25f * w, 0.2f * len + 0.3f * w);
        float hw = 0.17f * w;
        float hd = Math.min(0.17f * w * depth / DEPTH, 0.45f * d);
        float mid = 0.5f * len;
        float zc = -0.5f * d;
        boxPoint(k, 0f, mid + hh, zc, gem, 0);
        boxPoint(k, 0f, mid - hh, zc, gem, 3);
        boxPoint(k, hw, mid, zc, gem, 6);
        boxPoint(k, 0f, mid, zc + hd, gem, 9);
        boxPoint(k, -hw, mid, zc, gem, 12);
        boxPoint(k, 0f, mid, zc - hd, gem, 15);
    }

    /** Facet f of {@link #gem} (0-3 round the first tip, 4-7 round the second): its tip, then its two middle points. */
    private int gemCorner(int f, int j) {
        int i = f & 3;
        if (j == 0) return f < 4 ? 0 : 1;
        return 2 + (j == 1 ? i : (i + 1) % 4);
    }

    /**
     * @return how facet f of {@link #gem} is lit (0 to 1, {@link #LIGHT_X}), or NaN when it is turned away from the
     *         camera
     */
    private float gemFacet(int f) {
        int t = 3 * gemCorner(f, 0);
        int a = 3 * gemCorner(f, 1);
        int b = 3 * gemCorner(f, 2);
        float ux = gem[a] - gem[t], uy = gem[a + 1] - gem[t + 1], uz = gem[a + 2] - gem[t + 2];
        float vx = gem[b] - gem[t], vy = gem[b + 1] - gem[t + 1], vz = gem[b + 2] - gem[t + 2];
        float nx = uy * vz - uz * vy;
        float ny = uz * vx - ux * vz;
        float nz = ux * vy - uy * vx;
        float nl = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (!(nl > 1e-6f)) return Float.NaN;
        // outward: away from the gem's middle (the two tips' midpoint)
        float mx = 0.5f * (gem[0] + gem[3]), my = 0.5f * (gem[1] + gem[4]), mz = 0.5f * (gem[2] + gem[5]);
        float cx = (gem[t] + gem[a] + gem[b]) / 3f;
        float cy = (gem[t + 1] + gem[a + 1] + gem[b + 1]) / 3f;
        float cz = (gem[t + 2] + gem[a + 2] + gem[b + 2]) / 3f;
        if (nx * (cx - mx) + ny * (cy - my) + nz * (cz - mz) < 0f) nl = -nl;
        nx /= nl;
        ny /= nl;
        nz /= nl;
        if (!(nx * (cam.position.x - cx) + ny * (cam.position.y - cy) + nz * (cam.position.z - cz) > 0f)) {
            return Float.NaN;
        }
        return Math.max(0f, nx * LIGHT_X + ny * LIGHT_Y + nz * LIGHT_Z);
    }

    /** @return true when facet f of {@link #gem} is turned to the camera ({@link #gemShown}) */
    private boolean shown(int f) {
        return gemShown[f];
    }

    /**
     * Sets {@link #tmp} to a gem facet lit {@code lit} of box k: from as deep as {@link Theme#DRAG_DEEP} is of
     * {@link Theme#DRAG} (its colour may be turning grey) through its colour to {@link Theme#DRAG_LIGHT}.
     */
    private void gemColour(int k, float lit) {
        float r = boxes[k + 5], g = boxes[k + 6], b = boxes[k + 7];
        float t = 0.25f + 0.75f * lit;
        if (t < 0.5f) {
            float s = t / 0.5f;
            gemCol.set(r * Theme.DRAG_DEEP.r / Theme.DRAG.r, g * Theme.DRAG_DEEP.g / Theme.DRAG.g,
                b * Theme.DRAG_DEEP.b / Theme.DRAG.b, 1f);
            tmp.set(gemCol.r + (r - gemCol.r) * s, gemCol.g + (g - gemCol.g) * s, gemCol.b + (b - gemCol.b) * s, 1f);
        } else {
            float s = (t - 0.5f) / 0.5f;
            tmp.set(r + (Theme.DRAG_LIGHT.r - r) * s, g + (Theme.DRAG_LIGHT.g - g) * s,
                b + (Theme.DRAG_LIGHT.b - b) * s, 1f);
        }
    }

    /** Facet f of {@link #gem} in {@link #tmp} at {@code a}. */
    private void gemTri(int f, float a) {
        for (int j = 0; j < 3; j++) {
            int o = 3 * gemCorner(f, j);
            vertex(gem[o], gem[o + 1], gem[o + 2], tmp, a);
        }
    }

    /** A small white glint on facet f of {@link #gem}, toward its tip. */
    private void gemGlint(int f, float a) {
        int t = 3 * gemCorner(f, 0);
        int p = 3 * gemCorner(f, 1);
        int q = 3 * gemCorner(f, 2);
        tmp.set(Color.WHITE);
        for (int c = 0; c < 3; c++) {
            float cx = (gem[t] + gem[p] + gem[q]) / 3f;
            float cy = (gem[t + 1] + gem[p + 1] + gem[q + 1]) / 3f;
            float cz = (gem[t + 2] + gem[p + 2] + gem[q + 2]) / 3f;
            int o = c == 0 ? t : c == 1 ? p : q;
            float k = c == 0 ? 0.55f : 0.2f;
            vertex(cx + k * (gem[o] - cx), cy + k * (gem[o + 1] - cy), cz + k * (gem[o + 2] - cz), tmp, a);
        }
    }

    /**
     * Edge i to j of the points {@code p}: a line {@code line} each side in {@link #rimLine} at {@code a}, and when
     * {@code soft} is above it a soft edge out to {@code soft} in {@link #rimSoft} from {@code sa} to nothing.
     */
    private void glowEdge(float[] p, int i, int j, float line, float soft, float a, float sa) {
        float ax = p[3 * i], ay = p[3 * i + 1], az = p[3 * i + 2];
        float bx = p[3 * j], by = p[3 * j + 1], bz = p[3 * j + 2];
        edgeDir.set(bx - ax, by - ay, bz - az);
        float len = edgeDir.len();
        if (!(len > 1e-3f)) return;
        edgeDir.scl(1f / len);
        edgeEye.set(cam.position).sub(0.5f * (ax + bx), 0.5f * (ay + by), 0.5f * (az + bz));
        edgeSide.set(edgeDir).crs(edgeEye);
        float sl = edgeSide.len();
        if (!(sl > 1e-3f * edgeEye.len())) return;
        edgeSide.scl(1f / sl);
        if (soft > line && sa > 0.002f) {
            tmp.set(rimSoft);
            strip(ax, ay, az, bx, by, bz, line, soft, sa, 0f);
            strip(ax, ay, az, bx, by, bz, -line, -soft, sa, 0f);
        }
        tmp.set(rimLine);
        strip(ax, ay, az, bx, by, bz, -line, line, a, a);
    }

    /**
     * Into {@code out} at {@code o}: the point {@code lx} across box k, {@code ly} along it from its leading edge and
     * {@code lz} deeper than its front (negative inward), in 3D: as {@link #corners} places its corners.
     */
    private void boxPoint(int k, float lx, float ly, float lz, float[] out, int o) {
        float cos = MathUtils.cosDeg(boxes[k + 4]);
        float sin = MathUtils.sinDeg(boxes[k + 4]);
        float cx = MathUtils.cosDeg(boxes[k + 15]);
        float sx = MathUtils.sinDeg(boxes[k + 15]);
        float cy = MathUtils.cosDeg(boxes[k + 16]);
        float sy = MathUtils.sinDeg(boxes[k + 16]);
        float pivot = boxes[k + 17];
        ly -= pivot;
        // about the along axis, then the across axis through the pivot; then the key's own turn
        float ax = lx * cy + lz * sy;
        float az = lz * cy - lx * sy;
        float ay = ly * cx - az * sx + pivot;
        float x = boxes[k] + ax * cos - ay * sin;
        float y = boxes[k + 1] + ax * sin + ay * cos;
        float z = boxes[k + 14] + ly * sx + az * cx;
        int f = (int) boxes[k + 18];
        if (f >= 0) { // on a turned lane or sea: through its frame
            int q = f * FRAME_FLOATS;
            out[o] = frames[q] * x + frames[q + 1] * y + frames[q + 2] * z + frames[q + 9];
            out[o + 1] = frames[q + 3] * x + frames[q + 4] * y + frames[q + 5] * z + frames[q + 10];
            out[o + 2] = frames[q + 6] * x + frames[q + 7] * y + frames[q + 8] * z + frames[q + 11];
        } else {
            out[o] = x;
            out[o + 1] = y;
            out[o + 2] = z;
        }
    }

    /** A strip along a → b from {@code s0} to {@code s1} along {@link #edgeSide}, α {@code a0} at s0, a1 at s1. */
    private void strip(float ax, float ay, float az, float bx, float by, float bz, float s0, float s1, float a0,
                       float a1) {
        float x0 = edgeSide.x * s0;
        float y0 = edgeSide.y * s0;
        float z0 = edgeSide.z * s0;
        float x1 = edgeSide.x * s1;
        float y1 = edgeSide.y * s1;
        float z1 = edgeSide.z * s1;
        if (curFrame < 0 && primitive == GL20.GL_TRIANGLES && shapes.getNumVertices() % 6 == 0) {
            // as the six vertex() below, the room looked at and the two colours packed once (a sync frame's hexagon
            // mesh is thousands of these)
            if (shapes.getNumVertices() + 6 > shapes.getMaxVertices()) {
                shapes.end();
                shapes.begin(cam.combined, primitive);
            }
            float c0 = Color.toFloatBits(tmp.r, tmp.g, tmp.b, MathUtils.clamp(a0, 0f, 1f));
            float c1 = Color.toFloatBits(tmp.r, tmp.g, tmp.b, MathUtils.clamp(a1, 0f, 1f));
            shapes.color(c0);
            shapes.vertex(ax + x0, ay + y0, az + z0);
            shapes.color(c0);
            shapes.vertex(bx + x0, by + y0, bz + z0);
            shapes.color(c1);
            shapes.vertex(bx + x1, by + y1, bz + z1);
            shapes.color(c0);
            shapes.vertex(ax + x0, ay + y0, az + z0);
            shapes.color(c1);
            shapes.vertex(bx + x1, by + y1, bz + z1);
            shapes.color(c1);
            shapes.vertex(ax + x1, ay + y1, az + z1);
            return;
        }
        vertex(ax + x0, ay + y0, az + z0, tmp, a0);
        vertex(bx + x0, by + y0, bz + z0, tmp, a0);
        vertex(bx + x1, by + y1, bz + z1, tmp, a1);
        vertex(ax + x0, ay + y0, az + z0, tmp, a0);
        vertex(bx + x1, by + y1, bz + z1, tmp, a1);
        vertex(ax + x1, ay + y1, az + z1, tmp, a1);
    }

    private final Color tmp = new Color();

    /**
     * Draws the seas (海面, Kelvin 2026-11-07 16:04–16:16; CHART_FORMAT §5.7) shown at the frame's beat: each a deep-blue
     * sheet over its x and depth, its surface through its height at its middle at its tilt, heaving ({@link #heave}),
     * one piece across the gaps (15:38), its front edge a light line; times {@code alpha}. Behind the flat picture.
     */
    void drawSeas(GameEngine e, float alpha, float seconds) {
        Chart chart = e.chart();
        if (chart == null || chart.seas().isEmpty()) return;
        LaneLayout lay = e.layout();
        float beat = lay.beat();
        for (int edge = 0; edge < 2; edge++) {
            begin(edge == 0 ? GL20.GL_TRIANGLES : GL20.GL_LINES);
            for (int j = 0; j < chart.seas().size(); j++) {
                Sea s = chart.seas().get(j);
                float a = alpha * s.shownAt(beat);
                float l = lay.freeX(s.xMin(beat));
                float r = lay.freeX(s.xMax(beat));
                if (a <= 0.002f || !(r > l)) continue;
                float d0 = s.zMin(beat);
                float d1 = s.zMax(beat);
                frame(seaFrame(j)); // level, then turned about its origin (Kelvin 2026-11-09 00:13)
                seaSheet(s, l, r, d0, d1, beat, seconds);
                if (edge == 0) heaving(l, r, d0, d1, Theme.SEA, SEA_A * a, false, true);
                else heaving(l, r, d0, d1, Theme.SEA_EDGE, SEA_EDGE_A * a, true, false);
                frame(-1);
            }
        }
        end();
    }

    /** Sets sea s over x in [l, r] and depth [d0, d1] at the beat as the sheet {@link #heaving} draws next. */
    private void seaSheet(Sea s, float l, float r, float d0, float d1, float beat, float seconds) {
        heaveSheet(l, 0.5f * (d0 + d1), Field.y(s.yAt(beat)), 0f, 0.5f * (l + r), 0f, 0f, 0f, seconds, true);
    }

    /**
     * Records where a key on sea s will land ({@link #LAND_FILL_A}): its footprint over world x in [x0, x1] and depth
     * [d0, d1] (reference units) on the sea's surface, in its colour c at strength k (0 – 1).
     */
    void landing(Sea s, int index, float x0, float x1, float d0, float d1, Color c, float k) {
        if (s == null || !(k > 0.002f) || !(x1 > x0) || !(d1 > d0)) return;
        if (landSeas.length <= landCount) {
            landSeas = java.util.Arrays.copyOf(landSeas, 2 * landCount + 4);
            lands = java.util.Arrays.copyOf(lands, LAND_FLOATS * (2 * landCount + 4));
            landIndex = java.util.Arrays.copyOf(landIndex, 2 * landCount + 4);
        }
        landIndex[landCount] = index;
        int o = LAND_FLOATS * landCount;
        lands[o] = x0;
        lands[o + 1] = x1;
        lands[o + 2] = d0;
        lands[o + 3] = d1;
        lands[o + 4] = c.r;
        lands[o + 5] = c.g;
        lands[o + 6] = c.b;
        lands[o + 7] = k;
        landSeas[landCount++] = s;
    }

    /** Draws the recorded landing marks on their seas' heaving surfaces, within the seas, times {@code alpha}. */
    private void drawLandings(LaneLayout lay, float alpha, float seconds) {
        if (landCount == 0) return;
        float beat = lay.beat();
        for (int edge = 0; edge < 2; edge++) {
            begin(edge == 0 ? GL20.GL_TRIANGLES : GL20.GL_LINES);
            for (int i = 0; i < landCount; i++) {
                int o = LAND_FLOATS * i;
                Sea s = landSeas[i];
                float l = lay.freeX(s.xMin(beat));
                float r = lay.freeX(s.xMax(beat));
                float d0 = s.zMin(beat);
                float d1 = s.zMax(beat);
                float x0 = Math.max(lands[o], l);
                float x1 = Math.min(lands[o + 1], r);
                float z0 = Math.max(lands[o + 2], d0);
                float z1 = Math.min(lands[o + 3], d1);
                if (!(x1 > x0) || !(z1 > z0)) continue;
                frame(seaFrame(landIndex[i]));
                seaSheet(s, l, r, d0, d1, beat, seconds);
                tmp.set(lands[o + 4], lands[o + 5], lands[o + 6], 1f);
                float a = lands[o + 7] * alpha;
                if (edge == 0) heaving(x0, x1, z0, z1, tmp, LAND_FILL_A * a, false, false);
                else outline(x0, x1, z0, z1, tmp, LAND_EDGE_A * a);
                frame(-1);
            }
        }
        end();
    }

    /** The edge of [x0, x1] × [d0, d1] on the current sheet ({@link #heaveSheet}) as lines along its heave. */
    private void outline(float x0, float x1, float d0, float d1, Color c, float a) {
        int nx = MathUtils.clamp((int) Math.ceil((x1 - x0) / (HEAVE_STEP * Field.kx())), 1, 96);
        int nz = MathUtils.clamp((int) Math.ceil((d1 - d0) / HEAVE_STEP), 1, 32);
        for (int side = 0; side < 4; side++) {
            boolean across = side < 2;
            int n = across ? nx : nz;
            for (int i = 0; i < n; i++) {
                float t0 = (float) i / n;
                float t1 = (float) (i + 1) / n;
                float ax = across ? x0 + (x1 - x0) * t0 : side == 2 ? x0 : x1;
                float bx = across ? x0 + (x1 - x0) * t1 : ax;
                float ad = across ? (side == 0 ? d0 : d1) : d0 + (d1 - d0) * t0;
                float bd = across ? ad : d0 + (d1 - d0) * t1;
                heavePoint(pa, ax, ad);
                heavePoint(pb, bx, bd);
                vertex(pa[0], pa[1], pa[2], c, a);
                vertex(pb[0], pb[1], pb[2], c, a);
            }
        }
    }

    /**
     * Sets the sheet {@link #heaving} draws next (left end, middle depth, surface, turn about (px, py), time; a sea's
     * surface heaves as {@link #seaHeave}).
     */
    private void heaveSheet(float l, float dm, float y, float slope, float mid, float deg, float px, float py,
                            float t, boolean sea) {
        hsea = sea;
        hl = l;
        hdm = dm;
        hy = y;
        hslope = slope;
        hmid = mid;
        hpx = px;
        hpy = py;
        hcos = MathUtils.cosDeg(deg);
        hsin = MathUtils.sinDeg(deg);
        hzk = depth / DEPTH;
        ht = t;
    }

    /** The point of the current sheet over world x at depth d (reference units, 0 = the front plane). */
    private void heavePoint(float[] out, float x, float d) {
        float h = hsea ? seaHeave((x - hl) / Field.kx(), d - hdm, ht) : heave((x - hl) / Field.kx(), d - hdm, ht);
        // trough 0 – crest 1: the largest heave is 2.6 HEAVE times SEA_HEAVE_K
        out[3] = MathUtils.clamp(0.5f + h / (5.2f * SEA_HEAVE_K * HEAVE), 0f, 1f);
        float y = hy + hslope * (x - hmid) + h * Field.ky();
        float dx = x - hpx;
        float dy = y - hpy;
        out[0] = hpx + dx * hcos - dy * hsin;
        out[1] = hpy + dx * hsin + dy * hcos;
        out[2] = -d * hzk;
    }

    /**
     * Draws the current sheet ({@link #heaveSheet}) over x in [l, r] and depth [d0, d1] (reference units) on a grid of
     * {@link #HEAVE_STEP}; with {@code edge} only its front edge (the smaller depth) as lines; with {@code crest} its
     * fill shaded from {@link #SEA_TROUGH} to {@link #SEA_CREST} by the heave instead of c.
     */
    private void heaving(float l, float r, float d0, float d1, Color c, float a, boolean edge, boolean crest) {
        int nx = MathUtils.clamp((int) Math.ceil((r - l) / (HEAVE_STEP * Field.kx())), 1, 96);
        int nz = edge ? 1 : MathUtils.clamp((int) Math.ceil(Math.abs(d1 - d0) / HEAVE_STEP), 1, 32);
        float front = Math.min(d0, d1);
        for (int j = 0; j < nz; j++) {
            float da = edge ? front : d0 + (d1 - d0) * j / nz;
            float db = d0 + (d1 - d0) * (j + 1) / nz;
            for (int i = 0; i < nx; i++) {
                float xa = l + (r - l) * i / nx;
                float xb = l + (r - l) * (i + 1) / nx;
                heavePoint(pa, xa, da);
                heavePoint(pb, xb, da);
                if (edge) {
                    vertex(pa[0], pa[1], pa[2], c, a);
                    vertex(pb[0], pb[1], pb[2], c, a);
                    continue;
                }
                heavePoint(pc, xb, db);
                heavePoint(pd, xa, db);
                sheetVertex(pa, c, a, crest);
                sheetVertex(pb, c, a, crest);
                sheetVertex(pc, c, a, crest);
                sheetVertex(pa, c, a, crest);
                sheetVertex(pc, c, a, crest);
                sheetVertex(pd, c, a, crest);
            }
        }
    }

    /** Pearl spacing and radius of a sky TIDE's sheet, reference units, and how much more opaque than a sheet. */
    static final float PEARL_STEP = 60f, PEARL_R = 9f, PEARL_A = 2.4f;

    /**
     * A sky TIDE's sheet as pearls (Kelvin 2026-11-09 00:05 「浪花跟海面类似，原来的珍珠线也拓展为珍珠面」): one every
     * {@link #PEARL_STEP} across x in [l, r] and depth [d0, d1] on the current sheet ({@link #heaveSheet}), each two
     * crossed diamonds, upright and lying, in c.
     */
    private void pearlSheet(float l, float r, float d0, float d1, Color c, float a) {
        int nx = MathUtils.clamp(Math.round((r - l) / (PEARL_STEP * Field.kx())), 1, 96);
        int nz = MathUtils.clamp(Math.round(Math.abs(d1 - d0) / PEARL_STEP), 1, 32);
        float pr = PEARL_R * Field.ky();
        float zr = PEARL_R * depth / DEPTH;
        float pa2 = Math.min(1f, a * PEARL_A);
        for (int j = 0; j < nz; j++) {
            float d = d0 + (d1 - d0) * (j + 0.5f) / nz;
            for (int i = 0; i < nx; i++) {
                heavePoint(pa, l + (r - l) * (i + 0.5f) / nx, d);
                float x = pa[0], y = pa[1], z = pa[2];
                vertex(x - pr, y, z, c, pa2);
                vertex(x, y + pr, z, c, pa2);
                vertex(x + pr, y, z, c, pa2);
                vertex(x - pr, y, z, c, pa2);
                vertex(x + pr, y, z, c, pa2);
                vertex(x, y - pr, z, c, pa2);
                vertex(x - pr, y, z, c, pa2);
                vertex(x, y, z - zr, c, pa2);
                vertex(x + pr, y, z, c, pa2);
                vertex(x - pr, y, z, c, pa2);
                vertex(x + pr, y, z, c, pa2);
                vertex(x, y, z + zr, c, pa2);
            }
        }
    }

    /** A sheet point p as a vertex in c at a; with {@code crest} shaded by its heave ({@link #heaving}). */
    private void sheetVertex(float[] p, Color c, float a, boolean crest) {
        if (!crest) {
            vertex(p[0], p[1], p[2], c, a);
            return;
        }
        crestC.set(SEA_TROUGH).lerp(SEA_CREST, p[3]);
        vertex(p[0], p[1], p[2], crestC, a * (0.85f + 0.4f * p[3]));
    }

    /**
     * A MINE box's face (Kelvin 2026-11-09 17:24 「水雷要六面都有纹理」), the rectangle from corner A of {@link #p3}
     * along to B and to D, wound as the box's faces are: as the flat mine's front reads, its dark core, its red rims
     * and three studs on each long edge, all within the face (17:25: nothing stands out of it), shaded by
     * {@code shade}.
     */
    private void mineFace(int A, int B, int D, float shade, float a) {
        float ux = p3[3 * B] - p3[3 * A];
        float uy = p3[3 * B + 1] - p3[3 * A + 1];
        float uz = p3[3 * B + 2] - p3[3 * A + 2];
        float vx = p3[3 * D] - p3[3 * A];
        float vy = p3[3 * D + 1] - p3[3 * A + 1];
        float vz = p3[3 * D + 2] - p3[3 * A + 2];
        float lu = (float) Math.sqrt(ux * ux + uy * uy + uz * uz);
        float lv = (float) Math.sqrt(vx * vx + vy * vy + vz * vz);
        if (!(lu > 0f) || !(lv > 0f)) return;
        float r = Math.min(MINE_RIM, 0.25f * Math.min(lu, lv));
        float ru = r / lu;
        float rv = r / lv;
        Color c = Theme.MINE_CORE;
        tmp.set(c.r * shade, c.g * shade, c.b * shade, 1f);
        facePart(A, B, D, ru, rv, 1f - ru, 1f - rv, c.a * 0.92f * a);
        Color m = Theme.MINE;
        tmp.set(m.r * shade, m.g * shade, m.b * shade, 1f);
        float ma = m.a * a;
        facePart(A, B, D, 0f, 0f, 1f, rv, ma);
        facePart(A, B, D, 0f, 1f - rv, 1f, 1f, ma);
        facePart(A, B, D, 0f, rv, ru, 1f - rv, ma);
        facePart(A, B, D, 1f - ru, rv, 1f, 1f - rv, ma);
        for (int k = 1; k <= 3; k++) { // studs at 1/4, 1/2, 3/4 of the long edges
            float t = k * 0.25f;
            if (lu >= lv) {
                facePart(A, B, D, t - ru, 0f, t + ru, 2f * rv, ma);
                facePart(A, B, D, t - ru, 1f - 2f * rv, t + ru, 1f, ma);
            } else {
                facePart(A, B, D, 0f, t - rv, 2f * ru, t + rv, ma);
                facePart(A, B, D, 1f - 2f * ru, t - rv, 1f, t + rv, ma);
            }
        }
    }

    /** Scratch polygons of {@link #columnFace}: (across, along) pairs. */
    private final float[] qa = new float[16], qb = new float[16];

    /**
     * A LANE MINE column's long face (Kelvin 2026-11-10 01:13 「四面都是那种红色斜线那种」), the rectangle from corner A of
     * {@link #p3} across to B and along to D, wound as the box's faces are, shaded by {@code shade}: as the column's
     * flat front reads ({@link NoteRenderer#paintLaneMineColumn}), its {@code mineCore} fill, the 45° {@code mine}
     * stripes drifting toward its line ({@code off}, {@link NoteShapes#stripeOffset}), its rims along both long edges
     * and its tail cap, all the way up (01:36 「这个纹理还是没有到顶」). Across it runs from {@code sA} to {@code sB} round
     * the column (the front's x carried on round its corners, so the stripes run on round them); along, from
     * {@code yA} to {@code yD} (0 at the column's leading edge).
     */
    private void columnFace(int A, int B, int D, float sA, float sB, float yA, float yD, float shade, float a,
                            float off) {
        float du = sB - sA;
        float dv = yD - yA;
        float len = Math.abs(dv);
        if (du == 0f || dv == 0f) return;
        Color c = Theme.MINE_CORE;
        tmp.set(c.r * shade, c.g * shade, c.b * shade, 1f);
        facePart(A, B, D, 0f, 0f, 1f, 1f, c.a * NoteShapes.LANE_MINE_FILL_A * a);
        Color m = Theme.MINE;
        tmp.set(m.r * shade, m.g * shade, m.b * shade, 1f);
        float lo = Math.min(sA, sB);
        float hi = Math.max(sA, sB);
        float p = NoteShapes.stripeAxisPeriod();
        float sw = NoteShapes.stripeAxisWidth();
        float sa = m.a * NoteShapes.STRIPE_A * a;
        boolean flip = du < 0f != dv < 0f; // across or along runs backwards: the winding turns over
        // stripe k lies between the 45° lines y = s + c and y = s + c + sw, c = off + k·p, as on the front
        int k1 = (int) Math.floor((len - lo - off) / p);
        for (int k = (int) Math.ceil((-hi - sw - off) / p); k <= k1; k++) {
            float cc = off + k * p;
            qa[0] = lo;
            qa[1] = lo + cc;
            qa[2] = hi;
            qa[3] = hi + cc;
            qa[4] = hi;
            qa[5] = hi + cc + sw;
            qa[6] = lo;
            qa[7] = lo + cc + sw;
            int nv = clipAlong(qa, 4, qb, 0f, false);
            nv = clipAlong(qb, nv, qa, len, true);
            for (int j = 1; j + 1 < nv; j++) { // a fan
                stripePoint(A, B, D, 0, sA, du, yA, dv, sa);
                stripePoint(A, B, D, flip ? j + 1 : j, sA, du, yA, dv, sa);
                stripePoint(A, B, D, flip ? j : j + 1, sA, du, yA, dv, sa);
            }
        }
        float ma = m.a * a;
        float ru = Math.min(0.25f, NoteShapes.LANE_MINE_RIM / Math.abs(du));
        facePart(A, B, D, 0f, 0f, ru, 1f, ma);
        facePart(A, B, D, 1f - ru, 0f, 1f, 1f, ma);
        float cap = Math.min(NoteShapes.LANE_MINE_CAP, len) / len;
        if (dv > 0f) facePart(A, B, D, 0f, 1f - cap, 1f, 1f, ma);
        else facePart(A, B, D, 0f, 0f, 1f, cap, ma);
    }

    /** Clips polygon {@code in} ({@code n} (across, along) pairs) to along ≥ b, or ≤ b when {@code below}. */
    private static int clipAlong(float[] in, int n, float[] out, float b, boolean below) {
        int m = 0;
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            float yi = in[2 * i + 1];
            float yj = in[2 * j + 1];
            boolean ini = below ? yi <= b : yi >= b;
            if (ini) {
                out[2 * m] = in[2 * i];
                out[2 * m++ + 1] = yi;
            }
            if (ini != (below ? yj <= b : yj >= b)) {
                float t = (b - yi) / (yj - yi);
                out[2 * m] = in[2 * i] + t * (in[2 * j] - in[2 * i]);
                out[2 * m++ + 1] = b;
            }
        }
        return m;
    }

    /** {@link #columnFace}'s point j of {@link #qa} on its face. */
    private void stripePoint(int A, int B, int D, int j, float sA, float du, float yA, float dv, float a) {
        facePoint(A, B, D, (qa[2 * j] - sA) / du, (qa[2 * j + 1] - yA) / dv, a);
    }

    /** The part [u0, u1] × [v0, v1] of {@link #mineFace}'s face, u along A→B, v along A→D, in {@link #tmp}. */
    private void facePart(int A, int B, int D, float u0, float v0, float u1, float v1, float a) {
        facePoint(A, B, D, u0, v0, a);
        facePoint(A, B, D, u1, v0, a);
        facePoint(A, B, D, u1, v1, a);
        facePoint(A, B, D, u0, v0, a);
        facePoint(A, B, D, u1, v1, a);
        facePoint(A, B, D, u0, v1, a);
    }

    private void facePoint(int A, int B, int D, float u, float v, float a) {
        int o = 3 * A;
        vertex(p3[o] + u * (p3[3 * B] - p3[o]) + v * (p3[3 * D] - p3[o]),
            p3[o + 1] + u * (p3[3 * B + 1] - p3[o + 1]) + v * (p3[3 * D + 1] - p3[o + 1]),
            p3[o + 2] + u * (p3[3 * B + 2] - p3[o + 2]) + v * (p3[3 * D + 2] - p3[o + 2]), tmp, a);
    }

    /** A vertex at corner c of {@link #p3} in colour {@link #tmp}. */
    private void corner(int c, float a) {
        vertex(p3[3 * c], p3[3 * c + 1], p3[3 * c + 2], tmp, a);
    }

    private void tint(int k, float shade) {
        tmp.set(boxes[k + 5] * shade, boxes[k + 6] * shade, boxes[k + 7] * shade, 1f);
    }

    /** Sets the column colours ({@link #face} …) for a lane {@code k} red as a mine lane (0: the usual blue). */
    private void tint(float k) {
        face.set(FACE).lerp(MINE_FACE, k);
        edge.set(EDGE).lerp(Theme.MINE, k);
        plane.set(PLANE).lerp(MINE_PLANE, k);
        rim.set(Color.WHITE).lerp(MINE_LIGHT, k);
    }

    private void begin(int type) {
        if (shapes == null) shapes = new ImmediateModeRenderer20(MAX_VERTICES, false, true, 0);
        if (primitive != 0) shapes.end();
        else {
            Gdx.gl.glEnable(GL20.GL_BLEND);
            Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
        }
        primitive = type;
        shapes.begin(cam.combined, type);
    }

    private void end() {
        if (primitive != 0) shapes.end();
        primitive = 0;
    }

    private void vertex(float x, float y, float z, Color c, float a) {
        if (curFrame >= 0) { // a turned lane's or sea's: through its frame
            int o = curFrame * FRAME_FLOATS;
            float fx = frames[o] * x + frames[o + 1] * y + frames[o + 2] * z + frames[o + 9];
            float fy = frames[o + 3] * x + frames[o + 4] * y + frames[o + 5] * z + frames[o + 10];
            z = frames[o + 6] * x + frames[o + 7] * y + frames[o + 8] * z + frames[o + 11];
            x = fx;
            y = fy;
        }
        int per = primitive == GL20.GL_LINES ? 2 : 6;
        if (shapes.getNumVertices() % per == 0 && shapes.getNumVertices() + per > shapes.getMaxVertices()) {
            shapes.end();
            shapes.begin(cam.combined, primitive);
        }
        shapes.color(c.r, c.g, c.b, MathUtils.clamp(a, 0f, 1f));
        shapes.vertex(x, y, z);
    }

    /**
     * The edges of the veils showing in 3D, over the water the veil renderer drew (Kelvin 2026-11-09 21:21
     * 「椭球和长方体可以」, the preview Kelvin saw): a box's twelve, an ellipsoid's rings across its own z axis; none for a
     * curtain or round an eye inside one. Call outside the batch.
     */
    void drawVolumes(Volumes7 v, float alpha) {
        if (!active || v == null || v.count() == 0 || !(alpha > 0.003f)) return;
        frame(-1);
        begin(GL20.GL_LINES);
        for (int k = 0; k < v.count(); k++) {
            if (v.curtain(k) || v.kind(k) == Volumes7.EVERYWHERE) continue;
            if (v.ellipsoid(k)) {
                for (int j = -2; j <= 2; j++) volumeRing(v, k, j / 3f, VOLUME_RING_A * alpha);
                continue;
            }
            for (int i = 0; i < 8; i++) {
                for (int bit = 1; bit < 8; bit <<= 1) { // each edge once: from the corner without the bit
                    if ((i & bit) != 0) continue;
                    volumeCorner(v, k, i, VOLUME_EDGE_A * alpha);
                    volumeCorner(v, k, i | bit, VOLUME_EDGE_A * alpha);
                }
            }
        }
        end();
    }

    /** Corner i (bits: +x, +y, +z) of box k as a line vertex. */
    private void volumeCorner(Volumes7 v, int k, int i, float a) {
        float sx = (i & 1) == 0 ? -1f : 1f, sy = (i & 2) == 0 ? -1f : 1f, sz = (i & 4) == 0 ? -1f : 1f;
        vertex(v.centre(k, 0) + sx * v.axis(k, 0, 0) + sy * v.axis(k, 1, 0) + sz * v.axis(k, 2, 0),
            v.centre(k, 1) + sx * v.axis(k, 0, 1) + sy * v.axis(k, 1, 1) + sz * v.axis(k, 2, 1),
            v.centre(k, 2) + sx * v.axis(k, 0, 2) + sy * v.axis(k, 1, 2) + sz * v.axis(k, 2, 2), VOLUME_EDGE, a);
    }

    /** The ring of ellipsoid k at {@code t} (−1..1) along its own z axis, as line pieces. */
    private void volumeRing(Volumes7 v, int k, float t, float a) {
        float f = (float) Math.sqrt(1f - t * t);
        float px = 0f, py = 0f, pz = 0f;
        for (int s = 0; s <= RING_STEPS; s++) {
            float c = f * MathUtils.cos(MathUtils.PI2 * s / RING_STEPS);
            float n = f * MathUtils.sin(MathUtils.PI2 * s / RING_STEPS);
            float x = v.centre(k, 0) + t * v.axis(k, 2, 0) + c * v.axis(k, 0, 0) + n * v.axis(k, 1, 0);
            float y = v.centre(k, 1) + t * v.axis(k, 2, 1) + c * v.axis(k, 0, 1) + n * v.axis(k, 1, 1);
            float z = v.centre(k, 2) + t * v.axis(k, 2, 2) + c * v.axis(k, 0, 2) + n * v.axis(k, 1, 2);
            if (s > 0) {
                vertex(px, py, pz, VOLUME_EDGE, a);
                vertex(x, y, z, VOLUME_EDGE, a);
            }
            px = x;
            py = y;
            pz = z;
        }
    }

    /** Frees the GL resources. */
    void dispose() {
        if (shapes != null) shapes.dispose();
        shapes = null;
        if (tapeQuads != null) {
            tapeQuads.dispose();
            tapeLines.dispose();
        }
        tapeQuads = tapeLines = null;
        if (lanes != null) lanes.dispose();
        lanes = null;
        if (boxFaces != null) boxFaces.dispose();
        boxFaces = null;
        if (mineStripes != null) mineStripes.dispose();
        mineStripes = null;
        laneFx.dispose();
        lanesLay = null;
    }
}
