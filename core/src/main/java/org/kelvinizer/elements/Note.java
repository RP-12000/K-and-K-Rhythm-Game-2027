package org.kelvinizer.elements;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 谱面中的一个音符（v2 模型）：位置、旋转、透明度和尾长都是谱面拍数的纯函数。轨道水雷碰到判定线后就固定在线上。
 *
 * <p>One note of a chart (format v2 model, ARCHITECTURE §13.2). Chart data is immutable; the
 * derived indices ({@link #index()}, {@link #laneIndex()}, {@link #slot()}, groups, sync,
 * {@link #sharesBeat()}, ms times) are filled once when the owning {@link Chart} is built.
 *
 * <p>Runtime judgement state (judged, grade, held, …) does not live here: the engine keeps it
 * in arrays indexed by {@link #index()}, so a chart can be replayed without reloading.
 *
 * <p>Motion (all pure functions of the chart beat, no allocation):
 * <ul>
 *   <li>{@link #positionAt}: distance from the note's judgement line in ref units (lower-line
 *       notes sit at {@code lineY + pos}, upper-line notes at {@code lineY − pos}). Outside its
 *       movement events a note is parked at {@link #HIDDEN_POSITION}, except a hold (or a TIDE
 *       STREAM) after its judgement time, whose head sticks to the line (0). A LANE MINE is
 *       <b>pinned</b> from its judgement beat on (Kelvin 2026-10-12 03:03: 「轨道水雷没法上下移动。碰到判定线就不能再动了」):
 *       distance exactly 0 and angle frozen at {@code angleAt(judgement)}, whatever movement or
 *       rotation events follow.</li>
 *   <li><b>Authored motion is used as written</b> (Kelvin 2026-10-13): beats no movement event
 *       covers are off screen, also just before the judgement, so a note can show its motion
 *       early and be judged later unseen. A missed tap goes on past the line only when a
 *       movement event reaches the judgement (within {@link #APPROACH_PROBE_BEATS}): it follows its
 *       events, and after the last one keeps that event's end speed, position and angle alike, like
 *       inertia (Kelvin 2026-10-27: 「按照最后的事件延续吧，保留速度的那个值」).</li>
 *   <li><b>Default approach</b>: only a note with <b>no</b> movement events moves
 *       {@link #DEFAULT_SPAWN_DISTANCE} → 0 linearly over the {@link #DEFAULT_APPROACH_BEATS}
 *       beats before its judgement (the speed of the shipped charts) and
 *       {@link #usesDefaultApproach()} is true. Exception (Kelvin 2026-10-12 21:09, as in the
 *       original game): when its authored {@code appearance} is at or after its judgement it has no
 *       approach. A tap, TIDE drop or mine stays hidden (a judgement point cued by another note,
 *       e.g. a bouncing one), and a hold, TIDE STREAM or LANE MINE appears on its line at its
 *       judgement and shrinks to its end. Format v1 charts keep their old look: the converter
 *       gives every v1 note whose motion misses its judgement the default approach as its
 *       movement ({@link #v1NeedsApproach}).</li>
 *   <li>{@link #angleAt} (degrees, base 0) and {@link #opacityAt} (base 1, from
 *       {@code DisappearEvents}). The note turns about its <b>pivot</b> (Kelvin 2026-10-16:
 *       「旋转一个note可以选择旋转中心的坐标，以这个note的几何中心为原点」): {@link #pivotX()},
 *       {@link #pivotY()} in reference units in the note's own frame (a sky note's frame is turned
 *       180° with it), origin (0, 0) = the centre of its head (a hold, TIDE STREAM or LANE MINE:
 *       the centre of its base, the tail left out; a TIDE: the middle of the on-screen part of its
 *       bar), the default. A lane note may turn about an absolute point of the screen instead, its
 *       {@link #orbit()} (公转, Kelvin 2026-10-29), which can move and carries the note with it. Drawing only.</li>
 *   <li>{@link #tailHeightAt}: visible tail length of a hold, TIDE STREAM band or LANE MINE
 *       column: the containing {@code HeightEvents} event's value (ARCHITECTURE §20 "Tail
 *       motion": a bar may keep growing while held), else the default rule ({@code height} until
 *       the judgement, then shrinking linearly to 0 at the end); never negative. Visual only:
 *       judging, {@link #endBeat()} and scoring never read it.</li>
 * </ul>
 *
 * <p><b>TIDE STREAM</b> (ARCHITECTURE §19): a {@link NoteType#UNIVERSAL universal} note with a
 * positive {@code duration} (beats; {@code height} is its band length in ref units, as for holds).
 * {@link #isTideStream()} tells it from the TIDE drop (a universal note without duration); it
 * pins to its line after its judgement like a hold and {@link #endBeat()} / {@link #endMs()}
 * include the duration.
 *
 * <p><b>LANE MINE</b> (轨道水雷, ARCHITECTURE §20): a {@link NoteType#MINE mine} with a positive
 * {@code duration}. It blocks its lane on its line from its judgement (when it reaches the line;
 * {@code Params.LANE_MINE_LEAD_MS} is 0) until {@link #endMs()} (half-open); {@link #isLaneMine()}
 * tells it from a plain mine. Like a hold it is {@link #isSustained() sustained}: its head stops on
 * the line and its column (length {@link #tailHeightAt}) follows it.
 *
 * <p>{@link #trails()} are the note's afterimage trail segments (ARCHITECTURE §17; several since
 * 2026-10-14, each with its own window and look), {@link #glitches()} its glitch segments
 * (CHART_FORMAT_v4 §6.9) and {@link #distortions()} its distortion segments (§6.11): drawing only, never read by
 * the engine; empty when the chart gives none.
 * {@link #trail()} is the first trail segment ({@link NoteTrail#NONE} when there is none).
 */
public final class Note {
    /** Movement value outside every movement event: far off screen. */
    public static final float HIDDEN_POSITION = 2000f;
    /**
     * Start distance of the default approach (ref units; where the shipped charts spawn notes; 972 when 1080 high).
     * Kept at 1080 when the lines moved to 1080 / 120 (Kelvin 2026-10-19 15:19: 「默认下落改为两拍1080的距离」).
     */
    public static final float DEFAULT_SPAWN_DISTANCE = 1080f;
    /** Length of the default approach in beats (1080 over 2 beats: the shipped charts' 540 units/beat). */
    public static final float DEFAULT_APPROACH_BEATS = 2f;
    /**
     * Movement ending at most this long before the judgement (1/32 beat, about 10 ms at 182 BPM)
     * still reaches it: shorter gaps are float rounding of the authoring tool.
     */
    public static final float APPROACH_PROBE_BEATS = 1f / 32f;

    private final NoteType type;
    private final Line line;
    private final int laneId;
    private final float appearance;
    private final float judgement;
    private final float duration;
    private final float height;
    private final List<Events> movementEvents;
    private final List<Events> rotationEvents;
    private final List<Events> disappearEvents;
    /** {@code HeightEvents} (tail length), kept only for sustained notes; empty otherwise. */
    private final List<Events> heightEvents;
    /** Movement used for positioning: the authored events, or the default approach. */
    private final List<Events> motion;
    private final boolean defaultApproach;
    /** Position at the judgement beat (the line for the default approach), for extrapolation. */
    private final float positionAtJudgement;
    private final float visibleFrom;
    private final float lastVelocity;
    /** Angle at the judgement beat, where a LANE MINE freezes (0 for other notes). */
    private final float pinnedAngle;
    private final float pivotX;
    private final float pivotY;
    private final NoteTrail trail;
    private final List<NoteTrail> trails;
    private final List<NoteGlitch> glitches;
    private final List<NoteDistortion> distortions;
    private final float waveSpeed;
    private final float offsetX;
    private final List<Events> offsetXEvents;
    private final float orbitFrom;
    private final float orbitTo;
    private final NoteOrbit orbit;
    private final boolean fake;

    /** The lane as written when it is a decimal between two lanes ({@link #between(float)}), else NaN. */
    private float lanePos = Float.NaN;
    /** Where its file put it ({@link #writtenAt()}), NaN when that is where it is judged. */
    private float writtenAt = Float.NaN;
    /** A STREAM whose lane changes while it is held ({@link #heldShift}). */
    private final boolean rides;

    // Derived, set once by Chart.
    int index = -1;
    int laneIndex = -1;
    /** How far a key between two lanes is from lane {@link #laneIndex} toward the next one, 0 (in it) to 1. */
    float laneFrac;
    /** The binding id of the TIDE a key is bound to ({@link #onSea}); 0 for a key in a lane. */
    private int boundTo;
    /** A TIDE's binding id ({@link #bind(int)}); 0 for a note that carries no bound keys. */
    private int bindId;
    /** A TIDE drawn as a bar of its own length ({@link #span}): its middle and length (0 allowed). */
    private float spanX, spanWidth;
    /** True once {@link #span} gave this TIDE a length; false for one across the window. */
    private boolean spanned;
    /** A TIDE's length and wave speed over time ({@link #shape}), sorted; empty for none. */
    private List<Events> widthEvents = Collections.emptyList(), waveSpeedEvents = Collections.emptyList();
    /** A key on a sea: its x, reference units right of the screen's centre line. */
    private float freeX;
    /** The sea of the TIDE a key is bound to ({@link #boundTo}), set by the chart. */
    Sea sea;
    int slot = -1;
    int groupStart = -1;
    int groupSize = 1;
    int syncStart = -1;
    int syncSize = 1;
    boolean sharesBeat;
    double judgementMs;
    double endMs;

    /**
     * @param type            note type
     * @param line            judgement line
     * @param laneId          lane id (0 only for the inserted lane 0, CHART_FORMAT_v4 §3.6; ignored and
     *                        stored as 0 for universal)
     * @param appearance      authored appearance beat (NaN = derive from the events)
     * @param judgement       judgement beat (finite)
     * @param duration        length in beats of a hold, a TIDE STREAM (universal) or a LANE MINE
     *                        (mine); ignored for taps; negative, NaN or infinite → 0 (a universal
     *                        note with 0 is a TIDE drop, a mine with 0 a plain mine)
     * @param height          hold tail / TIDE STREAM band / LANE MINE column length in ref units (NaN → 0)
     * @param movementEvents  {@code MovementEvents} (copied and sorted; null = none)
     * @param rotationEvents  {@code RotationEvents}
     * @param disappearEvents {@code DisappearEvents} (note opacity)
     * @throws IllegalArgumentException for a null type / line or a non-finite judgement
     */
    public Note(NoteType type, Line line, int laneId, float appearance, float judgement, float duration,
                float height, List<Events> movementEvents, List<Events> rotationEvents,
                List<Events> disappearEvents) {
        this(type, line, laneId, appearance, judgement, duration, height, movementEvents, rotationEvents,
            disappearEvents, NoteTrail.NONE);
    }

    /**
     * Same as the constructor without a trail, plus the note's afterimage trail.
     *
     * @param trail afterimage trail (null = {@link NoteTrail#NONE})
     */
    public Note(NoteType type, Line line, int laneId, float appearance, float judgement, float duration,
                float height, List<Events> movementEvents, List<Events> rotationEvents,
                List<Events> disappearEvents, NoteTrail trail) {
        this(type, line, laneId, appearance, judgement, duration, height, movementEvents, rotationEvents,
            disappearEvents, null, trail);
    }

    /**
     * Same as the constructor with a trail, plus the note's {@code HeightEvents}.
     *
     * @param heightEvents visible tail length events (copied and sorted; null = none; kept only
     *                     for holds, TIDE STREAMs and LANE MINEs)
     * @param trail        afterimage trail (null = {@link NoteTrail#NONE})
     */
    public Note(NoteType type, Line line, int laneId, float appearance, float judgement, float duration,
                float height, List<Events> movementEvents, List<Events> rotationEvents,
                List<Events> disappearEvents, List<Events> heightEvents, NoteTrail trail) {
        this(type, line, laneId, appearance, judgement, duration, height, movementEvents, rotationEvents,
            disappearEvents, heightEvents, trail == null ? null : Collections.singletonList(trail), null);
    }

    /**
     * Same as the constructor with {@code HeightEvents} and a trail, with any number of trail
     * segments and the note's glitch segments (CHART_FORMAT_v4 §6.8–§6.9).
     *
     * @param trails   afterimage trail segments (null = none; {@link NoteTrail#NONE} entries and
     *                 nulls are left out)
     * @param glitches glitch segments (null = none; nulls are left out; kept sorted by
     *                 {@code from}, stable)
     */
    public Note(NoteType type, Line line, int laneId, float appearance, float judgement, float duration,
                float height, List<Events> movementEvents, List<Events> rotationEvents,
                List<Events> disappearEvents, List<Events> heightEvents, List<NoteTrail> trails,
                List<NoteGlitch> glitches) {
        this(type, line, laneId, appearance, judgement, duration, height, movementEvents, rotationEvents,
            disappearEvents, heightEvents, trails, glitches, 0f, 0f);
    }

    /**
     * Same as the constructor with trail segments and glitches, plus the rotation pivot (CHART_FORMAT
     * §6.1.1, Kelvin 2026-10-16).
     *
     * @param pivotX pivot x in reference units in the note's own frame, from the origin ({@link #pivotX()};
     *               NaN or infinite → 0)
     * @param pivotY pivot y, likewise (−20 = the edge of a DROP that faces its line)
     */
    public Note(NoteType type, Line line, int laneId, float appearance, float judgement, float duration,
                float height, List<Events> movementEvents, List<Events> rotationEvents,
                List<Events> disappearEvents, List<Events> heightEvents, List<NoteTrail> trails,
                List<NoteGlitch> glitches, float pivotX, float pivotY) {
        this(type, line, laneId, appearance, judgement, duration, height, movementEvents, rotationEvents,
            disappearEvents, heightEvents, trails, glitches, pivotX, pivotY, null);
    }

    /**
     * Same as the constructor with the rotation pivot, plus the note's distortion segments (CHART_FORMAT_v4 §6.11,
     * Kelvin 2026-10-23 16:57).
     *
     * @param distortions distortion segments (null = none; nulls are left out; kept sorted by {@code from}, stable)
     */
    public Note(NoteType type, Line line, int laneId, float appearance, float judgement, float duration,
                float height, List<Events> movementEvents, List<Events> rotationEvents,
                List<Events> disappearEvents, List<Events> heightEvents, List<NoteTrail> trails,
                List<NoteGlitch> glitches, float pivotX, float pivotY, List<NoteDistortion> distortions) {
        this(type, line, laneId, appearance, judgement, duration, height, movementEvents, rotationEvents,
            disappearEvents, heightEvents, trails, glitches, pivotX, pivotY, distortions, 0f);
    }

    /**
     * Same as the constructor with distortions, plus how fast a TIDE's wave flows sideways (Kelvin 2026-10-28 00:33
     * 「加一个参数吧，就是可以让这些波动起来的那种」).
     *
     * @param waveSpeed waves per beat, positive to the right ({@link #waveSpeed()}; kept only on a TIDE or TIDE
     *                  STREAM, NaN or infinite → 0)
     */
    public Note(NoteType type, Line line, int laneId, float appearance, float judgement, float duration,
                float height, List<Events> movementEvents, List<Events> rotationEvents,
                List<Events> disappearEvents, List<Events> heightEvents, List<NoteTrail> trails,
                List<NoteGlitch> glitches, float pivotX, float pivotY, List<NoteDistortion> distortions,
                float waveSpeed) {
        this(type, line, laneId, appearance, judgement, duration, height, movementEvents, rotationEvents,
            disappearEvents, heightEvents, trails, glitches, pivotX, pivotY, distortions, waveSpeed, 0f);
    }

    /**
     * Same as the constructor with a wave speed, plus a sideways shift of a lane note off its lane's centre (Kelvin
     * 2026-10-28 01:47 「能否修改一下游戏的底层架构来让这种旋转得以实现」: with it and a pivot, any shape of notes turns
     * about one point).
     *
     * @param offsetX reference units to the right on screen ({@link #offsetX()}; lane notes and TIDEs only, NaN or
     *                infinite → 0)
     */
    public Note(NoteType type, Line line, int laneId, float appearance, float judgement, float duration,
                float height, List<Events> movementEvents, List<Events> rotationEvents,
                List<Events> disappearEvents, List<Events> heightEvents, List<NoteTrail> trails,
                List<NoteGlitch> glitches, float pivotX, float pivotY, List<NoteDistortion> distortions,
                float waveSpeed, float offsetX) {
        this(type, line, laneId, appearance, judgement, duration, height, movementEvents, rotationEvents,
            disappearEvents, heightEvents, trails, glitches, pivotX, pivotY, distortions, waveSpeed, offsetX, null);
    }

    /**
     * Same as the constructor with a sideways shift, plus events that move the shift over time (Kelvin 2026-10-28
     * 02:19: the snowflake slides right and left while it turns).
     *
     * @param offsetXEvents sideways shift by beat ({@link #offsetXAt}; lane notes and TIDEs only, null for none)
     */
    public Note(NoteType type, Line line, int laneId, float appearance, float judgement, float duration,
                float height, List<Events> movementEvents, List<Events> rotationEvents,
                List<Events> disappearEvents, List<Events> heightEvents, List<NoteTrail> trails,
                List<NoteGlitch> glitches, float pivotX, float pivotY, List<NoteDistortion> distortions,
                float waveSpeed, float offsetX, List<Events> offsetXEvents) {
        this(type, line, laneId, appearance, judgement, duration, height, movementEvents, rotationEvents,
            disappearEvents, heightEvents, trails, glitches, pivotX, pivotY, distortions, waveSpeed, offsetX,
            offsetXEvents, null);
    }

    /**
     * Same as the constructor with sideways shift events, plus an orbit centre (Kelvin 2026-10-29 19:04: the key turns
     * about an absolute point of the screen, 公转, and moves with it).
     *
     * @param orbit the absolute centre the note turns about instead of its pivot ({@link #orbit()}; lane notes only,
     *              null for none)
     */
    public Note(NoteType type, Line line, int laneId, float appearance, float judgement, float duration,
                float height, List<Events> movementEvents, List<Events> rotationEvents,
                List<Events> disappearEvents, List<Events> heightEvents, List<NoteTrail> trails,
                List<NoteGlitch> glitches, float pivotX, float pivotY, List<NoteDistortion> distortions,
                float waveSpeed, float offsetX, List<Events> offsetXEvents, NoteOrbit orbit) {
        this(type, line, laneId, appearance, judgement, duration, height, movementEvents, rotationEvents,
            disappearEvents, heightEvents, trails, glitches, pivotX, pivotY, distortions, waveSpeed, offsetX,
            offsetXEvents, orbit, false);
    }

    /**
     * Same as the constructor with an orbit centre, plus the decoration flag (Kelvin 2026-11-02).
     *
     * @param fake a decoration that is only drawn ({@link #fake()}; tap, hold, mine, TIDE and red TIDE only, else
     *             ignored)
     */
    public Note(NoteType type, Line line, int laneId, float appearance, float judgement, float duration,
                float height, List<Events> movementEvents, List<Events> rotationEvents,
                List<Events> disappearEvents, List<Events> heightEvents, List<NoteTrail> trails,
                List<NoteGlitch> glitches, float pivotX, float pivotY, List<NoteDistortion> distortions,
                float waveSpeed, float offsetX, List<Events> offsetXEvents, NoteOrbit orbit, boolean fake) {
        if (type == null || line == null) throw new IllegalArgumentException("note type and line are required");
        if (Float.isNaN(judgement) || Float.isInfinite(judgement)) {
            throw new IllegalArgumentException("note judgement must be finite: " + judgement);
        }
        this.type = type;
        this.line = line;
        this.laneId = type.inLane() ? laneId : 0;
        this.judgement = judgement == 0f ? 0f : judgement; // folds −0 into +0 so == and compare agree
        this.duration = type.sustainable() && duration > 0f && duration < Float.POSITIVE_INFINITY ? duration : 0f;
        this.height = Float.isNaN(height) || Float.isInfinite(height) ? 0f : height;
        this.movementEvents = Events.sortedCopy(movementEvents);
        this.rotationEvents = Events.sortedCopy(rotationEvents);
        this.disappearEvents = Events.sortedCopy(disappearEvents);
        this.heightEvents = isSustained() ? Events.sortedCopy(heightEvents) : Collections.<Events>emptyList();
        this.defaultApproach = this.movementEvents.isEmpty()
            && !appearsAtJudgement(this.movementEvents, appearance, this.judgement);
        this.motion = defaultApproach ? Collections.singletonList(defaultApproachEvent(this.judgement))
            : this.movementEvents;
        // the slide past the line starts where the motion reaching the judgement leaves the note
        Events atJudgement = activeAt(this.motion, this.judgement, false);
        this.positionAtJudgement = atJudgement != null && atJudgement.endTime() >= this.judgement - APPROACH_PROBE_BEATS
            ? atJudgement.valueAt(this.judgement) : HIDDEN_POSITION;
        float from = this.judgement;
        if (!this.motion.isEmpty()) from = Math.min(from, this.motion.get(0).startTime());
        if (!this.rotationEvents.isEmpty()) from = Math.min(from, this.rotationEvents.get(0).startTime());
        if (!this.disappearEvents.isEmpty()) from = Math.min(from, this.disappearEvents.get(0).startTime());
        this.visibleFrom = from;
        this.appearance = Float.isNaN(appearance) || Float.isInfinite(appearance) ? from : appearance;
        this.lastVelocity = atJudgement != null ? endSpeed(atJudgement) : 0f;
        this.pinnedAngle = isBlockMine() ? Events.calculateValue(this.rotationEvents, this.judgement, 0f) : 0f;
        this.pivotX = finiteOrZero(pivotX);
        this.pivotY = finiteOrZero(pivotY);
        this.trails = visibleTrails(trails);
        this.trail = this.trails.isEmpty() ? NoteTrail.NONE : this.trails.get(0);
        this.glitches = sortedGlitches(glitches);
        this.distortions = sortedDistortions(distortions);
        this.waveSpeed = type.inLane() ? 0f : finiteOrZero(waveSpeed);
        // a TIDE slides too (2026-12-02), drawn only when it has a length (span; ChartMapper drops it otherwise)
        boolean slides = type.inLane() || type == NoteType.UNIVERSAL || type == NoteType.TIDE_MINE;
        this.offsetX = slides ? finiteOrZero(offsetX) : 0f;
        this.offsetXEvents = slides ? Events.sortedCopy(offsetXEvents) : Collections.<Events>emptyList();
        this.rides = type == NoteType.HOLD && ridesLanes(this.offsetXEvents, judgement, judgement + duration);
        this.orbit = type.inLane() ? orbit : null;
        this.fake = fake && (type.inLane() || type == NoteType.UNIVERSAL || type == NoteType.TIDE_MINE);
        // a radius orbit is in effect from its first event (centre, radius or angle) to its last, or always without one
        float of = Float.POSITIVE_INFINITY;
        float ot = Float.NEGATIVE_INFINITY;
        if (this.orbit != null && this.orbit.polar()) {
            for (List<Events> l : Arrays.asList(this.orbit.xEvents(), this.orbit.yEvents(), this.orbit.radiusEvents(),
                this.orbit.angleEvents())) {
                for (Events e : l) {
                    of = Math.min(of, e.startTime());
                    ot = Math.max(ot, e.endTime());
                }
            }
            if (of > ot) {
                of = Float.NEGATIVE_INFINITY;
                ot = Float.POSITIVE_INFINITY;
            }
        }
        this.orbitFrom = of;
        this.orbitTo = ot;
    }

    private static float finiteOrZero(float v) {
        return Float.isNaN(v) || Float.isInfinite(v) || v == 0f ? 0f : v; // also folds −0 into +0
    }

    private static List<NoteTrail> visibleTrails(List<NoteTrail> in) {
        if (in == null || in.isEmpty()) return Collections.emptyList();
        List<NoteTrail> out = new ArrayList<>(in.size());
        for (NoteTrail t : in) {
            if (t != null && !t.isNone()) out.add(t);
        }
        return out.isEmpty() ? Collections.<NoteTrail>emptyList() : Collections.unmodifiableList(out);
    }

    private static List<NoteGlitch> sortedGlitches(List<NoteGlitch> in) {
        if (in == null || in.isEmpty()) return Collections.emptyList();
        List<NoteGlitch> out = new ArrayList<>(in.size());
        for (NoteGlitch g : in) {
            if (g != null) out.add(g);
        }
        if (out.isEmpty()) return Collections.emptyList();
        out.sort((a, b) -> Float.compare(a.from(), b.from())); // List.sort is stable
        return Collections.unmodifiableList(out);
    }

    private static List<NoteDistortion> sortedDistortions(List<NoteDistortion> in) {
        if (in == null || in.isEmpty()) return Collections.emptyList();
        List<NoteDistortion> out = new ArrayList<>(in.size());
        for (NoteDistortion d : in) {
            if (d != null) out.add(d);
        }
        if (out.isEmpty()) return Collections.emptyList();
        out.sort((a, b) -> Float.compare(a.from(), b.from())); // List.sort is stable
        return Collections.unmodifiableList(out);
    }

    /**
     * @return true for a note with no movement events whose authored appearance is at or after its
     *         judgement: it has no approach, as in the original game (a tap is never drawn, a bar
     *         appears on its line at its judgement), so it does not get the default approach
     */
    private static boolean appearsAtJudgement(List<Events> movement, float appearance, float judgement) {
        return movement.isEmpty() && !Float.isNaN(appearance) && !Float.isInfinite(appearance)
            && appearance >= judgement;
    }

    /**
     * The approach rule of format v1 (and of v2 before 2026-10-13): true when the movement events
     * do not cover the moment {@link #APPROACH_PROBE_BEATS} before the judgement and the note is
     * not an appearance-at-judgement one. Such a note moved with the default approach, so the
     * converter gives it {@link #defaultApproachEvent} as its movement.
     */
    public static boolean v1NeedsApproach(List<Events> movement, float appearance, float judgement) {
        List<Events> m = Events.sortedCopy(movement);
        return !appearsAtJudgement(m, appearance, judgement)
            && activeAt(m, judgement - APPROACH_PROBE_BEATS, true) == null;
    }

    /** @return the default approach as a movement event: 1080 → 0, linear, over the 2 beats before the judgement. */
    public static Events defaultApproachEvent(float judgement) {
        return new Events(Events.TYPE.Movement, judgement - DEFAULT_APPROACH_BEATS, judgement, DEFAULT_SPAWN_DISTANCE,
            0f, 1f);
    }

    /**
     * @return the event {@link Events#calculateValue} uses at {@code beat} (the last one starting
     *         at or before it), or null; with {@code covering} only when it also contains the beat
     */
    private static Events activeAt(List<Events> events, float beat, boolean covering) {
        Events active = null;
        for (int i = 0; i < events.size(); i++) {
            Events e = events.get(i);
            if (e.startTime() <= beat) active = e;
            else break;
        }
        if (active != null && covering && !active.contains(beat)) return null;
        return active;
    }

    // ------------------------------------------------------------------ chart data

    /** @return note type. */
    public NoteType type() { return type; }
    /** @return judgement line. */
    public Line line() { return line; }
    /** @return true for a sky-line note. */
    public boolean isUpper() { return line == Line.UPPER; }
    /** @return lane id (0 for universal notes; for a key {@link #between()} lanes the lane at or below it). */
    public int laneId() { return laneId; }

    /**
     * Puts a tap, hold, DRAG or MINE (a LANE MINE too) between two lanes (Kelvin 2026-11-27: 「drag允许写分数轨道」;
     * every key since 2026-12-03: 「直接把下面的这个判定线也允许放置无轨按键吧，drag和drop分开处理太麻烦了」; mines since
     * 2026-12-04: 「水雷和轨道水雷现在也改为无轨，允许放置在分数轨道上」): {@code pos} is a decimal
     * between two lane ids, 0 at the lower lane's centre, halfway on the border and 1 at the upper lane's centre (2.5
     * is the border of lanes 2 and 3; with lanes −1 and 1 and no lane 0, 0 is the centre line). Such a tap or hold
     * is judged by its own x, as a key on a sea ({@link #byX()}); such a mine is touched within its box about that x
     * ({@code LaneLayout.keyCentre}, {@code keyWidth}). Only before the note joins a chart.
     *
     * @return this note
     */
    public Note between(float pos) {
        if (index != -1) throw new IllegalStateException("note already belongs to a chart: " + this);
        if (type != NoteType.TAP && type != NoteType.HOLD && type != NoteType.DRAG && type != NoteType.MINE) {
            throw new IllegalArgumentException("only a tap, hold, DRAG or MINE lies between lanes: " + this);
        }
        if (Float.isNaN(pos) || Float.isInfinite(pos)) throw new IllegalArgumentException("lane " + pos);
        lanePos = pos;
        return this;
    }

    /**
     * Binds a tap, hold or DRAG to a TIDE (Kelvin 2026-11-27: 「可以在浪花上写按键，按键落在浪花上是垂直判定」;
     * 2026-11-28: 「落在浪花上的键就可以无轨排版了」): it belongs to no lane, lands at its own x on the height that
     * tide is at then and is judged by its column, {@link #FREE_WIDTH} wide, at any height. Only before the note
     * joins a chart.
     *
     * @param tide the binding id of the TIDE ({@link #bind(int)}), 1 or more
     * @param x    reference units right of the screen's centre line
     * @return this note
     */
    public Note onSea(int tide, float x) {
        if (index != -1) throw new IllegalStateException("note already belongs to a chart: " + this);
        if (type != NoteType.TAP && type != NoteType.HOLD && type != NoteType.DRAG) {
            throw new IllegalArgumentException("only a tap, hold or DRAG lands on a sea: " + this);
        }
        if (tide < 1 || Float.isNaN(x) || Float.isInfinite(x)) throw new IllegalArgumentException("sea " + tide);
        boundTo = tide;
        freeX = x;
        return this;
    }

    /**
     * Gives a TIDE or TIDE STREAM its binding id (Kelvin 2026-11-28: 「所有的浪花都带一个“绑定按键”的参数」): keys
     * written with that id ({@link #onSea}) land on it. Only before the note joins a chart.
     *
     * @param id 1 or more, its own among the chart's tides
     * @return this note
     */
    public Note bind(int id) {
        if (index != -1) throw new IllegalStateException("note already belongs to a chart: " + this);
        if (type != NoteType.UNIVERSAL && type != NoteType.TIDE_MINE) {
            throw new IllegalArgumentException("only a TIDE or a red TIDE carries bound keys: " + this);
        }
        if (id < 1) throw new IllegalArgumentException("binding id " + id);
        bindId = id;
        return this;
    }

    /**
     * Draws a TIDE as a bar {@code width} long whose middle is {@code x} right of the lanes' axis, instead of across
     * the window (Kelvin 2026-12-02: 「4个轨道长的红色浪花判定线」). Only the drawing: it still turns about its own
     * middle, its keys still land on it, and a real one is still judged on its whole line. Only before the note joins
     * a chart, and only for a TIDE or a red TIDE.
     *
     * @param x     reference units right of the lanes' axis
     * @param width reference units, 0 or more (Kelvin 2026-12-11 「0长度浪花可以被允许」: a TIDE of length 0 is not
     *              drawn, but its keys still land on it and a real one is still judged)
     * @return this note
     */
    public Note span(float x, float width) {
        if (index != -1) throw new IllegalStateException("note already belongs to a chart: " + this);
        if (type != NoteType.UNIVERSAL && type != NoteType.TIDE_MINE) {
            throw new IllegalArgumentException("only a TIDE or a red TIDE has a length: " + this);
        }
        if (!(width >= 0f) || Float.isInfinite(width) || Float.isNaN(x) || Float.isInfinite(x)) {
            throw new IllegalArgumentException("span " + x + " " + width);
        }
        spanX = x;
        spanWidth = width;
        spanned = true;
        return this;
    }

    /**
     * Gives a TIDE its length and wave speed as curves (Kelvin 2026-12-20: 「浪花…长度…作为可以改变的曲线参数出现」
     * 「波动速度也一样」): before the first event the written {@code width} / {@code waveSpeed} hold, after each event its
     * final value ({@link Events#heldValue}). The length only matters on a TIDE that has one ({@link #span}). Only
     * before the note joins a chart, and only for a TIDE or a red TIDE.
     *
     * @param width events of the length, reference units (null or empty for none)
     * @param wave  events of the wave speed, waves per beat (null or empty for none)
     * @return this note
     */
    public Note shape(List<Events> width, List<Events> wave) {
        if (index != -1) throw new IllegalStateException("note already belongs to a chart: " + this);
        if (type != NoteType.UNIVERSAL && type != NoteType.TIDE_MINE) {
            throw new IllegalArgumentException("only a TIDE or a red TIDE has a length or waves: " + this);
        }
        widthEvents = Events.sortedCopy(width);
        waveSpeedEvents = Events.sortedCopy(wave);
        return this;
    }

    /** @return the events of a TIDE's length ({@link #shape}), sorted (empty for none). */
    public List<Events> widthEvents() { return widthEvents; }

    /** @return the events of a TIDE's wave speed ({@link #shape}), sorted (empty for none). */
    public List<Events> waveSpeedEvents() { return waveSpeedEvents; }

    /** @return a {@link #spanned()} TIDE's length at {@code beat}, 0 or more ({@link #spanWidth} without events). */
    public float spanWidthAt(float beat) {
        if (widthEvents.isEmpty()) return spanWidth;
        return Math.max(0f, Events.heldValue(widthEvents, beat, spanWidth));
    }

    /** @return a TIDE's wave speed at {@code beat}, waves per beat ({@link #waveSpeed} without events). */
    public float waveSpeedAt(float beat) {
        return waveSpeedEvents.isEmpty() ? waveSpeed : Events.heldValue(waveSpeedEvents, beat, waveSpeed);
    }

    /**
     * @return how far a TIDE's waves have flowed by {@code beat}, in waves: the wave speed summed over the beats from
     *         0 ({@code waveSpeed × beat} without events), so a speed that changes never makes the waves jump
     */
    public float wavePhaseAt(float beat) {
        if (waveSpeedEvents.isEmpty() || beat <= 0f) return waveSpeed * beat;
        float at = 0f, held = waveSpeed, sum = 0f;
        for (Events e : waveSpeedEvents) {
            if (e.startTime() >= beat) break;
            float a = Math.max(at, e.startTime());
            sum += held * (a - at);
            float b = Math.min(e.endTime(), beat);
            if (b > a) {
                // Simpson's rule over the eased span: exact for linear, close for the editors' exponents
                float h = (b - a) / WAVE_STEPS, s = e.valueAt(a) + e.valueAt(b);
                for (int k = 1; k < WAVE_STEPS; k++) s += (k % 2 == 1 ? 4f : 2f) * e.valueAt(a + k * h);
                sum += s * h / 3f;
            }
            at = Math.max(a, b);
            held = e.finalValue();
        }
        return sum + held * Math.max(0f, beat - at);
    }

    /** Steps (even) of the sum over one eased wave speed event ({@link #wavePhaseAt}). */
    private static final int WAVE_STEPS = 8;

    /** @return true when TIDE {@code o} flows exactly as this one: the same wave speed and wave speed events. */
    public boolean sameWaves(Note o) {
        return waveSpeed == o.waveSpeed && waveSpeedEvents.equals(o.waveSpeedEvents);
    }

    /** @return true for a TIDE drawn as a bar of its own length ({@link #span}), false for one across the window. */
    public boolean spanned() { return spanned; }

    /** @return a {@link #spanned()} TIDE's middle, reference units right of the lanes' axis (0 for other notes). */
    public float spanX() { return spanX; }

    /** @return a {@link #spanned()} TIDE's length in reference units (0 for other notes). */
    public float spanWidth() { return spanWidth; }

    /** @return a TIDE's binding id ({@link #bind(int)}), 0 for a note that carries no bound keys. */
    public int bindId() { return bindId; }

    /** Width of a key on a sea, reference units: a lane of the default eight. */
    public static final float FREE_WIDTH = 240f;

    /** @return true for a key bound to a TIDE ({@link #onSea}): placed and judged by its own x, in no lane. */
    public boolean free() { return boundTo > 0; }

    /** @return a key on a sea: its x, reference units right of the screen's centre line; 0 for other notes. */
    public float x() { return freeX; }

    /** @return the binding id of the TIDE the key is bound to ({@link #bindId()}), 0 for a key in a lane. */
    public int boundTo() { return boundTo; }

    /** @return the sea the key lands on (set by the chart), null for a key in a lane. */
    public Sea sea() { return sea; }

    /** @return true for a key or mine written with a decimal lane ({@link #between(float)}). */
    public boolean between() { return !Float.isNaN(lanePos); }

    /**
     * @return true for a key placed by its own x, in no lane's stream: one on a sea ({@link #free()}) or between two
     *         lanes ({@link #between()}); its tap or hold head is a candidate of a touch near that x. A mine between
     *         two lanes is not a key: false
     */
    public boolean byX() { return free() || between() && type != NoteType.MINE; }

    /** @return the lane as written: the lane id, or the decimal of a key {@link #between()} lanes. */
    public float lanePos() { return Float.isNaN(lanePos) ? laneId : lanePos; }

    /**
     * @return how far the key is from lane {@link #laneIndex()} toward the next lane, 0 to 1 (0 for a key in its
     *         lane; set by the chart)
     */
    public float laneFrac() { return laneFrac; }
    /** @return authored appearance beat (informational; drawing uses {@link #visibleFrom()}). */
    public float appearance() { return appearance; }
    /** @return judgement beat. */
    public float judgement() { return judgement; }
    /** @return length in beats of a hold, a TIDE STREAM or a LANE MINE (0 for every other note). */
    public float duration() { return duration; }

    /**
     * @return true for a TIDE STREAM (潮汐): a universal note with a positive duration, held by
     *         a finger of its own on its line (ARCHITECTURE §19). A universal note without one is a TIDE drop.
     */
    public boolean isTideStream() { return type == NoteType.UNIVERSAL && duration > 0f; }

    /**
     * @return true for a LANE MINE (轨道水雷): a mine with a positive duration that blocks its lane
     *         on its line (ARCHITECTURE §20). A mine without one is a plain MINE.
     */
    public boolean isLaneMine() { return type == NoteType.MINE && duration > 0f; }

    /**
     * @return true for a TIDE MINE (浪花水雷) or TIDE STREAM MINE (潮汐水雷): a mine over its line's whole zone
     *         (Kelvin 2026-10-31)
     */
    public boolean isTideMine() { return type == NoteType.TIDE_MINE; }

    /**
     * @return true for a mine that blocks over {@code [T, end)} once it reaches the line: a LANE MINE (its lane) or a
     *         TIDE STREAM MINE (its line's whole zone)
     */
    public boolean isBlockMine() { return !type.judged() && duration > 0f; }

    /** @return true for a TIDE STREAM or a TIDE STREAM MINE: a band across the window follows its head. */
    public boolean hasTideBand() { return !type.inLane() && duration > 0f; }

    /**
     * @return true when the head sticks to the line after the judgement and a tail (hold ribbon,
     *         TIDE STREAM band, LANE MINE column) follows it: holds, TIDE STREAMs, LANE MINEs and TIDE STREAM MINEs
     */
    public boolean isSustained() { return type == NoteType.HOLD || hasTideBand() || isBlockMine(); }

    /** @return {@code judgement + duration} in beats. */
    public float endBeat() { return judgement + duration; }
    /** @return hold tail (TIDE STREAM band, LANE MINE column) length in ref units as authored. */
    public float height() { return height; }
    /**
     * @return authored movement events, sorted by start (unmodifiable); a note without any moves
     *         with the default approach (see {@link #usesDefaultApproach()})
     */
    public List<Events> movementEvents() { return movementEvents; }
    /** @return rotation events, sorted by start (unmodifiable). */
    public List<Events> rotationEvents() { return rotationEvents; }
    /** @return opacity events ({@code DisappearEvents}), sorted by start (unmodifiable). */
    public List<Events> disappearEvents() { return disappearEvents; }

    /**
     * @return tail length events ({@code HeightEvents}), sorted by start (unmodifiable); always
     *         empty for notes that are not {@link #isSustained() sustained}
     */
    public List<Events> heightEvents() { return heightEvents; }

    /**
     * @return the first afterimage trail segment (ARCHITECTURE §17), never null:
     *         {@link NoteTrail#NONE} when the note has none. Visual only; the engine never reads it.
     *         {@link #trails()} has every segment.
     */
    public NoteTrail trail() { return trail; }

    /**
     * @return every afterimage trail segment in chart order, each with copies (unmodifiable; empty
     *         when the note has none). Visual only.
     */
    public List<NoteTrail> trails() { return trails; }

    /**
     * @return the glitch segments sorted by {@code from} (unmodifiable; empty when the note has
     *         none; {@link NoteGlitch#activeAt} picks the one shown). Visual only.
     */
    public List<NoteGlitch> glitches() { return glitches; }

    /**
     * @return the distortion segments sorted by {@code from} (unmodifiable; empty when the note has none;
     *         {@link NoteDistortion#strengthAt} with {@link NoteDistortion#NOTE_BASE} gives the strength). Visual
     *         only.
     */
    public List<NoteDistortion> distortions() { return distortions; }

    /**
     * @return how fast this TIDE's look flows sideways, in waves per beat (positive = to the right, 0 = still): the
     * ground wave slides and the sky pearl string moves two pearls a wave (Kelvin 2026-10-28 00:33)
     */
    public float waveSpeed() { return waveSpeed; }

    /**
     * @return how far this lane note is drawn right of its lane's centre, in reference units (stretched by kx, the
     * same on both lines; 0 for a TIDE). It moves the body before it turns about its pivot, which stays measured from
     * the shifted body. 0 in every chart read since 2026-12-25: a note's lane is where it is at its beat.
     */
    public float offsetX() { return offsetX; }

    /**
     * @return the note's lane curve, sorted (empty for none), as distances from the lane it is judged in: the loader
     * puts a key in the lane its curve has at its beat, so the curve is 0 there (Kelvin 2026-12-25:
     * 「轨道和判定本身绑定……判定时间的时候在第几轨就是在第几轨判定」).
     */
    public List<Events> offsetXEvents() { return offsetXEvents; }

    /** @return where the file put this key when its lane curve had it judged elsewhere, else NaN (for editors) */
    public float writtenAt() { return writtenAt; }

    /** Keeps where the file put this key ({@link #writtenAt()}). */
    Note writtenAt(float pos) {
        writtenAt = pos;
        return this;
    }

    /** @return true when a curve moves between {@code from} and {@code to} (beats), by half a unit or more */
    private static boolean ridesLanes(List<Events> curve, float from, float to) {
        if (curve.isEmpty() || !(to > from)) return false;
        float at = heldAt(curve, from);
        if (Math.abs(heldAt(curve, to) - at) >= 0.5f) return true;
        for (int i = 0; i < curve.size(); i++) {
            Events e = curve.get(i);
            if (e.endTime() < from || e.startTime() > to) continue;
            if (e.startTime() >= from && Math.abs(e.initialValue() - at) >= 0.5f) return true;
            if (Math.abs(heldAt(curve, Math.min(e.endTime(), to)) - at) >= 0.5f) return true;
        }
        return false;
    }

    /**
     * @return a lane curve's value at {@code beat}: before its first event the value that one starts with, after an
     * event the value it ended with. Where two events meet, the later one's start counts.
     */
    static float heldAt(List<Events> curve, float beat) {
        return curve.isEmpty() ? 0f : Events.heldValue(curve, beat, curve.get(0).initialValue());
    }

    /**
     * @return true for a STREAM whose lane changes while it is held: it is then judged where it is at every moment
     * (Kelvin 2026-12-25: 「如果是长条，后续也是这么操作」)
     */
    public boolean rides() { return rides; }

    /** @return how far such a STREAM is from the lane its head was judged in, 0 up to its beat */
    public float heldShift(float beat) {
        return rides && beat > judgement ? heldAt(offsetXEvents, Math.min(beat, endBeat())) : 0f;
    }

    /**
     * @return the sideways shift at {@code beat}. A note without {@code offsetXEvents} keeps {@link #offsetX} all the
     * time; with events it follows the curve, which holds its first value before the first event and an event's end
     * value until the next one (Kelvin 2026-12-25; before that a key was back in its own lane outside its events, and
     * charts written so get events that keep it there, {@code LaneCurve}). A TIDE with a length
     * ({@link #spanned()}) slides its bar by it (Kelvin 2026-12-02: 「两根红色浪花侧减速飞进屏幕中间」). A key on a
     * sea slides with its TIDE as well ({@link #seaSlideAt}).
     */
    public float offsetXAt(float beat) {
        float own = offsetXEvents.isEmpty() ? offsetX : heldAt(offsetXEvents, beat);
        return own + seaSlideAt(beat);
    }

    /**
     * @return how far this key's sea slides it sideways at {@code beat}: its TIDE's {@link #offsetXAt} (a TIDE with a
     * length slides its bar, and the keys on it ride along, Kelvin 2026-12-04: 「手机上72拍的长条回有y轴位移」: made
     * up in the TIDE's height, the slide only matched a 16:10 screen); 0 for a key in a lane or a TIDE. The key is
     * judged where it is slid to. Past its end beat it stays where it was then ({@link #seaBeat}).
     */
    public float seaSlideAt(float beat) {
        return sea != null ? sea.tide().offsetXAt(seaBeat(beat)) : 0f;
    }

    /**
     * @return the beat a key on a sea reads its TIDE at: {@code beat} until its end beat, then its end beat, so a key
     *         drawn after it is judged (its hit afterglow) stays where it was judged instead of riding along with the
     *         TIDE (Kelvin 2026-12-11: 「判定完了以后没有立刻抵达下一个音」, a key of My Soul Deep's opening jumping
     *         with its 浪花 to the next key's height after it was hit)
     */
    public float seaBeat(float beat) {
        return Math.min(beat, endBeat());
    }

    /**
     * @return the absolute centre this lane note turns about, 公转 (Kelvin 2026-10-29 19:04), or null: then it turns
     * about its pivot ({@link #pivotX()}, {@link #pivotY()}), 自转. With an orbit the pivot is not used.
     */
    public NoteOrbit orbit() { return orbit; }

    /**
     * @return true for a decoration (假键, Kelvin 2026-11-02: snowflakes made of keys, then TIDE shows): drawn like any
     *         tap, hold, mine, TIDE or TIDE STREAM until its end beat and then gone, but never judged, counted, scored,
     *         hit or heard, with no sync hint and no lane glow; real notes on its beat do not count it as sharing their
     *         beat, and a decorative TIDE joins no TIDE group (each is drawn on its own)
     */
    public boolean fake() { return fake || strictLine(); }

    /**
     * @return true when the chart marked the note {@code "fake"} itself; unlike {@link #fake()} not true for a bound
     *         red TIDE that is only not marked (2026-12-02: a marked red TIDE stays fake once its keys are unbound)
     */
    public boolean markedFake() { return fake; }

    /**
     * @return true for a red TIDE (TIDE MINE / TIDE STREAM MINE) that carries a binding id (Kelvin 2026-11-28:
     *         「红色浪花是强制严判判定线」): it is no mine but a line that is only drawn, and the keys bound to it are
     *         judged strictly ({@link #strict()})
     */
    public boolean strictLine() { return type == NoteType.TIDE_MINE && bindId > 0; }

    /** @return true for a key bound to a red TIDE: RESONANCE inside its window or LOST, never ECHO. */
    public boolean strict() { return sea != null && sea.tide().strictLine(); }

    /**
     * @return true when an orbit with a radius and angle places the note at {@code beat} (Kelvin 2026-10-29 20:55):
     *         from the start of the first of its centre, radius and angle events to the end of the last (always when
     *         it has none); outside that the note is in its lane and turns about its own centre
     */
    public boolean inOrbitSpan(float beat) {
        return orbit != null && orbit.polar() && beat >= orbitFrom && beat <= orbitTo;
    }

    /** @return the first beat a radius orbit is in effect ({@link #inOrbitSpan}); +∞ without one, −∞ for always. */
    public float orbitFrom() { return orbitFrom; }

    /** @return the last beat a radius orbit is in effect ({@link #inOrbitSpan}). */
    public float orbitTo() { return orbitTo; }

    // ------------------------------------------------------------------ derived (set by Chart)

    /** @return position in {@link Chart#notes()}. */
    public int index() { return index; }

    /**
     * @return index of the note's lane in {@link Chart#lanes()} / {@link LaneLayout}, or −1 for
     *         universal notes
     */
    public int laneIndex() { return laneIndex; }

    /**
     * @return position in the note's stream array: {@link Chart#laneNotes} for tap / hold,
     *         {@link Chart#laneMines} for mines, {@link Chart#universals} for universal notes
     */
    public int slot() { return slot; }

    /**
     * @return for a universal note, the slot (in {@link Chart#universals}) of the first member of
     *         its group: universal notes on the same line with exactly the same judgement beat
     *         (ARCHITECTURE §13.2); for other types, {@link #slot()}
     */
    public int groupStart() { return groupStart; }

    /** @return size of the universal group (1 for other types and lone universal notes). */
    public int groupSize() { return groupSize; }

    /**
     * @return index in {@link Chart#notes()} of the first note of this note's sync group: the
     *         judged notes (not mines) on the same line with exactly the same judgement beat,
     *         stored contiguously (universal first, then lanes left to right)
     */
    public int syncStart() { return syncStart; }

    /** @return size of the sync group (1 = not a sync note). Mines are always 1. */
    public int syncSize() { return syncSize; }

    /** @return true when the note shares its judgement beat with another judged note on the same line. */
    public boolean isSync() { return syncSize > 1; }

    /**
     * @return true when any other note of the chart has exactly the same judgement beat: any type
     *         on either line (DROPs, STREAMs, MINEs, LANE MINEs, TIDEs and TIDE STREAMs alike), so
     *         a DROP with a same-line TIDE, stacked TIDEs and a row of mines all share their beat.
     *         Such a note carries the sync pearl while it is live (Kelvin 2026-10-12 12:39
     *         「同一时刻都带」). Drawing only: joint judging reads the sync and universal groups.
     */
    public boolean sharesBeat() { return sharesBeat; }

    /** @return judgement time in song ms. */
    public double judgementMs() { return judgementMs; }

    /** @return end time ({@link #endBeat()}) in song ms. */
    public double endMs() { return endMs; }

    // ------------------------------------------------------------------ motion

    /**
     * @return true when the note has no movement events (and no appearance at or after its
     *         judgement), so it moves with the default approach (see the class comment)
     */
    public boolean usesDefaultApproach() { return defaultApproach; }

    /**
     * @return earliest beat at which any of the note's events (the default approach included)
     *         starts, or its judgement beat
     */
    public float visibleFrom() { return visibleFrom; }

    /**
     * @return speed (ref units per beat) at its end of the movement event in effect at the judgement (0 if none or
     *         zero length): how fast a missed tap leaves the line once that event is over
     */
    public float lastVelocity() { return lastVelocity; }

    /**
     * @return distance from the judgement line at {@code beat} (see the class comment); exactly 0
     *         for a LANE MINE at or after its judgement beat
     */
    public float positionAt(float beat) {
        if (beat >= judgement && isBlockMine()) return 0f;
        float base = isSustained() && beat > judgement ? 0f : HIDDEN_POSITION;
        return Events.calculateValue(motion, beat, base);
    }

    /**
     * @return the position past the judgement beat (Kelvin 2026-10-27: a missed note keeps going, like inertia): the
     *         movement events while one still covers {@code beat}; after the last one ends, its final value moved on
     *         at the speed it ended with ({@link #continued}); {@link #HIDDEN_POSITION} when no movement reaches the
     *         judgement
     */
    public float positionPastJudgement(float beat) {
        if (positionAtJudgement == HIDDEN_POSITION) return HIDDEN_POSITION; // judged unseen: stays off screen
        return continued(motion, beat, HIDDEN_POSITION);
    }

    /**
     * A channel past the judgement: the last event started by {@code beat} while it covers it; once it is over, its
     * final value plus its end speed times the beats since its end, when it was still running at the judgement
     * (else {@code base}, as before the judgement).
     */
    private float continued(List<Events> events, float beat, float base) {
        Events e = lastStarted(events, beat);
        if (e == null) return base;
        if (beat <= e.endTime()) return e.valueAt(beat);
        if (e.endTime() < judgement - APPROACH_PROBE_BEATS) return base;
        // one ending a float rounding before the judgement moves on from the line at the judgement
        return e.finalValue() + endSpeed(e) * (beat - Math.max(e.endTime(), judgement));
    }

    /** @return the last event (sorted by start) starting at or before {@code beat}, or null; no allocation */
    private static Events lastStarted(List<Events> events, float beat) {
        int lo = 0;
        int hi = events.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (events.get(mid).startTime() <= beat) lo = mid + 1;
            else hi = mid;
        }
        return lo > 0 ? events.get(lo - 1) : null;
    }

    /** @return the eased event's rate of change at its end, per beat: (final − initial) · its curve's end slope / length */
    private static float endSpeed(Events e) {
        float dt = e.endTime() - e.startTime();
        if (!(dt > 0f)) return 0f;
        float v = (e.finalValue() - e.initialValue()) * Events.endSlope(e.exponent()) / dt;
        return Float.isFinite(v) ? v : 0f;
    }

    /**
     * @return rotation in degrees at {@code beat}; a LANE MINE keeps {@code angleAt(judgement)}
     *         from its judgement beat on; past the judgement a tap, mine or TIDE keeps turning ({@link #continued})
     */
    public float angleAt(float beat) {
        if (beat >= judgement && isBlockMine()) return pinnedAngle;
        if (beat > judgement && !isSustained()) return continued(rotationEvents, beat, 0f); // keeps turning
        return Events.calculateValue(rotationEvents, beat, 0f);
    }

    /**
     * @return x of the rotation pivot (reference units, in the note's own frame: + is right on the
     *         ground line and left on the sky line, whose frame is turned 180°) from the origin, the
     *         centre of the head (a hold, TIDE STREAM or LANE MINE: of its base; a TIDE: the middle of
     *         the on-screen part of its bar); 0 by default
     */
    public float pivotX() { return pivotX; }

    /**
     * @return y of the rotation pivot from the origin, + away from the line (reference units; −20 is a
     *         DROP's edge facing its line, where notes turned before 2026-10-16); 0 by default
     */
    public float pivotY() { return pivotY; }

    /** @return true when the chart gives the note a pivot other than its origin. */
    public boolean hasPivot() { return pivotX != 0f || pivotY != 0f; }

    /** @return note opacity at {@code beat} (authored {@code DisappearEvents}, base 1). */
    public float opacityAt(float beat) {
        return Events.calculateValue(disappearEvents, beat, 1f);
    }

    /** @return the opacity the note is drawn with at {@code beat}: {@link #shownOpacity} of {@link #opacityAt}. */
    public float shownOpacityAt(float beat) {
        return shownOpacity(opacityAt(beat));
    }

    /**
     * Opacity as drawn: 0 for {@code o ≤ 0} or NaN, {@code o} up to 1, and above 1 the low byte of
     * {@code 255·o} over 255, as the old game's colour packing did, so an opacity rising past 1 blinks:
     * 0 → 12 in one beat brightens and drops out twelve times (Kelvin 2026-10-13: 「之前是比如说我设置opacity在1拍内
     * 从0到12，那么它就会先变亮再变暗，这种交替进行，就能创造闪烁的效果」).
     */
    public static float shownOpacity(float o) {
        if (!(o > 0f)) return 0f;
        if (o <= 1f) return o;
        return ((int) (255f * o) & 0xFF) / 255f;
    }

    /**
     * @return visible tail length at {@code beat} of a hold, TIDE STREAM band or LANE MINE column:
     *         the value of the {@code HeightEvents} event containing {@code beat}, else the default
     *         rule ({@link #height()} until the judgement beat, then shrinking linearly to 0 at the
     *         end); clamped to ≥ 0. 0 for every other note. Drawing only.
     */
    public float tailHeightAt(float beat) {
        if (!isSustained()) return 0f;
        float base;
        if (duration <= 0f || beat <= judgement) {
            base = height;
        } else {
            float progress = (beat - judgement) / duration;
            base = Math.max(0f, height * (1f - progress));
        }
        if (heightEvents.isEmpty()) return base;
        float v = Events.calculateValue(heightEvents, beat, base);
        return v > 0f ? v : 0f;
    }

    @Override
    public String toString() {
        return type.json + "@" + judgement + " " + line.json + (type.inLane() ? " lane " + laneId : "")
            + (duration > 0f ? " dur " + duration : "")
            + (heightEvents.isEmpty() ? "" : " heights " + heightEvents.size())
            + (trails.isEmpty() ? "" : " " + (trails.size() == 1 ? trail.toString() : trails.size() + " trails"))
            + (glitches.isEmpty() ? "" : " " + glitches.size() + " glitch(es)")
            + (distortions.isEmpty() ? "" : " " + distortions.size() + " distortion(s)")
            + (hasPivot() ? " pivot (" + pivotX + ", " + pivotY + ")" : "")
            + (orbit != null ? " " + orbit : "") + (fake ? " fake" : "");
    }
}
