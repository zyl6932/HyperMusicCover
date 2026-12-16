package com.os4.musiccover.wallpaper;

import com.os4.musiccover.Gen;
import com.os4.musiccover.WallpaperProbe;
import com.os4.musiccover.Xp;
import com.os4.musiccover.cover.CoverCompose;
import com.os4.musiccover.cover.CoverStore;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.SystemClock;
import java.io.File;
import java.io.FileOutputStream;

/**
 * The cover's picture in this process: composing it from the raw source SystemUI hands over (and
 * keeping a composition around for a quick way back), the frosted copy the lyrics page blurs to,
 * whether the lyric blur is wanted, and the JPEG and source kept on disk for a cold start.
 *
 * Moved out of WallpaperProbe as it was (2026-11-04): every member whole with its comments,
 * references across the line prefixed with WallpaperProbe. or WallpaperArt., private dropped
 * where the other side needs it, and the static synchronized methods (the frosted cache and
 * composer) kept on WallpaperProbe.class explicitly so they still share the one lock with
 * register and videoWorker. Nothing else changed.
 */
public final class WallpaperArt {

    private WallpaperArt() {
    }

    private static Bitmap sFrosted, sFrostedOf;
    private static Bitmap sFrosted2, sFrostedOf2;

    /**
     * How long the desktop stays swapped without being told again.
     *
     * The message that ends it is a broadcast, and a broadcast has no delivery guarantee. This is
     * the only thing standing between a lost one and the user's home screen showing an album
     * cover indefinitely, so it exists, and it is generous enough that an ordinary pull-down -
     * which is seconds long - is refreshed many times over.
     *
     * The cost of expiring early is small by construction: SystemUI draws the cover inside the
     * shade window as well, so the background still looks right; only the glass goes back to
     * sampling the real wallpaper.
     */
    private static final long SHADE_TTL_MS = 10000L;

    /** The whole of a file, or null. Used for the art SystemUI hands over by path. */
    public static byte[] readBytes(String path) {
        try {
            java.io.File f = new java.io.File(path);
            byte[] buf = new byte[(int) f.length()];
            java.io.DataInputStream in = new java.io.DataInputStream(
                    new java.io.FileInputStream(f));
            try {
                in.readFully(buf);
            } finally {
                in.close();
            }
            return buf;
        } catch (Throwable t) {
            Xp.log(WallpaperProbe.TAG + "could not read " + path + ": " + t);
            return null;
        }
    }

    public static Bitmap frostedIfWanted(Bitmap sharp) {
        return sharp == null || !WallpaperProbe.sLyricBlur ? sharp : frostedOf(sharp);
    }

    /**
     * The frosted copy already made for this fitted picture, or null. Never blurs: the caller
     * is the upload hook, and a full-screen frost there is the same half-built frame as an
     * inline crop (#155). Null with the blur on means "fit and frost this off the GL thread".
     */
    public static Bitmap frostedCached(Bitmap sharp) {
        if (sharp == null || !WallpaperProbe.sLyricBlur) return sharp;
        synchronized (WallpaperProbe.class) {
            if (sFrosted != null && sFrostedOf == sharp && !sFrosted.isRecycled()) return sFrosted;
            if (sFrosted2 != null && sFrostedOf2 == sharp && !sFrosted2.isRecycled()) return sFrosted2;
        }
        return null;
    }

    /**
     * The frosted copy of one fitted picture, made once. Called off the GL thread first.
     *
     * Two are kept, because a track change needs both ends of its crossfade at the same time -
     * the song going out and the one coming in. With one slot, the incoming picture evicted the
     * outgoing one and the fade paid for it a second time, which is the cost this is here to
     * avoid in the first place.
     */
    private static Bitmap frostedOf(Bitmap sharp) {
        synchronized (WallpaperProbe.class) {
            if (sFrosted != null && sFrostedOf == sharp && !sFrosted.isRecycled()) return sFrosted;
            if (sFrosted2 != null && sFrostedOf2 == sharp && !sFrosted2.isRecycled()) {
                // Answered from the older slot: make it the newer one, so the next picture evicts
                // whichever of the two has gone longest without being asked for.
                Bitmap f = sFrosted2, of = sFrostedOf2;
                sFrosted2 = sFrosted;
                sFrostedOf2 = sFrostedOf;
                sFrosted = f;
                sFrostedOf = of;
                return f;
            }
            long t0 = SystemClock.uptimeMillis();
            // The kept composition's own frosting when this is it: a stretch, where frosted() is a
            // full-screen blur (783ms measured on a busy phone, the lyrics switched on in the cover).
            Composed kept = WallpaperProbe.sComposed;
            boolean fromKept = kept != null && (kept.sharp == sharp
                    || (WallpaperProbe.sFitted == sharp && WallpaperProbe.sFittedOf == kept.sharp));
            Bitmap f = fromKept
                    ? frostOf(kept, sharp.getWidth(), sharp.getHeight()) : CoverCompose.frosted(sharp);
            cacheFrosted(sharp, f);
            Xp.log(WallpaperProbe.TAG + "frosted " + WallpaperProbe.describe(sharp) + " in " + (SystemClock.uptimeMillis() - t0)
                    + "ms");
            return f;
        }
    }

    /** Puts a frosted copy in the newer slot, keyed on the sharp picture it stands in for. */
    private static void cacheFrosted(Bitmap sharp, Bitmap frosted) {
        synchronized (WallpaperProbe.class) {
            if (frosted == null) return;
            sFrosted2 = sFrosted;
            sFrostedOf2 = sFrostedOf;
            sFrosted = frosted;
            sFrostedOf = sharp;
        }
    }

    /**
     * Lets go of both frosted copies. Not recycled: a fade in the air holds its own reference to
     * whichever one it is drawing from, and dropping ours only means the next one is made again.
     * Called when the cover goes, where two screen-sized bitmaps are pure cost.
     */
    public static void dropFrosted() {
        synchronized (WallpaperProbe.class) {
            sFrosted = null;
            sFrostedOf = null;
            sFrosted2 = null;
            sFrostedOf2 = null;
        }
    }

    public static Bitmap sharpFittedArt() {
        Bitmap art = WallpaperProbe.sArt;
        if (art == null) return null;
        int targetW = WallpaperProbe.sReportedW;
        int targetH = WallpaperProbe.sReportedH;
        if (targetW <= 0 || targetH <= 0) {
            Context ctx = WallpaperProbe.sCtx;
            if (ctx != null) {
                targetW = ctx.getResources().getDisplayMetrics().widthPixels;
                targetH = ctx.getResources().getDisplayMetrics().heightPixels;
            }
        }
        if (targetW <= 0 || targetH <= 0) return null;
        if (art.getWidth() == targetW && art.getHeight() == targetH) return art;
        Bitmap cached = WallpaperProbe.sFitted;
        if (cached != null && WallpaperProbe.sFittedOf == art
                && cached.getWidth() == targetW && cached.getHeight() == targetH) {
            return cached;
        }
        Bitmap fitted = centerCrop(art, targetW, targetH);
        WallpaperProbe.sFitted = fitted;
        WallpaperProbe.sFittedOf = art;
        return fitted;
    }

    /** The pending fit, so one miss cannot queue the same work once per upload. */
    private static Bitmap sFitLaterArt;
    private static int sFitLaterW, sFitLaterH;

    /**
     * Fits (and frosts, if the lyrics have it on) one picture for a texture size away from the
     * GL thread, then asks the wallpaper to draw it. The upload hook calls this instead of
     * cropping inline: the crop runs inside the OEM's onSurfaceCreated(), and the surface stays
     * half-built for as long as it takes - long enough on a 2K texture for the compositor to
     * catch a frame and show the wallpaper jumping scale (#155).
     */
    public static void fitLater(final Bitmap art, final int w, final int h) {
        if (art == null || w <= 0 || h <= 0) return;
        synchronized (WallpaperProbe.class) {
            if (sFitLaterArt == art && sFitLaterW == w && sFitLaterH == h) return;
            sFitLaterArt = art;
            sFitLaterW = w;
            sFitLaterH = h;
        }
        composer().post(new Runnable() {
            @Override
            public void run() {
                if (WallpaperProbe.sArt != art) return;
                try {
                    Bitmap fitted = art.getWidth() == w && art.getHeight() == h
                            ? art : centerCrop(art, w, h);
                    if (WallpaperProbe.sLyricBlur) frostedOf(fitted);
                    synchronized (WallpaperProbe.class) {
                        if (WallpaperProbe.sArt != art) return;
                        WallpaperProbe.sFitted = fitted;
                        WallpaperProbe.sFittedOf = art;
                    }
                    Xp.log(WallpaperProbe.TAG + "fitted the cover for " + w + "x" + h
                            + " off the GL thread");
                    WallpaperEngines.reloadTexture();
                } catch (Throwable t) {
                    Xp.w(WallpaperProbe.TAG + "could not fit the cover off the GL thread: " + t);
                }
            }
        });
    }

    public static void saveArtLater(final Context ctx, final byte[] jpg) {
        WallpaperProbe.sArtSaving.incrementAndGet();
        Gen.thread("mc-art-save", () -> {
            try {
                saveArt(ctx, jpg);
            } finally {
                WallpaperProbe.sArtSaving.decrementAndGet();
            }
        }, WallpaperProbe.sArtSaving::decrementAndGet);
    }

    private static void saveArt(Context ctx, byte[] jpg) {
        // Beside it, then renamed: killed half way, the process came back to a truncated JPEG.
        File tmp = CoverStore.artTmp(ctx);
        try {
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(jpg);
            }
            if (!tmp.renameTo(CoverStore.art(ctx))) {
                throw new java.io.IOException("rename failed");
            }
        } catch (Throwable t) {
            Xp.w(WallpaperProbe.TAG + "saveArt failed: " + t);
        }
    }

    /**
     * The texture is only read when the GL surface is created, i.e. at process start, so the art
     * has to be on disk here before that happens - a bitmap pushed later would not be uploaded
     * until something recreated the surface.
     */
    public static void loadArt(Context ctx) {
        File f = CoverStore.art(ctx);
        // The source, when the last cover came that way: the JPEG is deleted as soon as a
        // composed-here cover is shown, so whichever of the two is newer is the one on screen.
        File src = CoverStore.source(ctx);
        WallpaperProbe.sCardMode = CoverStore.cardMode(ctx).exists();
        if (src.exists() && (!f.exists() || src.lastModified() >= f.lastModified())) {
            try {
                CoverCompose.Source s = CoverCompose.readSource(src);
                if (s != null) {
                    WallpaperProbe.sArt = WallpaperProbe.sCardMode ? CoverCompose.cardBackground(s.src, s.w, s.h)
                            : CoverCompose.composeWallpaper(s.src, s.w, s.h, s.bias);
                    WallpaperProbe.sAsks = 0;
                    Xp.log(WallpaperProbe.TAG + "art restored from the saved source " + WallpaperProbe.describe(WallpaperProbe.sArt));
                    return;
                }
            } catch (Throwable t) {
                Xp.log(WallpaperProbe.TAG + "the saved source could not be composed: " + t);
            }
        }
        if (!f.exists()) return;
        Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath());
        if (b != null) {
            WallpaperProbe.sArt = b;
            WallpaperProbe.sAsks = 0;
            Xp.log(WallpaperProbe.TAG + "art restored from disk " + WallpaperProbe.describe(b));
        }
    }

    /** Fills w x h from the source without distorting it, the way CENTER_CROP would. */
    public static Bitmap centerCrop(Bitmap src, int w, int h) {
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        float scale = Math.max((float) w / src.getWidth(), (float) h / src.getHeight());
        float dw = src.getWidth() * scale, dh = src.getHeight() * scale;
        cv.drawBitmap(src, null, new RectF((w - dw) / 2f, (h - dh) / 2f,
                (w + dw) / 2f, (h + dh) / 2f), new Paint(Paint.FILTER_BITMAP_FLAG));
        return out;
    }

    /**
     * Takes a blur answer from SystemUI, unless a later one has already been taken. Answers
     * whether this one was the later.
     *
     * The place in line rides with the answer because the two messages that can carry one are
     * built and sent from different threads over there: the cover push is composed and sent on
     * the worker while the answer itself is decided on the main thread. The one that arrives last
     * is therefore not the one that was decided last, and the cover is the slow half - it is read
     * first and sent after - so it is the one that arrives holding the stale answer. Taken at
     * face value that answer undoes the switch that came after it, and nothing re-sends, which is
     * a song playing out sharp under its lyrics.
     */
    public static boolean takeBlurDecision(long seq, boolean on, String via) {
        if (seq != 0L && seq < WallpaperProbe.sBlurSeq) {
            Xp.log(WallpaperProbe.TAG + "the " + via + " carried an answer made before the one in hand ("
                    + seq + " against " + WallpaperProbe.sBlurSeq + "), leaving the cover "
                    + (WallpaperProbe.sLyricBlurWant ? "frosted" : "sharp"));
            return false;
        }
        if (seq > WallpaperProbe.sBlurSeq) WallpaperProbe.sBlurSeq = seq;
        if (WallpaperProbe.sLyricBlurWant != on) {
            WallpaperProbe.sLyricBlurWant = on;
            Xp.log(WallpaperProbe.TAG + "the " + via + " asks for a " + (on ? "frosted" : "sharp")
                    + " cover (decided at " + seq + ")");
        }
        return true;
    }

    /**
     * Frosts the cover for the lyrics, or clears it. The blur is made on the composer thread; the
     * fade waits for one already in the air - the cover arriving, a track changing - to land
     * first, because a new fade starts from the picture it is handed, not from what is on screen.
     */
    static boolean lyricBlurWanted() {
        return WallpaperProbe.sLyricBlurWant;
    }

    public static void setLyricBlur(final boolean on) {
        WallpaperProbe.sLyricBlurWant = on;
        WallpaperVideo.setFrost(on);
        composer().post(new Runnable() {
            @Override
            public void run() {
                // Warming the still path's frosted copy. A live wallpaper's cover is frosted by
                // the video worker instead, and this was 110-150ms on the composer - the thread
                // the next cover's decode waits on - for a picture nothing reads.
                Bitmap sharp = VideoTakeover.videoPath() ? null : sharpFittedArt();
                if (on && sharp != null) frostedOf(sharp);
                final long t0 = SystemClock.uptimeMillis();
                final Runnable settle = new Runnable() {
                    @Override
                    public void run() {
                        // Overtaken while this one was waiting out a fade. The wait re-posts,
                        // so a newer switch reaches the main thread first and this one would
                        // otherwise land afterwards and undo it.
                        if (on != WallpaperProbe.sLyricBlurWant) return;
                        boolean video = VideoTakeover.videoPath();
                        if (on == WallpaperProbe.sLyricBlur) {
                            // Already frosted - carried in on the cover itself.
                            if (on && !video) WallpaperProbe.tellBlurShown("already frosted");
                            return;
                        }
                        if ((WallpaperProbe.sFade != null || WallpaperProbe.sGpuFade != null)
                                && SystemClock.uptimeMillis() - t0 < 1500L) {
                            Gen.postDelayed(this, 30L);
                            return;
                        }
                        // The lyrics wait for this before they come in, so that the two come in
                        // together (LockLyrics.blurSettled). Told as the fade starts, not as it
                        // ends: the lyrics have a fade of their own.
                        if (on && !video) {
                            WallpaperProbe.tellBlurShown(WallpaperProbe.sArt == null ? "no cover to frost" : "frosting");
                        }
                        // On the video path `from` is only the crossfade's other end, and
                        // without a crossfade it would be a frosting on the main thread for
                        // nothing.
                        Bitmap from = video && !VideoTakeover.sVideoFade ? null : WallpaperProbe.fittedArt();
                        WallpaperProbe.sLyricBlur = on;
                        Bitmap to = video ? null : WallpaperProbe.fittedArt();
                        Xp.log(WallpaperProbe.TAG + "lyric blur " + (on ? "on" : "off") + " (waited "
                                + (SystemClock.uptimeMillis() - t0) + "ms)");
                        if (WallpaperProbe.sArt == null) return;
                        if (video) {
                            VideoTakeover.sFadeFrom = from;
                            VideoTakeover.videoWindowTakeover(false);
                            return;
                        }
                        if (from != null && to != null) WallpaperFade.startFade(from, to, null);
                        else WallpaperEngines.reloadTexture();
                    }
                };
                Gen.post(settle);
            }
        });
    }

    private static Handler sComposer;

    public static void resetWorker() {
        synchronized (WallpaperProbe.class) {
            sComposer = null;
        }
    }

    private static Handler composer() {
        synchronized (WallpaperProbe.class) {
            if (sComposer == null) {
                android.os.HandlerThread t = Gen.handlerThread("mc-compose",
                        android.os.Process.THREAD_PRIORITY_DISPLAY);
                sComposer = new Handler(t.getLooper());
            }
            return sComposer;
        }
    }

    /**
     * Composes the cover here from the source SystemUI handed over, then applies it.
     *
     * Off the main thread, because the main thread is where the GPU fade's frames are asked
     * for, and a fast skip lands this while the previous track's fade is still running.
     */
    public static void composeFromSource(final Context c, final String path,
                                          final boolean reload, final boolean fade,
                                          final boolean cardMode, final String preKey) {
        final int seq = ++WallpaperProbe.sSrcSeq;
        final long t0 = SystemClock.uptimeMillis();
        WallpaperProbe.sComposing.incrementAndGet();
        boolean posted = composer().post(new Runnable() {
            @Override
            public void run() {
                if (seq != WallpaperProbe.sSrcSeq) {
                    WallpaperProbe.sComposing.decrementAndGet();
                    return;
                }
                final Bitmap b;
                final long read, composed;
                final boolean kept;
                try {
                    CoverCompose.Source s = CoverCompose.readSource(new File(path));
                    if (s == null) {
                        Xp.log(WallpaperProbe.TAG + "source at " + path + " is not one this build reads");
                        WallpaperProbe.sComposing.decrementAndGet();
                        return;
                    }
                    read = SystemClock.uptimeMillis();
                    WallpaperProbe.sTmRead = read;
                    if (seq != WallpaperProbe.sSrcSeq) {
                        WallpaperProbe.sComposing.decrementAndGet();
                        return;
                    }
                    long key = CoverCompose.sourceKey(s, cardMode);
                    WallpaperVideo.setDisplaySize(s.w, s.h);
                    int targetW = composeWidth(s);
                    int targetH = composeHeight(s);
                    Composed hit = composedFor(key, targetW, targetH);
                    kept = hit != null;
                    Composed made = kept ? hit : compose(s, cardMode, key, targetW, targetH);
                    // SystemUI's name for it, which the next tap asks for (applyKept).
                    if (preKey != null) made.preKey = preKey;
                    made.source = s;
                    b = made.sharp;
                    composed = SystemClock.uptimeMillis();
                    WallpaperProbe.sTmComposed = composed;
                    // Under the lyrics the picture that actually goes up is the frosted copy, and
                    // making it is another full-screen blur. Left to applyArt() it would be made
                    // on the main thread, in front of the crossfade the track change is waiting
                    // on. Made here it is already in the cache by the time that asks - keyed on
                    // this very bitmap, so it only hits when the composition is texture-sized,
                    // which is the normal case (composed directly to sReportedW x sReportedH).
                    if (WallpaperProbe.sLyricBlurWant && b.getWidth() == WallpaperProbe.sReportedW && b.getHeight() == WallpaperProbe.sReportedH
                            && !frostedHas(b)) {
                        // Built from the source and the layout, not from `b` - see
                        // CoverCompose.frostedFor() - but cached under `b`, which is what every
                        // reader asks with once this becomes the art. The kept small copy makes
                        // it a stretch rather than a blur.
                        cacheFrosted(b, frostOf(made, targetW, targetH));
                    }
                    WallpaperProbe.sTmFrosted = SystemClock.uptimeMillis();
                    keepComposed(made, 0L);
                    saveSourceLater(c, s, cardMode);
                    precomposeAltOrientation(s, cardMode, seq, targetW, targetH);
                } catch (Throwable t) {
                    Xp.w(WallpaperProbe.TAG + "composing from the source failed: " + t);
                    WallpaperProbe.sComposing.decrementAndGet();
                    return;
                }
                // Still counted until the picture is up: the check section must not let the
                // process retire between the composition and the thread that applies it.
                Runnable apply = new Runnable() {
                    @Override
                    public void run() {
                        try {
                            if (seq != WallpaperProbe.sSrcSeq) {
                                Xp.log(WallpaperProbe.TAG + "composed cover overtaken by a newer one, dropped");
                                return;
                            }
                            Xp.log(WallpaperProbe.TAG + "composed from the source: read " + (read - t0)
                                    + "ms, compose " + (composed - read) + "ms"
                                    + (kept ? " (kept)" : "") + ", to the main thread "
                                    + (SystemClock.uptimeMillis() - composed) + "ms");
                            WallpaperProbe.applyArt(b, reload, fade);
                            // The JPEG from the old path is now older than what is on screen.
                            CoverStore.art(c).delete();
                        } finally {
                            WallpaperProbe.sComposing.decrementAndGet();
                        }
                    }
                };
                // Refused while a dry run has the gate closed: nothing will apply it, and a
                // count left up here would refuse every hot reload after it.
                if (!Gen.post(apply)) WallpaperProbe.sComposing.decrementAndGet();
            }
        });
        if (!posted) WallpaperProbe.sComposing.decrementAndGet();
    }

    /**
     * One composition and the frosting for it before its stretch, under the key of the source
     * they came from (CoverCompose.sourceKey).
     */
    public static final class Composed {
        final long key;
        public final Bitmap sharp;
        final Bitmap frostSmall;
        /** frostSmall stretched to the texture, made the first time the lyrics want it. */
        volatile Bitmap frost;
        /** SystemUI's name for it when it came as a precompose: what the tap asks for. */
        public volatile String preKey;
        /** Its source, for this process's copy on disk once the tap has put it up. */
        volatile CoverCompose.Source source;

        Composed(long key, Bitmap sharp, Bitmap frostSmall) {
            this.key = key;
            this.sharp = sharp;
            this.frostSmall = frostSmall;
        }
    }

    private static final long COMPOSED_KEEP_MS = 30_000L;
    private static final long PRECOMPOSED_KEEP_MS = 60_000L;

    /** [c]'s frosted cover at the texture's size, stretched once and kept with it. */
    private static Bitmap frostOf(Composed c, int w, int h) {
        Bitmap f = c.frost;
        if (f == null || f.isRecycled() || f.getWidth() != w || f.getHeight() != h) {
            f = CoverCompose.stretchFrosted(c.frostSmall, w, h);
            c.frost = f;
        }
        return f;
    }

    /**
     * Composing directly at the wallpaper texture's reported size avoids an extra main-thread
     * centerCrop, keeps applyKept() matching, and lets lyric frosting stay off the main thread on
     * devices whose texture width is aligned narrower than the screen (e.g. 1216 vs 1220), and on
     * tablets whose wallpaper texture stays landscape (e.g. 3048x2032) even in portrait.
     */
    private static int composeWidth(CoverCompose.Source s) {
        return !VideoTakeover.videoPath() && WallpaperProbe.sReportedW > 0 && WallpaperProbe.sReportedH > 0
                ? WallpaperProbe.sReportedW : s.w;
    }

    private static int composeHeight(CoverCompose.Source s) {
        return !VideoTakeover.videoPath() && WallpaperProbe.sReportedW > 0 && WallpaperProbe.sReportedH > 0
                ? WallpaperProbe.sReportedH : s.h;
    }

    private static volatile int sLiveDispW, sLiveDispH;

    /**
     * Reads the current display bounds synchronously from DisplayManager (zero broadcast lag).
     * Inside onSurfaceCreated() during a tablet rotation, ACTION_CONFIGURATION_CHANGED is still
     * ~450-500ms away, while Display.getRealSize() already reports the new rotated dimensions.
     */
    @SuppressWarnings("deprecation")
    public static void syncLiveDisplaySize(Context ctx) {
        if (ctx == null) return;
        try {
            android.hardware.display.DisplayManager dm =
                    ctx.getSystemService(android.hardware.display.DisplayManager.class);
            android.view.Display d = dm == null ? null : dm.getDisplay(android.view.Display.DEFAULT_DISPLAY);
            if (d != null) {
                android.graphics.Point p = new android.graphics.Point();
                d.getRealSize(p);
                if (p.x > 0 && p.y > 0) {
                    sLiveDispW = p.x;
                    sLiveDispH = p.y;
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            android.util.DisplayMetrics m = ctx.getResources().getDisplayMetrics();
            if (m.widthPixels > 0 && m.heightPixels > 0) {
                sLiveDispW = m.widthPixels;
                sLiveDispH = m.heightPixels;
            }
        } catch (Throwable ignored) {
        }
    }

    public static int liveDisplayW() {
        return sLiveDispW;
    }

    public static int liveDisplayH() {
        return sLiveDispH;
    }

    /**
     * Called on the GL thread right before the keyguard texture is uploaded (T = 0ms of a
     * rotation). If the display has already rotated to the opposite orientation and the
     * precomposed bitmap for that orientation is ready in sAltComposed, swaps sArt in place so
     * the very first rotated frame draws the right layout with zero post-rotation size jump.
     */
    public static void adoptLiveOrientationForUpload() {
        syncLiveDisplaySize(WallpaperProbe.sCtx);
        int dw = sLiveDispW, dh = sLiveDispH;
        if (dw <= 0 || dh <= 0) return;
        WallpaperVideo.setDisplaySizeImmediate(dw, dh);
        if (WallpaperProbe.sArt == null || VideoTakeover.videoPath()) return;
        Composed cur = WallpaperProbe.sComposed;
        if (cur == null || cur.source == null) return;
        if ((cur.source.w > cur.source.h) == (dw > dh)) return;
        Composed alt = sAltComposed;
        if (alt != null && alt.source != null && !alt.sharp.isRecycled()
                && (alt.source.w > alt.source.h) == (dw > dh)) {
            WallpaperProbe.sComposed = alt;
            sAltComposed = cur;
            WallpaperProbe.sArt = alt.sharp;
            WallpaperProbe.sFitted = null;
            WallpaperProbe.sFittedOf = null;
            if (WallpaperProbe.sLyricBlur && !frostedHas(alt.sharp)) {
                cacheFrosted(alt.sharp, frostOf(alt, alt.sharp.getWidth(), alt.sharp.getHeight()));
            }
            Xp.log(WallpaperProbe.TAG + "rotation upload hit precomposed " + dw + "x" + dh + " at T=0ms");
        } else {
            // Not precomposed yet: kick off recompose right away without waiting 500ms for broadcast.
            onDisplayRotated(dw, dh);
        }
    }

    /**
     * Pre-composes the swapped orientation in the background right after a cover loads, so the
     * very first rotation on a tablet hits sAltComposed at T = 0ms with zero recomposition lag.
     */
    private static void precomposeAltOrientation(final CoverCompose.Source s,
                                                 final boolean cardMode,
                                                 final int seq,
                                                 final int targetW,
                                                 final int targetH) {
        if (s == null || s.src == null || s.src.isRecycled() || s.w <= 0 || s.h <= 0 || s.w == s.h) {
            return;
        }
        composer().post(() -> {
            if (seq != WallpaperProbe.sSrcSeq || WallpaperProbe.sArt == null) return;
            try {
                CoverCompose.Source altSrc = new CoverCompose.Source(s.src, s.h, s.w, s.bias);
                long altKey = CoverCompose.sourceKey(altSrc, cardMode);
                if (composedFor(altKey, targetW, targetH) != null) return;
                Composed made = compose(altSrc, cardMode, altKey, targetW, targetH);
                made.source = altSrc;
                if (seq == WallpaperProbe.sSrcSeq) {
                    sAltComposed = made;
                    Xp.log(WallpaperProbe.TAG + "precomposed alt orientation " + s.h + "x" + s.w
                            + " in texture " + targetW + "x" + targetH);
                }
            } catch (Throwable t) {
                Xp.log(WallpaperProbe.TAG + "alt orientation precompose skipped: " + t);
            }
        });
    }

    /**
     * Called when the display configuration rotates while a cover is on screen.
     * Updates WallpaperVideo immediately and re-composes the still cover from the kept source
     * into the current texture using the new display viewport dimensions.
     */
    public static void onDisplayRotated(final int dispW, final int dispH) {
        if (dispW <= 0 || dispH <= 0) return;
        WallpaperVideo.setDisplaySize(dispW, dispH);
        if (WallpaperProbe.sArt == null || VideoTakeover.videoPath()) return;
        final Composed cur = WallpaperProbe.sComposed;
        final CoverCompose.Source src = cur == null ? null : cur.source;
        if (src == null || src.src == null || src.src.isRecycled()) return;
        if ((src.w > src.h) == (dispW > dispH)) return;
        final boolean cardMode = WallpaperProbe.sCardMode;
        final int seq = ++WallpaperProbe.sSrcSeq;
        WallpaperProbe.sComposing.incrementAndGet();
        boolean posted = composer().post(() -> {
            try {
                if (seq != WallpaperProbe.sSrcSeq || WallpaperProbe.sArt == null) {
                    WallpaperProbe.sComposing.decrementAndGet();
                    return;
                }
                CoverCompose.Source rotated = new CoverCompose.Source(src.src, dispW, dispH, src.bias);
                int targetW = composeWidth(rotated);
                int targetH = composeHeight(rotated);
                long ck = CoverCompose.sourceKey(rotated, cardMode);
                Composed hit = composedFor(ck, targetW, targetH);
                Composed made = hit != null ? hit : compose(rotated, cardMode, ck, targetW, targetH);
                made.source = rotated;
                if (WallpaperProbe.sLyricBlurWant && !frostedHas(made.sharp)) {
                    cacheFrosted(made.sharp, frostOf(made, targetW, targetH));
                }
                keepComposed(made, 0L);
                final Bitmap b = made.sharp;
                Runnable apply = () -> {
                    try {
                        if (seq != WallpaperProbe.sSrcSeq || WallpaperProbe.sArt == null) return;
                        Xp.log(WallpaperProbe.TAG + "recomposed cover for display " + dispW + "x" + dispH
                                + " in texture " + targetW + "x" + targetH
                                + (hit != null ? " (cached)" : ""));
                        WallpaperProbe.applyArt(b, true, true);
                    } finally {
                        WallpaperProbe.sComposing.decrementAndGet();
                    }
                };
                if (!Gen.post(apply)) WallpaperProbe.sComposing.decrementAndGet();
            } catch (Throwable t) {
                Xp.w(WallpaperProbe.TAG + "recompose on display rotation failed: " + t);
                WallpaperProbe.sComposing.decrementAndGet();
            }
        });
        if (!posted) WallpaperProbe.sComposing.decrementAndGet();
    }

    /** Second kept composition slot (e.g. the other orientation on a rotating tablet). */
    private static volatile Composed sAltComposed;

    private static Composed composedFor(long key, int w, int h) {
        Composed c = WallpaperProbe.sComposed;
        if (c != null && c.key == key && !c.sharp.isRecycled()
                && c.sharp.getWidth() == w && c.sharp.getHeight() == h) {
            return c;
        }
        Composed alt = sAltComposed;
        if (alt != null && alt.key == key && !alt.sharp.isRecycled()
                && alt.sharp.getWidth() == w && alt.sharp.getHeight() == h) {
            return alt;
        }
        return null;
    }

    private static Composed compose(CoverCompose.Source s, boolean cardMode, long key, int w, int h) {
        WallpaperVideo.setDisplaySize(s.w, s.h);
        Bitmap sharp = cardMode ? CoverCompose.cardBackground(s.src, w, h, s.w, s.h)
                : CoverCompose.composeWallpaper(s.src, w, h, s.w, s.h, s.bias);
        Bitmap frost = CoverCompose.frostedSmallFor(s.src, w, h, s.w, s.h, cardMode ? 0.5f : s.bias);
        return new Composed(key, sharp, frost);
    }

    /** Keeps [c]; with [dropAfterMs] above 0, lets it go then unless a cover is showing it. */
    private static void keepComposed(Composed c, long dropAfterMs) {
        Composed prev = WallpaperProbe.sComposed;
        if (prev != null && prev != c) sAltComposed = prev;
        WallpaperProbe.sComposed = c;
        composer().removeCallbacks(DROP_COMPOSED);
        if (dropAfterMs > 0L) composer().postDelayed(DROP_COMPOSED, dropAfterMs);
    }

    /** The cover has gone: what it showed is kept a while for the way back in. */
    public static void composedLater() {
        composer().removeCallbacks(DROP_COMPOSED);
        composer().postDelayed(DROP_COMPOSED, COMPOSED_KEEP_MS);
    }

    private static final Runnable DROP_COMPOSED = new Runnable() {
        @Override
        public void run() {
            Composed c = WallpaperProbe.sComposed;
            // On screen again: the cover going off says when to start counting.
            if (c == null || WallpaperProbe.sArt == c.sharp) return;
            WallpaperProbe.sComposed = null;
            sAltComposed = null;
            Xp.log(WallpaperProbe.TAG + "kept composition let go");
        }
    };

    /**
     * The tap's own message (CoverPush.sendKeptFirst): the kept composition SystemUI handed over
     * ahead of it, put up right here on the main thread - no source to read, no composer queue
     * to wait in. Nothing when it is not here or not this one; the push behind brings it then.
     */
    public static boolean applyKept(String preKey, boolean reload, boolean fade) {
        Composed c = WallpaperProbe.sComposed;
        int w = WallpaperProbe.sReportedW, h = WallpaperProbe.sReportedH;
        if (c == null || preKey == null || !preKey.equals(c.preKey) || c.sharp.isRecycled()
                || c.sharp.getWidth() != w || c.sharp.getHeight() != h || VideoTakeover.videoPath()) {
            Xp.log(WallpaperProbe.TAG + "the tap's kept cover is not here (" + (c == null ? "nothing kept"
                    : preKey != null && preKey.equals(c.preKey) ? "size or path" : "another")
                    + "), waiting for the push");
            return false;
        }
        WallpaperProbe.sSrcSeq++;
        // Kept for as long as it is on screen again (DROP_COMPOSED looks at sArt).
        composer().removeCallbacks(DROP_COMPOSED);
        if (WallpaperProbe.sLyricBlurWant && !frostedHas(c.sharp)) cacheFrosted(c.sharp, frostOf(c, w, h));
        WallpaperProbe.sKeptShown = preKey;
        Xp.log(WallpaperProbe.TAG + "cover put up from the tap, kept composition");
        WallpaperProbe.applyArt(c.sharp, reload, fade);
        final CoverCompose.Source src = c.source;
        if (src != null && WallpaperProbe.sCtx != null) saveSourceLater(WallpaperProbe.sCtx, src, WallpaperProbe.sCardMode);
        return true;
    }

    private static boolean frostedHas(Bitmap sharp) {
        synchronized (WallpaperProbe.class) {
            return sFrosted != null && sFrostedOf == sharp && !sFrosted.isRecycled()
                    || sFrosted2 != null && sFrostedOf2 == sharp && !sFrosted2.isRecycled();
        }
    }

    /**
     * Composes a source SystemUI expects to be asked for soon - the lock screen is up with a
     * media card on it - and keeps it without showing it, so entering cover mode finds it done.
     * Never touches sSrcSeq: a real cover arriving meanwhile is not overtaken by this.
     */
    public static void precompose(final String path, final boolean cardMode,
                                   final String preKey) {
        WallpaperProbe.sComposing.incrementAndGet();
        boolean posted = composer().post(new Runnable() {
            @Override
            public void run() {
                try {
                    if (WallpaperProbe.sArt != null) return;
                    long t0 = SystemClock.uptimeMillis();
                    CoverCompose.Source s = CoverCompose.readSource(new File(path));
                    if (s == null) return;
                    long key = CoverCompose.sourceKey(s, cardMode);
                    WallpaperVideo.setDisplaySize(s.w, s.h);
                    int targetW = composeWidth(s);
                    int targetH = composeHeight(s);
                    Composed have = composedFor(key, targetW, targetH);
                    Composed c = have != null ? have : compose(s, cardMode, key, targetW, targetH);
                    c.preKey = preKey;
                    c.source = s;
                    // Stretched now as well: the tap shows it from the main thread, and a
                    // full-screen draw there is a frame the fade would start late by.
                    if (targetW == WallpaperProbe.sReportedW && targetH == WallpaperProbe.sReportedH) {
                        frostOf(c, targetW, targetH);
                    }
                    keepComposed(c, PRECOMPOSED_KEEP_MS);
                    Xp.log(WallpaperProbe.TAG + "precomposed" + (have != null ? " (already kept)" : "") + " in "
                            + (SystemClock.uptimeMillis() - t0) + "ms");
                } catch (Throwable t) {
                    Xp.w(WallpaperProbe.TAG + "precompose failed: " + t);
                } finally {
                    WallpaperProbe.sComposing.decrementAndGet();
                }
            }
        });
        if (!posted) WallpaperProbe.sComposing.decrementAndGet();
    }

    /** This process's own copy of the source, for its next cold start. Low priority, later. */
    private static void saveSourceLater(final Context c, final CoverCompose.Source s,
                                        final boolean cardMode) {
        // Counted with the JPEG write: both are what a later cold start restores, and the
        // check section must not let this generation go before one of them has landed.
        WallpaperProbe.sArtSaving.incrementAndGet();
        Gen.thread("mc-src-save", () -> {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            try {
                CoverCompose.writeSource(CoverStore.source(c),
                        s.src, s.w, s.h, s.bias);
                File marker = CoverStore.cardMode(c);
                if (cardMode) marker.createNewFile();
                else marker.delete();
            } catch (Throwable t) {
                Xp.w(WallpaperProbe.TAG + "saving the source failed: " + t);
            } finally {
                WallpaperProbe.sArtSaving.decrementAndGet();
            }
        }, WallpaperProbe.sArtSaving::decrementAndGet);
    }

    /**
     * Re-uploads the wallpaper texture in place.
     *
     * The engine's field b is the "surface needs creating" flag its preRender step reads, u()
     * is what the OEM calls to arm it, and T(false) posts that preRender onto the GL thread -
     * which is the path that ends in the texture being re-read. Setting the field as well as
     * calling u() is deliberate: u() is obfuscated, and this is the one bit that decides whether
     * the frame re-reads the texture or just redraws the old one.
     *
     * Every step stands on its own now. On a 1080x2400 HyperOS build T does not exist at all:
     * the flag was still armed, the request threw, one "reload failed" went to the log, and the
     * texture kept the album art. Leaving cover mode then put the depth layer back but not the
     * wallpaper, so the lock screen read as the cover stuck behind the subject. See Handoff 27.
     */
    /**
     * The cover the desktop wallpaper should be showing, fitted to the texture it is about to be
     * uploaded in place of.
     *
     * Fitted to the ORIGINAL's dimensions rather than to the screen's, because that is the rule
     * the keyguard side learned the hard way: updateDimensions/updateMatrix derive the GL matrix
     * from the bitmap's size, so anything that is not exactly this texture lands the wallpaper
     * askew - a corner of the picture in a corner of the screen.
     *
     * Returns null for "leave it alone", which is every case except an open shade with art.
     */
    public static Bitmap shadeCoverFor(Bitmap orig) {
        if (!WallpaperProbe.sShadeOn) return null;
        if (android.os.SystemClock.uptimeMillis() - WallpaperProbe.sShadeAt > SHADE_TTL_MS) {
            // Nothing has refreshed this, so the shade is not up any more and the message that
            // would have said so never arrived. Put the desktop back.
            WallpaperProbe.sShadeOn = false;
            Xp.log(WallpaperProbe.TAG + "shade art expired with no word - desktop wallpaper back to its own");
            return null;
        }
        Bitmap art = WallpaperProbe.sArt;
        if (art == null || art.isRecycled() || orig == null) return null;
        final int w = orig.getWidth(), h = orig.getHeight();
        if (w <= 0 || h <= 0) return null;
        if (art.getWidth() == w && art.getHeight() == h) return art;
        final String key = w + "x" + h;
        Bitmap fitted = WallpaperProbe.sShadeFitted;
        if (fitted != null && !fitted.isRecycled() && WallpaperProbe.sShadeFitArt == art
                && key.equals(WallpaperProbe.sShadeFitOf)) {
            return fitted;
        }
        try {
            fitted = Bitmap.createScaledBitmap(art, w, h, true);
        } catch (Throwable t) {
            Xp.log(WallpaperProbe.TAG + "shade art could not be fitted to " + key + ": " + t);
            return null;
        }
        WallpaperProbe.sShadeFitted = fitted;
        WallpaperProbe.sShadeFitArt = art;
        WallpaperProbe.sShadeFitOf = key;
        return fitted;
    }
}
