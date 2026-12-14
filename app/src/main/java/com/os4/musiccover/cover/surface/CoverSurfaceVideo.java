package com.os4.musiccover.cover.surface;

import com.os4.musiccover.Gen;
import com.os4.musiccover.Main;
import com.os4.musiccover.Settings;
import com.os4.musiccover.Xp;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.PixelFormat;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * The surface route's motion cover: the wallpaper process's video composition, moved into
 * SystemUI and drawn into a layer of its own above the two still covers.
 *
 * <p>The picture is WallpaperVideo's, shaders and all - the video mirrored away from the sharp
 * band, box-blurred at 48 wide, the band placed by bias - because the point of the move is that
 * both routes look alike. What changes is the sink: an EGL window surface on a SurfaceView here,
 * instead of the wallpaper engine's texture.
 *
 * <p>Only the video layer lives here. The still layers, the fades and the OEM's scale are
 * CoverSurfaceView's; this class is handed the path by MotionCover and starts and stops.
 */
final class CoverSurfaceVideo {

    private static final String TAG = "[MCSurfaceVideo] ";
    private static final int MAX_DIM = 1920;
    private static final float BIAS_FALLBACK = 0.25f;

    private static SurfaceView sView;
    private static volatile float sScale = 1f;
    private static ValueAnimator sFade;
    private static final SurfaceControl.Transaction TX = new SurfaceControl.Transaction();

    // ------------------------------------------------------------------ GL thread

    private static HandlerThread sThread;
    private static Handler sGl;
    private static EGLDisplay sDisplay = EGL14.EGL_NO_DISPLAY;
    private static EGLConfig sConfig;
    private static EGLContext sContext = EGL14.EGL_NO_CONTEXT;
    private static EGLSurface sWindow = EGL14.EGL_NO_SURFACE;
    private static SurfaceTexture sTexture;
    private static Surface sInput;
    private static MediaPlayer sPlayer;
    private static int sVideoW, sVideoH;
    private static int sProgMirror, sProgBlur, sProgCompose, sProgBlit;
    private static int sOes;
    private static int sFullW, sFullH, sFullTex, sFullFbo;
    private static int sSmallW, sSmallH;
    private static final int[] sSmallTex = new int[2];
    private static final int[] sSmallFbo = new int[2];
    private static final float[] sSt = new float[16];
    private static FloatBuffer sQuad;
    private static boolean sGlReady;
    private static volatile boolean sFrameWaiting;
    private static volatile String sWanted;
    private static volatile String sPlaying;
    private static volatile long sFadeMs = 370L;
    private static volatile boolean sFrameSeen;
    /**
     * The lyrics' frost, eased the way WallpaperVideo eases it: 350ms, a step per frame, so the
     * video goes sharp to frosted with the still next to it instead of cutting.
     */
    private static volatile boolean sFrostWant;
    private static float sFrost;
    private static float sFrostTarget;
    private static long sFrostAt;
    private static final float FROST_MS = 350f;

    private CoverSurfaceVideo() {
    }

    // ------------------------------------------------------------------ main thread

    /** Adds the video layer under the veil. Returns the view if one could be made. */
    static SurfaceView attach(ViewGroup slot) {
        if (sView != null) {
            if (sView.getParent() != slot) slot.addView(sView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            return sView;
        }
        SurfaceView sv = new SurfaceView(slot.getContext());
        sv.getHolder().setFormat(PixelFormat.TRANSLUCENT);
        try {
            sv.setSurfaceLifecycle(SurfaceView.SURFACE_LIFECYCLE_FOLLOWS_ATTACHMENT);
        } catch (Throwable ignored) {
        }
        sv.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                // surfaceChanged always follows.
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
                if (w <= 0 || h <= 0) return;
                if (w > MAX_DIM || h > MAX_DIM) {
                    holder.setFixedSize(Math.max(1, w / 2), Math.max(1, h / 2));
                    return;
                }
                makeWindow(holder.getSurface(), w, h);
                // A rebuilt layer starts at scale 1; put the AOD's back.
                applyScaleToView();
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                dropWindow();
            }
        });
        slot.addView(sv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        sView = sv;
        applyAlpha(0f);
        return sv;
    }

    /** Takes the layer down and stops decoding. Main thread. */
    static void detach() {
        cancelFade();
        closePlayer();
        final SurfaceView v = sView;
        sView = null;
        sPlaying = null;
        sWanted = null;
        if (v != null) {
            if (v.getParent() instanceof ViewGroup) ((ViewGroup) v.getParent()).removeView(v);
        }
        dropWindow();
    }

    /** Plays {@code path} (a file another process can read too), fading the layer in. */
    static void show(String path, long fadeMs) {
        if (path == null) {
            hide(fadeMs);
            return;
        }
        sWanted = path;
        sFadeMs = Math.max(1L, fadeMs);
        if (!path.equals(sPlaying)) {
            // In on the first frame, not before: a buffer with nothing in it at alpha 1 is a
            // black sheet over the still.
            applyAlpha(0f);
            openPlayer(path);
        } else {
            fadeAlphaTo(1f, fadeMs, null);
        }
    }

    /** Fades the video layer out; the still underneath shows again. */
    static void hide(long fadeMs) {
        sWanted = null;
        if (sView == null) return;
        fadeAlphaTo(0f, Math.max(1L, fadeMs), new Runnable() {
            @Override
            public void run() {
                // A new cover may have arrived while this one was going out.
                if (sWanted == null) closePlayer();
            }
        });
    }

    /** The lyrics' frost, as the still layers get it. Main thread. */
    static void setFrost(boolean on) {
        sFrostWant = on;
        if (sPlayer != null) postFrame();
    }

    /** The OEM's shrink, set on this SurfaceView the way it is set on every animation view. */
    static void setScale(float s) {
        float v = Math.max(0.1f, Math.min(2f, s));
        if (Math.abs(v - sScale) < 0.001f) return;
        sScale = v;
        applyScaleToView();
    }

    private static void applyScaleToView() {
        SurfaceView v = sView;
        if (v == null) return;
        int w = v.getWidth();
        int h = v.getHeight();
        if (w > 0 && h > 0) {
            v.setPivotX(w * 0.5f);
            v.setPivotY(h * 0.4f);
        }
        v.setScaleX(sScale);
        v.setScaleY(sScale);
    }

    static String describe() {
        return "video=" + (sPlaying == null ? "none" : sPlaying)
                + " size=" + sVideoW + "x" + sVideoH
                + " layer=" + (sView != null ? (sView.isAttachedToWindow() ? "attached" : "detached") : "none");
    }

    // ------------------------------------------------------------------ alpha and scale

    private static void fadeAlphaTo(final float to, long ms, final Runnable end) {
        cancelFade();
        float from = currentAlpha();
        ValueAnimator an = ValueAnimator.ofFloat(from, to);
        an.setDuration(Math.max(1L, ms));
        an.setInterpolator(new DecelerateInterpolator(3f));
        an.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator v) {
                applyAlpha((Float) v.getAnimatedValue());
            }
        });
        an.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override
            public void onAnimationCancel(Animator a) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(Animator a) {
                if (cancelled || sFade != a) return;
                sFade = null;
                if (end != null) end.run();
            }
        });
        sFade = an;
        an.start();
    }

    private static void cancelFade() {
        ValueAnimator a = sFade;
        sFade = null;
        if (a != null) {
            a.removeAllListeners();
            a.cancel();
        }
    }

    private static float currentAlpha() {
        SurfaceView v = sView;
        return v == null ? 0f : v.getAlpha();
    }

    private static void applyAlpha(float a) {
        SurfaceView v = sView;
        if (v == null) return;
        float f = Math.max(0f, Math.min(1f, a));
        v.setAlpha(f);
        try {
            SurfaceControl sc = v.getSurfaceControl();
            if (sc != null && sc.isValid()) commit(TX.setAlpha(sc, f));
        } catch (Throwable ignored) {
        }
    }

    private static void commit(SurfaceControl.Transaction t) {
        SurfaceView v = sView;
        android.view.AttachedSurfaceControl root = v == null ? null : v.getRootSurfaceControl();
        if (root != null && Main.screenOnCached()) {
            try {
                if (root.applyTransactionOnDraw(t)) {
                    v.invalidate();
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        t.apply();
    }

    // ------------------------------------------------------------------ player (GL thread)

    private static Handler gl() {
        if (sGl == null) {
            sThread = Gen.handlerThread("MCSurfaceVideo");
            sGl = new Handler(sThread.getLooper());
        }
        return sGl;
    }

    private static void openPlayer(final String path) {
        gl().post(new Runnable() {
            @Override
            public void run() {
                if (sInput == null || sWindow == EGL14.EGL_NO_SURFACE) return;
                closePlayerLocked();
                if (!path.equals(sWanted)) return;
                try {
                    MediaPlayer mp = new MediaPlayer();
                    mp.setDataSource(path);
                    mp.setSurface(sInput);
                    mp.setLooping(true);
                    mp.setOnVideoSizeChangedListener(new MediaPlayer.OnVideoSizeChangedListener() {
                        @Override
                        public void onVideoSizeChanged(MediaPlayer m, int w, int h) {
                            sVideoW = w;
                            sVideoH = h;
                        }
                    });
                    mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                        @Override
                        public void onPrepared(MediaPlayer m) {
                            if (!path.equals(sWanted)) return;
                            m.start();
                            postFrame();
                        }
                    });
                    mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                        @Override
                        public boolean onError(MediaPlayer m, int what, int extra) {
                            Xp.w(TAG + "player error " + what + "/" + extra);
                            return true;
                        }
                    });
                    sPlayer = mp;
                    sPlaying = path;
                    mp.prepareAsync();
                    Xp.log(TAG + "playing " + path);
                } catch (Throwable t) {
                    Xp.w(TAG + "player failed: " + t);
                    closePlayerLocked();
                }
            }
        });
    }

    /** Any thread; the GL thread does the work. */
    private static void closePlayer() {
        if (sGl == null) return;
        gl().post(new Runnable() {
            @Override
            public void run() {
                closePlayerLocked();
            }
        });
    }

    private static void closePlayerLocked() {
        sPlaying = null;
        sFrameSeen = false;
        MediaPlayer mp = sPlayer;
        sPlayer = null;
        if (mp != null) {
            try {
                mp.stop();
            } catch (Throwable ignored) {
            }
            mp.release();
        }
        sVideoW = sVideoH = 0;
    }

    // ------------------------------------------------------------------ GL

    private static void makeWindow(final Surface surface, final int w, final int h) {
        gl().post(new Runnable() {
            @Override
            public void run() {
                ensureGl();
                dropWindowLocked();
                try {
                    sWindow = EGL14.eglCreateWindowSurface(sDisplay, sConfig, surface,
                            new int[] {EGL14.EGL_NONE}, 0);
                    if (sWindow == EGL14.EGL_NO_SURFACE) throw new RuntimeException("eglCreateWindowSurface");
                    EGL14.eglMakeCurrent(sDisplay, sWindow, sWindow, sContext);
                    // GL objects need the context current; the window is what made it current.
                    ensureObjects();
                    makeFull(w, h);
                    postFrame();
                    if (sWanted != null && sPlayer == null) openPlayer(sWanted);
                } catch (Throwable t) {
                    Xp.w(TAG + "window surface failed: " + t);
                    sWindow = EGL14.EGL_NO_SURFACE;
                }
            }
        });
    }

    private static void dropWindow() {
        if (sGl == null) return;
        gl().post(new Runnable() {
            @Override
            public void run() {
                dropWindowLocked();
            }
        });
    }

    private static void dropWindowLocked() {
        // The player writes into the SurfaceTexture, not the window; a layout change stops the
        // drawing for a moment, not the video.
        if (sWindow != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(sDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, sContext);
            EGL14.eglDestroySurface(sDisplay, sWindow);
            sWindow = EGL14.EGL_NO_SURFACE;
        }
    }

    /** Display, config and context: no GL calls, so it may run before a window exists. */
    private static void ensureGl() {
        if (sDisplay != EGL14.EGL_NO_DISPLAY) return;
        sDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] ver = new int[2];
        if (!EGL14.eglInitialize(sDisplay, ver, 0, ver, 1)) throw new RuntimeException("eglInitialize");
        int[] cfg = {
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_NONE};
        EGLConfig[] configs = new EGLConfig[1];
        int[] count = new int[1];
        if (!EGL14.eglChooseConfig(sDisplay, cfg, 0, configs, 0, 1, count, 0) || count[0] == 0) {
            throw new RuntimeException("no EGLConfig");
        }
        sConfig = configs[0];
        int[] attrs = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
        sContext = EGL14.eglCreateContext(sDisplay, sConfig, EGL14.EGL_NO_CONTEXT, attrs, 0);
    }

    /** The GL objects: only with the context current. */
    private static void ensureObjects() {
        if (sGlReady) return;
        int[] id = new int[1];
        GLES20.glGenTextures(1, id, 0);
        sOes = id[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, sOes);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        sTexture = new SurfaceTexture(sOes);
        sInput = new Surface(sTexture);
        sTexture.setOnFrameAvailableListener(new SurfaceTexture.OnFrameAvailableListener() {
            @Override
            public void onFrameAvailable(SurfaceTexture st) {
                postFrame();
            }
        });

        sProgMirror = program(VS, FS_MIRROR);
        sProgBlur = program(VS, FS_BLUR);
        sProgCompose = program(VS, FS_COMPOSE);
        sProgBlit = program(VS, FS_BLIT);
        sQuad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        sQuad.put(new float[] {-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f}).position(0);
        sGlReady = true;
        Xp.log(TAG + "GL ready (" + GLES20.glGetString(GLES20.GL_VERSION) + ")");
    }

    private static void makeFull(int w, int h) {
        deleteFull();
        sFullW = Math.max(1, w);
        sFullH = Math.max(1, h);
        sFullTex = texture2d(sFullW, sFullH);
        sFullFbo = fbo(sFullTex);
        sSmallW = 48;
        sSmallH = Math.max(1, Math.round(48f * sFullH / sFullW));
        for (int i = 0; i < 2; i++) {
            sSmallTex[i] = texture2d(sSmallW, sSmallH);
            sSmallFbo[i] = fbo(sSmallTex[i]);
        }
        Xp.log(TAG + "target " + sFullW + "x" + sFullH + ", backdrop " + sSmallW + "x" + sSmallH);
    }

    private static void postFrame() {
        if (sFrameWaiting) return;
        sFrameWaiting = true;
        gl().post(RENDER);
    }

    private static final Runnable RENDER = new Runnable() {
        @Override
        public void run() {
            sFrameWaiting = false;
            if (sWindow == EGL14.EGL_NO_SURFACE || sTexture == null || sPlayer == null) return;
            if (sVideoW <= 0 || sVideoH <= 0) return;
            try {
                EGL14.eglMakeCurrent(sDisplay, sWindow, sWindow, sContext);
                sTexture.updateTexImage();
                sTexture.getTransformMatrix(sSt);
                compose();
                EGL14.eglSwapBuffers(sDisplay, sWindow);
                if (!sFrameSeen) {
                    sFrameSeen = true;
                    final String p = sPlaying;
                    Gen.handler().post(new Runnable() {
                        @Override
                        public void run() {
                            if (p != null && p.equals(sWanted)) {
                                fadeAlphaTo(1f, sFadeMs, null);
                            }
                        }
                    });
                }
            } catch (Throwable t) {
                Xp.w(TAG + "render failed: " + t);
            }
        }
    };

    private static void compose() {
        // The lyrics' frost moves a step per frame, as WallpaperVideo's does.
        float frostTo = sFrostWant ? 1f : 0f;
        long now = android.os.SystemClock.uptimeMillis();
        if (frostTo != sFrostTarget) {
            sFrostTarget = frostTo;
            sFrostAt = now;
        }
        if (sFrost != frostTo) {
            long dt = sFrostAt == 0L ? 16L : Math.min(50L, Math.max(1L, now - sFrostAt));
            sFrost = frostTo > sFrost ? Math.min(frostTo, sFrost + dt / FROST_MS)
                    : Math.max(frostTo, sFrost - dt / FROST_MS);
            if (sFrost != frostTo && sGl != null) sGl.postDelayed(RENDER, 16L);
        }
        sFrostAt = now;

        int[] i1 = new int[1];
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, i1, 0);
        int oldFbo = i1[0];
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);

        float bias = Settings.BIAS.get();
        if (Float.isNaN(bias)) bias = BIAS_FALLBACK;
        bias = Math.max(0f, Math.min(1f, bias));
        float coverH = sFullW * (sVideoH / (float) Math.max(1, sVideoW));
        float top = (sFullH - coverH) * bias;

        // 1. mirrored backdrop, small, 4x4 supersampled
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sSmallFbo[0]);
        GLES20.glViewport(0, 0, sSmallW, sSmallH);
        int prog = sProgMirror;
        GLES20.glUseProgram(prog);
        attrib(prog);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, sOes);
        GLES20.glUniform1i(loc(prog, "uVideo"), 0);
        GLES20.glUniformMatrix4fv(loc(prog, "uSt"), 1, false, sSt, 0);
        GLES20.glUniform2f(loc(prog, "uSize"), sSmallW, sSmallH);
        GLES20.glUniform2f(loc(prog, "uFull"), sFullW, sFullH);
        GLES20.glUniform2f(loc(prog, "uBand"), top, coverH);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);

        // 2. box blur, three times each way
        prog = sProgBlur;
        GLES20.glUseProgram(prog);
        attrib(prog);
        GLES20.glUniform1i(loc(prog, "uTex"), 0);
        GLES20.glUniform2f(loc(prog, "uSize"), sSmallW, sSmallH);
        int dir = loc(prog, "uDir");
        for (int pass = 0; pass < 6; pass++) {
            int src = pass % 2, dst = 1 - src;
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sSmallFbo[dst]);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sSmallTex[src]);
            if (pass % 2 == 0) GLES20.glUniform2f(dir, 1f / sSmallW, 0f);
            else GLES20.glUniform2f(dir, 0f, 1f / sSmallH);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        }

        // 3. the composition, video band over the blurred backdrop
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, sFullFbo);
        GLES20.glViewport(0, 0, sFullW, sFullH);
        prog = sProgCompose;
        GLES20.glUseProgram(prog);
        attrib(prog);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sSmallTex[0]);
        GLES20.glUniform1i(loc(prog, "uBack"), 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, sOes);
        GLES20.glUniform1i(loc(prog, "uVideo"), 1);
        GLES20.glUniformMatrix4fv(loc(prog, "uSt"), 1, false, sSt, 0);
        GLES20.glUniform2f(loc(prog, "uFull"), sFullW, sFullH);
        GLES20.glUniform3f(loc(prog, "uBand"), top, coverH,
                Math.min(240f, Math.round(coverH / 4f)));
        GLES20.glUniform1f(loc(prog, "uAlpha"), 1f);
        GLES20.glUniform1f(loc(prog, "uFrost"), sFrost);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);

        // 4. to the surface; the FBO's rows are the picture's, the screen's are the other way up
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glViewport(0, 0, sFullW, sFullH);
        prog = sProgBlit;
        GLES20.glUseProgram(prog);
        attrib(prog);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sFullTex);
        GLES20.glUniform1i(loc(prog, "uTex"), 0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, oldFbo);
    }

    private static void attrib(int prog) {
        GLES20.glVertexAttribPointer(loc(prog, "aPos"), 2, GLES20.GL_FLOAT, false, 0, sQuad);
        GLES20.glEnableVertexAttribArray(loc(prog, "aPos"));
    }

    private static void deleteFull() {
        if (sFullFbo != 0) GLES20.glDeleteFramebuffers(1, new int[] {sFullFbo}, 0);
        if (sFullTex != 0) GLES20.glDeleteTextures(1, new int[] {sFullTex}, 0);
        for (int i = 0; i < 2; i++) {
            if (sSmallFbo[i] != 0) GLES20.glDeleteFramebuffers(1, new int[] {sSmallFbo[i]}, 0);
            if (sSmallTex[i] != 0) GLES20.glDeleteTextures(1, new int[] {sSmallTex[i]}, 0);
        }
        sFullFbo = sFullTex = 0;
        sSmallFbo[0] = sSmallFbo[1] = sSmallTex[0] = sSmallTex[1] = 0;
    }

    private static int texture2d(int w, int h) {
        int[] id = new int[1];
        GLES20.glGenTextures(1, id, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id[0]);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        return id[0];
    }

    private static int fbo(int tex) {
        int[] id = new int[1];
        GLES20.glGenFramebuffers(1, id, 0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, id[0]);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, tex, 0);
        return id[0];
    }

    private static int program(String vs, String fs) {
        int v = shader(GLES20.GL_VERTEX_SHADER, vs);
        int f = shader(GLES20.GL_FRAGMENT_SHADER, fs);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, v);
        GLES20.glAttachShader(p, f);
        GLES20.glLinkProgram(p);
        return p;
    }

    private static int shader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        return s;
    }

    private static int loc(int prog, String name) {
        return GLES20.glGetAttribLocation(prog, name) >= 0
                ? GLES20.glGetAttribLocation(prog, name)
                : GLES20.glGetUniformLocation(prog, name);
    }

    // ------------------------------------------------------------------ shaders

    private static final String VS = ""
            + "attribute vec2 aPos;\n"
            + "varying vec2 vUv;\n"
            + "void main() { vUv = aPos * 0.5 + 0.5; gl_Position = vec4(aPos, 0.0, 1.0); }\n";

    private static final String VIDEO = ""
            + "uniform samplerExternalOES uVideo;\n"
            + "uniform mat4 uSt;\n"
            + "vec4 video(vec2 uv) {\n"
            + "  vec2 t = (uSt * vec4(uv.x, 1.0 - uv.y, 0.0, 1.0)).xy;\n"
            + "  return texture2D(uVideo, t);\n"
            + "}\n";

    private static final String FS_MIRROR = ""
            + "#extension GL_OES_EGL_image_external : require\n"
            + "precision highp float;\n"
            + VIDEO
            + "uniform vec2 uSize;\n"
            + "uniform vec2 uFull;\n"
            + "uniform vec2 uBand;\n"
            + "vec4 mirrored(vec2 full) {\n"
            + "  float v = mod((full.y - uBand.x) / uBand.y, 2.0);\n"
            + "  if (v > 1.0) v = 2.0 - v;\n"
            + "  return video(vec2(clamp(full.x / uFull.x, 0.0, 1.0), clamp(v, 0.0, 1.0)));\n"
            + "}\n"
            + "void main() {\n"
            + "  vec2 cell = uFull / uSize;\n"
            + "  vec2 base = floor(gl_FragCoord.xy) * cell;\n"
            + "  vec4 sum = vec4(0.0);\n"
            + "  for (int y = 0; y < 4; y++) for (int x = 0; x < 4; x++)\n"
            + "    sum += mirrored(base + (vec2(float(x), float(y)) + 0.5) * cell * 0.25);\n"
            + "  gl_FragColor = sum / 16.0;\n"
            + "}\n";

    private static final String FS_BLUR = ""
            + "precision mediump float;\n"
            + "uniform sampler2D uTex;\n"
            + "uniform vec2 uSize;\n"
            + "uniform vec2 uDir;\n"
            + "void main() {\n"
            + "  vec2 uv = gl_FragCoord.xy / uSize;\n"
            + "  vec4 sum = vec4(0.0);\n"
            + "  for (int i = -4; i <= 4; i++) sum += texture2D(uTex, uv + uDir * float(i));\n"
            + "  gl_FragColor = sum / 9.0;\n"
            + "}\n";

    private static final String FS_COMPOSE = ""
            + "#extension GL_OES_EGL_image_external : require\n"
            + "precision highp float;\n"
            + VIDEO
            + "uniform sampler2D uBack;\n"
            + "uniform float uAlpha;\n"
            + "uniform float uFrost;\n"
            + "uniform vec2 uFull;\n"
            + "uniform vec3 uBand;\n"
            + "void main() {\n"
            + "  vec2 p = gl_FragCoord.xy;\n"
            + "  vec3 c = texture2D(uBack, p / uFull).rgb * (1.0 - 20.0 / 255.0);\n"
            + "  float y = p.y - uBand.x;\n"
            + "  if (y >= 0.0 && y <= uBand.y) {\n"
            + "    float a = uBand.z > 0.0\n"
            + "        ? clamp(min(y, uBand.y - y) / uBand.z, 0.0, 1.0) : 1.0;\n"
            + "    c = mix(c, video(vec2(p.x / uFull.x, y / uBand.y)).rgb, a);\n"
            + "  }\n"
            // CoverCompose.frostedOf: saturation 1.3, then the two washes.
            + "  if (uFrost > 0.0) {\n"
            + "    vec3 b = texture2D(uBack, p / uFull).rgb;\n"
            + "    float l = dot(b, vec3(0.213, 0.715, 0.072));\n"
            + "    vec3 f = clamp(mix(vec3(l), b, 1.3), 0.0, 1.0)\n"
            + "        * (1.0 - 20.0 / 255.0) * (1.0 - 97.0 / 255.0);\n"
            + "    c = mix(c, f, uFrost);\n"
            + "  }\n"
            + "  gl_FragColor = vec4(c, 1.0);\n"
            + "}\n";

    private static final String FS_BLIT = ""
            + "precision mediump float;\n"
            + "varying vec2 vUv;\n"
            + "uniform sampler2D uTex;\n"
            + "void main() { gl_FragColor = texture2D(uTex, vec2(vUv.x, 1.0 - vUv.y)); }\n";
}
