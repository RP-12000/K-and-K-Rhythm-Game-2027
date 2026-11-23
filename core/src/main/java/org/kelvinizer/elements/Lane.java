package org.kelvinizer.elements;

import java.util.Collections;
import java.util.List;

/**
 * v2 谱面的一条轨道（不可变）：用非 0 的 id 标识，负数在左，按 id 从小到大排列，两条判定线共用。
 * 宽度权重和透明度都可以随拍数变化；透明度只作用于轨道自己的装饰（分隔线、刻度、光晕），不影响音符。
 * 插入的轨道（2026-10-15）在插入开始前不存在，插入时从初始大小长到最终大小，0 号轨只能是插入的轨道。
 * 删除的轨道（2026-10-17）从删除开始时的宽度缩到最终大小（默认 0），删完以后不存在。
 * 轨道还可以整列平移（左右、上下、纵深）并改柱子伸出判定线的长度（2026-11-07，{@link Channels#LANE}）。
 *
 * <p>One lane of chart format v2 (ARCHITECTURE §13.1), immutable.
 *
 * <p>A lane is identified by a non-zero id; negative ids sit left of positive ids and lanes are
 * laid out in ascending id order. Both judgement lines share the lane set. Each lane has two
 * animated channels evaluated with {@link Events#calculateValue}:
 * <ul>
 *   <li><b>width</b> (base {@value #DEFAULT_WIDTH}): negative or non-finite values count as 0.
 *       With unlimited lanes (the default) it is the lane's width in reference units; with a
 *       finite {@code laneCount} it is a weight and {@link LaneLayout} divides the frame in
 *       proportion (see {@link Chart#laneLimit()}).</li>
 *   <li><b>opacity</b> (base 1, clamped 0..1): multiplies the lane's own furniture only
 *       (separators, ticks, glows), never its notes.</li>
 * </ul>
 *
 * <p>An <b>inserted</b> lane (Kelvin 2026-10-15, chart key {@code insert}) has width 0 before its
 * insertion starts, follows the insertion event (initial → final, eased) while it runs and is a
 * normal lane after it, with {@code width} = the event's final value. Only an inserted lane may
 * have id 0 (inserted between −1 and 1). With unlimited lanes {@link LaneLayout} squeezes the
 * other lanes to make room on the screen.
 *
 * <p>A <b>deleted</b> lane (Kelvin 2026-10-17, chart key {@code delete}) is normal until its deletion
 * starts, follows the deletion event (initial → final, eased; by default from its width at the start
 * down to 0) while it runs and has width 0 after it. With unlimited lanes {@link LaneLayout} widens
 * the other lanes to take back its room. A lane may be both inserted and deleted; once the deletion
 * starts it wins.
 *
 * <p>A lane's <b>motion</b> (Kelvin 2026-11-07 22:54, {@link #space()}, chart keys {@code x}, {@code y}, {@code z},
 * {@code scaleY} and their events): its whole column moves across, up and in depth, with its line segment, keys,
 * hit effects and judging, and its reach past the lines is scaled ({@link LaneLayout#moveY} …).
 */
public final class Lane {
    /** Default width weight (8 lanes × 240 fill the 1920-wide screen). */
    public static final float DEFAULT_WIDTH = 240f;
    /** Default opacity. */
    public static final float DEFAULT_OPACITY = 1f;

    private final int id;
    private final float width;
    private final float opacity;
    private final List<Events> widthEvents;
    private final List<Events> opacityEvents;
    private final boolean implicit;
    private final Events insert;
    private final Events deletion;
    /** Width the lane would have at the start of its deletion without it (what the deletion gives back). */
    private final float deletedFrom;
    /** The column's motion ({@link Channels#LANE}; a v7 lane's functions, {@link Channels#LANE7}), or null. */
    private final Channels space;
    /** A v7 lane's opacity {@code o} ({@link #v7(int, Channels, Fn)}), or null. */
    private Fn opacity7;
    /** A v7 lane's own opacity {@code l} ({@link #v7(int, Channels, Fn, Fn, Fn)}), or null: 1. */
    private Fn own7;
    /** A v7 lane's mine {@code m} ({@link #v7(int, Channels, Fn, Fn, Fn)}), or null: none. */
    private Fn mine7;
    /** The pose of a v7 lane's group ({@link Lane7#g}, chart version 2.1), or null: none. */
    private Group7.Pose group7;
    /** A v7 lane's afterimages, glitches and distortions ({@link #setFx7}), none by default. */
    private List<NoteTrail> trails7 = Collections.emptyList();
    private List<NoteGlitch> glitches7 = Collections.emptyList();
    private List<NoteDistortion> distortions7 = Collections.emptyList();

    /** Creates a lane with default width, opacity and no events. */
    public Lane(int id) {
        this(id, DEFAULT_WIDTH, DEFAULT_OPACITY, null, null);
    }

    private Lane(int id, boolean implicit) {
        this.id = id;
        this.width = DEFAULT_WIDTH;
        this.opacity = DEFAULT_OPACITY;
        this.widthEvents = Events.sortedCopy(null);
        this.opacityEvents = Events.sortedCopy(null);
        this.implicit = implicit;
        this.insert = null;
        this.deletion = null;
        this.deletedFrom = 0f;
        this.space = null;
    }

    /**
     * @return a default lane the loader adds for unlimited lanes (an id gap, or a lane the screen
     *         can reach); it is not written back to the file
     */
    static Lane implicitLane(int id) {
        if (id == 0) throw new IllegalArgumentException("lane id 0 is invalid");
        return new Lane(id, true);
    }

    /**
     * @param id        the lane's id (any, 0 too)
     * @param functions its chart format v7 functions ({@link Channels#LANE7}, Kelvin 2026-11-09 18:44)
     * @return a lane of chart format v7: its width, place and pose are its functions; nothing else
     */
    static Lane v7(int id, Channels functions) {
        return v7(id, functions, null);
    }

    /**
     * {@link #v7(int, Channels)} with its opacity {@code o} (Kelvin 2026-11-09 21:37 「加回透明度」; kept, not copied;
     * null = 1).
     */
    static Lane v7(int id, Channels functions, Fn opacity) {
        return v7(id, functions, opacity, null, null);
    }

    /**
     * {@link #v7(int, Channels, Fn)} with its own opacity {@code l} ({@link Lane7#l}; null = 1) and its mine {@code m}
     * ({@link Lane7#m}; null = none), both kept, not copied.
     */
    static Lane v7(int id, Channels functions, Fn opacity, Fn own, Fn mine) {
        return v7(id, functions, opacity, own, mine, null);
    }

    /**
     * {@link #v7(int, Channels, Fn, Fn, Fn)} in a group ({@link Lane7#g}, chart version 2.1; its pose, kept; null:
     * none): {@link LaneLayout} places, turns and sizes it with the group, and the group's opacity fades it.
     */
    static Lane v7(int id, Channels functions, Fn opacity, Fn own, Fn mine, Group7.Pose group) {
        if (functions == null || functions.keys() != Channels.LANE7) throw new IllegalArgumentException("no v7 lane");
        Lane l = new Lane(new Lane(id, false), functions);
        l.opacity7 = opacity;
        l.own7 = own;
        l.mine7 = mine;
        l.group7 = group;
        return l;
    }

    /** @return the pose of a v7 lane's group (chart version 2.1), or null for a lane in none */
    public Group7.Pose group7() { return group7; }

    /**
     * Sets a v7 lane's afterimages, glitches and distortions ({@link Lane7#trails}; Kelvin 2026-11-23 「直接做轨道的glitch和
     * 残影和distortion」) as a note keeps its own: copied, the trails without copies left out, the glitches and
     * distortions sorted by {@code from}. They show on what the lane draws, not on its keys; judging does not change.
     */
    void setFx7(List<NoteTrail> trails, List<NoteGlitch> glitches, List<NoteDistortion> distortions) {
        trails7 = Note.visibleTrails(trails);
        glitches7 = Note.sortedGlitches(glitches);
        distortions7 = Note.sortedDistortions(distortions);
    }

    /** @return a v7 lane's afterimage trails (unmodifiable; empty when it has none) */
    public List<NoteTrail> trails7() { return trails7; }

    /** @return a v7 lane's glitch segments sorted by {@code from} (unmodifiable; empty when it has none) */
    public List<NoteGlitch> glitches7() { return glitches7; }

    /** @return a v7 lane's distortion segments sorted by {@code from} (unmodifiable; empty when it has none) */
    public List<NoteDistortion> distortions7() { return distortions7; }

    /** @return true when a v7 lane has afterimages, glitches or distortions */
    public boolean hasFx7() {
        return !trails7.isEmpty() || !glitches7.isEmpty() || !distortions7.isEmpty();
    }

    /** @return true for a lane of chart format v7 ({@link #v7}) */
    public boolean isV7() { return space != null && space.keys() == Channels.LANE7; }

    /**
     * 这条 v7 轨道在 beat 附近哪一段拍子里完全不变（位置、朝向、大小、透明度、红色、所在的组）。
     * Where everything a v7 lane is read for holds still round {@code beat}: its pose ({@link #space()}), its
     * opacities and its red, and its groups' transforms and opacities. When it does, {@code span} (two floats: an
     * open range of beats, to start with −∞ and +∞) is narrowed to beats in which {@link #widthAt},
     * {@link #opacityAt}, {@link #mineAt} and its pose give exactly what they give at {@code beat}, and −∞ is
     * returned; else the beat up to which something of it goes on changing ({@code beat} itself at an edge, or for
     * a lane that is not v7). {@link LaneLayout} then leaves a still lane as worked out
     * (Kelvin 2026-11-20, weaker devices: My Soul Deep has 7 692 lanes, most of them still at any beat).
     */
    float still(float beat, float[] span) {
        if (!isV7()) return beat;
        float until = space.still(beat, span);
        if (opacity7 != null) until = Math.max(until, opacity7.still(beat, span));
        if (own7 != null) until = Math.max(until, own7.still(beat, span));
        if (mine7 != null) until = Math.max(until, mine7.still(beat, span));
        if (group7 != null) until = Math.max(until, group7.still(beat, span));
        return until;
    }

    /**
     * {@link #still} for what {@link #widthAt}, {@link #opacityAt} and {@link #mineAt} read alone: its width, its
     * opacities with its groups' and its red, not its pose. When those hold round {@code beat}, {@code span} is
     * narrowed to beats in which the three give exactly what they give at {@code beat} and −∞ is returned; else the
     * beat up to which one of them goes on changing ({@code beat} itself at an edge, or for a lane that is not v7).
     * {@link LaneLayout} keeps the three for a lane that only moves (Kelvin 2026-11-21, weaker devices: My Soul Deep
     * moves some 2 700 lanes at once whose width, opacity and red hold).
     */
    float stillLook(float beat, float[] span) {
        if (!isV7()) return beat;
        float until = space.still(Channels.A_W, beat, span);
        if (opacity7 != null) until = Math.max(until, opacity7.still(beat, span));
        if (own7 != null) until = Math.max(until, own7.still(beat, span));
        if (mine7 != null) until = Math.max(until, mine7.still(beat, span));
        if (group7 != null) until = Math.max(until, group7.stillOpacity(beat, span));
        return until;
    }

    /** @return true for a v7 lane whose own opacity {@code l} is 0 throughout: it draws nothing of its own */
    public boolean drawsNothing() { return own7 != null && own7.isEmpty() && !(own7.constant > 0f); }

    /**
     * @param id            non-zero lane id
     * @param width         base width weight
     * @param opacity       base opacity
     * @param widthEvents   width channel events (copied and sorted; null = none)
     * @param opacityEvents opacity channel events (copied and sorted; null = none)
     * @throws IllegalArgumentException when {@code id == 0}
     */
    public Lane(int id, float width, float opacity, List<Events> widthEvents, List<Events> opacityEvents) {
        this(id, width, opacity, widthEvents, opacityEvents, null);
    }

    /**
     * A lane that may be inserted during the song (Kelvin 2026-10-15).
     *
     * @param id            lane id; 0 only for an inserted lane
     * @param width         base width weight (an inserted lane's width once its insertion is over;
     *                      the reader passes the insertion's final value)
     * @param opacity       base opacity
     * @param widthEvents   width channel events (copied and sorted; null = none), used after the insertion
     * @param opacityEvents opacity channel events (copied and sorted; null = none)
     * @param insert        the insertion (start and end beat, initial and final width, exponent), or null
     *                      for a lane that is always there
     * @throws IllegalArgumentException when {@code id == 0} and {@code insert} is null
     */
    public Lane(int id, float width, float opacity, List<Events> widthEvents, List<Events> opacityEvents,
                Events insert) {
        this(id, width, opacity, widthEvents, opacityEvents, insert, null);
    }

    /**
     * A lane that may be inserted and / or deleted during the song (Kelvin 2026-10-15, 2026-10-17).
     *
     * @param id            lane id; 0 only for an inserted lane
     * @param width         base width weight (see the six-argument constructor)
     * @param opacity       base opacity
     * @param widthEvents   width channel events (copied and sorted; null = none)
     * @param opacityEvents opacity channel events (copied and sorted; null = none)
     * @param insert        the insertion, or null
     * @param deletion      the deletion (start and end beat, initial and final width, exponent), or null for
     *                      a lane that stays; from its start beat it overrides everything else, and the lane
     *                      is 0 wide after its end
     * @throws IllegalArgumentException when {@code id == 0} and {@code insert} is null
     */
    public Lane(int id, float width, float opacity, List<Events> widthEvents, List<Events> opacityEvents,
                Events insert, Events deletion) {
        if (id == 0 && insert == null) throw new IllegalArgumentException("lane id 0 is invalid");
        this.id = id;
        this.width = width;
        this.opacity = opacity;
        this.widthEvents = Events.sortedCopy(widthEvents);
        this.opacityEvents = Events.sortedCopy(opacityEvents);
        this.implicit = false;
        this.insert = insert;
        this.deletion = deletion;
        this.deletedFrom = deletion != null ? normalWidthAt(deletion.startTime()) : 0f;
        this.space = null;
    }

    private Lane(Lane o, Channels space) {
        this.id = o.id;
        this.width = o.width;
        this.opacity = o.opacity;
        this.widthEvents = o.widthEvents;
        this.opacityEvents = o.opacityEvents;
        this.implicit = o.implicit;
        this.insert = o.insert;
        this.deletion = o.deletion;
        this.deletedFrom = o.deletedFrom;
        this.space = space;
        this.opacity7 = o.opacity7;
        this.own7 = o.own7;
        this.mine7 = o.mine7;
        this.group7 = o.group7;
        this.trails7 = o.trails7;
        this.glitches7 = o.glitches7;
        this.distortions7 = o.distortions7;
    }

    /**
     * @param space the column's motion ({@link Channels#LANE} or {@link Channels#LANE7} channels), or null
     * @return this lane with that motion (Kelvin 2026-11-07 22:54); other channel sets count as none
     */
    public Lane withSpace(Channels space) {
        Channels s = space != null && (space.keys() == Channels.LANE || space.keys() == Channels.LANE7) ? space : null;
        return s == this.space ? this : new Lane(this, s);
    }

    /** @return the column's motion ({@link Channels#LANE}, or a v7 lane's {@link Channels#LANE7}), or null */
    public Channels space() { return space; }

    /** @return the lane id (0 only for an inserted lane). */
    public int id() { return id; }
    /** @return base width weight as authored. */
    public float baseWidth() { return width; }
    /** @return base opacity as authored. */
    public float baseOpacity() { return opacity; }
    /** @return width events, sorted by start (unmodifiable). */
    public List<Events> widthEvents() { return widthEvents; }
    /** @return opacity events, sorted by start (unmodifiable). */
    public List<Events> opacityEvents() { return opacityEvents; }
    /** @return true for a lane the loader added (not in the file's {@code lanes}; not written back). */
    public boolean implicit() { return implicit; }
    /** @return true for a lane inserted during the song ({@link #insert()} is not null). */
    public boolean inserted() { return insert != null; }
    /** @return the insertion (start and end beat, initial and final width, exponent), or null. */
    public Events insert() { return insert; }
    /** @return true for a lane deleted during the song ({@link #deletion()} is not null). */
    public boolean deleted() { return deletion != null; }
    /** @return the deletion (start and end beat, initial and final width, exponent), or null. */
    public Events deletion() { return deletion; }
    /**
     * @return the width the lane would have at the start of its deletion without it (insertion and width
     *         events only; ≥ 0), the room the deletion gives back to the other lanes; 0 without a deletion
     */
    public float deletedFrom() { return deletedFrom; }

    /**
     * @return the width weight at {@code beat}, clamped to ≥ 0 (negative, NaN or infinite → 0); an
     *         inserted lane is 0 before its insertion and follows the insertion while it runs; a deleted
     *         lane follows its deletion from the start beat and is 0 after the end beat
     */
    public float widthAt(float beat) {
        if (isV7()) { // its base's width, a v7 function
            float w = space.at(Channels.A_W, beat);
            return w > 0f && w < Float.POSITIVE_INFINITY ? w : 0f;
        }
        if (deletion != null && beat >= deletion.startTime()) {
            float w = beat > deletion.endTime() ? 0f : deletion.valueAt(beat);
            return w > 0f && w < Float.POSITIVE_INFINITY ? w : 0f;
        }
        return normalWidthAt(beat);
    }

    /** {@link #widthAt} without the deletion: the insertion, then the width channel; clamped to ≥ 0. */
    private float normalWidthAt(float beat) {
        float w;
        if (insert != null && !(beat > insert.endTime())) {
            w = beat < insert.startTime() ? 0f : insert.valueAt(beat);
        } else {
            w = widthEvents.isEmpty() ? width : Events.calculateValue(widthEvents, beat, width);
        }
        return w > 0f && w < Float.POSITIVE_INFINITY ? w : 0f;
    }

    /** @return {@code o} clamped to 0..1 (NaN → 0) */
    static float clamp01(float o) {
        if (!(o > 0f)) return 0f;
        return o < 1f ? o : 1f;
    }

    /**
     * @return how red the lane is at {@code beat} as a mine lane (Kelvin 2026-11-10 23:01 「这些轨道会变红」): a v7
     *         lane's {@code m} clamped to 0..1, else 0
     */
    public float mineAt(float beat) {
        return mine7 == null ? 0f : clamp01(mine7.at(beat));
    }

    /**
     * @return the opacity at {@code beat}, clamped to 0..1 (NaN → 0); a v7 lane's is its {@code o} times its
     *         groups' and its own {@code l} (only what the lane draws; its keys leave out its {@code l},
     *         {@link Note#opacityAt})
     */
    public float opacityAt(float beat) {
        if (isV7()) {
            float o = opacity7 == null ? 1f : clamp01(opacity7.at(beat));
            if (group7 != null) o *= group7.opacityAt(beat);
            return own7 == null ? o : o * clamp01(own7.at(beat));
        }
        float o = opacityEvents.isEmpty() ? opacity : Events.calculateValue(opacityEvents, beat, opacity);
        if (!(o > 0f)) return 0f;
        return o < 1f ? o : 1f;
    }

    @Override
    public String toString() {
        return "Lane(" + id + ", w " + width + ", a " + opacity + ", " + widthEvents.size() + "/"
            + opacityEvents.size() + " events" + (insert != null ? ", inserted " + insert.startTime() + ".."
            + insert.endTime() : "") + (deletion != null ? ", deleted " + deletion.startTime() + ".."
            + deletion.endTime() : "") + (space != null ? ", " + space : "") + ")";
    }
}
