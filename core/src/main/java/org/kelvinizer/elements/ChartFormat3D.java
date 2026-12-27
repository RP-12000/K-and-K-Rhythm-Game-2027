package org.kelvinizer.elements;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * <p>三维版的谱面（谱面版本 2.x，格式 v7「简单函数」：顶层 {@code "format": "2.5"} 这样的字符串，键在 {@code keys} 里）
 * 读进二维版：先换成 v5 的 JSON，再交给 {@link ChartFormatV5}。游戏和谱面编辑器（它编译游戏的源码）都走这里，
 * 文件本身不变，谱面编辑器存盘时写成 v5。Kelvin 2026-12-08：「冰点medium谱面是旧版3D谱面做的，我要你像新的2D兼容」
 * 「顺手把制谱器的也写了兼容的」。</p>
 *
 * <p>换法：{@code face: "sky"} → {@code line: "upper"}；{@code tap}、{@code drag}、{@code mine} 照旧；{@code stream} →
 * {@code hold}；{@code streamMine} → 有长度的 {@code mine}；{@code wave} / {@code tide} → {@code universal}（潮汐有长度）；
 * {@code waveMine} / {@code tideMine} → {@code tideMine}。判定拍 = {@code h} 最后一段的 {@code tf}；{@code h} 不是默认下落
 * （T−2 → T、1080 → 0）时写成 {@code positionEvents}；{@code H} → 长度、尾巴长和（不是匀速缩短时）{@code heightEvents}；
 * {@code o} → {@code opacityEvents}；{@code fake}、残影、故障、扭曲照搬。轨道只看 id、{@code v.x}、{@code a.w}：位置和
 * 二维默认轨道不同的键加 {@code offsetX}，只跨一部分轨道的浪花写 {@code x}、{@code width}。三维才有的东西（轨道的运动和转向、组、
 * 相机、水幕水帘、轨道的残影故障扭曲、红色轨道）不读。</p>
 *
 * <p>Reads a 3D-version chart (chart version 2.x, format v7 "simple functions": a string top-level {@code "format"}
 * such as {@code "2.5"}, notes under {@code keys}) into the 2D version by rewriting it as v5 JSON for
 * {@link ChartFormatV5}. Both the game and the chart editor (which compiles the game sources) load through here; the
 * file is unchanged until the editor saves it as v5. 3D-only content (lane motion and rotation, groups, camera,
 * volumes, lane effects, red lanes) is dropped.</p>
 */
final class ChartFormat3D {
    private static final float DEFAULT_WIDTH = 240f;

    private ChartFormat3D() {
    }

    /** @return true when the chart has the 3D-specific top-level {@code "keys"} and {@code "lanes"} arrays */
    static boolean is3D(JsonFactory factory, byte[] json) {
        try (JsonParser p = factory.createParser(json)) {
            if (p.nextToken() != JsonToken.START_OBJECT) return false;
            boolean hasKeys = false;
            boolean hasLanes = false;
            while (p.nextToken() == JsonToken.FIELD_NAME) {
                String name = p.currentName();
                JsonToken v = p.nextToken();
                if ("keys".equals(name) && v == JsonToken.START_ARRAY) hasKeys = true;
                if ("lanes".equals(name) && v == JsonToken.START_ARRAY) hasLanes = true;
                p.skipChildren();
            }
            return hasKeys && hasLanes;
        } catch (IOException e) {
            return false;
        }
    }

    /** Rewrites a 3D chart as v5 JSON. */
    @SuppressWarnings("unchecked")
    static byte[] toV5(JsonFactory factory, byte[] json) throws IOException {
        Map<String, Object> src;
        try (JsonParser p = factory.createParser(json)) {
            p.nextToken();
            src = (Map<String, Object>) read(p);
        }
        Map<Integer, float[]> lanes = new HashMap<>(); // id → {x, width}
        for (Object o : list(src.get("lanes"))) {
            if (!(o instanceof Map)) continue;
            Map<String, Object> l = (Map<String, Object>) o;
            Number id = num(l.get("id"));
            if (id == null) continue;
            float x = first(field(l.get("v"), "x"), defaultX(id.intValue()));
            float w = widest(field(l.get("a"), "w"), DEFAULT_WIDTH);
            lanes.put(id.intValue(), new float[]{x, w});
        }
        List<Map<String, Object>> notes = new ArrayList<>();
        for (Object o : list(src.get("keys"))) {
            if (o instanceof Map) {
                Map<String, Object> n = note((Map<String, Object>) o, lanes);
                if (n != null) notes.add(n);
            }
        }
        notes.sort((a, b) -> {
            int c = Float.compare(((Number) a.get("beat")).floatValue(), ((Number) b.get("beat")).floatValue());
            if (c != 0) return c;
            Number la = num(a.get("lane")), lb = num(b.get("lane"));
            return Float.compare(la == null ? 0 : la.floatValue(), lb == null ? 0 : lb.floatValue());
        });
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("format", ChartFormatV5.FORMAT);
        for (String k : new String[]{"charter", "constant", "song"}) if (src.containsKey(k)) out.put(k, src.get(k));
        out.put("notes", notes);
        if (src.containsKey("editor")) out.put("editor", src.get("editor"));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(json.length);
        try (JsonGenerator g = factory.createGenerator(bytes)) {
            write(g, out);
        }
        return bytes.toByteArray();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> note(Map<String, Object> k, Map<Integer, float[]> lanes) {
        String type = String.valueOf(k.get("type"));
        String v5;
        boolean tide = false;
        switch (type) {
            case "tap": case "drag": case "mine": v5 = type; break;
            case "stream": v5 = "hold"; break;
            case "streamMine": v5 = "mine"; break;
            case "wave": case "tide": v5 = "universal"; tide = true; break;
            case "waveMine": case "tideMine": v5 = "tideMine"; tide = true; break;
            default: return null;
        }
        List<Map<String, Object>> h = segs(k.get("h"));
        if (h.isEmpty()) return null; // a key without h is dropped, as in the 3D reader
        float beat = f(h.get(h.size() - 1), "tf");
        Map<String, Object> n = new LinkedHashMap<>();
        n.put("type", v5);
        if ("sky".equals(k.get("face"))) n.put("line", "upper");
        float offset = 0f;
        if (tide) {
            float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE;
            int count = 0;
            for (Object id : list(k.get("lanes"))) {
                Number i = num(id);
                float[] l = i == null ? null : lanes.get(i.intValue());
                if (l == null || l[1] <= 0f) continue;
                lo = Math.min(lo, l[0] - l[1] / 2f);
                hi = Math.max(hi, l[0] + l[1] / 2f);
                count++;
            }
            if (count > 0 && count < activeLanes(lanes)) {
                float x = (lo + hi) / 2f;
                if (x != 0f) n.put("x", clean(x));
                n.put("width", clean(hi - lo));
            }
        } else {
            Number lane = num(k.get("lane"));
            if (lane == null || !lanes.containsKey(lane.intValue())) return null;
            int id = lane.intValue();
            n.put("lane", id);
            offset = lanes.get(id)[0] - defaultX(id);
        }
        if (Boolean.TRUE.equals(k.get("fake"))) n.put("fake", true);
        n.put("beat", clean(beat));
        List<Map<String, Object>> tail = segs(k.get("H"));
        boolean longNote = "stream".equals(type) || "streamMine".equals(type) || "tide".equals(type)
                || "tideMine".equals(type);
        if (longNote) {
            float end = tail.isEmpty() ? beat + 1f / 64f : Math.max(beat, f(tail.get(tail.size() - 1), "tf"));
            n.put("duration", clean(end - beat));
            float height = tail.isEmpty() ? 0f : valueAt(tail, beat);
            n.put("height", clean(height));
            if (!(tail.size() == 1 && near(f(tail.get(0), "ti"), beat) && f(tail.get(0), "xf") == 0f
                    && e(tail.get(0)) == 1f) && !tail.isEmpty()) {
                n.put("heightEvents", events(tail));
            }
        }
        if (!(h.size() == 1 && near(f(h.get(0), "tf") - f(h.get(0), "ti"), 2f) && f(h.get(0), "xi") == 1080f
                && f(h.get(0), "xf") == 0f && e(h.get(0)) == 1f)) {
            n.put("positionEvents", events(h));
        }
        if (offset != 0f) n.put("offsetX", clean(offset));
        Object o = k.get("o");
        if (o instanceof Number && ((Number) o).floatValue() < 1f) {
            float end = ((Number) n.get("beat")).floatValue()
                    + (n.containsKey("duration") ? ((Number) n.get("duration")).floatValue() : 0f);
            float v = Math.max(0f, ((Number) o).floatValue());
            n.put("opacityEvents", List.of(event(f(h.get(0), "ti"), end, v, v, 1f)));
        } else if (o instanceof List) {
            n.put("opacityEvents", events(segs(o)));
        }
        for (String fx : new String[]{"trails", "glitches", "distortions"}) if (k.containsKey(fx)) n.put(fx, k.get(fx));
        return n;
    }

    /**
     * A function's segments as v5 events; gaps between segments hold the previous end value (v7 holds, v5 does not).
     */
    private static List<Object> events(List<Map<String, Object>> segs) {
        List<Object> out = new ArrayList<>();
        for (int i = 0; i < segs.size(); i++) {
            Map<String, Object> s = segs.get(i);
            float ti = f(s, "ti"), tf = f(s, "tf");
            if (i + 1 < segs.size()) tf = Math.min(tf, f(segs.get(i + 1), "ti")); // later segment wins from its ti
            out.add(event(ti, tf, f(s, "xi"), f(s, "xf"), e(s)));
            if (i + 1 < segs.size()) {
                float next = f(segs.get(i + 1), "ti");
                if (next > tf) out.add(event(tf, next, f(s, "xf"), f(s, "xf"), 1f));
            }
        }
        return out;
    }

    private static Map<String, Object> event(float b0, float b1, float v0, float v1, float ease) {
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("beats", Arrays.asList(clean(b0), clean(b1)));
        ev.put("values", Arrays.asList(clean(v0), clean(v1)));
        if (ease != 1f) ev.put("ease", clean(ease));
        return ev;
    }

    private static float valueAt(List<Map<String, Object>> segs, float t) {
        float v = f(segs.get(0), "xi");
        for (Map<String, Object> s : segs) {
            float ti = f(s, "ti"), tf = f(s, "tf");
            if (t < ti) break;
            if (t >= tf || tf <= ti) { v = f(s, "xf"); continue; }
            float p = (t - ti) / (tf - ti);
            v = f(s, "xi") + (f(s, "xf") - f(s, "xi")) * (float) Events.eased(p, e(s));
        }
        return v;
    }

    private static int activeLanes(Map<Integer, float[]> lanes) {
        int c = 0;
        for (float[] l : lanes.values()) if (l[1] > 0f) c++;
        return c;
    }

    /** The 2D default centre of lane {@code id} (lanes 240 wide, −1 and 1 either side of the middle). */
    private static float defaultX(int id) {
        return id > 0 ? (id - 0.5f) * DEFAULT_WIDTH : id < 0 ? (id + 0.5f) * DEFAULT_WIDTH : 0f;
    }

    /** A 3D function (a number or a list of segments) → its starting value. */
    private static float first(Object fn, float fallback) {
        if (fn instanceof Number) return ((Number) fn).floatValue();
        List<Map<String, Object>> s = segs(fn);
        return s.isEmpty() ? fallback : f(s.get(0), "xi");
    }

    /** A 3D function → its largest value (a lane that grows from 0 still counts at its full width). */
    private static float widest(Object fn, float fallback) {
        if (fn instanceof Number) return ((Number) fn).floatValue();
        List<Map<String, Object>> s = segs(fn);
        if (s.isEmpty()) return fallback;
        float w = 0f;
        for (Map<String, Object> x : s) w = Math.max(w, Math.max(f(x, "xi"), f(x, "xf")));
        return w;
    }

    @SuppressWarnings("unchecked")
    private static Object field(Object map, String key) {
        return map instanceof Map ? ((Map<String, Object>) map).get(key) : null;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> segs(Object fn) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (fn instanceof Number) {
            Map<String, Object> s = new HashMap<>();
            float v = ((Number) fn).floatValue();
            s.put("ti", -1e6f); s.put("tf", -1e6f); s.put("xi", v); s.put("xf", v);
            out.add(s);
        } else {
            for (Object o : list(fn)) if (o instanceof Map) out.add((Map<String, Object>) o);
            out.sort((a, b) -> Float.compare(f(a, "ti"), f(b, "ti")));
        }
        return out;
    }

    private static float f(Map<String, Object> s, String key) {
        Number n = num(s.get(key));
        return n == null ? 0f : n.floatValue();
    }

    private static float e(Map<String, Object> s) {
        Number n = num(s.get("e"));
        return n == null ? 1f : Events.modernEase(n.floatValue());
    }

    private static boolean near(float a, float b) {
        return Math.abs(a - b) < 1e-4f;
    }

    private static Number num(Object o) {
        return o instanceof Number ? (Number) o : null;
    }

    private static List<?> list(Object o) {
        return o instanceof List ? (List<?>) o : List.of();
    }

    /** Whole numbers as integers so the file reads like a hand-written v5 chart. */
    private static Number clean(float v) {
        return v == Math.rint(v) && Math.abs(v) < 1e9f ? (Number) (int) v : (Number) v;
    }

    // ------------------------------------------------------------------ minimal JSON tree

    private static Object read(JsonParser p) throws IOException {
        JsonToken t = p.currentToken();
        if (t == null) return null;
        switch (t) {
            case START_OBJECT: {
                Map<String, Object> m = new LinkedHashMap<>();
                while (p.nextToken() == JsonToken.FIELD_NAME) {
                    String name = p.currentName();
                    p.nextToken();
                    m.put(name, read(p));
                }
                return m;
            }
            case START_ARRAY: {
                List<Object> l = new ArrayList<>();
                while (p.nextToken() != JsonToken.END_ARRAY) l.add(read(p));
                return l;
            }
            case VALUE_STRING: return p.getText();
            case VALUE_NUMBER_INT: return p.getLongValue();
            case VALUE_NUMBER_FLOAT: return p.getDoubleValue();
            case VALUE_TRUE: return Boolean.TRUE;
            case VALUE_FALSE: return Boolean.FALSE;
            default: return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static void write(JsonGenerator g, Object o) throws IOException {
        if (o instanceof Map) {
            g.writeStartObject();
            for (Map.Entry<String, Object> e : ((Map<String, Object>) o).entrySet()) {
                g.writeFieldName(e.getKey());
                write(g, e.getValue());
            }
            g.writeEndObject();
        } else if (o instanceof List) {
            g.writeStartArray();
            for (Object x : (List<Object>) o) write(g, x);
            g.writeEndArray();
        } else if (o instanceof Integer || o instanceof Long) {
            g.writeNumber(((Number) o).longValue());
        } else if (o instanceof Number) {
            g.writeNumber(((Number) o).doubleValue());
        } else if (o instanceof Boolean) {
            g.writeBoolean((Boolean) o);
        } else if (o == null) {
            g.writeNull();
        } else {
            g.writeString(o.toString());
        }
    }
}
