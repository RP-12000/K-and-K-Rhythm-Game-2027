package org.kelvinizer.elements;

import java.util.List;

/**
 * 谱面的判定线几何（JSON {@code "LineEvents"}，不可变）：两条判定线的高度、全局轨道缩放、镜头平移（camera frame），以及让它们动起来的事件。
 * 以前的左右边框（窗口）2026-10-13 起不再有：轨道露出整个屏幕。两条判定线还可以一起变暗（{@code opacityEvents}，2026-12-03）。
 *
 * <p>The chart's line geometry (JSON {@code "LineEvents"}), immutable: base y of the two judgement
 * lines, the global lane scale, the camera frame, and the events that animate them (times in
 * beats, values in ref units). Evaluate with {@link #upperAt}, {@link #lowerAt},
 * {@link #laneScaleAt}, {@link #cameraFrameAt} (O(log events), no allocation, thread-safe).
 *
 * <p>Global lane scaling (Kelvin 2026-10-13): {@link #laneScaleAt} multiplies every lane's width
 * about the lanes' axis. Scaling some lanes only is their own width events.
 *
 * <p>Camera frame (Kelvin 2026-10-13 05:29): {@link #cameraFrameAt} moves the lanes' axis (the
 * border between lanes −1 and 1) from x {@link LaneLayout#TILE_CENTRE}; positive moves it and
 * every lane right. It replaces the window ({@code leftBound} / {@code rightBound} and their
 * events): the lanes show across the whole screen. Format v1 windows load as a lane scale and a
 * camera frame ({@link ChartMapper}).
 *
 * <p>Line opacity (Kelvin 2026-12-03: 「就整体调成30%亮度」): {@link #opacityAt} dims both line strokes
 * together, 1 outside its events; it changes only how the lines look, never where they are or what they judge.
 *
 * <p>Line tilt (2026-12-10: 「上下两端的母线也是可以倾斜的了」): {@link #upperAngleAt} / {@link #lowerAngleAt} turn a
 * line about x 960 of the reference frame (degrees, counter-clockwise, 0 = flat, as a TIDE's {@code rotationEvents}).
 * A key in a lane still falls straight down its lane and lands where the lane's centre crosses the turned line,
 * {@code y = lineY + (x − 960)·tan(angle)}; it is still judged by its lane.
 *
 * <p>Line nodes (2026-12-11: 「母判定线能够设置节点，节点本身可以上下移动，然后母线就会变成折线」「完全disjoint应该也能通过节点实现」
 * 「母判定线本体是3个屏幕长度」): {@link #nodes} bend a line into a polyline. A node sits at a reference x of the lanes'
 * frame (it moves with the camera frame and the global lane scale, not with one lane's own width) and lifts the line
 * there by {@link Node#yAt} (up is +); the line runs straight between nodes. A node with a second height
 * ({@link Node#cut}) breaks the line there: the left part ends at y, the right part starts at y2, so every lane can
 * have a height of its own. The line's body is three screens wide ({@link #BODY_LEFT} … {@link #BODY_RIGHT}): its two
 * ends sit at the line's own height unless a node is put there, and past them it stays level. Nodes are added on top
 * of the tilt: {@code y = lineY + (x − 960)·tan(angle) + offset(x)}.
 */
public final class JudgementLine {
    /**
     * Default sky line y: 1080, 120 under the top of the reference frame (Kelvin 2026-10-19 14:55: 「我觉得换成1080/120」;
     * 1066.67 in chart format v3, 960 in the old 1080-high frame).
     */
    public static final float DEFAULT_UPPER = 1080f;
    /** Default ground line y: 120 (133.33 in chart format v3, 120 in the old 1080-high frame). */
    public static final float DEFAULT_LOWER = 120f;
    /** Reference screen left x; also the default left of an old format v2 window ({@link ChartMapper}). */
    public static final float DEFAULT_LEFT = 0f;
    /** Reference screen right x; also the default right of an old format v2 window. */
    public static final float DEFAULT_RIGHT = 1920f;

    private final float upperBase;
    private final float lowerBase;
    private final List<Events> upperEvents;
    private final List<Events> lowerEvents;
    private final float laneScaleBase;
    private final List<Events> laneScaleEvents;
    private final float cameraBase;
    private final List<Events> cameraEvents;
    private final List<Events> opacityEvents;
    private final float upperAngleBase;
    private final float lowerAngleBase;
    private final List<Events> upperAngleEvents;
    private final List<Events> lowerAngleEvents;
    /** Nodes of the sky / ground line, by reference x (empty = a straight line). */
    private final List<Node> upperNodes;
    private final List<Node> lowerNodes;

    /**
     * @param upper             base sky line y
     * @param lower             base ground line y
     * @param upperEvents       sky line y events ({@code JudgementUp}; copied and sorted; null = none)
     * @param lowerEvents       ground line y events ({@code JudgementDown})
     * @param laneScale         base global lane scale (1 = lanes at their own widths)
     * @param laneScaleEvents   global lane scale events ({@code LaneScale})
     * @param cameraFrame       base camera frame: the lanes' axis offset from x 960 (positive = right)
     * @param cameraFrameEvents camera frame events ({@code CameraFrame})
     */
    public JudgementLine(float upper, float lower, List<Events> upperEvents, List<Events> lowerEvents,
                         float laneScale, List<Events> laneScaleEvents, float cameraFrame,
                         List<Events> cameraFrameEvents) {
        this(upper, lower, upperEvents, lowerEvents, laneScale, laneScaleEvents, cameraFrame, cameraFrameEvents, null);
    }

    /**
     * As the other constructor, plus the lines' opacity.
     *
     * @param opacityEvents both lines' opacity events ({@code Opacity}; copied and sorted; null = none, opacity 1)
     */
    public JudgementLine(float upper, float lower, List<Events> upperEvents, List<Events> lowerEvents,
                         float laneScale, List<Events> laneScaleEvents, float cameraFrame,
                         List<Events> cameraFrameEvents, List<Events> opacityEvents) {
        this(upper, lower, upperEvents, lowerEvents, laneScale, laneScaleEvents, cameraFrame, cameraFrameEvents,
            opacityEvents, 0f, null, 0f, null);
    }

    /**
     * As the other constructors, plus the lines' tilt (2026-12-10).
     *
     * @param upperAngle       base sky line angle, degrees counter-clockwise about x 960 (NaN or infinite → 0)
     * @param upperAngleEvents sky line angle events ({@code Rotation}; copied and sorted; null = none)
     * @param lowerAngle       base ground line angle
     * @param lowerAngleEvents ground line angle events
     */
    public JudgementLine(float upper, float lower, List<Events> upperEvents, List<Events> lowerEvents,
                         float laneScale, List<Events> laneScaleEvents, float cameraFrame,
                         List<Events> cameraFrameEvents, List<Events> opacityEvents, float upperAngle,
                         List<Events> upperAngleEvents, float lowerAngle, List<Events> lowerAngleEvents) {
        this(upper, lower, upperEvents, lowerEvents, laneScale, laneScaleEvents, cameraFrame, cameraFrameEvents,
            opacityEvents, upperAngle, upperAngleEvents, lowerAngle, lowerAngleEvents, null, null);
    }

    /**
     * As the other constructors, plus the lines' nodes (2026-12-11).
     *
     * @param upperNodes sky line nodes (copied and sorted by x; nodes outside the body or at a NaN x are dropped; null =
     *                   none)
     * @param lowerNodes ground line nodes
     */
    public JudgementLine(float upper, float lower, List<Events> upperEvents, List<Events> lowerEvents,
                         float laneScale, List<Events> laneScaleEvents, float cameraFrame,
                         List<Events> cameraFrameEvents, List<Events> opacityEvents, float upperAngle,
                         List<Events> upperAngleEvents, float lowerAngle, List<Events> lowerAngleEvents,
                         List<Node> upperNodes, List<Node> lowerNodes) {
        this.upperNodes = Node.sortedCopy(upperNodes);
        this.lowerNodes = Node.sortedCopy(lowerNodes);
        this.upperAngleBase = finite(upperAngle);
        this.lowerAngleBase = finite(lowerAngle);
        this.upperAngleEvents = Events.sortedCopy(upperAngleEvents);
        this.lowerAngleEvents = Events.sortedCopy(lowerAngleEvents);
        this.upperBase = upper;
        this.lowerBase = lower;
        this.upperEvents = Events.sortedCopy(upperEvents);
        this.lowerEvents = Events.sortedCopy(lowerEvents);
        this.laneScaleBase = laneScale;
        this.laneScaleEvents = Events.sortedCopy(laneScaleEvents);
        this.cameraBase = cameraFrame;
        this.cameraEvents = Events.sortedCopy(cameraFrameEvents);
        this.opacityEvents = Events.sortedCopy(opacityEvents);
    }

    /** @return the defaults: lines at 1080 / 120, lane scale 1, camera frame 0, no events. */
    public static JudgementLine defaults() {
        return new JudgementLine(DEFAULT_UPPER, DEFAULT_LOWER, null, null, 1f, null, 0f, null);
    }

    /** @return sky line y at {@code beat}. */
    public float upperAt(float beat) {
        return Events.calculateValue(upperEvents, beat, upperBase);
    }

    /** @return ground line y at {@code beat}. */
    public float lowerAt(float beat) {
        return Events.calculateValue(lowerEvents, beat, lowerBase);
    }

    /** @return both lines' opacity at {@code beat}, 1 outside its events, clamped to 0..1 (NaN → 1). */
    public float opacityAt(float beat) {
        if (opacityEvents.isEmpty()) return 1f;
        float a = Events.calculateValue(opacityEvents, beat, 1f);
        return a >= 1f || Float.isNaN(a) ? 1f : a > 0f ? a : 0f;
    }

    /** @return sky line angle at {@code beat}: degrees counter-clockwise about x 960 (NaN or infinite → 0). */
    public float upperAngleAt(float beat) {
        return upperAngleEvents.isEmpty() ? upperAngleBase
            : finite(Events.calculateValue(upperAngleEvents, beat, upperAngleBase));
    }

    /** @return ground line angle at {@code beat} (see {@link #upperAngleAt}). */
    public float lowerAngleAt(float beat) {
        return lowerAngleEvents.isEmpty() ? lowerAngleBase
            : finite(Events.calculateValue(lowerAngleEvents, beat, lowerAngleBase));
    }

    /** @return angle of {@code line} at {@code beat} in degrees (see {@link #upperAngleAt}). */
    public float angleAt(Line line, float beat) {
        return line == Line.UPPER ? upperAngleAt(beat) : lowerAngleAt(beat);
    }

    /** @return true when neither line is ever tilted (base 0 and no angle events). */
    public boolean flat() {
        return upperAngleBase == 0f && lowerAngleBase == 0f && upperAngleEvents.isEmpty()
            && lowerAngleEvents.isEmpty();
    }

    /** @return y of {@code line} at {@code beat}. */
    public float yAt(Line line, float beat) {
        return line == Line.UPPER ? upperAt(beat) : lowerAt(beat);
    }

    /**
     * @return the factor on every lane width at {@code beat}, clamped to ≥ 0 (negative, NaN or
     *         infinite → 0)
     */
    public float laneScaleAt(float beat) {
        float k = laneScaleEvents.isEmpty() ? laneScaleBase
            : Events.calculateValue(laneScaleEvents, beat, laneScaleBase);
        return k > 0f && k < Float.POSITIVE_INFINITY ? k : 0f;
    }

    /**
     * @return the smallest global lane scale: the base or an event's end value, clamped to ≥ 0 as {@link #laneScaleAt}.
     */
    public float laneScaleMin() {
        float k = extreme(laneScaleBase, laneScaleEvents, false);
        return k > 0f && k < Float.POSITIVE_INFINITY ? k : 0f;
    }

    /**
     * @return the camera frame at {@code beat}: x offset of the lanes' axis from x 960 in ref
     *         units, positive = right (NaN or infinite → 0)
     */
    public float cameraFrameAt(float beat) {
        float c = cameraEvents.isEmpty() ? cameraBase : Events.calculateValue(cameraEvents, beat, cameraBase);
        return c > Float.NEGATIVE_INFINITY && c < Float.POSITIVE_INFINITY ? c : 0f;
    }

    /** @return the smallest camera frame: the base or an event's end value (eased values stay between them). */
    public float cameraFrameMin() {
        float c = extreme(cameraBase, cameraEvents, false);
        return c > Float.NEGATIVE_INFINITY && c < Float.POSITIVE_INFINITY ? c : 0f;
    }

    /** @return the largest camera frame: the base or an event's end value. */
    public float cameraFrameMax() {
        float c = extreme(cameraBase, cameraEvents, true);
        return c > Float.NEGATIVE_INFINITY && c < Float.POSITIVE_INFINITY ? c : 0f;
    }

    // ------------------------------------------------------------------ nodes (2026-12-11)

    /** Left end of a line's body in reference x: one screen left of the screen (the body is three screens wide). */
    public static final float BODY_LEFT = -1920f;
    /** Right end of a line's body in reference x: one screen right of the screen. */
    public static final float BODY_RIGHT = 3840f;
    /** Reference x of the line between lanes: the centre line (v6 lane number 0) is at 960, one lane is 240. */
    public static final float NODE_STEP = 240f;

    /** @return the nodes of {@code line}, sorted by x (unmodifiable; empty for a straight line). */
    public List<Node> nodes(Line line) {
        return line == Line.UPPER ? upperNodes : lowerNodes;
    }

    /** @return true when either line has nodes. */
    public boolean hasNodes() {
        return !upperNodes.isEmpty() || !lowerNodes.isEmpty();
    }

    /** @return a copy of these lines with other nodes (null = none): for the chart editor. */
    public JudgementLine withNodes(List<Node> upper, List<Node> lower) {
        return new JudgementLine(upperBase, lowerBase, upperEvents, lowerEvents, laneScaleBase, laneScaleEvents,
            cameraBase, cameraEvents, opacityEvents, upperAngleBase, upperAngleEvents, lowerAngleBase, lowerAngleEvents,
            upper, lower);
    }

    /**
     * @return how far {@code line} is lifted by its nodes at reference x at {@code beat} (up is +; 0 for a straight
     *         line). On a break the left part's height is returned exactly at the node. Allocation-free; O(nodes).
     */
    public float offsetAt(Line line, float beat, float x) {
        List<Node> ns = nodes(line);
        int n = ns.size();
        if (n == 0) return 0f;
        float x0 = BODY_LEFT, y0 = 0f;
        for (int i = 0; i < n; i++) {
            Node k = ns.get(i);
            if (x <= k.x) {
                float y1 = k.yAt(beat);
                return k.x <= x0 ? y1 : y0 + (y1 - y0) * (Math.max(x, x0) - x0) / (k.x - x0);
            }
            x0 = k.x;
            y0 = k.y2At(beat);
        }
        if (x >= BODY_RIGHT || x0 >= BODY_RIGHT) return x0 >= BODY_RIGHT ? y0 : 0f;
        return y0 + (0f - y0) * (x - x0) / (BODY_RIGHT - x0);
    }

    /**
     * One node of a line (2026-12-11), immutable: at reference x, it lifts the line by y (up is +, reference units,
     * animated by {@code yEvents}); with a second height y2 the line breaks here, the part to the right starting at y2.
     */
    public static final class Node {
        /** Reference x in the lanes' frame (960 = the centre line). */
        public final float x;
        private final float y;
        private final List<Events> yEvents;
        private final float y2;
        private final List<Events> y2Events;

        /**
         * @param x        reference x
         * @param y        lift (up is +; NaN or infinite → 0)
         * @param yEvents  lift events (copied and sorted; null = none)
         * @param y2       lift of the part to the right when the line breaks here; NaN = no break
         * @param y2Events its events (only with a break)
         */
        public Node(float x, float y, List<Events> yEvents, float y2, List<Events> y2Events) {
            this.x = x;
            this.y = finite(y);
            this.yEvents = Events.sortedCopy(yEvents);
            this.y2 = Float.isNaN(y2) ? Float.NaN : finite(y2);
            this.y2Events = Float.isNaN(y2) ? Events.sortedCopy(null) : Events.sortedCopy(y2Events);
        }

        /** @return the lift at {@code beat} (the left part's on a break). */
        public float yAt(float beat) {
            return yEvents.isEmpty() ? y : finite(Events.calculateValue(yEvents, beat, y));
        }

        /** @return the right part's lift at {@code beat}: {@link #yAt} unless the line breaks here. */
        public float y2At(float beat) {
            if (!cut()) return yAt(beat);
            return y2Events.isEmpty() ? y2 : finite(Events.calculateValue(y2Events, beat, y2));
        }

        /** @return true when the line breaks at this node. */
        public boolean cut() {
            return !Float.isNaN(y2);
        }

        /** @return base lift. */
        public float y() { return y; }
        /** @return lift events, sorted by start (unmodifiable). */
        public List<Events> yEvents() { return yEvents; }
        /** @return base lift of the right part (NaN = no break). */
        public float y2() { return y2; }
        /** @return the right part's lift events (unmodifiable; empty without a break). */
        public List<Events> y2Events() { return y2Events; }

        static List<Node> sortedCopy(List<Node> in) {
            if (in == null || in.isEmpty()) return java.util.Collections.emptyList();
            java.util.ArrayList<Node> out = new java.util.ArrayList<>(in.size());
            for (Node k : in) {
                if (k != null && k.x >= BODY_LEFT && k.x <= BODY_RIGHT) out.add(k);
            }
            out.sort((a, b) -> Float.compare(a.x, b.x));
            return java.util.Collections.unmodifiableList(out);
        }
    }

    /**
     * @return the largest ({@code max}) or smallest value of a channel: its base or an event's end
     *         values, each NaN or infinite one counted as 0 (what {@link #laneScaleAt} and
     *         {@link #cameraFrameAt} show for it)
     */
    private static float extreme(float base, List<Events> events, boolean max) {
        float v = finite(base);
        for (int i = 0; i < events.size(); i++) {
            Events e = events.get(i);
            float a = finite(e.initialValue());
            float b = finite(e.finalValue());
            v = max ? Math.max(v, Math.max(a, b)) : Math.min(v, Math.min(a, b));
        }
        return v;
    }

    private static float finite(float v) {
        return v > Float.NEGATIVE_INFINITY && v < Float.POSITIVE_INFINITY ? v : 0f;
    }

    /** @return base sky line y. */
    public float upperBase() { return upperBase; }
    /** @return base ground line y. */
    public float lowerBase() { return lowerBase; }
    /** @return sky line events, sorted by start (unmodifiable). */
    public List<Events> upperEvents() { return upperEvents; }
    /** @return ground line events, sorted by start (unmodifiable). */
    public List<Events> lowerEvents() { return lowerEvents; }
    /** @return base global lane scale. */
    public float laneScaleBase() { return laneScaleBase; }
    /** @return global lane scale events, sorted by start (unmodifiable). */
    public List<Events> laneScaleEvents() { return laneScaleEvents; }
    /** @return base camera frame. */
    public float cameraFrameBase() { return cameraBase; }
    /** @return camera frame events, sorted by start (unmodifiable). */
    public List<Events> cameraFrameEvents() { return cameraEvents; }
    /** @return the lines' opacity events, sorted by start (unmodifiable). */
    public List<Events> opacityEvents() { return opacityEvents; }
    /** @return base sky line angle in degrees. */
    public float upperAngleBase() { return upperAngleBase; }
    /** @return base ground line angle in degrees. */
    public float lowerAngleBase() { return lowerAngleBase; }
    /** @return sky line angle events, sorted by start (unmodifiable). */
    public List<Events> upperAngleEvents() { return upperAngleEvents; }
    /** @return ground line angle events, sorted by start (unmodifiable). */
    public List<Events> lowerAngleEvents() { return lowerAngleEvents; }
}
