package com.os4.musiccover.wallpaper;

import com.os4.musiccover.Gen;
import com.os4.musiccover.WallpaperProbe;
import com.os4.musiccover.Xp;
import android.content.Context;
import android.graphics.Bitmap;
import android.opengl.GLES20;
import android.os.Looper;
import android.os.SystemClock;
import io.github.libxposed.api.XposedInterface;

/**
 * The OEM's wallpaper engines as this module drives them: reloading the lock (and desktop)
 * texture in place, whether the lock screen and the desktop share one picture, the engine
 * instances and their reload, the draw hook that swaps in the video frame, the keep-dim pump, and
 * asking an engine for one more frame.
 *
 * Moved out of WallpaperProbe as it was (2026-11-04): every member whole with its comments,
 * references across the line prefixed with WallpaperProbe. or WallpaperEngines., private dropped
 * where the other side needs it. Nothing else changed.
 */
public final class WallpaperEngines {

    private WallpaperEngines() {
    }

    /** The pump's own frame request, on the main thread. */
    private static final long KEEP_PUMP_MS = 24L;
    /** The program and EGL context `uKeepDim` was last resolved on, and its location (-1: absent). */
    private static final Object KEEP_DIM_GL_LOCK = new Object();
    private static int sKeepDimProgram;
    private static android.opengl.EGLContext sKeepDimCtx;
    private static int sKeepDimLoc = -1;

    /** Cached architecture-aware frame-request candidates keyed on declaring base class. */
    private static final Object FRAME_REQ_LOCK = new Object();
    private static Class<?> sFrameReqClass;
    private static long sFrameReqVersion = -1L;
    private static java.util.List<EngineNames.FrameRequestCandidate> sFrameReqCandidates =
            java.util.Collections.emptyList();
    private static final java.util.Set<Integer> sRejectedFrameReqs = new java.util.HashSet<>();

    public static void resetFrameRequestCache() {
        synchronized (FRAME_REQ_LOCK) {
            sFrameReqClass = null;
            sFrameReqVersion = -1L;
            sFrameReqCandidates = java.util.Collections.emptyList();
            sRejectedFrameReqs.clear();
            WallpaperProbe.sFrameReq = -1;
        }
    }

    /**
     * Re-runs the DESKTOP renderer's own surface-created path, the same way reloadTexture() does
     * for the keyguard: the engine's pending-surface flag plus its own frame request, so the OEM
     * does the upload rather than us touching GL.
     */
    public static void reloadDesktopTexture() {
        Object eng = WallpaperProbe.sDesktopEngine;
        if (eng == null) {
            Xp.log(WallpaperProbe.TAG + "reload: no desktop engine captured - the desktop wallpaper cannot be "
                    + "swapped, so the cards' glass will keep showing the wallpaper");
            return;
        }
        reloadEngine(eng);
    }

    public static void reloadTexture() {
        Object eng = lockEngine();
        if (eng == null) {
            if (WallpaperProbe.sSharedLock) {
                // Not a failure: the desktop is on screen, and the cover waits for the lock
                // screen - see syncSharedLock().
                Xp.log(WallpaperProbe.TAG + "reload: the lock screen shares the desktop and is not up, the cover"
                        + " waits for it");
                return;
            }
            Xp.log(WallpaperProbe.TAG + "reload: no keyguard engine (is the lockscreen wallpaper "
                    + "still the same image as the desktop one?)");
            return;
        }
        reloadEngine(eng);
    }

    /**
     * The engine whose texture the lock screen shows: the keyguard's, or with a shared still the
     * desktop's while the lock screen is up. Null when the lock screen shows nothing of ours to
     * reload - shared, and the desktop is what is on screen.
     */
    static Object lockEngine() {
        if (!WallpaperProbe.sSharedLock) return WallpaperProbe.sKeyguardEngine;
        return sharedKeyguardShown() ? WallpaperProbe.sDesktopEngine : null;
    }

    private static boolean sharedKeyguardShown() {
        Boolean shown = WallpaperProbe.sDesktopKgShown;
        return shown != null ? shown : VideoTakeover.lockScreenUp();
    }

    /** Whether the desktop's next upload is the lock screen's. See sSharedLock. */
    public static boolean desktopOnLockWanted() {
        return WallpaperProbe.sSharedLock && (WallpaperProbe.sArt != null || WallpaperProbe.sFade != null) && sharedKeyguardShown();
    }

    /**
     * GL thread, from the upload hook: whether this desktop upload goes through the keyguard
     * branch. When it does not, everything the keyguard branch left on the desktop's texture is
     * taken back, so the home screen gets its own picture at its own geometry - the texture
     * dimension hook would otherwise keep answering with the screen-sized cut.
     */
    public static boolean desktopUpload(Object renderer, Bitmap orig) {
        WallpaperProbe.sDesktopRenderer = renderer;
        boolean lock = desktopOnLockWanted();
        if (lock != WallpaperProbe.sDesktopOnLock) {
            WallpaperProbe.sDesktopOnLock = lock;
            Xp.log(WallpaperProbe.TAG + (lock ? "the desktop renderer draws the lock screen's cover"
                    : "the desktop renderer is back to its own picture"));
        }
        boolean gaveOurs = WallpaperProbe.sDesktopGaveOurs;
        WallpaperProbe.sDesktopGaveOurs = false;
        if (lock) return true;
        if (gaveOurs) {
            // Unlocked between the source and the upload: what is about to go up is a cover, on
            // the home screen. Up it goes - this frame cannot be stopped - and straight after it
            // the desktop's own picture.
            Xp.log(WallpaperProbe.TAG + "the desktop was handed a cover as the lock screen went; reloading it");
            final Object eng = WallpaperProbe.sDesktopEngine;
            Gen.post(() -> {
                if (!desktopOnLockWanted()) reloadEngine(eng);
            });
        }
        try {
            Object t = Xp.getObjectField(renderer, "mTexture");
            if (t != null) {
                WallpaperProbe.sTexSizes.remove(t);
                if (WallpaperProbe.sKeyguardTexture == t) WallpaperProbe.sKeyguardTexture = null;
            }
        } catch (Throwable ignored) {
        }
        if (WallpaperProbe.sKeyguardRenderer == renderer) WallpaperProbe.sKeyguardRenderer = null;
        // What a cover fades in from. The keyguard branch learns it from the upload that carries
        // no cover, which on a shared still never comes, so it is taken from the desktop's own
        // uploads instead, cut to the screen exactly as the keyguard branch would cut it.
        if (WallpaperProbe.sSharedLock && !WallpaperProbe.sShadeOn && WallpaperProbe.sArt == null && !gaveOurs) {
            WallpaperProbe.adoptSurfaceOf(renderer);
            Bitmap screen = WallpaperProbe.screenSized(orig);
            WallpaperProbe.rememberOriginal(screen != null ? screen : orig);
        }
        return false;
    }

    /** Told by SystemUI on every message. See sSharedLock. */
    public static void noteSharedLock(boolean shared) {
        if (shared == WallpaperProbe.sSharedLock) return;
        WallpaperProbe.sSharedLock = shared;
        Xp.log(WallpaperProbe.TAG + (shared ? "the lock screen shares the desktop's still: the cover goes on the"
                + " desktop engine while locked" : "the lock screen has a wallpaper of its own again"));
        // Whatever was remembered belonged to the other arrangement's lock wallpaper.
        WallpaperProbe.sOrig = null;
        Gen.post(() -> {
            // The picture the first cover fades in from is learnt from a desktop upload with no
            // cover on it. One now, of the picture already on screen, so that first fade is not
            // a cut.
            if (shared && WallpaperProbe.sArt == null && WallpaperProbe.sDesktopEngine != null) reloadEngine(WallpaperProbe.sDesktopEngine);
            syncSharedLock();
        });
    }

    /**
     * The desktop engine was told the lock screen showed or hid. Main thread or binder - posted.
     */
    public static void onDesktopKeyguard(boolean showing) {
        WallpaperProbe.sDesktopKgShown = showing;
        Gen.post(WallpaperEngines::syncSharedLock);
    }

    /**
     * Puts the desktop's texture in step with the lock screen: the cover on it while the lock
     * screen is up, the desktop's own picture the moment it goes. One reload, and only when the
     * two disagree, so a phone without a cover never has its desktop touched. Main thread.
     */
    public static void syncSharedLock() {
        boolean want = desktopOnLockWanted();
        if (want == WallpaperProbe.sDesktopOnLock) return;
        Object eng = WallpaperProbe.sDesktopEngine;
        if (eng == null) return;
        // A fade in the air is left to finish on its own: its frames find no engine to reload
        // once the lock screen is gone, and its end is what clears the art on the way out.
        Xp.log(WallpaperProbe.TAG + (want ? "the cover goes on the shared desktop wallpaper"
                : "the shared desktop wallpaper gets its own picture back"));
        reloadEngine(eng);
    }

    /**
     * Records an engine instance and says what distinguishes it from the others.
     *
     * The int fields are dumped because on the multi-display build they are what tells the
     * instances apart: MultiDisplayEngineService.b is `which` - the value
     * MiuiWallpaperManager.isLockWhich reads to separate the lock engine from the desktop one -
     * and c is what it passes to WallpaperServiceController alongside it. Neither is named in a
     * way that can be relied on, so they are reported rather than interpreted.
     */
    public static void noteEngineInstance(Object eng) {
        if (eng == null || isPreviewEngine(eng)) return;
        int size;
        synchronized (WallpaperProbe.sKeyguardEngines) {
            WallpaperProbe.sKeyguardEngines.add(eng);
            size = WallpaperProbe.sKeyguardEngines.size();
        }
        Xp.log(WallpaperProbe.TAG + "keyguard engine #" + size + ": " + WallpaperDiag.describeEngine(eng));
    }

    /**
     * Checks whether an engine instance belongs to a Lockscreen/Wallpaper Editor preview.
     * Preview engines are destroyed when the editor closes and must never overwrite the live
     * keyguard/desktop engine references.
     */
    public static boolean isPreviewEngine(Object eng) {
        if (eng == null) return false;
        if (WallpaperProbe.sPreviewEngines.contains(eng)) return true;
        try {
            for (Class<?> k = eng.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
                for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    Object v = f.get(eng);
                    if (v instanceof android.service.wallpaper.WallpaperService.Engine) {
                        if (((android.service.wallpaper.WallpaperService.Engine) v).isPreview()) {
                            WallpaperProbe.sPreviewEngines.add(eng);
                            return true;
                        }
                        return false;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * Captures live still-image engines from UniversalEngine.onVisibilityChanged (which ART
     * cannot inline, unlike small engine constructors) while filtering out editor previews.
     */
    public static void noteVisibleEngine(Object eng, boolean preview) {
        if (eng == null) return;
        if (preview) {
            WallpaperProbe.sPreviewEngines.add(eng);
            synchronized (WallpaperProbe.sKeyguardEngines) {
                WallpaperProbe.sKeyguardEngines.remove(eng);
                if (WallpaperProbe.sKeyguardEngine == eng) {
                    Object fallback = null;
                    for (Object candidate : WallpaperProbe.sKeyguardEngines) {
                        if (candidate != null && candidate != eng
                                && !WallpaperProbe.sPreviewEngines.contains(candidate)) {
                            fallback = candidate;
                        }
                    }
                    WallpaperProbe.sKeyguardEngine = fallback;
                }
            }
            if (WallpaperProbe.sDesktopEngine == eng) WallpaperProbe.sDesktopEngine = null;
            return;
        }
        String n = eng.getClass().getName();
        if (n.contains("Video")) return;
        if (n.contains("Keyguard") && n.contains("ImageEngine")) {
            boolean changed = WallpaperProbe.sKeyguardEngine != eng;
            WallpaperProbe.sKeyguardEngine = eng;
            EngineNames.resolve(eng);
            if (changed) noteEngineInstance(eng);
        } else if (n.contains("Desktop") && n.contains("ImageEngine")) {
            WallpaperProbe.sDesktopEngine = eng;
            if (WallpaperProbe.sKeyguardEngine == null) EngineNames.resolve(eng);
        }
    }

    /** The wallpaper app's own version, which is what a report has to be read against. */
    static String wallpaperVersion() {
        try {
            Context c = WallpaperProbe.sCtx;
            if (c == null) return "unknown (no context)";
            android.content.pm.PackageInfo pi =
                    c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.packageName + " " + pi.versionName + " (" + pi.getLongVersionCode() + ")";
        } catch (Throwable t) {
            return "unknown: " + t;
        }
    }

    static long wallpaperVersionCode() {
        try {
            Context c = WallpaperProbe.sCtx;
            if (c == null) return 0L;
            android.content.pm.PackageInfo pi =
                    c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.getLongVersionCode();
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    static String describeFrameRequest() {
        java.util.List<EngineNames.FrameRequestCandidate> list = sFrameReqCandidates;
        int idx = WallpaperProbe.sFrameReq;
        if (idx < 0 || idx >= list.size()) return "none has answered yet";
        return list.get(idx).signature() + " (candidate " + (idx + 1) + " of " + list.size() + ")";
    }

    static void reloadEngine(Object eng) {
        reloadEngine(eng, false);
    }

    /**
     * keepAlive asks for the frame with the teardown-deferral flag set. Across both single-display
     * (7.0.7–7.2.2) and multi-display Fold/Flip (8.0.7–8.2.9.1) builds, false runs
     * finishRendering() on the spot (destroying the EGL surface/context after every frame) whereas
     * true defers teardown by 1000ms.
     */
    static void reloadEngine(Object eng, boolean keepAlive) {
        if (eng == null) return;
        EngineNames.resolve(eng);
        java.lang.reflect.Field flagField = EngineNames.pendingFlagField;
        if (flagField == null) {
            Xp.log(WallpaperProbe.TAG + "reload: no pending-surface flag resolved; the frame will redraw what is "
                    + "uploaded instead of re-reading it. " + EngineNames.report());
        } else {
            try {
                flagField.setBoolean(eng, true);
            } catch (Throwable t) {
                Xp.w(WallpaperProbe.TAG + "reload: the pending-surface field '"
                        + EngineNames.pendingFlag + "' failed: " + t);
            }
        }
        if (frameRequest(eng, keepAlive)) {
            if (!keepAlive) {
                Xp.log(WallpaperProbe.TAG + "reload requested on " + eng.getClass().getSimpleName()
                        + " via " + describeFrameRequest());
            }
            return;
        }
        WallpaperDiag.reportNoFrameRequest(eng);
    }

    /** WallpaperVideo still holds GL objects; one more frame on the keyguard lets them go. */
    public static volatile boolean sVideoGlLive;

    /**
     * The keyguard's frame with the motion cover in it: the OEM's own draw, with the texture it
     * binds swapped for the one WallpaperVideo composed this frame. See WallpaperVideo.
     */
    public static Object drawWithVideo(XposedInterface.Chain chain) throws Throwable {
        Object renderer = chain.getThisObject();
        Object wp = null;
        int oemTex = 0;
        try {
            Object prog = Xp.getObjectField(Xp.getObjectField(renderer, "mAnimator"),
                    "mProgram");
            wp = Xp.getObjectField(prog, "mAnimImageGLWallpaper");
            oemTex = ((Integer) Xp.getObjectField(wp, "mTextureId")).intValue();
        } catch (Throwable t) {
            wp = null;
        }
        int tex = wp == null ? 0 : WallpaperVideo.beforeDraw(renderer,
                WallpaperProbe.sGpuFade != null || WallpaperProbe.sFade != null, WallpaperProbe.sReportedW, WallpaperProbe.sReportedH, oemTex);
        sVideoGlLive = WallpaperVideo.on() || WallpaperVideo.holdsGl();
        if (tex != 0) {
            try {
                Xp.setObjectField(wp, "mTextureId", tex);
            } catch (Throwable t) {
                Xp.w(WallpaperProbe.TAG + "video: cannot swap the texture: " + t);
                tex = 0;
            }
        }
        if (tex == 0) wp = null;
        try {
            return chain.proceed();
        } finally {
            // Only if it is still ours: a reload inside the frame sets a new one of the OEM's.
            if (wp != null && ((Integer) Xp.getObjectField(wp, "mTextureId")).intValue() == tex) {
                Xp.setObjectField(wp, "mTextureId", oemTex);
            }
        }
    }

    static Class<?> plainProgram() {
        return WallpaperProbe.sPlainProgram;
    }

    /** Any thread: a frame for the video, asked for on the main thread like the fade's. */
    static void videoFrame() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            requestFrame(true);
        } else {
            Gen.post(() -> requestFrame(true));
        }
    }

    /**
     * Puts the current dim on whatever program is about to draw. GL thread, inside the
     * wallpaper's own draw.
     *
     * The location is cached per program: the keyguard's program is rebuilt on some
     * transitions, and asking the driver for the location every frame would be a call per
     * frame for a value that only moves during a transition.
     */
    public static void applyKeepDim(boolean keyguardDrawing) {
        float value = 0f;
        if (keyguardDrawing) {
            synchronized (WallpaperProbe.KEEP_LOCK) {
                if (WallpaperProbe.sKeepAt != 0L) {
                    float t = WallpaperProbe.sKeepDurMs <= 0 ? 1f
                            : Math.min(1f, (android.os.SystemClock.uptimeMillis() - WallpaperProbe.sKeepAt)
                            / (float) WallpaperProbe.sKeepDurMs);
                    float e = t * t * (3f - 2f * t);
                    WallpaperProbe.sKeepDim = WallpaperProbe.sKeepFrom + (WallpaperProbe.sKeepTo - WallpaperProbe.sKeepFrom) * e;
                    if (t >= 1f) {
                        WallpaperProbe.sKeepDim = WallpaperProbe.sKeepTo;
                        WallpaperProbe.sKeepFrom = WallpaperProbe.sKeepTo;
                        WallpaperProbe.sKeepAt = 0L;
                    }
                }
                noteKeepDrawLocked();
                value = WallpaperProbe.sKeepDim;
            }
        }
        final int[] curProg = new int[1];
        android.opengl.GLES20.glGetIntegerv(android.opengl.GLES20.GL_CURRENT_PROGRAM, curProg, 0);
        final int prog = curProg[0];
        final android.opengl.EGLContext ctx = android.opengl.EGL14.eglGetCurrentContext();
        final int loc;
        synchronized (KEEP_DIM_GL_LOCK) {
            if (prog != sKeepDimProgram || !java.util.Objects.equals(ctx, sKeepDimCtx)) {
                sKeepDimProgram = prog;
                sKeepDimCtx = ctx;
                sKeepDimLoc = prog == 0 ? -1
                        : android.opengl.GLES20.glGetUniformLocation(prog, "uKeepDim");
            }
            loc = sKeepDimLoc;
        }
        if (loc >= 0) {
            android.opengl.GLES20.glUniform1f(loc, value);
        }
    }

    /** The values the shader was really told, for `op keepdimreport`. Holds KEEP_LOCK. */
    private static void noteKeepDrawLocked() {
        int n = WallpaperProbe.sKeepLogN;
        float last = n == 0 ? Float.NaN : WallpaperProbe.sKeepLogV[(n - 1) % WallpaperProbe.KEEP_LOG];
        if (!Float.isNaN(last) && Math.abs(last - WallpaperProbe.sKeepDim) < 0.005f) return;
        WallpaperProbe.sKeepLogAt[n % WallpaperProbe.KEEP_LOG] = android.os.SystemClock.uptimeMillis();
        WallpaperProbe.sKeepLogV[n % WallpaperProbe.KEEP_LOG] = WallpaperProbe.sKeepDim;
        WallpaperProbe.sKeepLogN = n + 1;
        WallpaperProbe.sKeepDraws++;
    }

    /**
     * Asks for wallpaper frames while the dim is moving. A still wallpaper draws only when
     * asked, so without this the value would sit in a uniform nobody renders.
     */
    public static final Runnable KEEP_PUMP = new Runnable() {
        @Override
        public void run() {
            boolean live;
            boolean snapped = false;
            synchronized (WallpaperProbe.KEEP_LOCK) {
                live = WallpaperProbe.sKeepAt != 0L;
                // No frame came back for a while: the request is not reaching the renderer
                // on this build. Snap, ask for one final frame, and stop rather than pump forever.
                if (live && android.os.SystemClock.uptimeMillis() - WallpaperProbe.sKeepAt
                        > WallpaperProbe.sKeepDurMs + 250L) {
                    WallpaperProbe.sKeepDim = WallpaperProbe.sKeepTo;
                    WallpaperProbe.sKeepFrom = WallpaperProbe.sKeepTo;
                    WallpaperProbe.sKeepAt = 0L;
                    live = false;
                    snapped = true;
                }
            }
            if (!live) {
                WallpaperProbe.sKeepPumping = false;
                if (snapped) requestFrame(false);
                return;
            }
            requestFrame(true);
            WallpaperProbe.KEEP_MAIN.postDelayed(this, KEEP_PUMP_MS);
        }
    };

    public static void startKeepPump() {
        if (WallpaperProbe.sKeepPumping) return;
        WallpaperProbe.sKeepPumping = true;
        WallpaperProbe.KEEP_MAIN.removeCallbacks(KEEP_PUMP);
        WallpaperProbe.KEEP_MAIN.post(KEEP_PUMP);
    }

    /** The value the animation is at now, so a new target starts from what is on screen. */
    public static float keepDimNowLocked() {
        if (WallpaperProbe.sKeepAt == 0L) return WallpaperProbe.sKeepDim;
        float t = WallpaperProbe.sKeepDurMs <= 0 ? 1f
                : Math.min(1f, (android.os.SystemClock.uptimeMillis() - WallpaperProbe.sKeepAt)
                / (float) WallpaperProbe.sKeepDurMs);
        float e = t * t * (3f - 2f * t);
        return WallpaperProbe.sKeepFrom + (WallpaperProbe.sKeepTo - WallpaperProbe.sKeepFrom) * e;
    }

    /** A redraw of what is uploaded, with no reload - the GPU fade's per-frame request. */
    static void requestFrame(boolean keepAlive) {
        Object eng = lockEngine();
        if (eng != null && !frameRequest(eng, keepAlive)) WallpaperDiag.reportNoFrameRequest(eng);
    }

    private static java.util.List<EngineNames.FrameRequestCandidate> candidatesFor(Object eng) {
        EngineNames.resolve(eng);
        Class<?> declaring = EngineNames.frameRequestDeclaringClass(eng.getClass());
        long vc = wallpaperVersionCode();
        synchronized (FRAME_REQ_LOCK) {
            if (declaring != sFrameReqClass || (sFrameReqVersion == 0L && vc != 0L)) {
                sFrameReqCandidates = EngineNames.resolveFrameRequests(
                        declaring, EngineNames.multiDisplay, vc);
                sRejectedFrameReqs.clear();
                WallpaperProbe.sFrameReq = -1;
                sFrameReqClass = declaring;
                sFrameReqVersion = vc;
            }
            return sFrameReqCandidates;
        }
    }

    /**
     * Runtime liveness failover: if a GPU fade times out with 0 rendered frames and never armed,
     * the cached candidate did not schedule preRender (e.g. R8 collision). Reject it so the next
     * reload tries the remaining candidates instead of staying stuck on a no-op method.
     */
    static void onFadeTimedOutWithoutDraw(Object eng) {
        if (eng == null) return;
        java.util.List<EngineNames.FrameRequestCandidate> list = candidatesFor(eng);
        synchronized (FRAME_REQ_LOCK) {
            int idx = WallpaperProbe.sFrameReq;
            if (idx >= 0 && idx < list.size() && sRejectedFrameReqs.size() + 1 < list.size()) {
                sRejectedFrameReqs.add(idx);
                WallpaperProbe.sFrameReq = -1;
                Xp.log(WallpaperProbe.TAG + "frame request " + list.get(idx).signature()
                        + " produced 0 frames; failing over to next candidate");
            }
        }
    }

    /** Tries the resolved frame requests, the one that answered last time first. */
    private static boolean frameRequest(Object eng, boolean keepAlive) {
        java.util.List<EngineNames.FrameRequestCandidate> list = candidatesFor(eng);
        int known;
        boolean knownRejected;
        synchronized (FRAME_REQ_LOCK) {
            known = WallpaperProbe.sFrameReq;
            knownRejected = sRejectedFrameReqs.contains(known);
        }
        if (known >= 0 && known < list.size() && !knownRejected
                && callFrameRequest(eng, list.get(known), keepAlive)) {
            return true;
        }
        for (int i = 0; i < list.size(); i++) {
            boolean rejected;
            synchronized (FRAME_REQ_LOCK) {
                rejected = (i == known) || sRejectedFrameReqs.contains(i);
            }
            if (rejected) continue;
            if (callFrameRequest(eng, list.get(i), keepAlive)) {
                synchronized (FRAME_REQ_LOCK) {
                    WallpaperProbe.sFrameReq = i;
                }
                return true;
            }
        }
        return false;
    }

    private static boolean callFrameRequest(Object eng, EngineNames.FrameRequestCandidate c,
                                            boolean keepAlive) {
        return c.invoke(eng, keepAlive);
    }
}
