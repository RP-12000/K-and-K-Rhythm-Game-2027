package org.kelvinizer.ui;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.glutils.PixmapTextureData;

import java.nio.ByteBuffer;

/**
 * 游戏中背景的虚化曲绘（Kelvin 2026-12-03「能不能让曲绘在背景虚化出现？」）：把歌的曲绘按 16:9 取景裁好，
 * 再裁掉图里自带的纯黑边（16:58「对于宽屏你可能要调整一下曲绘，现在两侧有黑边」），缩成一张小图、做高斯模糊，
 * 太亮的曲绘整体压暗到同一个亮度上限，再交给 {@link Backdrop} 当背景图铺满画面。
 * 只在进歌转场盖住画面时算一次；浓度是设置里的「曲绘背景」（默认 80%）。
 *
 * <p>The blurred jacket behind gameplay: the song's jacket, cut to its 16:9 framing when it has one, without the
 * black bars baked into the picture (Kelvin 2026-12-03 16:58; My Soul's 16:9 jacket is 3:2 art between two bars,
 * which a wide screen showed down both sides), shrunk to a small image ({@link #OUT_H} pixels high, averaged so
 * nothing aliases), blurred (three box passes, close to a Gaussian of {@link #SIGMA} of the height) and, when its
 * mean luminance is above {@link #MAX_LUMA}, scaled down to it, so bright jackets stay as dark behind the notes as
 * dark ones. The result is a small linear-filtered texture that {@link Backdrop} draws cover-cropped like any image
 * hook. Made once per run while the transition covers the screen (GL thread).
 */
public final class JacketBlur {
    /** Height of the blurred image in pixels (the width follows the framing's aspect). */
    public static final int OUT_H = 180;
    /** Blur strength: the Gaussian's sigma as a share of the image height. */
    public static final float SIGMA = 0.03f;
    /** Upper bound of the mean luminance (0..1, linear in the 8-bit values) of the blurred image. */
    public static final float MAX_LUMA = 0.40f;
    /** The jacket is first drawn this many times larger than the result, then averaged down. */
    private static final int SUPER = 4;
    /** A bar's pixels are at most this bright (luminance of the 8-bit values; a little above JPEG noise on black). */
    private static final int BAR_LUMA = 12;
    /** Pixels sampled along each column or row when looking for bars; one of them may be brighter. */
    private static final int BAR_SAMPLES = 64;

    private JacketBlur() {
    }

    /**
     * @param jacket the song's jacket image
     * @param box    the song's 16:9 framing ({x, y, w, h} fractions, y from the top), or null for the whole image
     * @return the blurred jacket (linear filter, clamped to the edge; managed, so it comes back after a lost GL
     *         context; the caller disposes it, which frees its pixmap too), or null when the file is missing or
     *         cannot be decoded
     */
    public static Texture make(FileHandle jacket, float[] box) {
        return texture(pixmap(jacket, box));
    }

    /**
     * @param out a pixmap from {@link #pixmap} (it may be made on another thread), or null
     * @return the texture {@link #make} would give for it (it owns {@code out}), or null for null
     */
    public static Texture texture(Pixmap out) {
        if (out == null) return null;
        Texture t = new Owned(out);
        t.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
        t.setWrap(Texture.TextureWrap.ClampToEdge, Texture.TextureWrap.ClampToEdge);
        return t;
    }

    /**
     * @return the blurred jacket as a pixmap (RGBA8888, {@link #OUT_H} high; the caller disposes it), or null when
     *         the file is missing or cannot be decoded
     * @see #make
     */
    public static Pixmap pixmap(FileHandle jacket, float[] box) {
        if (jacket == null || !jacket.exists()) return null;
        Pixmap src;
        try {
            src = new Pixmap(jacket);
        } catch (Exception e) {
            return null;
        }
        int sw = src.getWidth(), sh = src.getHeight();
        int cx = 0, cy = 0, cw = sw, ch = sh;
        if (box != null && box.length >= 4 && box[2] > 0f && box[3] > 0f) {
            cx = Math.round(box[0] * sw);
            cy = Math.round(box[1] * sh);
            cw = Math.max(1, Math.min(sw - cx, Math.round(box[2] * sw)));
            ch = Math.max(1, Math.min(sh - cy, Math.round(box[3] * sh)));
        }
        // black bars inside that rect go (each side at most a quarter of it)
        int left = bar(src, cx, cy, cw, ch, 0), right = bar(src, cx, cy, cw, ch, 1);
        int top = bar(src, cx, cy, cw, ch, 2), bottom = bar(src, cx, cy, cw, ch, 3);
        cx += left;
        cw -= left + right;
        cy += top;
        ch -= top + bottom;
        int oh = OUT_H;
        int ow = Math.max(1, Math.round(OUT_H * (float) cw / ch));
        Pixmap big = new Pixmap(ow * SUPER, oh * SUPER, Pixmap.Format.RGBA8888);
        big.setBlending(Pixmap.Blending.None);
        big.setFilter(Pixmap.Filter.BiLinear);
        big.drawPixmap(src, cx, cy, cw, ch, 0, 0, ow * SUPER, oh * SUPER);
        src.dispose();

        float[] r = new float[ow * oh], g = new float[ow * oh], b = new float[ow * oh];
        average(big, ow, oh, r, g, b);
        big.dispose();
        float sigma = SIGMA * oh;
        for (float[] c : new float[][] {r, g, b}) blur(c, ow, oh, sigma);

        double sum = 0;
        for (int i = 0; i < r.length; i++) sum += 0.2126 * r[i] + 0.7152 * g[i] + 0.0722 * b[i];
        float mean = (float) (sum / r.length / 255.0);
        float k = mean > MAX_LUMA ? MAX_LUMA / mean : 1f;

        Pixmap out = new Pixmap(ow, oh, Pixmap.Format.RGBA8888);
        ByteBuffer px = out.getPixels();
        for (int i = 0; i < r.length; i++) {
            px.put(i * 4, (byte) clamp255(r[i] * k));
            px.put(i * 4 + 1, (byte) clamp255(g[i] * k));
            px.put(i * 4 + 2, (byte) clamp255(b[i] * k));
            px.put(i * 4 + 3, (byte) 255);
        }
        return out;
    }

    /**
     * How many columns (side 0 left, 1 right) or rows (2 top, 3 bottom) of the rect, from that edge inward, are black:
     * at most one of {@link #BAR_SAMPLES} pixels along each is brighter than {@link #BAR_LUMA}. At most a quarter of
     * the rect's width or height.
     */
    private static int bar(Pixmap p, int x, int y, int w, int h, int side) {
        boolean cols = side < 2;
        int lines = cols ? w : h, len = cols ? h : w, n = 0;
        while (n < lines / 4) {
            int at = side == 0 ? x + n : side == 1 ? x + w - 1 - n : side == 2 ? y + n : y + h - 1 - n;
            int bright = 0;
            for (int i = 0; i < BAR_SAMPLES && bright < 2; i++) {
                int along = (int) ((i + 0.5f) * len / BAR_SAMPLES);
                int c = cols ? p.getPixel(at, y + along) : p.getPixel(x + along, at);
                int luma = (2126 * (c >>> 24) + 7152 * ((c >>> 16) & 255) + 722 * ((c >>> 8) & 255)) / 10000;
                if (luma > BAR_LUMA) bright++;
            }
            if (bright >= 2) break;
            n++;
        }
        return n;
    }

    /** Averages each {@link #SUPER} × {@link #SUPER} block of {@code big} (RGBA8888) into one pixel. */
    private static void average(Pixmap big, int ow, int oh, float[] r, float[] g, float[] b) {
        ByteBuffer px = big.getPixels();
        int bw = ow * SUPER;
        float n = SUPER * SUPER;
        for (int y = 0; y < oh; y++) {
            for (int x = 0; x < ow; x++) {
                int sr = 0, sg = 0, sb = 0;
                for (int dy = 0; dy < SUPER; dy++) {
                    int p = ((y * SUPER + dy) * bw + x * SUPER) * 4;
                    for (int dx = 0; dx < SUPER; dx++, p += 4) {
                        sr += px.get(p) & 255;
                        sg += px.get(p + 1) & 255;
                        sb += px.get(p + 2) & 255;
                    }
                }
                int i = y * ow + x;
                r[i] = sr / n;
                g[i] = sg / n;
                b[i] = sb / n;
            }
        }
    }

    /** Three box passes each way, together close to a Gaussian of {@code sigma} pixels; edges are clamped. */
    private static void blur(float[] c, int w, int h, float sigma) {
        int rad = Math.max(1, Math.round(((float) Math.sqrt(4f * sigma * sigma + 1f) - 1f) / 2f));
        float[] tmp = new float[Math.max(w, h)];
        for (int pass = 0; pass < 3; pass++) {
            for (int y = 0; y < h; y++) box(c, y * w, 1, w, rad, tmp);
            for (int x = 0; x < w; x++) box(c, x, w, h, rad, tmp);
        }
    }

    /** One running-sum box pass of radius {@code rad} over {@code n} values starting at {@code off}. */
    private static void box(float[] c, int off, int step, int n, int rad, float[] tmp) {
        float sum = 0f;
        for (int i = -rad; i <= rad; i++) sum += c[off + Math.max(0, Math.min(n - 1, i)) * step];
        float inv = 1f / (2 * rad + 1);
        for (int i = 0; i < n; i++) {
            tmp[i] = sum * inv;
            sum += c[off + Math.min(n - 1, i + rad + 1) * step] - c[off + Math.max(0, i - rad) * step];
        }
        for (int i = 0; i < n; i++) c[off + i * step] = tmp[i];
    }

    private static int clamp255(float v) {
        return v <= 0f ? 0 : v >= 255f ? 255 : Math.round(v);
    }

    /** A managed texture that owns the pixmap it reloads from after a lost GL context, and frees it with itself. */
    private static final class Owned extends Texture {
        private final Pixmap pixmap;

        Owned(Pixmap pixmap) {
            super(new PixmapTextureData(pixmap, Pixmap.Format.RGBA8888, false, false, true));
            this.pixmap = pixmap;
        }

        @Override
        public void dispose() {
            super.dispose();
            if (!pixmap.isDisposed()) pixmap.dispose();
        }
    }
}
