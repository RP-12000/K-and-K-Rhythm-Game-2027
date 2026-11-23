package org.kelvinizer.elements;

import java.util.ArrayList;
import java.util.List;

/**
 * 谱面格式 v7 的一维函数：由若干简单函数（{@link Seg}）组成；两段之间保持上一段的终值，没有段时是一个常数。
 *
 * <p>A 1D function {@code R → R} of chart format v7 (Kelvin 2026-11-09 18:44, item 0): a list of simple functions
 * ({@link Seg}), kept sorted by {@code ti}. With no segments the value is {@link #constant} (at first the
 * function's default, {@link #def}). Otherwise the segment that started last at {@code t} decides: inside it its
 * curve, after its end its {@code xf} (so the value holds between segments, and where two overlap the later-starting
 * one wins from its {@code ti}); before the first segment the value is that segment's {@code xi}.
 */
public final class Fn {
    /** The default value: a function at it with no segments is left out of the file. */
    public final float def;
    /** The value when there are no segments. */
    public float constant;
    /** The segments, sorted by {@code ti} ({@link #sort()} after changing them). */
    public final List<Seg> segs = new ArrayList<>();
    /**
     * The segment {@link #at} found last: the next call looks there and one on before it searches, the beat asked
     * for nearly always being in the same segment or the next (Kelvin 2026-11-21, weaker devices: some 2 000 lanes
     * of My Soul Deep fade at once, each asked its opacity and its red every frame). Only a place to look first:
     * the segments are read as they are now. Not for two threads at once.
     */
    private int last;

    public Fn(float def) {
        this.def = def;
        this.constant = def;
    }

    /** @return the value at beat {@code t} */
    public float at(float t) {
        int n = segs.size();
        if (n == 0) return constant;
        int k = last;
        if (k < n) { // where it was last time, when that one still decides at t, or the one after it
            Seg s = segs.get(k);
            if (s.ti <= t) {
                if (k + 1 == n) return s.at(t);
                Seg next = segs.get(k + 1);
                if (t < next.ti) return s.at(t);
                if (next.ti <= t && (k + 2 == n || t < segs.get(k + 2).ti)) {
                    last = k + 1;
                    return next.at(t);
                }
            } else if (k == 0) {
                return s.xi; // before the first segment (or t is NaN): no segment has started
            }
        }
        // the last segment with ti <= t (binary search, segs sorted by ti; equal ti: the later one)
        int lo = 0, hi = n - 1;
        k = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (segs.get(mid).ti <= t) {
                k = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        if (k < 0) return segs.get(0).xi;
        last = k;
        return segs.get(k).at(t);
    }

    /**
     * 这个函数在 t 附近哪一段拍子里值不变（给 {@link LaneLayout} 用：不变的轨道不用每帧重算）。
     * Where the value holds still round beat {@code t}: when it does, {@code span} (two floats, an open range of
     * beats) is narrowed to beats in which {@link #at} gives exactly what it gives at t, and −∞ is returned; when
     * it may be changing at t, the beat up to which it goes on changing (t itself at an edge): through the segment
     * at t and every changing one that follows on from the one before it without a gap, so a fade made of many
     * short segments is asked about once (Kelvin 2026-11-21, weaker devices).
     */
    float still(float t, float[] span) {
        int n = segs.size();
        if (n == 0) return Float.NEGATIVE_INFINITY;
        int lo = 0, hi = n - 1, k = -1; // as at: the last segment with ti <= t
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (segs.get(mid).ti <= t) {
                k = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        if (k < 0) { // before the first segment: its xi
            if (!(t < segs.get(0).ti)) return t; // t is NaN
            span[1] = Math.min(span[1], segs.get(0).ti);
            return Float.NEGATIVE_INFINITY;
        }
        Seg s = segs.get(k);
        float next = k + 1 < n ? segs.get(k + 1).ti : Float.POSITIVE_INFINITY;
        float end = Math.max(s.ti, s.tf);
        // past its end its xf holds; a segment from a value to the same value holds all along
        float from = t > end ? end : level(s) ? s.ti : Float.NaN;
        if (!(t > from) || !(t < next)) {
            if (t > end) return t;
            float until = Math.min(end, next);
            for (k++; k < n && until == next; k++) { // the next one starts by this one's end: it decides from there
                while (k + 1 < n && segs.get(k + 1).ti == next) k++; // of those that start together, the last
                s = segs.get(k);
                end = Math.max(s.ti, s.tf);
                if (!(end > s.ti) || level(s)) break; // it holds from its start: the changing ends there
                next = k + 1 < n ? segs.get(k + 1).ti : Float.POSITIVE_INFINITY;
                until = Math.min(end, next);
            }
            return until;
        }
        span[0] = Math.max(span[0], from);
        span[1] = Math.min(span[1], next);
        return Float.NEGATIVE_INFINITY;
    }

    /** @return true for a segment from a value to the same value (not −0, whose sum is +0): it holds all along */
    private static boolean level(Seg s) {
        return Float.floatToIntBits(s.xi) == Float.floatToIntBits(s.xf) && s.xi - s.xi == 0f
            && Float.floatToIntBits(s.xi) != 0x80000000;
    }

    /** Sorts the segments by {@code ti}, keeping the order of segments that start together. */
    public void sort() {
        segs.sort((a, b) -> Float.compare(a.ti, b.ti));
    }

    /** @return true when there are no segments (the value is {@link #constant}) */
    public boolean isEmpty() {
        return segs.isEmpty();
    }

    /** @return the first segment's start beat, or NaN with no segments */
    public float firstTi() {
        return segs.isEmpty() ? Float.NaN : segs.get(0).ti;
    }

    /** @return the beat the last segment ends (from there on the value holds), or NaN with no segments */
    public float lastTf() {
        if (segs.isEmpty()) return Float.NaN;
        Seg s = segs.get(segs.size() - 1);
        return Math.max(s.ti, s.tf);
    }

    /** @return an independent copy (same default, constant and segments) */
    public Fn copy() {
        Fn c = new Fn(def);
        c.constant = constant;
        for (Seg s : segs) c.segs.add(new Seg(s.ti, s.tf, s.xi, s.xf, s.e));
        return c;
    }
}
