package com.os4.musiccover.cover.surface;

import com.os4.musiccover.Gen;
import com.os4.musiccover.Main;
import com.os4.musiccover.Settings;
import com.os4.musiccover.Xp;
import com.os4.musiccover.clock.AodColour;
import com.os4.musiccover.cover.CoverCardStyle;
import com.os4.musiccover.cover.CoverCompose;

import android.graphics.Bitmap;
import android.os.Looper;
import android.view.View;

/**
 * The surface route's controller: when the cover drawn under the lock screen window is up, what
 * picture it shows, and the switch that turns the whole route on.
 *
 * <p>It is the second renderer beside the wallpaper process's texture. The wallpaper route keeps
 * running untouched while this is on - the switch is an experiment, and turning it off must leave
 * the lock screen exactly as the other route draws it.
 *
 * <p>Shown only in cover mode's full-screen style, on a lit lock screen, and never in 保留壁纸
 * (there is no cover to draw over the user's wallpaper). The doze, the shade, an unlock and the
 * OEM's own wallpaper animation are not handled yet - phase 1 stops at a still picture that sits
 * where the cover would, so the route can be judged before any of that is built.
 *
 * <p>The two inputs arrive independently and either may come first: cover mode enters on the main
 * thread and the art lands on the push worker. Both end in {@link #apply}, which is the only
 * place that decides whether the layer is up.
 */
public final class CoverSurface {

    private static final String TAG = "[MCCoverSurface] ";

    /**
     * The switch, from Settings. A new route reaches no phone until it is asked for; the
     * setting is off by default. [sOverride] is a debug session's flip that outlives neither
     * its process nor the next real setting change.
     */
    private static volatile Boolean sOverride;
    /** Cover mode is on, as the lock screen's own state says. Main thread. */
    private static boolean sWanted;
    /** The picture the last push carried. The artwork source does not recycle it. */
    private static Bitmap sArt;
    /**
     * The full-screen composition the surface draws: the same picture the wallpaper route used
     * to make - the artwork in a band over a heavily blurred, mirrored copy of itself - so the
     * two routes look alike. Composed once per cover on the worker, not per frame.
     */
    private static Bitmap sComposed;
    /** The lyrics' frosting of the current composition, made on demand and kept per cover. */
    private static Bitmap sFrosted;
    private static volatile boolean sFrostWanted;
    /** The track {@link #sComposed} was made for, so a stale one is not shown as the current. */
    private static String sComposedKey = "";
    /**
     * When the lock screen started leaving. For a moment after it, an `apply()` that still
     * sees the keyguard as showing must not bring the cover back over the fade.
     */
    private static volatile long sLeavingAt;
    /**
     * Every push and every way out bumps it, so a composition that finished late cannot land
     * over a newer cover.
     */
    private static final java.util.concurrent.atomic.AtomicLong sGen =
            new java.util.concurrent.atomic.AtomicLong();

    private CoverSurface() {
    }

    /** `op csurface --ez on true|false`: this process only, until the setting says otherwise. */
    public static void setEnabled(final boolean on) {
        onMain(new Runnable() {
            @Override
            public void run() {
                sOverride = on;
                apply();
            }
        });
    }

    /** The setting changed (or was restored): follow it from here on. Main thread. */
    public static void refresh() {
        onMain(new Runnable() {
            @Override
            public void run() {
                sOverride = null;
                apply();
                if (!enabled()) tellVideo(false);
            }
        });
    }

    /** The switch as it stands: the setting, unless a debug session has flipped it. */
    private static boolean enabled() {
        Boolean o = sOverride;
        return o != null ? o : Settings.COVER_SURFACE.on();
    }

    /** A rebuilt keyguard or a display switch: put the layers on the new window. */
    public static void onContainerAttached() {
        // Posted: this is called from the tree's own attach dispatch, and a layer added there
        // is not something to rely on (the reason ImmersiveHost posts its restore too).
        Gen.handler().post(new Runnable() {
            @Override
            public void run() {
                apply();
            }
        });
    }

    /**
     * The lock screen started to leave (KeyguardService's own exit animation), the same signal
     * ImmersiveHost takes its page down on: 120ms, cubic ease-out, with the rest of the lock
     * screen's content. The 350/280ms fade the wallpaper uses is the wallpaper's own, and the
     * cover here is not in it.
     */
    public static void onLockScreenLeaving() {
        onMain(new Runnable() {
            @Override
            public void run() {
                if (!enabled() || !CoverSurfaceView.isUp()) return;
                sLeavingAt = android.os.SystemClock.uptimeMillis();
                // Kept: the next lock screen shows this picture at once instead of fading in
                // over the wallpaper.
                CoverSurfaceView.hide(120L, true);
                tellVideo(false);
            }
        });
    }

    /**
     * The screen went off with the cover kept: put it back now, while the lock screen is still
     * hidden, so the frame that lights up already has it instead of the wallpaper.
     */
    public static void onScreenOff() {
        onMain(new Runnable() {
            @Override
            public void run() {
                if (enabled() && Main.coverModeOn()) CoverSurfaceView.restoreKept();
            }
        });
    }

    /** The lock screen came or went (an unlock, a sleep, a wake): re-judge the layers. */
    public static void onKeyguardChanged() {
        onMain(new Runnable() {
            @Override
            public void run() {
                apply();
            }
        });
    }

    /** Main.enterCoverMode / Main.exitCoverMode, on the main thread. */
    public static void onCoverMode(final boolean on) {
        onMain(new Runnable() {
            @Override
            public void run() {
                sWanted = on;
                apply();
                // A live wallpaper goes on decoding under an opaque cover; the other route
                // stopped it through the window takeover, which this one does not need.
                tellVideo(on);
            }
        });
    }

    /**
     * CoverPush's one funnel for the cover going up and coming down, on its worker. Null is the
     * way out: the cover left, or this push carried none.
     */
    public static void setArt(final Bitmap art) {
        final long gen = sGen.incrementAndGet();
        if (art == null) {
            onMain(new Runnable() {
                @Override
                public void run() {
                    sArt = null;
                    Bitmap old = sComposed;
                    sComposed = null;
                    apply();
                    if (old != null && !old.isRecycled()) old.recycle();
                }
            });
            return;
        }
        onMain(new Runnable() {
            @Override
            public void run() {
                sArt = art;
            }
        });
        // The wallpaper route's own composition, moved here: the surface only scales it to its
        // buffer. It runs on the push worker, where the other route composed before.
        Main.worker().post(new Runnable() {
            @Override
            public void run() {
                if (art.isRecycled()) return;
                final Bitmap out = composeCover(art);
                if (out == null) return;
                final Bitmap composed = out;
                onMain(new Runnable() {
                    @Override
                    public void run() {
                        if (gen != sGen.get()) {
                            if (!composed.isRecycled()) composed.recycle();
                            return;
                        }
                        Bitmap old = sComposed;
                        sComposed = composed;
                        sComposedKey = Main.sTrackKey;
                        // The lyrics' copy belonged to the picture it was made from.
                        Bitmap oldFrost = sFrosted;
                        sFrosted = null;
                        if (oldFrost != null && !oldFrost.isRecycled()) oldFrost.recycle();
                        if (sFrostWanted) ensureFrost();
                        apply();
                        if (old != null && old != composed && !old.isRecycled()) old.recycle();
                    }
                });
            }
        });
    }

    /**
     * Whether this route is the one renderer for the next cover: the switch is on and the
     * style is the full-screen one. 保留壁纸 and the square have no picture here, so the
     * wallpaper route is left to draw them. Read from the push worker, before the wallpaper
     * side is even told about the cover.
     */
    public static boolean ownsPicture() {
        return enabled() && !Main.keepsWallpaper()
                && Settings.COVER_STYLE.get().mode != CoverCardStyle.KEEP;
    }

    /**
     * The OEM's shrink of the keyguard for the full-screen AOD (0.95 at rest), and its exit, in
     * the same units: the wallpaper window is not ours to move, so the layers take the matrix
     * the OEM gives the views.
     */
    public static void onKeyguardScale(final float scale) {
        onMain(new Runnable() {
            @Override
            public void run() {
                CoverSurfaceView.setScale(scale);
            }
        });
    }

    /** The AOD's wallpaper dim and the wake's reveal, as the OS animates them. */
    public static void onWallpaperBlack(final float v) {
        onMain(new Runnable() {
            @Override
            public void run() {
                CoverSurfaceView.setVeilAlpha(v);
            }
        });
    }

    /** The lyrics went up or came down: frosted while they are. Driven by lyricblur. */
    public static void setFrost(final boolean on) {
        onMain(new Runnable() {
            @Override
            public void run() {
                sFrostWanted = on;
                if (on) ensureFrost();
                // On the way out of cover mode the frost may be turned off after the cover has
                // started to leave; repainting it then is a flash of the sharp cover.
                if (sWanted) apply();
                CoverSurfaceVideo.setFrost(on);
            }
        });
    }

    /** A motion cover's video, or null to take it down. Driven by MotionCover. */
    public static void setMotion(final String path) {
        onMain(new Runnable() {
            @Override
            public void run() {
                if (!enabled()) {
                    CoverSurfaceVideo.hide(1);
                    return;
                }
                CoverSurfaceVideo.show(path, fadeMs());
            }
        });
    }

    /** The corner mark on the real cover. Main thread. */
    public static void setMark(final boolean on) {
        onMain(new Runnable() {
            @Override
            public void run() {
                CoverSurfaceView.setMark(on);
            }
        });
    }

    /** The phase 0 probe, kept as a debug entry beside the real cover. */
    public static void probe(final boolean on, final String mode) {
        onMain(new Runnable() {
            @Override
            public void run() {
                if (on) {
                    CoverSurfaceView.probeShow(anchor(), mode == null ? "dim" : mode);
                } else {
                    // Hand the slot back to whatever the real switch says.
                    apply();
                }
            }
        });
    }

    public static String describe() {
        return (enabled() ? "on" : "off")
                + (sOverride != null ? "(debug)" : "") + " wanted=" + sWanted
                + " style=" + Settings.COVER_STYLE.get().mode
                + " keep=" + Main.keepsWallpaper()
                + " coverMode=" + Main.coverModeOn()
                + " art=" + (sArt == null ? "none" : sArt.getWidth() + "x" + sArt.getHeight())
                + " composed=" + (sComposed == null ? "none"
                : sComposed.getWidth() + "x" + sComposed.getHeight())
                + " | " + CoverSurfaceView.describe();
    }

    private static void apply() {
        boolean can = enabled() && sWanted
                && Main.coverModeOn() && Main.keyguardShowing() && !Main.keepsWallpaper()
                && Settings.COVER_STYLE.get().mode != CoverCardStyle.KEEP
                && android.os.SystemClock.uptimeMillis() - sLeavingAt > 250L;
        if (!can) {
            // A keyguard that has gone cuts away with its own content; leaving cover mode on a
            // lit lock screen is the wallpaper's slower fade. An unlock keeps the picture for
            // the next lock screen; leaving cover mode does not.
            CoverSurfaceView.hide(Main.keyguardShowing() ? fadeMs() : 120L, Main.coverModeOn());
            return;
        }
        // While the lyrics' copy is being made, keep the last cover. Showing the sharp one and
        // crossfading to the frosted one a moment later is two fades where the eye expects one
        // - a pulse on entering the lyrics and on every track change inside them.
        Bitmap b = sFrostWanted ? sFrosted : sComposed;
        if (b == null || b.isRecycled()) return;
        View anchor = anchor();
        if (anchor == null) {
            Xp.log(TAG + "no lock screen view yet; the layer waits for the next state");
            return;
        }
        CoverSurfaceView.show(anchor, b, fadeMs());
    }

    /**
     * The cover for what is playing, made before cover mode is asked for. Without this the
     * second track's first entry starts on the previous track's picture and crossfades a beat
     * later; the push that would have made it only runs inside cover mode.
     */
    public static void prime() {
        if (Main.coverModeOn() || !Settings.COVER_FEATURE.on() || Main.keepsWallpaper()) return;
        final String key = Main.sTrackKey;
        if (key == null || key.isEmpty() || key.equals(sComposedKey)) return;
        final android.content.Context ctx = Main.sAppCtx;
        if (ctx == null) return;
        Main.worker().post(new Runnable() {
            @Override
            public void run() {
                Bitmap art;
                try {
                    art = com.os4.musiccover.cover.AlbumArt.albumArt(ctx, false);
                } catch (Throwable t) {
                    return;
                }
                if (art == null || art.isRecycled() || !key.equals(Main.sTrackKey)) return;
                final Bitmap out = composeCover(art);
                if (out == null) return;
                onMain(new Runnable() {
                    @Override
                    public void run() {
                        if (!key.equals(Main.sTrackKey)) {
                            if (!out.isRecycled()) out.recycle();
                            return;
                        }
                        sComposedKey = key;
                        Bitmap old = sComposed;
                        sComposed = out;
                        if (sFrostWanted) {
                            Bitmap oldFrost = sFrosted;
                            sFrosted = null;
                            if (oldFrost != null && !oldFrost.isRecycled()) oldFrost.recycle();
                            ensureFrost();
                        }
                        apply();
                        if (old != null && old != out && !old.isRecycled()) old.recycle();
                    }
                });
            }
        });
    }

    /** The square's backdrop or the full cover, whichever style is on. Worker thread. */
    private static Bitmap composeCover(Bitmap art) {
        try {
            Bitmap out = Settings.COVER_STYLE.get().mode == CoverCardStyle.CARD
                    ? CoverCompose.cardBackground(art, Main.sScreenW, Main.sScreenH)
                    : CoverCompose.composeWallpaper(art, Main.sScreenW, Main.sScreenH,
                    Settings.BIAS.get());
            // The clock's colours come from the same picture the other route measured - its
            // band on this composition - so the two routes tint alike.
            AodColour.measureCover(out);
            if (Main.coverModeOn()) AodColour.recolorClock();
            return out;
        } catch (Throwable t) {
            Xp.w(TAG + "compose failed: " + t);
            return null;
        }
    }

    /** The lyrics' copy, made once per cover on the push worker. */
    private static void ensureFrost() {
        final Bitmap src = sComposed;
        if (src == null || sFrosted != null) return;
        Main.worker().post(new Runnable() {
            @Override
            public void run() {
                Bitmap out;
                try {
                    out = CoverCompose.frosted(src);
                } catch (Throwable t) {
                    Xp.w(TAG + "frost failed: " + t);
                    return;
                }
                final Bitmap f = out;
                onMain(new Runnable() {
                    @Override
                    public void run() {
                        if (!sFrostWanted || src != sComposed) {
                            if (!f.isRecycled()) f.recycle();
                            return;
                        }
                        sFrosted = f;
                        apply();
                    }
                });
            }
        });
    }

    /** The wallpaper route's fade for the clock's response; one clock for both routes. */
    private static long fadeMs() {
        return Main.fadeMsFor(Settings.SPRING.get());
    }

    /** Pauses or resumes a live wallpaper's own video, through the wallpaper process. */
    private static void tellVideo(boolean suspend) {
        if (!enabled() || !Main.sVideoWallpaper) return;
        android.content.Context c = Main.sAppCtx;
        if (c == null) return;
        try {
            android.content.Intent i = new android.content.Intent("com.os4.musiccover.WPROBE");
            i.setPackage("com.miui.miwallpaper");
            i.putExtra("op", "vgl");
            i.putExtra("do", suspend ? "suspend" : "resume");
            com.os4.musiccover.ProbeGuard.send(c, i);
        } catch (Throwable t) {
            Xp.w(TAG + "video " + (suspend ? "suspend" : "resume") + " failed: " + t);
        }
    }

    private static View anchor() {
        return Main.sContainer != null ? Main.sContainer : Main.sCover;
    }

    private static void onMain(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) r.run();
        else Gen.handler().post(r);
    }
}
