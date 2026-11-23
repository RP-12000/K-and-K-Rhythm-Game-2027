package org.kelvinizer.elements;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 把 v7 谱面（{@link Chart7}）变成游戏跑的谱面：轨道的函数原样交给轨道（两段之间保持），键的 h、H 变成它的移动和长度，镜头放在 P；隐形全屏判定的区间原样带过去。
 *
 * <p>Builds the {@link Chart} the game plays from a chart of format v7 ({@link Chart7}, Kelvin 2026-11-09 18:44–18:45).
 * Every function holds its value between its segments and after the last one ({@link Fn}):
 * <ul>
 *   <li>a lane keeps its functions ({@link Channels#LANE7}, read with {@link Events#heldValue}): {@link LaneLayout}
 *       places, sizes and turns its column by them each frame ({@link LaneLayout#pose7}), and by its groups'
 *       ({@link Group7}, chart version 2.1) when it is in one;</li>
 *   <li>a key's {@code h} becomes its movement: its segments, each held to the next one's start, so it shows from
 *       the first segment on and is judged where the last one ends; a stream's or a tide's {@code H} becomes its
 *       height, held from when it shows to its end, which ends it;</li>
 *   <li>a wave or a tide spans its lanes ({@link Note#spanCount()}); one with none left spans the field;</li>
 *   <li>the camera is at {@code P} ({@link Chart#setCamera7}), looking at the origin;</li>
 *   <li>a key's trails, glitches and distortions go to its note as they are (Kelvin 2026-11-10 02:17), and a lane's
 *       to its lane (Kelvin 2026-11-23, {@link Lane#setFx7});</li>
 *   <li>the veils and curtains go to the chart as they are ({@link Chart#setVolumes7}, copies);</li>
 *   <li>a lane's opacity {@code o} and its groups' fade the lane ({@link Lane#opacityAt}), a key's is its {@code o}
 *       times those ({@link Note#opacityAt}; a wave's or tide's, the most of its lanes'), copies (Kelvin 2026-11-09
 *       21:37 「加回透明度」), and its own opacity {@code l} ({@link Lane7#l}, Kelvin 2026-11-11 02:12) fades only what
 *       the lane itself draws, not its keys;</li>
 *   <li>a lane's mine {@code m} ({@link Lane7#m}, Kelvin 2026-11-10 23:01 「这些轨道会变红」) reddens it
 *       ({@link Lane#mineAt}), and each stretch where it is above 0 becomes a red stretch on each of its two faces
 *       that has a key ({@link #keyedLanes}: one on a face without any cuts nothing)
 *       ({@link Note#fromLane}: a LANE MINE in form, never drawn, in no sync group and no mine; Kelvin 2026-11-12 「红色
 *       轨道只是强制严判轨道」), after the keys: the keys on it can only be RESONANCE.</li>
 * </ul>
 * The judgement lines stay at their defaults (each lane's faces are its own), the lanes have no gap and no other
 * object is made: no seas, shown full-screen ranges, laneless ranges or view events; the unseen full-screen judging
 * time ({@link Chart7#hiddenFullScreen}, chart version 2.5) is carried over. The song values (title, BPM and its
 * changes, offset, level) come from the chart the caller passes.
 */
public final class ChartV7Runtime {
    /** The shortest stream or tide, beats: one whose height ends at or before its judgement still is one. */
    static final float MIN_DURATION = 1f / 64f;

    private ChartV7Runtime() {
    }

    /**
     * @param c7   the v7 chart
     * @param song a chart with the song values (title, artist, illustrator, level, BPM and its changes, offset; its
     *             charter and constant when {@code c7} has none); its lanes and keys are not read
     * @return the chart the game plays
     */
    public static Chart build(Chart7 c7, Chart song) {
        return build(c7, song, false);
    }

    /**
     * {@link #build(Chart7, Chart)}; {@code spend}: {@code c7} was read for this alone, so each of its lanes is given
     * up as it is built ({@code c7.lanes} holds nulls afterwards) and its opacities and its red go to the game's lane
     * as they are, not as copies (Kelvin 2026-11-21 「轨道上限15000+150万事件」: read and built side by side, such a
     * chart took over twice the memory it plays in).
     */
    public static Chart build(Chart7 c7, Chart song, boolean spend) {
        List<Lane> lanes = new ArrayList<>();
        Set<Integer> ids = new HashSet<>();
        Map<Integer, Fn> opacity = new HashMap<>(); // each lane's o, copied (the editor changes its own)
        Map<Integer, Group7.Pose> poses = poses(c7.groups);
        Map<Integer, Group7.Pose> grouped = new HashMap<>(); // each grouped lane's group
        List<Fn> reds = new ArrayList<>(); // each red lane's m, as its lane in the game has it, and its id
        List<Integer> redIds = new ArrayList<>();
        for (int k = 0; k < c7.lanes.size(); k++) {
            Lane7 l = c7.lanes.get(k);
            if (spend) c7.lanes.set(k, null);
            if (l == null || !ids.add(l.id)) continue;
            Fn o = spend ? l.o : l.o.copy();
            opacity.put(l.id, o);
            Fn m = l.m.isEmpty() && !(l.m.constant > 0f) ? null : spend ? l.m : l.m.copy();
            if (m != null) {
                reds.add(m);
                redIds.add(l.id);
            }
            Fn own = l.l.isEmpty() && l.l.constant == 1f ? null : spend ? l.l : l.l.copy();
            Group7.Pose g = l.g != 0 ? poses.get(l.g) : null;
            if (g != null) grouped.put(l.id, g);
            Lane lane = Lane.v7(l.id, functions(l), o, own, m, g);
            lane.setFx7(l.trails, l.glitches, l.distortions);
            lanes.add(lane);
        }
        List<Note> notes = new ArrayList<>();
        for (Key7 k : c7.keys) {
            Note n = k != null ? note(k, ids) : null;
            if (n == null) continue;
            notes.add(n);
            int[] on;
            if (k.kind.spans()) {
                on = new int[n.spanCount()];
                for (int i = 0; i < on.length; i++) on[i] = n.spanValue(i);
            } else {
                on = new int[] {k.lane};
            }
            Fn[] fade = new Fn[on.length];
            Group7.Pose[] in = null;
            for (int i = 0; i < on.length; i++) {
                fade[i] = opacity.get(on[i]);
                Group7.Pose g = grouped.get(on[i]);
                if (g == null) continue;
                if (in == null) in = new Group7.Pose[on.length];
                in[i] = g;
            }
            n.setOpacity7(k.o.copy(), fade, in);
            if (!k.t.isEmpty() || k.t.constant != k.t.def) n.setThickness7(k.t.copy()); // chart version 2.3
        }
        float last = 0f; // a stretch still on after its lane's last segment ends with the last key
        for (Note n : notes) last = Math.max(last, n.endBeat());
        List<Set<Integer>> keyed = keyedLanes(notes);
        for (int k = 0; k < reds.size(); k++) {
            int id = redIds.get(k);
            boolean any = false;
            for (Set<Integer> on : keyed) any |= on == null || on.contains(id);
            if (any) mines(id, positive(reds.get(k), last), notes, keyed);
        }
        return chart(c7, song, lanes, notes);
    }

    /**
     * The chart of {@link #build}, its lanes and keys made. A method of its own, away from the loops that make them
     * (Kelvin 2026-11-22 00:36 「还是不行。可以看出来背景有轨道在动但是可能视角错位了」, a Mate 9): Android 9 compiles
     * {@code build} while those loops run, the first time a chart is read, and that code stored 0 for the lane width
     * below (a constant of the setter it had taken in), so every lane of the first chart played shared the screen
     * with the others; 15 380 of them came out thinner than a pixel and none was drawn.
     */
    private static Chart chart(Chart7 c7, Chart song, List<Lane> lanes, List<Note> notes) {
        Chart c = new Chart(song.title(), song.artist(), song.illustrator(),
            c7.charter != null ? c7.charter : song.charter(), song.level(),
            c7.constant != null ? c7.constant : song.chartConstant(), song.bpm(), song.offsetMs(), lanes,
            JudgementLine.defaults(), notes, song.bpmListBeats(), song.bpmListValues(), -1);
        c.setLaneWidth(Lane.DEFAULT_WIDTH); // a lane is as wide as its base: no factor
        c.setCamera7(Channels.held(Channels.CAMERA7, bases(c7.camera.x, c7.camera.y, c7.camera.z),
            segments(c7.camera.x, c7.camera.y, c7.camera.z)));
        c.setFov7(c7.fov.copy());
        List<Volume7> vols = new ArrayList<>(c7.volumes.size());
        for (Volume7 v : c7.volumes) if (v != null) vols.add(v.copy());
        c.setVolumes7(vols);
        c.setFullScreenUnseen(c7.hiddenFullScreen);
        c.sourceFormat = song.sourceFormat;
        c.report = song.report;
        return c;
    }

    /**
     * @return the pose of each group by its id ({@link Group7.Pose}), of copies of the groups (the editor changes its
     *         own), each with the pose of the group it is in
     */
    public static Map<Integer, Group7.Pose> poses(List<Group7> groups) {
        Map<Integer, Group7> byId = new HashMap<>();
        for (Group7 g : groups) {
            if (g != null && g.id != 0) byId.putIfAbsent(g.id, g.copy());
        }
        Map<Integer, Group7.Pose> out = new HashMap<>();
        for (Group7 g : byId.values()) pose(g, byId, out, 0);
        return out;
    }

    /** @return group g's pose, made with those of the groups it is in (a ring, which the reader breaks, ends) */
    private static Group7.Pose pose(Group7 g, Map<Integer, Group7> byId, Map<Integer, Group7.Pose> out, int depth) {
        Group7.Pose p = out.get(g.id);
        if (p != null) return p;
        Group7 up = g.p != 0 && depth < byId.size() ? byId.get(g.p) : null;
        p = new Group7.Pose(g, up != null ? pose(up, byId, out, depth + 1) : null);
        out.put(g.id, p);
        return p;
    }

    /** The first beat a mine lane's stretch can start: one from before its {@code m}'s first segment starts here. */
    static final float MINE_FROM = -8f;

    /**
     * @return for each line ({@link Line#ordinal}) the ids of the lanes with a key on it, or null for a line with a
     *         key placed by position ({@link Note#free()}: on any lane). A red stretch only cuts the keys of its own
     *         lane and line (the game's {@code findShadows}), so the stretches of a lane's face without a key are
     *         never made (Kelvin 2026-11-21 「轨道上限15000+150万事件」: My Soul Deep made 182 332 of them, 61 MB,
     *         for 859 lanes with keys).
     */
    private static List<Set<Integer>> keyedLanes(List<Note> notes) {
        List<Set<Integer>> out = new ArrayList<>(Line.COUNT);
        boolean[] anywhere = new boolean[Line.COUNT];
        for (int i = 0; i < Line.COUNT; i++) out.add(new HashSet<Integer>());
        for (Note n : notes) {
            if (!n.type().inLane()) continue;
            int l = n.line().ordinal();
            if (n.free()) anywhere[l] = true;
            else out.get(l).add(n.laneId());
        }
        for (int i = 0; i < Line.COUNT; i++) if (anywhere[i]) out.set(i, null);
        return out;
    }

    /**
     * Adds a red stretch on each face of the lane {@code id} with a key ({@code keyed}, {@link #keyedLanes}) for
     * each stretch {@code spans} (from, to pairs), never drawn.
     */
    private static void mines(int id, float[] spans, List<Note> notes, List<Set<Integer>> keyed) {
        for (int i = 0; i + 1 < spans.length; i += 2) {
            for (Line line : Line.values()) {
                Set<Integer> on = keyed.get(line.ordinal());
                if (on != null && !on.contains(id)) continue;
                Note n = new Note(NoteType.MINE, line, (float) id, Float.NaN, spans[i], spans[i + 1] - spans[i], 0f,
                    null, null, null, null, null, null, 0f, 0f, null, 0f, 0f, null, null, false, false, null);
                n.setOpacity7(new Fn(0f), null);
                n.fromLane = true;
                notes.add(n);
            }
        }
    }

    /**
     * @return where f is above 0, as from, to pairs (beats; touching ones joined): from {@link #MINE_FROM} at the
     *         earliest; held above 0 after its last segment (or as a constant), up to {@code last}. A segment's curve
     *         goes one way ({@link Seg#at}), so it crosses 0 once at most.
     */
    static float[] positive(Fn f, float last) {
        float[] out = new float[8];
        int n = 0;
        if (f.isEmpty()) {
            if (f.constant > 0f) n = span(out, n, MINE_FROM, last);
            return Arrays.copyOf(out, n);
        }
        List<Seg> s = f.segs;
        if (s.get(0).xi > 0f) n = span(out, n, MINE_FROM, s.get(0).ti);
        for (int k = 0; k < s.size(); k++) {
            Seg g = s.get(k);
            float tf = Math.max(g.ti, g.tf);
            float next = k + 1 < s.size() ? s.get(k + 1).ti : Math.max(tf, last);
            float a = g.ti, b = Math.min(tf, next);
            if (tf > g.ti && (g.xi > 0f || g.xf > 0f)) { // its curve
                if (!(g.xi > 0f && g.xf > 0f)) { // where it crosses 0
                    double p = Math.pow(-g.xi / (g.xf - g.xi), 1.0 / (g.e > 0f ? g.e : 1f));
                    float c = g.ti + (float) p * (tf - g.ti);
                    if (g.xi > 0f) b = Math.min(b, c);
                    else a = c;
                }
                if (out.length < n + 2) out = Arrays.copyOf(out, 2 * out.length);
                n = span(out, n, a, b);
            }
            if (g.xf > 0f) { // held after it
                if (out.length < n + 2) out = Arrays.copyOf(out, 2 * out.length);
                n = span(out, n, tf, next);
            }
        }
        return Arrays.copyOf(out, n);
    }

    /** Adds [a, b) to the pairs in {@code out} (n floats so far), joined to the last one when they touch. */
    private static int span(float[] out, int n, float a, float b) {
        if (!(b > a)) return n;
        if (n >= 2 && a <= out[n - 1]) {
            out[n - 1] = Math.max(out[n - 1], b);
            return n;
        }
        out[n] = a;
        out[n + 1] = b;
        return n + 2;
    }

    /** @return lane l's functions ({@link Channels#LANE7} order) */
    static Channels functions(Lane7 l) {
        Fn[] f = {l.u.x, l.u.y, l.u.z, l.v.x, l.v.y, l.v.z, l.w, l.h, l.S, l.s, l.F, l.f, l.n.x, l.n.y, l.n.z,
            l.R.x, l.R.y, l.R.z};
        float[] b = bases(f);
        List<List<Events>> e = segments(f);
        if (!l.facing()) { // n not written: the lane turns the shortest way (Channels#LANE7)
            for (int c = Channels.N_X; c <= Channels.N_Z; c++) {
                b[c] = Float.NaN;
                e.set(c, null);
            }
        }
        return Channels.held(Channels.LANE7, b, e);
    }

    /** @return each function's value before its first segment (its constant when it has none) */
    private static float[] bases(Fn... f) {
        float[] b = new float[f.length];
        for (int i = 0; i < f.length; i++) b[i] = f[i].isEmpty() ? f[i].constant : f[i].segs.get(0).xi;
        return b;
    }

    /** @return each function's segments as events ({@link #event}), to read with {@link Events#heldValue} */
    private static List<List<Events>> segments(Fn... f) {
        List<List<Events>> out = new ArrayList<>(f.length);
        for (Fn fn : f) {
            List<Events> l = new ArrayList<>(fn.segs.size());
            for (Seg s : fn.segs) l.add(event(Events.TYPE.Movement, s));
            out.add(l);
        }
        return out;
    }

    /** @return segment s as an event: a segment ending before it starts jumps at its start; e not above 0 is 1 */
    static Events event(Events.TYPE type, Seg s) {
        return new Events(type, s.ti, Math.max(s.ti, s.tf), s.xi, s.xf, s.e > 0f ? s.e : 1f);
    }

    /**
     * @return f from its first segment's start to its last one's end as events read with
     *         {@link Events#calculateValue}: each segment, and where one ends before the next starts, a constant one
     *         holding its end value to there; from {@code from} on to the first segment, a constant one at its start
     *         value (none when {@code from} is NaN or not before it)
     */
    static List<Events> heldEvents(Fn f, Events.TYPE type, float from) {
        List<Seg> s = f.segs;
        List<Events> out = new ArrayList<>(2 * s.size() + 1);
        if (s.isEmpty()) return out;
        if (from < s.get(0).ti) out.add(new Events(type, from, s.get(0).ti, s.get(0).xi, s.get(0).xi, 1f));
        for (int i = 0; i < s.size(); i++) {
            Events e = event(type, s.get(i));
            out.add(e);
            if (i + 1 < s.size() && e.endTime() < s.get(i + 1).ti) {
                out.add(new Events(type, e.endTime(), s.get(i + 1).ti, e.finalValue(), e.finalValue(), 1f));
            }
        }
        return out;
    }

    /** @return key k as a note, or null when it has no {@code h} or its lane is not in {@code ids} */
    static Note note(Key7 k, Set<Integer> ids) {
        if (k.kind == null || k.h.isEmpty()) return null;
        NoteType type;
        switch (k.kind) {
            case TAP: type = NoteType.TAP; break;
            case DRAG: type = NoteType.DRAG; break;
            case MINE: case STREAM_MINE: type = NoteType.MINE; break;
            case STREAM: type = NoteType.HOLD; break;
            case WAVE: case TIDE: type = NoteType.UNIVERSAL; break;
            default: type = NoteType.TIDE_MINE; break; // WAVE_MINE, TIDE_MINE
        }
        if (type.inLane() && !ids.contains(k.lane)) return null;
        float j = k.judgeBeat();
        List<Events> move = heldEvents(k.h, Events.TYPE.Movement, Float.NaN);
        float from = move.get(0).startTime();
        if (from <= 0f) { // unseen before it too (an event from beat 0 or before would show its start value)
            move.add(0, new Events(Events.TYPE.Movement, from, from, Note.HIDDEN_POSITION, Note.HIDDEN_POSITION, 1f));
        }
        float duration = 0f;
        float height = 0f;
        List<Events> heights = null;
        if (k.kind.hasHeight()) {
            float end = k.H.isEmpty() ? j : k.H.lastTf();
            duration = Math.max(end - j, MIN_DURATION);
            height = Math.max(0f, k.H.at(j));
            heights = heldEvents(k.H, Events.TYPE.Height, k.showBeat());
            if (k.H.isEmpty()) {
                heights.add(new Events(Events.TYPE.Height, k.showBeat(), j + duration, height, height, 1f));
            }
        }
        Note n = new Note(type, k.sky ? Line.UPPER : Line.LOWER, type.inLane() ? (float) k.lane : 0f, Float.NaN, j,
            duration, height, move, null, null, heights, k.trails, k.glitches, 0f, 0f, k.distortions, 0f, 0f, null,
            null, k.fake, false, null);
        if (k.kind.spans()) {
            int[] spans = new int[2 * k.lanes.length];
            int m = 0;
            for (int id : k.lanes) {
                if (ids.contains(id)) {
                    spans[m++] = 0; // a lane
                    spans[m++] = id;
                }
            }
            n.spans = m > 0 ? Arrays.copyOf(spans, m) : null;
        }
        return n;
    }
}
