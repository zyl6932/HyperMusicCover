package com.os4.musiccover.cover;

import com.os4.musiccover.Xp;
import android.graphics.Bitmap;

/**
 * The cover composition, shared by both processes.
 *
 * Lives on its own so the wallpaper process can call it without touching Main, whose static
 * state belongs to SystemUI. Pure: the same source, size and bias give the same pixels in
 * either process, which is what lets SystemUI hand over the small source instead of the
 * composed picture - see CoverPush.pushArtToWallpaper().
 */
public final class CoverCompose {

    private CoverCompose() {
    }

    // ------------------------------------------------------------------ the source hand-over

    /** "MCSR", then a version, so a file written by another build is refused rather than misread. */
    private static final int MAGIC = 0x4D435352;
    private static final int VERSION = 1;
    private static final int HEADER_INTS = 7;

    /** What a hand-over file holds: the source and everything the composition depends on. */
    public static final class Source {
        public final Bitmap src;
        public final int w, h;
        public final float bias;

        public Source(Bitmap src, int w, int h, float bias) {
            this.src = src;
            this.w = w;
            this.h = h;
            this.bias = bias;
        }
    }

    /**
     * Where the sharp cover sits inside a target of size {@code targetW x targetH}, and which
     * axis is mirrored and feathered to fill the leftover space.
     *
     * Portrait (or any target narrower than the artwork): full width, placed vertically by
     * {@code bias}, mirrored and feathered above and below.
     * Landscape / tablet (target wider than the artwork): full height, centred horizontally to
     * match the iPadOS / iOS 27 lock screen, mirrored and feathered left and right.
     */
    public static final class BandLayout {
        public final float left, top, width, height;
        public final boolean horizontal;
        public final int featherX, featherY;

        BandLayout(float left, float top, float width, float height,
                   boolean horizontal, int featherX, int featherY) {
            this.left = left;
            this.top = top;
            this.width = width;
            this.height = height;
            this.horizontal = horizontal;
            this.featherX = featherX;
            this.featherY = featherY;
        }
    }

    /** Computes the sharp cover band and feathering for a source and target size. */
    public static BandLayout bandLayout(int srcW, int srcH, int targetW, int targetH, float bias) {
        return bandLayout(srcW, srcH, targetW, targetH, targetW, targetH, bias);
    }

    /**
     * Computes the sharp cover band inside a {@code texW x texH} texture when the screen displays
     * the centre-cropped {@code dispW x dispH} viewport of that texture.
     *
     * On phones and rotating-texture devices {@code dispW/dispH == texW/texH}, so the visible
     * viewport is the entire texture. On tablets whose wallpaper engine keeps a fixed landscape
     * texture (e.g. 3048x2032) even in portrait (2032x3048), MIUI centre-crops the middle
     * 1355x2032 strip onto the portrait screen; laying the portrait band out inside that visible
     * strip keeps the cover full-width (zero left/right crop) and placed at {@code bias} vertically.
     */
    public static BandLayout bandLayout(int srcW, int srcH, int texW, int texH,
                                        int dispW, int dispH, float bias) {
        int sw = Math.max(1, srcW);
        int sh = Math.max(1, srcH);
        int tw = Math.max(1, texW);
        int th = Math.max(1, texH);
        int dw = dispW > 0 ? dispW : tw;
        int dh = dispH > 0 ? dispH : th;
        if (bias < 0f) bias = 0f;
        if (bias > 1f) bias = 1f;

        // Visible centre-cropped viewport inside texW x texH that maps to dispW x dispH.
        float visW, visH, visLeft, visTop;
        if ((long) tw * dh > (long) th * dw) {
            // Texture is wider than the display (e.g. 3048x2032 texture on 2032x3048 portrait).
            visH = th;
            visW = th * (dw / (float) dh);
            visLeft = (tw - visW) * 0.5f;
            visTop = 0f;
        } else if ((long) tw * dh < (long) th * dw) {
            // Texture is taller than the display.
            visW = tw;
            visH = tw * (dh / (float) dw);
            visLeft = 0f;
            visTop = (th - visH) * 0.5f;
        } else {
            visW = tw;
            visH = th;
            visLeft = 0f;
            visTop = 0f;
        }

        // Scale the 240px screen feather cap into texture pixels so feather width stays consistent.
        float texPerDisp = visW / (float) dw;
        int featherCap = Math.max(1, Math.round(240f * texPerDisp));

        // Exact aspect comparison against the visible display: wider than artwork -> horizontal mode.
        if ((long) sh * dw > (long) sw * dh) {
            float coverW = sw * (visH / (float) sh);
            float left = visLeft + (visW - coverW) * 0.5f;
            int featherX = Math.min(featherCap, Math.round(coverW / 4f));
            return new BandLayout(left, visTop, coverW, visH, true, featherX, 0);
        }
        float coverH = sh * (visW / (float) sw);
        float top = visTop + (visH - coverH) * bias;
        int featherY = Math.min(featherCap, Math.round(coverH / 4f));
        return new BandLayout(visLeft, top, visW, coverH, false, 0, featherY);
    }

    /**
     * The source as it is composed from, in either process.
     *
     * A software ARGB_8888 copy, because the session can hand over a HARDWARE bitmap or an
     * RGB_565 one and neither can be read out as bytes. And no wider than the sharp band: the
     * composition only ever draws the source at that width or smaller, so extra columns
     * are bytes to move for nothing - a player that publishes 3000x3000 would otherwise be a
     * 36MB hand-over. SystemUI composes from this same bitmap, so both sides get the same pixels.
     */
    static Bitmap prepareSource(Bitmap art, int screenW) {
        return prepareSource(art, screenW, 0);
    }

    static Bitmap prepareSource(Bitmap art, int screenW, int screenH) {
        Bitmap b = art;
        int maxW = screenW;
        if (screenW > 0 && screenH > 0 && b.getWidth() > 0 && b.getHeight() > 0) {
            BandLayout layout = bandLayout(b.getWidth(), b.getHeight(), screenW, screenH, 0.5f);
            maxW = Math.max(1, Math.round(layout.width));
        }
        if (b.getWidth() > maxW && maxW > 0) {
            int nh = Math.max(1, Math.round(b.getHeight() * (maxW / (float) b.getWidth())));
            b = Bitmap.createScaledBitmap(b, maxW, nh, true);
        }
        if (b.getConfig() != Bitmap.Config.ARGB_8888) {
            b = b.copy(Bitmap.Config.ARGB_8888, false);
        }
        return b;
    }

    /**
     * Writes the source to `dest` atomically: into a temporary file, then renamed over it.
     *
     * The rename is what makes one fixed name safe across fast track changes. A reader that
     * opened the previous file keeps reading that file's inode to the end; one that opens after
     * the rename gets the whole new one. Never half of each.
     */
    public static void writeSource(java.io.File dest, Bitmap src, int w, int h, float bias)
            throws java.io.IOException {
        int n = src.getByteCount();
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocateDirect(HEADER_INTS * 4 + 4 + n);
        buf.putInt(MAGIC).putInt(VERSION)
                .putInt(src.getWidth()).putInt(src.getHeight())
                .putInt(w).putInt(h)
                .putInt(colorSpaceIndex(src))
                .putFloat(bias);
        src.copyPixelsToBuffer(buf);
        buf.flip();
        java.io.File tmp = new java.io.File(dest.getPath() + ".tmp");
        java.io.FileOutputStream out = new java.io.FileOutputStream(tmp);
        try {
            java.nio.channels.FileChannel ch = out.getChannel();
            while (buf.hasRemaining()) ch.write(buf);
        } finally {
            out.close();
        }
        tmp.setReadable(true, false);
        if (!tmp.renameTo(dest)) {
            throw new java.io.IOException("rename " + tmp + " -> " + dest + " failed");
        }
    }

    /** The source a hand-over file holds, or null if it is not one this build wrote. */
    public static Source readSource(java.io.File f) throws java.io.IOException {
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try {
            java.nio.channels.FileChannel ch = in.getChannel();
            java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocateDirect((int) ch.size());
            while (buf.hasRemaining() && ch.read(buf) > 0) {
                // read it all
            }
            buf.flip();
            if (buf.remaining() < HEADER_INTS * 4 + 4) return null;
            if (buf.getInt() != MAGIC || buf.getInt() != VERSION) return null;
            int sw = buf.getInt(), sh = buf.getInt(), w = buf.getInt(), h = buf.getInt();
            int cs = buf.getInt();
            float bias = buf.getFloat();
            if (sw <= 0 || sh <= 0 || w <= 0 || h <= 0
                    || buf.remaining() < (long) sw * sh * 4) {
                return null;
            }
            Bitmap src = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888, true,
                    colorSpaceAt(cs));
            src.copyPixelsFromBuffer(buf);
            return new Source(src, w, h, bias);
        } finally {
            in.close();
        }
    }

    /** A named colour space's index, so a Display P3 source is composed as P3 on both sides. */
    private static int colorSpaceIndex(Bitmap b) {
        android.graphics.ColorSpace cs = b.getColorSpace();
        if (cs == null) return -1;
        android.graphics.ColorSpace.Named[] all = android.graphics.ColorSpace.Named.values();
        for (int i = 0; i < all.length; i++) {
            if (android.graphics.ColorSpace.get(all[i]).equals(cs)) return i;
        }
        return -1;
    }

    private static android.graphics.ColorSpace colorSpaceAt(int i) {
        android.graphics.ColorSpace.Named[] all = android.graphics.ColorSpace.Named.values();
        return android.graphics.ColorSpace.get(i >= 0 && i < all.length
                ? all[i] : android.graphics.ColorSpace.Named.SRGB);
    }

    /**
     * Lays the cover out the way the Apple reference does: the artwork sharp at full width and
     * its own aspect, with a heavily blurred copy filling the screen above and below it.
     * Center-cropping a square cover into a 1200x2608 screen instead zooms ~5x and throws most
     * of the artwork away - on the Lover cover it cut the face in half.
     *
     * bias places the sharp band in the leftover vertical space: 0 flush with the top, 0.5
     * centred, 1 flush with the bottom. Centred is what the media card covers, so the default
     * sits above that.
     */
    public static Bitmap composeWallpaper(final Bitmap src, final int w, final int h, float bias) {
        return composeWallpaper(src, w, h, w, h, bias);
    }

    public static Bitmap composeWallpaper(final Bitmap src, final int w, final int h,
                                          int dispW, int dispH, float bias) {
        final BandLayout layout = bandLayout(src.getWidth(), src.getHeight(), w, h, dispW, dispH, bias);

        Bitmap bg = mirroredBackground(src, w, h, dispW, dispH, bias);
        final Bitmap blurred = layout.horizontal ? blur(bg, 224, 4, 2) : blur(bg, 48, 4, 3);
        if (blurred != bg) bg.recycle();
        try {
            return full(w, h, cv -> {
                android.graphics.Paint p = new android.graphics.Paint(
                        android.graphics.Paint.FILTER_BITMAP_FLAG);
                // The 8% wash rides on the stretch rather than being a full-screen pass of its own.
                p.setColorFilter(wash());
                cv.drawBitmap(blurred, null, new android.graphics.RectF(0, 0, w, h), p);
                p.setColorFilter(null);
                if (layout.horizontal) {
                    drawBandH(cv, src, Math.round(layout.width), Math.round(layout.height),
                            Math.round(layout.left), Math.round(layout.top), layout.featherX, p);
                } else {
                    drawBand(cv, src, Math.round(layout.width), Math.round(layout.height),
                            Math.round(layout.left), Math.round(layout.top), layout.featherY, p);
                }
            });
        } finally {
            blurred.recycle();
        }
    }

    /** Card mode uses the same mirrored, softened artwork as the full-cover backdrop. */
    public static Bitmap cardBackground(Bitmap src, int w, int h) {
        return cardBackground(src, w, h, w, h);
    }

    public static Bitmap cardBackground(Bitmap src, int w, int h, int dispW, int dispH) {
        Bitmap backdrop = mirroredBackground(src, w, h, dispW, dispH, 0.5f);
        Bitmap soft = blur(backdrop, 48, 4, 3);
        try {
            return full(w, h, cv -> {
                android.graphics.Paint p = new android.graphics.Paint(
                        android.graphics.Paint.FILTER_BITMAP_FLAG);
                p.setColorFilter(wash());
                cv.drawBitmap(soft, null, new android.graphics.RectF(0, 0, w, h), p);
            });
        } finally {
            if (soft != backdrop) soft.recycle();
            backdrop.recycle();
        }
    }

    /**
     * drawColor(0x14000000) over an opaque picture, as a colour filter: source-over black at
     * 0x14 is every channel times (255 - 0x14) / 255. Put on the paint that stretches the small
     * blur, it costs nothing, where the drawColor was one more pass over all 3.1M pixels.
     */
    private static volatile android.graphics.ColorMatrixColorFilter sWash;

    private static android.graphics.ColorMatrixColorFilter wash() {
        android.graphics.ColorMatrixColorFilter f = sWash;
        if (f == null) {
            float k = (255 - 0x14) / 255f;
            android.graphics.ColorMatrix m = new android.graphics.ColorMatrix();
            m.setScale(k, k, k, 1f);
            f = new android.graphics.ColorMatrixColorFilter(m);
            sWash = f;
        }
        return f;
    }

    /**
     * The quarter-size backdrop the composition blurs: the artwork at its place in the layout,
     * mirrored away from there until it fills the screen.
     *
     * Blurring a centre-crop gave a muddy wash whose colours did not meet the sharp cover at the
     * seam. Extending the artwork by MIRRORING it means the rows either side of a seam are the
     * same row of the artwork, so the join is continuous by construction, and the blur keeps
     * local colour instead of averaging the whole image.
     *
     * Its own method because the lyrics' frosted copy is built from the same backdrop - see
     * frostedFor(), which is the whole reason that copy no longer costs more than the
     * composition it follows.
     */
    private static Bitmap mirroredBackground(Bitmap src, int w, int h, int dispW, int dispH, float bias) {
        BandLayout layout = bandLayout(src.getWidth(), src.getHeight(), w, h, dispW, dispH, bias);
        int bw = Math.max(1, w / 4), bh = Math.max(1, h / 4);
        Bitmap bg = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas bc = new android.graphics.Canvas(bg);
        android.graphics.Paint p = new android.graphics.Paint(
                android.graphics.Paint.FILTER_BITMAP_FLAG);
        float kx = bw / (float) w;
        float ky = bh / (float) h;
        float cW = Math.max(1f, layout.width * kx);
        float cH = Math.max(1f, layout.height * ky);
        float lf = layout.left * kx;
        float tp = layout.top * ky;

        int minIx = (int) Math.floor(-lf / cW) - 1;
        int maxIx = (int) Math.ceil((bw - lf) / cW) + 1;
        int minIy = (int) Math.floor(-tp / cH) - 1;
        int maxIy = (int) Math.ceil((bh - tp) / cH) + 1;
        // Bounded for degenerate aspect ratios.
        minIx = Math.max(-64, minIx);
        maxIx = Math.min(64, maxIx);
        minIy = Math.max(-64, minIy);
        maxIy = Math.min(64, maxIy);
        for (int iy = minIy; iy <= maxIy; iy++) {
            float y = tp + iy * cH;
            if (y > bh || y + cH < 0f) continue;
            boolean flipY = (iy & 1) != 0;
            for (int ix = minIx; ix <= maxIx; ix++) {
                float x = lf + ix * cW;
                if (x > bw || x + cW < 0f) continue;
                boolean flipX = (ix & 1) != 0;
                drawTile2D(bc, src, x, y, cW, cH, flipX, flipY, p);
            }
        }
        return bg;
    }

    /** One mirrored tile of the artwork at (x, y) of size (cW, cH), flipped along either axis. */
    private static void drawTile2D(android.graphics.Canvas cv, Bitmap src, float x, float y,
                                   float cW, float cH, boolean flipX, boolean flipY,
                                   android.graphics.Paint p) {
        if (!flipX && !flipY) {
            cv.drawBitmap(src, null, new android.graphics.RectF(x, y, x + cW, y + cH), p);
            return;
        }
        cv.save();
        cv.translate(flipX ? x + cW : x, flipY ? y + cH : y);
        cv.scale(flipX ? -1f : 1f, flipY ? -1f : 1f);
        cv.drawBitmap(src, null, new android.graphics.RectF(0f, 0f, cW, cH), p);
        cv.restore();
    }

    /**
     * The artwork at full width and its own aspect, `bandH` rows from row `top`, with the top
     * and bottom `feather` rows faded out - drawn straight onto the composition in one pass.
     *
     * Masking a layer is what this replaced first, and it put a one-pixel line along the band's
     * top edge: the layer began at a fractional `top`, the mask rect over it was snapped to whole
     * pixels by a different rule, and the band's first row landed on the background at full
     * strength. Then the band was its own 1200x1200 bitmap with the ramp in its pixels - right,
     * but a 5.7MB allocation and two more passes on every cover. Here the ramp is the alpha of
     * the shader that draws the artwork, and the band starts on a whole row, so its first row
     * still has nothing to show and there is no fractional bound for anything to disagree about.
     */
    private static void drawBand(android.graphics.Canvas cv, Bitmap src, int bandW, int bandH,
                                 int left, int top, int feather, android.graphics.Paint p) {
        android.graphics.BitmapShader art = new android.graphics.BitmapShader(src,
                android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP);
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.setScale(bandW / (float) src.getWidth(), bandH / (float) src.getHeight());
        m.postTranslate(left, top);
        art.setLocalMatrix(m);
        android.graphics.Shader shader = art;
        if (feather > 0 && feather * 2 <= bandH) {
            float f = feather / (float) bandH;
            android.graphics.LinearGradient ramp = new android.graphics.LinearGradient(
                    0f, top, 0f, top + bandH,
                    new int[]{0x00000000, 0xFF000000, 0xFF000000, 0x00000000},
                    new float[]{0f, f, 1f - f, 1f}, android.graphics.Shader.TileMode.CLAMP);
            shader = new android.graphics.ComposeShader(art, ramp,
                    android.graphics.PorterDuff.Mode.DST_IN);
        }
        p.setShader(shader);
        cv.drawRect(left, top, left + bandW, top + bandH, p);
        p.setShader(null);
    }

    /** Horizontal counterpart of drawBand(): full viewport height, left/right feathered into the mirror. */
    private static void drawBandH(android.graphics.Canvas cv, Bitmap src, int bandW, int bandH,
                                  int left, int top, int feather, android.graphics.Paint p) {
        android.graphics.BitmapShader art = new android.graphics.BitmapShader(src,
                android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP);
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.setScale(bandW / (float) src.getWidth(), bandH / (float) src.getHeight());
        m.postTranslate(left, top);
        art.setLocalMatrix(m);
        android.graphics.Shader shader = art;
        if (feather > 0 && feather * 2 <= bandW) {
            float f = feather / (float) bandW;
            android.graphics.LinearGradient ramp = new android.graphics.LinearGradient(
                    left, 0f, left + bandW, 0f,
                    new int[]{0x00000000, 0xFF000000, 0xFF000000, 0x00000000},
                    new float[]{0f, f, 1f - f, 1f}, android.graphics.Shader.TileMode.CLAMP);
            shader = new android.graphics.ComposeShader(art, ramp,
                    android.graphics.PorterDuff.Mode.DST_IN);
        }
        p.setShader(shader);
        cv.drawRect(left, top, left + bandW, top + bandH, p);
        p.setShader(null);
    }

    /**
     * The cover behind the lock screen lyrics: the same picture at the same size, blurred until
     * only its colour is left and darkened so white text reads over any of it. Saturation goes up
     * a little first, because darkening alone turns a bright cover grey.
     */
    public static Bitmap frosted(Bitmap src) {
        return frostedOf(blur(src, 36, 3, 3), src, src.getWidth(), src.getHeight());
    }

    /**
     * The same frosted cover, built from the layout instead of from the finished composition.
     *
     * Measured on device, 1200x2608: frosted() cost 110ms a track change - more than composing
     * the cover it follows - and nearly all of it went on carrying a full-screen picture down to
     * 36 pixels wide, one halving at a time, to throw away everything but its colour. The
     * backdrop the composition already builds is that colour, at a quarter of the size and with
     * the artwork in the same place, so blurring THAT to 36 lands on the same pixels for a
     * sixteenth of the work.
     *
     * Two things the finished composition has that this does not: the sharp band, which is the
     * same artwork in the same place and vanishes at 36 pixels either way, and the 8% darkening
     * over the backdrop, which is applied here so the two paths agree.
     */
    static Bitmap frostedFor(Bitmap src, int w, int h, float bias) {
        Bitmap small = frostedSmallFor(src, w, h, bias);
        Bitmap out = stretchFrosted(small, w, h);
        small.recycle();
        return out;
    }

    /**
     * frostedFor() before its stretch: every colour it will have, at the blur's own size (a few
     * hundred pixels wide, ~0.3MB). Small enough to keep around, which is the point - kept, the
     * frosted cover is one stretch away (stretchFrosted) instead of a blur.
     */
    public static Bitmap frostedSmallFor(Bitmap src, int w, int h, float bias) {
        return frostedSmallFor(src, w, h, w, h, bias);
    }

    public static Bitmap frostedSmallFor(Bitmap src, int w, int h, int dispW, int dispH, float bias) {
        Bitmap bg = mirroredBackground(src, w, h, dispW, dispH, bias);
        Bitmap soft = blur(bg, 36, 3, 3);
        if (soft != bg) bg.recycle();
        return colouredFrost(soft, null);
    }

    /** A frostedSmallFor() picture at the texture's size. The small one is the caller's. */
    public static Bitmap stretchFrosted(final Bitmap small, final int w, final int h) {
        return full(w, h, cv -> cv.drawBitmap(small, null,
                new android.graphics.RectF(0, 0, w, h),
                new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)));
    }

    /**
     * Whether full-screen draws go to the GPU (full). The wallpaper process's switch alone: in
     * SystemUI the GPU's renderer is the lock screen's own, and a cover drawn there would queue
     * in front of its frames.
     */
    public static volatile boolean sGpu;
    private static volatile boolean sGpuBroken;

    /** One full-screen picture's draws. */
    interface Draw {
        void into(android.graphics.Canvas c);
    }

    /**
     * A w x h software bitmap with [draw] in it, drawn by the GPU where sGpu says so.
     *
     * Rasterising these on the CPU was the cost of a new cover: the stretch of the blur over all
     * 3.1M pixels, the colour filter on it, the band and the frosting's stretch - 736ms of CPU on
     * a phone at 1.1GHz with four cores up, the most of any thread on it while a track changed,
     * and SystemUI's own frames went 73-112ms waiting for those cores (trace 2026-10-20). Recorded
     * as a Picture and rendered as a HARDWARE bitmap, the same draws are a GPU pass, and what is
     * left on the CPU is reading the pixels back - which the texture upload needs anyway. The
     * bitmaps drawn from must stay alive until this returns; it is synchronous.
     */
    static Bitmap full(int w, int h, Draw draw) {
        if (sGpu && !sGpuBroken) {
            try {
                android.graphics.Picture pic = new android.graphics.Picture();
                draw.into(pic.beginRecording(w, h));
                pic.endRecording();
                Bitmap hw = Bitmap.createBitmap(pic, w, h, Bitmap.Config.HARDWARE);
                Bitmap out = hw.copy(Bitmap.Config.ARGB_8888, true);
                hw.recycle();
                if (out != null) return out;
                throw new IllegalStateException("no read back");
            } catch (Throwable t) {
                sGpuBroken = true;
                Xp.w("[MCCompose] GPU drawing unavailable, back on the CPU: " + t);
            }
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        draw.into(new android.graphics.Canvas(out));
        return out;
    }

    /**
     * The shared tail: a blurred picture stretched over the whole screen, saturated a little
     * because darkening alone turns a bright cover grey, and then darkened so white text reads
     * over any of it. `keep` is the caller's own bitmap, never recycled here.
     */
    private static Bitmap frostedOf(Bitmap soft, Bitmap keep, int w, int h) {
        Bitmap small = colouredFrost(soft, keep);
        Bitmap out = stretchFrosted(small, w, h);
        small.recycle();
        return out;
    }

    private static Bitmap colouredFrost(Bitmap soft, Bitmap keep) {
        // Coloured at the blur's own size, then stretched once.
        //
        // Saturating and darkening are per-pixel linear operations and so is the stretch, so the
        // two orders land on the same colours - but after the stretch they run over every pixel
        // of the screen, three times, and before it they run over a sixteenth as many. The stretch
        // itself still has to happen either way; what this removes is the work on top of it.
        int sw = soft.getWidth(), sh = soft.getHeight();
        Bitmap small = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas sc = new android.graphics.Canvas(small);
        android.graphics.Paint sp = new android.graphics.Paint(
                android.graphics.Paint.FILTER_BITMAP_FLAG);
        android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();
        cm.setSaturation(1.3f);
        sp.setColorFilter(new android.graphics.ColorMatrixColorFilter(cm));
        sc.drawBitmap(soft, 0f, 0f, sp);
        // 0x14 is the wash composeWallpaper() lays over its own backdrop; 0x61 is the frosting.
        // Both, so a cover frosted from the layout matches one frosted from the composition.
        if (keep == null) sc.drawColor(0x14000000);
        sc.drawColor(0x61000000);
        if (soft != keep) soft.recycle();
        return small;
    }

    /**
     * What a composition depends on, as one number: the source's pixels (a 64x64 grid of them),
     * its size and colour space, the screen, the bias and the mode. Equal keys compose to the
     * same picture, so a composition can be kept and handed out again under its key.
     */
    public static long sourceKey(Source s, boolean cardMode) {
        Bitmap b = s.src;
        int bw = b.getWidth(), bh = b.getHeight();
        int sx = Math.max(1, bw / 64), sy = Math.max(1, bh / 64);
        int[] row = new int[bw];
        long k = 1125899906842597L;
        for (int y = 0; y < bh; y += sy) {
            b.getPixels(row, 0, bw, 0, y, bw, 1);
            for (int x = 0; x < bw; x += sx) k = 31 * k + row[x];
        }
        k = 31 * k + bw;
        k = 31 * k + bh;
        k = 31 * k + colorSpaceIndex(b);
        k = 31 * k + s.w;
        k = 31 * k + s.h;
        k = 31 * k + Float.floatToIntBits(s.bias);
        return 31 * k + (cardMode ? 1 : 0);
    }

    /**
     * Downscaling hard and letting one bilinear upscale smear it back is not a blur - it leaves
     * the tell-tale blocky diamonds of interpolating a tiny image. Halve step by step (each
     * halving is a box average), run a real separable box blur at the small size where it costs
     * almost nothing, then double back up, so nothing is ever interpolated across a big jump.
     */
    public static Bitmap blur(Bitmap src, int smallSide, int radius, int passes) {
        boolean landscape = src.getWidth() > src.getHeight();
        Bitmap cur = src;
        while ((landscape ? cur.getHeight() : cur.getWidth()) / 2 > smallSide) {
            Bitmap next = Bitmap.createScaledBitmap(cur,
                    Math.max(1, cur.getWidth() / 2), Math.max(1, cur.getHeight() / 2), true);
            if (cur != src) cur.recycle();
            cur = next;
        }
        int sw = landscape ? Math.max(1, cur.getWidth() * smallSide / cur.getHeight()) : smallSide;
        int sh = landscape ? smallSide : Math.max(1, cur.getHeight() * smallSide / cur.getWidth());
        Bitmap small = Bitmap.createScaledBitmap(cur, sw, sh, true);
        if (cur != src) cur.recycle();

        int n = sw * sh;
        int[] a = new int[n], b = new int[n];
        small.getPixels(a, 0, sw, 0, 0, sw, sh);
        for (int i = 0; i < passes; i++) {
            boxH(a, b, sw, sh, radius);
            boxV(b, a, sw, sh, radius);
        }
        small.setPixels(a, 0, sw, 0, 0, sw, sh);

        // Climb back up in doublings; the caller's final draw stretches the last step.
        Bitmap up = small;
        while (up.getWidth() * 2 <= src.getWidth() && up.getHeight() * 2 <= src.getHeight()) {
            Bitmap next = Bitmap.createScaledBitmap(up, up.getWidth() * 2, up.getHeight() * 2, true);
            if (up != small) up.recycle();
            up = next;
        }
        if (up != small) small.recycle();
        return up;
    }

    private static void boxH(int[] src, int[] dst, int w, int h, int r) {
        int n = 2 * r + 1;
        for (int y = 0; y < h; y++) {
            int base = y * w, sr = 0, sg = 0, sb = 0;
            for (int i = -r; i <= r; i++) {
                int c = src[base + Math.min(w - 1, Math.max(0, i))];
                sr += (c >> 16) & 0xff; sg += (c >> 8) & 0xff; sb += c & 0xff;
            }
            for (int x = 0; x < w; x++) {
                dst[base + x] = 0xFF000000 | ((sr / n) << 16) | ((sg / n) << 8) | (sb / n);
                int o = src[base + Math.min(w - 1, Math.max(0, x - r))];
                int in = src[base + Math.min(w - 1, Math.max(0, x + r + 1))];
                sr += ((in >> 16) & 0xff) - ((o >> 16) & 0xff);
                sg += ((in >> 8) & 0xff) - ((o >> 8) & 0xff);
                sb += (in & 0xff) - (o & 0xff);
            }
        }
    }

    private static void boxV(int[] src, int[] dst, int w, int h, int r) {
        int n = 2 * r + 1;
        for (int x = 0; x < w; x++) {
            int sr = 0, sg = 0, sb = 0;
            for (int i = -r; i <= r; i++) {
                int c = src[Math.min(h - 1, Math.max(0, i)) * w + x];
                sr += (c >> 16) & 0xff; sg += (c >> 8) & 0xff; sb += c & 0xff;
            }
            for (int y = 0; y < h; y++) {
                dst[y * w + x] = 0xFF000000 | ((sr / n) << 16) | ((sg / n) << 8) | (sb / n);
                int o = src[Math.min(h - 1, Math.max(0, y - r)) * w + x];
                int in = src[Math.min(h - 1, Math.max(0, y + r + 1)) * w + x];
                sr += ((in >> 16) & 0xff) - ((o >> 16) & 0xff);
                sg += ((in >> 8) & 0xff) - ((o >> 8) & 0xff);
                sb += (in & 0xff) - (o & 0xff);
            }
        }
    }
}
