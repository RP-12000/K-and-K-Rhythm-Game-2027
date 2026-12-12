package org.kelvinizer.ui;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.PixmapPacker;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.GdxRuntimeException;
import com.badlogic.gdx.utils.JsonReader;
import com.badlogic.gdx.utils.JsonValue;
import com.badlogic.gdx.utils.ObjectMap;

import java.nio.ByteBuffer;

/**
 * 材质包（音符的样子）：{@code assets/skins/skin.txt} 写正在用的包名，包在 {@code assets/skins/包名/}，
 * 里面一个 {@code skin.json}（音符颜色、各音符用哪几张图）和几张 PNG。换样子只换包或改 skin.txt，不用改代码；
 * 没有 skin.txt、写 default、或包有任何问题，都用游戏内置的样子（问题写进日志，不会闪退）。
 * 键还可以单独给双押的样子（换一套图层、外框、光），代替内置的双押外框。
 * 图在启动时打进 {@link Draw} 的同一张图集，画音符不多切贴图。格式见 docs/SKINS.md。
 *
 * <p>A texture pack (Kelvin 2026-12-06: 「把这些作为材质包保存，到时候换的话就不要改代码，我们可以直接换材质包」). The
 * first non-empty line of {@code skins/skin.txt} (internal assets) names the active pack, the folder
 * {@code skins/<name>/} holding a {@code skin.json} and its PNG images. A pack can set the note colours of
 * {@link Theme} and give images for the lane-note head ({@code key}: DROP, STREAM), the MINE ({@code mine}) and the
 * DRAG ({@code drag}); a note it gives no images for keeps its built-in look in the pack's colours. No
 * {@code skin.txt}, {@code default}, or anything wrong with the pack (missing file, bad JSON, layers of different
 * sizes, too many layers, an atlas overflow) means the built-in look and colours, with the reason in the log.
 *
 * <p>Each note look is a {@link Piece}: layers of the same size drawn over the note's box, the image's bottom row at
 * the leading edge, each tinted by its kind (the note's colours, the mine's, a fixed colour or the image's own). The
 * end caps keep their aspect (scaled with the box height) and the middle stretches to the box width. A piece may give
 * a second set of layers for the sky line, drawn as they look on the sky line (leading edge at the top); they are
 * turned over when packed. The key piece may also mark a key sharing its beat (other layers, a frame and a halo in
 * the line's sync colour) in place of the built-in rim. {@link #load} only reads files (no GL); {@link Draw} packs the
 * images into its atlas, resolves the regions and applies the colours. The format is in docs/SKINS.md.
 */
public final class NoteSkin {
    /** Folder of the packs (internal assets). */
    public static final String DIR = "skins/";
    /** The file naming the active pack. */
    public static final String ACTIVE = "skin.txt";
    /** A pack's description. */
    public static final String SPEC = "skin.json";
    /** The name of the built-in look. */
    public static final String BUILT_IN = "default";

    /** Layer tints: the note's colours (leading edge → far edge), its body colour, its leading-edge colour. */
    public static final int TINT_NOTE = 0, TINT_BASE = 1, TINT_DEEP = 2;
    /** Layer tints: the image's own colours, {@link Theme#MINE}, {@link Theme#MINE_CORE}, a fixed colour. */
    public static final int TINT_IMAGE = 3, TINT_MINE = 4, TINT_MINE_CORE = 5, TINT_FIXED = 6;
    /**
     * Layer tint: the sync highlight of the note's line ({@link Theme#SYNC_HIGHLIGHT_SKY},
     * {@link Theme#SYNC_HIGHLIGHT}).
     */
    public static final int TINT_SYNC = 7;

    /** Most layers per piece, so a note keeps within the quad bounds of NoteRenderer (3 quads a layer). */
    private static final int KEY_LAYERS = 3, MINE_LAYERS = 8, DRAG_LAYERS = 6;

    /** One image of a piece, drawn over the whole box. */
    public static final class Layer {
        /** One of the {@code TINT_*} kinds. */
        public final int tint;
        /** The colour of a {@link #TINT_FIXED} layer (white otherwise). */
        public final Color color;
        /** Opacity factor. */
        public final float alpha;
        /** Further opacity factor while the note shows its LOST look. */
        public final float lostAlpha;
        /** The atlas region (set by {@link #resolve}). */
        public TextureRegion region;
        final String key;

        Layer(int tint, Color color, float alpha, float lostAlpha, String key) {
            this.tint = tint;
            this.color = color;
            this.alpha = alpha;
            this.lostAlpha = lostAlpha;
            this.key = key;
        }
    }

    /**
     * A note's halo (additive, in the colour of its glow): an image of the box plus {@link #pad} pixels round it,
     * drawn in place of the built-in halo with the box part on the note's box and the pad part on the halo's reach.
     */
    public static final class Halo {
        /** Image size and its margin round the box, in the halo image's pixels. */
        public final float width, height, pad;
        /** The atlas region (set by {@link #resolve}). */
        public TextureRegion region;
        final String key;

        Halo(float width, float height, float pad, String key) {
            this.width = width;
            this.height = height;
            this.pad = pad;
            this.key = key;
        }
    }

    /**
     * One note's look: its layers, and the layers of the sky line (the same ones when the pack gives none); for a key,
     * optionally how a key sharing its beat is marked: other layers, a frame round it and a halo in the sync colour.
     */
    public static final class Piece {
        /** Image size in pixels (every layer the same). */
        public final float width, height;
        /** End caps in image pixels, kept to their aspect; the middle stretches. */
        public final float capL, capR;
        /**
         * How far inside the box edge the note's halo starts, in image pixels (negative: the built-in amount), so a
         * shape with cut corners shows no dark notch there; and the halo's strength factor.
         */
        public final float glowInset, glow;
        /** The pack's halo of this note, or null for the built-in one. */
        public final Halo halo;
        /**
         * A key sharing its beat: a frame round it (normal blend, in the sync colour; the image's pad is the frame's
         * reach) and a halo round that (additive, in the sync colour) with its strength factor; null for none.
         */
        public Halo syncFrame, syncHalo;
        /** Optional colour for a key sharing its beat's frame and halo; defaults to the line's sync colour. */
        public Color syncColor;
        /** Optional sky-line override for a key sharing its beat's frame and halo. */
        public Color syncColorSky;
        public float syncGlow = 1f;
        private final Layer[] ground, sky;
        private Layer[] syncGround, syncSky;

        Piece(float width, float height, float capL, float capR, float glowInset, float glow, Halo halo,
              Layer[] ground, Layer[] sky) {
            this.width = width;
            this.height = height;
            this.capL = capL;
            this.capR = capR;
            this.glowInset = glowInset;
            this.glow = glow;
            this.halo = halo;
            this.ground = ground;
            this.sky = sky;
        }

        /** @return the layers of a note on the sky line ({@code up}) or the ground line */
        public Layer[] layers(boolean up) {
            return up ? sky : ground;
        }

        /**
         * @return the layers of a key, sharing its beat ({@code sync}: the pack's sync layers if it has them) or not
         */
        public Layer[] layers(boolean up, boolean sync) {
            if (sync && syncGround != null) return up ? syncSky : syncGround;
            return up ? sky : ground;
        }

        /** @return whether the pack marks a key sharing its beat itself (in place of the built-in rim) */
        public boolean marksSync() {
            return syncGround != null || syncFrame != null || syncHalo != null;
        }
    }

    /** The pack's folder name. */
    public final String name;
    /** Looks of the lane-note head, the MINE and the DRAG; null keeps the built-in look of that note. */
    public final Piece key, mine, drag;

    private final ObjectMap<String, Pixmap> images;
    private final Array<Layer> all = new Array<>();
    private final Array<Halo> halos = new Array<>();
    private final Array<Color> colourTargets = new Array<>();
    private final Array<Color> colourValues = new Array<>();
    private final FileHandle dir;

    private NoteSkin(String name, FileHandle dir, JsonValue spec, ObjectMap<String, Pixmap> images) {
        this.name = name;
        this.dir = dir;
        this.images = images;
        colours(spec.get("colors"));
        key = piece(spec.get("key"), "key", KEY_LAYERS);
        mine = piece(spec.get("mine"), "mine", MINE_LAYERS);
        drag = piece(spec.get("drag"), "drag", DRAG_LAYERS);
    }

    /**
     * Reads the active pack: its description and images (decoded into pixmaps, no GL).
     *
     * @return the pack, or null for the built-in look (none chosen, or the pack cannot be used: logged)
     */
    public static NoteSkin load() {
        String name = null;
        ObjectMap<String, Pixmap> images = new ObjectMap<>();
        try {
            FileHandle active = Gdx.files.internal(DIR + ACTIVE);
            if (!active.exists()) return null;
            name = firstLine(active.readString("UTF-8"));
            if (name.isEmpty() || name.equalsIgnoreCase(BUILT_IN)) return null;
            FileHandle dir = Gdx.files.internal(DIR + name);
            return new NoteSkin(name, dir, new JsonReader().parse(dir.child(SPEC)), images);
        } catch (RuntimeException e) { // GdxRuntimeException, SerializationException, NumberFormatException …
            for (Pixmap p : images.values()) p.dispose();
            log("texture pack '" + name + "' not used, built-in look instead: " + e.getMessage());
            return null;
        }
    }

    /**
     * Packs the images into {@code packer} (names {@code skin:<file>}, a sky layer's {@code skin:<file>@sky}); they
     * stay loaded for another try until {@link #disposeImages}.
     *
     * @return false when they do not fit on the packer's one page
     */
    boolean pack(PixmapPacker packer) {
        try {
            for (ObjectMap.Entry<String, Pixmap> e : images) packer.pack(e.key, e.value);
            return packer.getPages().size == 1;
        } catch (GdxRuntimeException e) { // an image larger than the page
            return false;
        }
    }

    /** Sets every layer's region from the packed rectangles, then applies the pack's colours to {@link Theme}. */
    void resolve(PixmapPacker packer, Texture page) {
        for (Layer l : all) {
            PixmapPacker.PixmapPackerRectangle r = packer.getRect(l.key);
            if (r == null) throw new GdxRuntimeException("Texture pack layer not packed: " + l.key);
            l.region = new TextureRegion(page, r.getX(), r.getY(), r.getWidth(), r.getHeight());
        }
        for (Halo h : halos) {
            PixmapPacker.PixmapPackerRectangle r = packer.getRect(h.key);
            if (r == null) throw new GdxRuntimeException("Texture pack halo not packed: " + h.key);
            h.region = new TextureRegion(page, r.getX(), r.getY(), r.getWidth(), r.getHeight());
        }
        for (int i = 0; i < colourTargets.size; i++) colourTargets.get(i).set(colourValues.get(i));
        log("texture pack '" + name + "'");
    }

    /** Frees the decoded images (once packed, or when the pack is given up). */
    void disposeImages() {
        for (Pixmap p : images.values()) p.dispose();
        images.clear();
    }

    // ------------------------------------------------------------------ reading
    /** {@code "colors"}: note colours of {@link Theme}, as {@code "RRGGBB"} (applied once packed). */
    private void colours(JsonValue c) {
        if (c == null) return;
        for (JsonValue v = c.child; v != null; v = v.next) {
            Color target = themeColour(v.name);
            if (target == null) throw new GdxRuntimeException("unknown colour \"" + v.name + "\"");
            colourTargets.add(target);
            colourValues.add(hex(v.asString()));
        }
    }

    private static Color themeColour(String name) {
        switch (name) {
            case "sky": return Theme.SKY_NOTE;
            case "skyDeep": return Theme.SKY_NOTE_DEEP;
            case "ground": return Theme.GROUND_NOTE;
            case "groundDeep": return Theme.GROUND_NOTE_DEEP;
            case "drag": return Theme.DRAG;
            case "dragRim": return Theme.DRAG_DEEP;
            case "dragDiamond": return Theme.DRAG_DIAMOND;
            case "dragGlow": return Theme.DRAG_GLOW;
            case "mine": return Theme.MINE;
            case "mineCore": return Theme.MINE_CORE;
            case "syncSky": return Theme.SYNC_HIGHLIGHT_SKY;
            case "syncGround": return Theme.SYNC_HIGHLIGHT;
            default: return null;
        }
    }

    /**
     * A piece: {@code "caps": [left, right]} (image pixels), {@code "layers"}, optional {@code "sky"},
     * {@code "glowInset"} (image pixels), {@code "glow"} (halo strength factor) and {@code "halo"}
     * ({@code {"image": …, "pad": margin in its pixels}}); for a key sharing its beat optional {@code "sync"} and
     * {@code "syncSky"} (layers in place of the others), {@code "syncFrame"}, {@code "syncHalo"} (as the halo) and
     * {@code "syncGlow"}, {@code "syncColor"} and {@code "syncColorSky"} (frame and halo colours; default to the
     * line's sync colours).
     */
    private Piece piece(JsonValue v, String what, int maxLayers) {
        if (v == null || v.isNull()) return null;
        JsonValue caps = v.get("caps");
        float capL = 0f, capR = 0f;
        if (caps != null) {
            capL = caps.isArray() ? caps.getFloat(0) : caps.asFloat();
            capR = caps.isArray() ? caps.getFloat(caps.size > 1 ? 1 : 0) : capL;
        }
        Layer[] ground = layers(v.get("layers"), what, false, maxLayers);
        Layer[] sky = v.has("sky") ? layers(v.get("sky"), what + ".sky", true, maxLayers) : ground;
        Layer[] syncGround = v.has("sync") ? layers(v.get("sync"), what + ".sync", false, maxLayers) : null;
        Layer[] syncSky = v.has("syncSky") ? layers(v.get("syncSky"), what + ".syncSky", true, maxLayers) : syncGround;
        if (syncSky != null && syncGround == null) throw new GdxRuntimeException(what + ": syncSky without sync");
        Pixmap first = images.get(ground[0].key);
        int w = first.getWidth(), h = first.getHeight();
        for (Layer[] set : new Layer[][] {ground, sky, syncGround, syncSky}) {
            if (set == null) continue;
            for (Layer l : set) {
                Pixmap p = images.get(l.key);
                if (p.getWidth() != w || p.getHeight() != h) {
                    throw new GdxRuntimeException(what + ": layers differ in size (" + l.key + ")");
                }
            }
        }
        if (capL < 0f || capR < 0f || capL + capR > w) {
            throw new GdxRuntimeException(what + ": caps wider than the image");
        }
        Piece piece = new Piece(w, h, capL, capR, v.getFloat("glowInset", -1f), Math.max(0f, v.getFloat("glow", 1f)),
            halo(v.get("halo"), what + ".halo"), ground, sky);
        piece.syncGround = syncGround;
        piece.syncSky = syncSky;
        piece.syncFrame = halo(v.get("syncFrame"), what + ".syncFrame");
        piece.syncHalo = halo(v.get("syncHalo"), what + ".syncHalo");
        piece.syncGlow = Math.max(0f, v.getFloat("syncGlow", 1f));
        piece.syncColor = v.has("syncColor") ? hex(v.getString("syncColor")) : null;
        piece.syncColorSky = v.has("syncColorSky") ? hex(v.getString("syncColorSky")) : null;
        return piece;
    }

    /** A halo or frame: {@code {"image": …, "pad": margin round the box in its pixels}}; null when not given. */
    private Halo halo(JsonValue hv, String what) {
        if (hv == null || hv.isNull()) return null;
        String file = hv.getString("image");
        String key = "skin:" + file;
        if (!images.containsKey(key)) images.put(key, image(dir.child(file), false));
        Pixmap hp = images.get(key);
        float pad = hv.getFloat("pad", 0f);
        if (pad < 0f || 2f * pad >= hp.getHeight() || 2f * pad >= hp.getWidth()) {
            throw new GdxRuntimeException(what + ": pad too large");
        }
        Halo halo = new Halo(hp.getWidth(), hp.getHeight(), pad, key);
        halos.add(halo);
        return halo;
    }

    private Layer[] layers(JsonValue list, String what, boolean sky, int max) {
        if (list == null || !list.isArray() || list.size == 0) throw new GdxRuntimeException(what + ": no layers");
        if (list.size > max) throw new GdxRuntimeException(what + ": more than " + max + " layers");
        Layer[] out = new Layer[list.size];
        int i = 0;
        for (JsonValue l = list.child; l != null; l = l.next) {
            String file = l.getString("image");
            String key = "skin:" + file + (sky ? "@sky" : "");
            if (!images.containsKey(key)) {
                Pixmap p = image(dir.child(file), sky);
                Pixmap upright = sky ? images.get("skin:" + file) : null;
                if (upright != null && upright.getPixels().equals(p.getPixels())) { // the same turned over: share it
                    p.dispose();
                    key = "skin:" + file;
                } else {
                    images.put(key, p);
                }
            }
            String t = l.getString("tint", "image");
            int tint;
            Color fixed = Color.WHITE;
            switch (t) {
                case "note": tint = TINT_NOTE; break;
                case "base": tint = TINT_BASE; break;
                case "deep": tint = TINT_DEEP; break;
                case "image": tint = TINT_IMAGE; break;
                case "mine": tint = TINT_MINE; break;
                case "mineCore": tint = TINT_MINE_CORE; break;
                case "sync": tint = TINT_SYNC; break;
                default:
                    tint = TINT_FIXED;
                    fixed = hex(t);
            }
            Layer layer = new Layer(tint, fixed, l.getFloat("alpha", 1f), l.getFloat("lost", 1f), key);
            all.add(layer);
            out[i++] = layer;
        }
        return out;
    }

    /** Decodes an image as RGBA8888, turned over for a sky layer, with its clear pixels given the shape's colour. */
    private static Pixmap image(FileHandle f, boolean turn) {
        Pixmap src = new Pixmap(f);
        int w = src.getWidth(), h = src.getHeight();
        Pixmap p = new Pixmap(w, h, Pixmap.Format.RGBA8888);
        p.setBlending(Pixmap.Blending.None);
        p.drawPixmap(src, 0, 0);
        src.dispose();
        ByteBuffer b = p.getPixels();
        if (turn) { // 180°: pixel i ↔ pixel n − 1 − i
            int n = w * h;
            for (int i = 0, j = n - 1; i < j; i++, j--) {
                int a = b.getInt(i * 4);
                b.putInt(i * 4, b.getInt(j * 4));
                b.putInt(j * 4, a);
            }
        }
        bleed(b, w, h);
        return p;
    }

    /**
     * Gives fully clear pixels the colour of their visible neighbours (a few passes, then white), so linear filtering
     * and the atlas' mipmaps do not darken a shape's edge.
     */
    private static void bleed(ByteBuffer b, int w, int h) {
        int n = w * h;
        byte[] done = new byte[n];
        for (int i = 0; i < n; i++) done[i] = (byte) ((b.get(i * 4 + 3) != 0) ? 1 : 0);
        byte[] next = new byte[n];
        for (int pass = 0; pass < 8; pass++) {
            boolean any = false;
            System.arraycopy(done, 0, next, 0, n);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int i = y * w + x;
                    if (done[i] != 0) continue;
                    int r = 0, g = 0, bl = 0, k = 0;
                    for (int dy = -1; dy <= 1; dy++) {
                        int yy = y + dy;
                        if (yy < 0 || yy >= h) continue;
                        for (int dx = -1; dx <= 1; dx++) {
                            int xx = x + dx;
                            if (xx < 0 || xx >= w) continue;
                            int j = yy * w + xx;
                            if (done[j] == 0) continue;
                            r += b.get(j * 4) & 0xFF;
                            g += b.get(j * 4 + 1) & 0xFF;
                            bl += b.get(j * 4 + 2) & 0xFF;
                            k++;
                        }
                    }
                    if (k == 0) continue;
                    b.put(i * 4, (byte) (r / k));
                    b.put(i * 4 + 1, (byte) (g / k));
                    b.put(i * 4 + 2, (byte) (bl / k));
                    next[i] = 1;
                    any = true;
                }
            }
            System.arraycopy(next, 0, done, 0, n);
            if (!any) break;
        }
        for (int i = 0; i < n; i++) {
            if (done[i] != 0) continue; // still clear: white, as the built-in sprites' padding
            b.put(i * 4, (byte) 0xFF);
            b.put(i * 4 + 1, (byte) 0xFF);
            b.put(i * 4 + 2, (byte) 0xFF);
        }
    }

    /** {@code "RRGGBB"} or {@code "RRGGBBAA"}, with or without {@code #}. */
    private static Color hex(String s) {
        String t = s.trim();
        if (t.startsWith("#")) t = t.substring(1);
        if (t.length() == 6) t = t + "FF";
        if (t.length() != 8) throw new GdxRuntimeException("bad colour \"" + s + "\"");
        return new Color((int) Long.parseLong(t, 16));
    }

    private static String firstLine(String text) {
        for (String line : text.split("\\R")) {
            String t = line.trim();
            if (t.startsWith("﻿")) t = t.substring(1).trim();
            if (!t.isEmpty() && !t.startsWith("#")) return t;
        }
        return "";
    }

    private static void log(String message) {
        if (Gdx.app != null) Gdx.app.log("NoteSkin", message);
    }
}
