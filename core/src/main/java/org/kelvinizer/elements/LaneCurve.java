package org.kelvinizer.elements;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 按键的「轨道」只有一个（谱面 4.0，Kelvin 2026-12-25：「轨道和判定本身绑定。不要再填“第几轨”了」「判定时间的时候在第几轨就是在第几轨
 * 判定」）：文件里 {@code laneEvents} 写每一刻真实的轨道号（0 = 中线，±0.5 = 最靠中间的两轨），第一个事件之前 = 它开头的
 * 值，事件结束以后停在最后的值。读进来时把按键放到它判定那一拍所在的轨道，曲线换成离这条轨道的距离，判定、特效、水雷就
 * 都用同一个轨道。绑在浪花上的键一样，量的是没跟浪花横移之前的位置；浪花自己的 {@code x} 不动（绑着的键是从中线量的）。
 *
 * <p>4.0 以前的 {@code offsetXEvents} 是离按键自己轨道的距离，事件之外回到自己的轨道：看得见的空档补上停在原位的事件，
 * 样子不变。假键不判定，只有它那条线的轨道都一样宽一样高时才换轨道，免得样子变。
 *
 * <p>A key has one lane (chart 4.0): {@code laneEvents} gives its real lane number over time, held outside the events.
 * The reader puts the key in the lane it is in at its beat and keeps the curve as distances from there, so judging,
 * effects and mines all use that lane. The older {@code offsetXEvents} (a distance from the key's own lane, back in it
 * outside the events) gets events for the gaps in which the key shows, so it looks the same. A fake key, which is never
 * judged, only changes its lane where every lane of the chart is alike.
 */
public final class LaneCurve {
    /** Reference units of one lane number. */
    public static final float CELL = 240f;
    /** A lane number this close to a lane's own is that lane (about a unit). */
    private static final float SNAP = 0.005f;
    /** A key farther than this from its line does not show, whatever its event says (shows park keys at 5000). */
    private static final float PARKED = 4000f;

    private LaneCurve() {
    }

    /** @return lane number {@code v} without float noise: a lane's own number when it is that close, else 4 decimals */
    public static float tidy(float v) {
        float half = Math.round(v - 0.5f) + 0.5f;
        return Math.abs(v - half) <= SNAP ? half : Math.round(v * 10000.0) / 10000f;
    }

    /** @return the lane number written for {@code units} right of the centre line: 5 decimals */
    static float number(float units) {
        return (float) (Math.round(units / (double) CELL * 1e5) / 1e5);
    }

    /** @return the {@code laneEvents} of a note whose curve is measured from {@code zero} (units off the centre) */
    static List<Events> written(List<Events> curve, float zero) {
        List<Events> out = new ArrayList<>(curve.size());
        for (Events e : curve) {
            out.add(new Events(e.type(), e.startTime(), e.endTime(), number(e.initialValue() + zero),
                number(e.finalValue() + zero), e.exponent()));
        }
        return out;
    }

    /** @return {@code curve} counted from {@code by} further right; {@code k} scales its values first (lanes: 240) */
    static List<Events> moved(List<Events> curve, float k, float by) {
        if (k == 1f && by == 0f) return curve;
        List<Events> out = new ArrayList<>(curve.size());
        for (Events e : curve) {
            out.add(new Events(e.type(), e.startTime(), e.endTime(), hundredth(e.initialValue() * k - by),
                hundredth(e.finalValue() * k - by), e.exponent()));
        }
        return out;
    }

    private static float hundredth(float v) {
        return Math.round(v * 100.0) / 100f;
    }

    /**
     * Turns raw note {@code r}'s sideways events into a curve counted from the lane it is judged in and puts it there.
     *
     * @param sea    a key bound to a TIDE (it is placed by {@code x})
     * @param tide   a TIDE with a length: its {@code x} stays
     * @param rehome false for a fake key that keeps its lane ({@link #alike})
     * @param lo     lane number of the leftmost lane, {@code hi} of the rightmost
     */
    static void read(ChartMapper.RawNote r, boolean sea, boolean tide, boolean rehome, float lo, float hi) {
        List<Events> curve = Events.sortedCopy(r.laneEvents != null ? r.laneEvents : r.offsetXEvents);
        if (curve.isEmpty() && r.offsetX == 0f) return;
        float zero = sea ? r.x : tide ? (ChartMapper.bad(r.x) ? 0f : r.x) : CELL * ChartMapper.laneToFile(r.lanePos);
        if (ChartMapper.bad(zero)) return;
        if (r.laneEvents != null) curve = moved(curve, CELL, zero);
        else if (!curve.isEmpty()) curve = filled(r, curve, tide);
        else curve = Collections.singletonList(new Events(null, r.judgement, r.judgement, r.offsetX, r.offsetX, 1f));
        boolean still = r.laneEvents == null && (r.offsetXEvents == null || r.offsetXEvents.isEmpty());
        r.offsetX = 0f;
        r.offsetXEvents = curve;
        if (tide || !rehome) return;
        float at = Note.heldAt(curve, r.judgement), by;
        if (sea) {
            by = Math.abs(at) < 0.05f ? 0f : at;
            if (by != 0f) r.writtenAt = r.x;
            r.x += by;
        } else {
            float was = zero / CELL, lane = tidy(Math.max(lo, Math.min(hi, (zero + at) / CELL)));
            by = Math.abs(lane - was) < 1e-4f ? 0f : lane * CELL - zero;
            if (by != 0f) {
                r.writtenAt = r.lanePos;
                r.lanePos = ChartMapper.laneFromFile(lane);
                r.lane = (int) r.lanePos;
            }
        }
        curve = moved(curve, 1f, by);
        r.offsetXEvents = still && Math.abs(curve.get(0).initialValue()) <= 1.01f * SNAP * CELL ? null : curve;
    }

    /**
     * @return the old sideways events of {@code r} as a held curve: where the old rule had it back in its own lane and
     *         the key can be seen (or is judged), an event keeps it there; elsewhere nothing is added
     */
    private static List<Events> filled(ChartMapper.RawNote r, List<Events> old, boolean tide) {
        List<Events> out = new ArrayList<>(old.size() + 2);
        float until = r.duration > 0f ? r.judgement + r.duration : r.judgement;
        Events first = old.get(0), last = old.get(old.size() - 1);
        if (first.initialValue() != 0f) {
            float from = shows(r, Float.NEGATIVE_INFINITY, first.startTime(), until, tide);
            if (!Float.isNaN(from)) out.add(rest(Math.min(from, first.startTime()), first.startTime()));
        }
        for (int i = 0; i < old.size(); i++) {
            Events e = old.get(i);
            out.add(e);
            if (e == last || e.finalValue() == 0f) continue;
            float next = old.get(i + 1).startTime();
            if (next > e.endTime() && !Float.isNaN(shows(r, e.endTime(), next, until, tide))) {
                out.add(rest(e.endTime(), next));
            }
        }
        if (last.finalValue() != 0f && !Float.isNaN(shows(r, last.endTime(), Float.POSITIVE_INFINITY, until, tide))) {
            out.add(rest(last.endTime(), Math.max(last.endTime(), until)));
        }
        return out;
    }

    private static Events rest(float from, float to) {
        return new Events(null, from, to, 0f, 0f, 1f);
    }

    /** @return the first beat after {@code lo} and before {@code hi} at which the key may show, NaN for none */
    private static float shows(ChartMapper.RawNote r, float lo, float hi, float until, boolean tide) {
        float j = r.judgement;
        if (tide) return lo == Float.NEGATIVE_INFINITY ? Math.min(hi, j) : lo; // its keys may ride it at any beat
        float found = Float.NaN;
        if (lo < j && j < hi && !r.fake) found = j;
        if (r.movement == null || r.movement.isEmpty()) {
            float from = j - Note.DEFAULT_APPROACH_BEATS;
            if (r.appearance < from) from = r.appearance;
            return first(found, from, until, lo, hi);
        }
        boolean always = r.duration > 0f || r.hasOrbit;
        for (Events e : r.movement) {
            boolean parked = Math.min(e.initialValue(), e.finalValue()) > PARKED
                || Math.max(e.initialValue(), e.finalValue()) < -PARKED;
            if (parked && !always) continue;
            found = first(found, e.startTime(), Math.min(e.endTime(), until), lo, hi);
        }
        if (r.duration > 0f) found = first(found, j, until, lo, hi); // a held key stays on its line
        return found;
    }

    /** @return the earlier of {@code found} and the start of the part of {@code from}…{@code to} inside lo…hi */
    private static float first(float found, float from, float to, float lo, float hi) {
        float a = Math.max(from, lo), b = Math.min(to, hi);
        if (!(a < b)) return found;
        return Float.isNaN(found) ? a : Math.min(found, a);
    }

    /**
     * @return true when every lane of a chart is alike: as wide and as high as the others all the time, at scale 1.
     *         Only then does a fake key look the same from another lane.
     */
    static boolean alike(Iterable<Lane> lanes, JudgementLine line) {
        if (line.laneScaleBase() != 1f || !line.laneScaleEvents().isEmpty()) return false;
        for (Lane l : lanes) {
            if (l == null || l.baseWidth() != Lane.DEFAULT_WIDTH || !l.widthEvents().isEmpty() || l.inserted()
                || l.deleted() || l.hasLift()) return false;
        }
        return true;
    }
}
