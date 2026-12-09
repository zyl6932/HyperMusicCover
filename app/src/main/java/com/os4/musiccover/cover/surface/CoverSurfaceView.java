package com.os4.musiccover.cover.surface;

import com.os4.musiccover.Gen;
import com.os4.musiccover.Main;
import com.os4.musiccover.Xp;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.view.SurfaceControl;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;

/**
 * The layer the surface route draws the cover on: two full-screen, TRANSLUCENT SurfaceViews at
 * the bottom of the lock screen window, under every keyguard view. LiveAlertScene uses the same
 * arrangement for a page drawn by another process, and phase 0's probe (commit 8c9c25ee)
 * verified the two facts this relies on: the surface is visible over the wallpaper, and the
 * official glass - the clock's and the cards' backdrop - samples it.
 *
 * <p>Two layers, not one, because a track change is a crossfade in the other route - the old
 * cover and the new one are on screen together for the wallpaper fade. Two layers with
 * complementary alphas would darken in the middle (what is drawn is new*a + old*(1-a)^2), so
 * the old one stays solid and the new one fades in over it; whichever layer is on top alternates.
 *
 * <p>Drawn with a software Canvas, not GL: each cover is one still picture, redrawn only when
 * its art or the size changes. The buffer is halved when the window is taller than
 * {@link #MAX_DIM} and the compositor stretches it - the picture has no detail to lose and a 2K
 * surface is 11MB a frame otherwise.
 *
 * <p>Only the pieces that must know about SurfaceView and SurfaceControl live here. What to
 * draw, when the cover is up, and the switch are {@link CoverSurface}'s.
 */
final class CoverSurfaceView {

    private static final String TAG = "[MCCoverSurface] ";
    /** The slot's Z in the lock screen window root, the same place ImmersiveHost puts its slot. */
    private static final float SLOT_Z = -2f;
    /** Above this the buffer is halved until it fits; see the class comment. */
    private static final int MAX_DIM = 1920;

    private static final Paint PAINT = new Paint();

    static {
        PAINT.setFilterBitmap(true);
        PAINT.setAntiAlias(true);
    }

    private static FrameLayout sSlot;
    /** Below, then above. The later one is composited over the earlier one. */
    private static SurfaceView sA;
    private static SurfaceView sB;
    /**
     * A black sheet above both covers, for what the OEM does to the wallpaper window and this
     * surface is not in: the AOD's dim and the wake's reveal. 8x8 and stretched - black has no
     * detail to lose.
     */
    private static SurfaceView sVeil;
    private static float sVeilAlpha;
    /**
     * Each layer's alpha as last asked for. A surface is made again on every rebuild, and its
     * layer starts at 1 - the black spare at the bottom then covers the picture above it unless
     * the target is put back after the draw.
     */
    private static float sAlphaA, sAlphaB;
    /** The OEM's shrink of the keyguard for the full-screen AOD (0.95 at rest), and the unlock. */
    private static float sScale = 1f;
    private static Bitmap sArtA;
    private static Bitmap sArtB;
    /** The layer that is (or is heading to) alpha 1. Null before the first show. */
    private static SurfaceView sCur;
    /** Where a running fade is heading; a cut settles there. */
    private static SurfaceView sTarget;
    private static ValueAnimator sFade;
    private static final SurfaceControl.Transaction TX = new SurfaceControl.Transaction();

    /** "dim" or "art" for the phase 0 probe; null for the real cover. */
    private static String sDebugMode;
    /**
     * A corner mark on the real cover, off by default - the route is judged and shipping a
     * label on people's lock screens is not acceptable. `op csurface --ez mark true` turns it
     * on for a debugging session.
     */
    private static boolean sMark;

    private CoverSurfaceView() {
    }

    /** Crossfade (or fade in) to {@code b} over {@code ms}. Main thread. */
    static void show(View anchor, Bitmap b, long ms) {
        sDebugMode = null;
        // The same target again - a repeated apply, the frost still being made - is not a new
        // transition; restarting it is what read as a pulse. If an unlock left the layers at
        // zero, they come straight back: a relock must not fade in over the wallpaper.
        if (b == sShown && sCur != null && !sHiding) {
            if (sFade != null) return;
            SurfaceView other = sCur == sA ? sB : sA;
            if ((sCur == sA ? sAlphaA : sAlphaB) < 0.999f) {
                applyAlpha(other, 0f);
                applyAlpha(sCur, 1f);
            }
            return;
        }
        sHiding = false;
        sShown = b;
        ensure(anchor);
        if (sA == null) return;
        // Whichever layer is about to be used may have been laid out at another size since;
        // put the current scale and pivot on both before the picture goes on.
        applyViewScale();
        cancelFade(true);
        long d = Math.max(1L, ms);
        if (sCur == null) {
            // Nothing under the new cover: fade it in over the wallpaper, as the other route's
            // first cover arrives.
            sCur = sB;
            sTarget = sB;
            setArt(sB, b);
            redraw(sB);
            animateAlpha(sB, 0f, 1f, null, 0f, 0f, d, new Runnable() {
                @Override
                public void run() {
                    sTarget = null;
                }
            });
            return;
        }
        SurfaceView old = sCur;
        SurfaceView next = old == sA ? sB : sA;
        setArt(next, b);
        redraw(next);
        sTarget = next;
        if (next == sB) {
            // New picture on top: the old one stays solid underneath and the new one fades in.
            animateAlpha(old, 1f, 1f, next, 0f, 1f, d, new Runnable() {
                @Override
                public void run() {
                    clearArt(old);
                    applyAlpha(old, 0f);
                    sCur = next;
                    sTarget = null;
                }
            });
        } else {
            // New picture below: it is solid at once and the old one fades out over it.
            applyAlpha(next, 1f);
            animateAlpha(old, 1f, 0f, next, 1f, 1f, d, new Runnable() {
                @Override
                public void run() {
                    clearArt(old);
                    applyAlpha(old, 0f);
                    sCur = next;
                    sTarget = null;
                }
            });
        }
    }

    /** Whether a cover is up (or fading). Main thread. */
    static boolean isUp() {
        return sCur != null;
    }

    /**
     * Fade the cover out over {@code ms}, then take the layers down. Main thread.
     *
     * Both layers go from where each one is: settling a running crossfade to its end first was
     * a jump to full brightness in the middle of the way out, and starting the fade again on
     * every apply() made it pulse. One way out per cover.
     */
    private static boolean sHiding;
    /** What the layers are showing or fading to; the same picture again starts no fade. */
    private static Bitmap sShown;

    static void hide(long ms) {
        hide(ms, false);
    }

    /**
     * @param keepForNext an unlock takes the cover away but leaves it ready: the same picture
     *                    is put straight back when the lock screen returns, instead of fading
     *                    in over the wallpaper.
     */
    static void hide(long ms, boolean keepForNext) {
        CoverSurfaceVideo.hide(ms);
        if (sHiding) return;
        if (sA == null) return;
        if (sAlphaA <= 0f && sAlphaB <= 0f) {
            if (!keepForNext) dropPictures();
            return;
        }
        sHiding = true;
        cancelFade(false);
        sTarget = null;
        final float aA = sAlphaA;
        final float aB = sAlphaB;
        animateAlpha(sA, aA, 0f, sB, aB, 0f, Math.max(1L, ms), new Runnable() {
            @Override
            public void run() {
                sHiding = false;
                // The layers stay. Built again for every entry, a SurfaceView shows its first
                // frame at the buffer's own size in the corner before layout stretches it -
                // the flash of a small cover in the top-left. Reusing it goes straight in.
                if (!keepForNext) dropPictures();
            }
        });
    }

    /**
     * A relock after an unlock that kept the picture: back at once, on the frame it shows.
     * Whatever fade is still running is cut here - it is an exit that is no longer wanted,
     * and letting it finish would leave the cover at zero when the screen lights up.
     */
    static void restoreKept() {
        if (sCur == null || sShown == null) return;
        cancelFade(false);
        sHiding = false;
        sTarget = null;
        applyViewScale();
        SurfaceView other = sCur == sA ? sB : sA;
        applyAlpha(other, 0f);
        applyAlpha(sCur, 1f);
    }

    /** The cover is gone; the surfaces stay for the next one. */
    private static void dropPictures() {
        sShown = null;
        sArtA = null;
        sArtB = null;
        sCur = null;
        sTarget = null;
    }

    /** The corner mark on the real cover. Main thread. */
    static void setMark(boolean on) {
        sMark = on;
        redraw(sA);
        redraw(sB);
    }

    /** Phase 0's probe, kept as a debug entry. Main thread. */
    static void probeShow(View anchor, String mode) {
        sDebugMode = mode;
        ensure(anchor);
        if (sA == null) return;
        cancelFade(false);
        CoverSurfaceVideo.hide(1);
        sArtA = null;
        sArtB = null;
        sHiding = false;
        sCur = sA;
        sTarget = null;
        sVeilAlpha = 0f;
        applyAlpha(sA, 1f);
        applyAlpha(sB, 0f);
        applyAlpha(sVeil, 0f);
        redraw(sA);
    }

    static String describe() {
        return "slot=" + (sSlot != null ? (sSlot.isAttachedToWindow() ? "attached" : "detached") : "none")
                + " cur=" + (sCur == sA ? "A" : sCur == sB ? "B" : "none")
                + " a=" + artOf(sArtA) + " b=" + artOf(sArtB)
                + " mode=" + (sDebugMode != null ? sDebugMode : "cover")
                + " mark=" + sMark
                + " fading=" + (sFade != null)
                + " alphaA=" + sAlphaA
                + " alphaB=" + sAlphaB
                + " veil=" + sVeilAlpha
                + " scale=" + sScale
                + " buffer=" + bufferOf(sA)
                + " | " + CoverSurfaceVideo.describe();
    }

    private static String artOf(Bitmap b) {
        return b == null ? "none" : b.getWidth() + "x" + b.getHeight();
    }

    private static String bufferOf(SurfaceView sv) {
        if (sv == null || sv.getHolder().getSurfaceFrame() == null) return "-";
        Rect f = sv.getHolder().getSurfaceFrame();
        return f.width() + "x" + f.height();
    }

    private static void ensure(View anchor) {
        if (anchor == null) {
            Xp.log(TAG + "no lock screen view yet");
            return;
        }
        View root = anchor.getRootView();
        if (!(root instanceof ViewGroup)) {
            Xp.log(TAG + "no lock screen window yet");
            return;
        }
        if (sSlot != null && sSlot.getParent() == root && sSlot.isAttachedToWindow()) return;
        // The window was rebuilt (an unlock and relock): the picture kept for exactly this
        // moment must not be dropped with the old views, or the new lock screen fades in over
        // the wallpaper first.
        Bitmap keep = sShown;
        detach();
        FrameLayout slot = new FrameLayout(root.getContext());
        // A view without an id in a ConstraintLayout crashes SystemUI when the keyguard swaps
        // its blueprint; the same rule ImmersiveHost's slot follows.
        slot.setId(View.generateViewId());
        slot.setTranslationZ(SLOT_Z);

        SurfaceView a = newLayer(root, false);
        SurfaceView b = newLayer(root, true);
        slot.addView(a, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        slot.addView(b, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // Above the stills, under the veil.
        CoverSurfaceVideo.attach(slot);
        SurfaceView veil = newVeil(root);
        slot.addView(veil, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        ((ViewGroup) root).addView(slot, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        Gen.ownView((ViewGroup) root, slot);
        sSlot = slot;
        sA = a;
        sB = b;
        sVeil = veil;
        // Nothing is drawn yet; a black buffer under alpha 1 would be in the glass's backdrop
        // from the first frame.
        applyAlpha(a, 0f);
        applyAlpha(b, 0f);
        applyAlpha(veil, sVeilAlpha);
        if (keep != null && !keep.isRecycled()) {
            // Straight on, at full strength, on the new layer: the first frame that can show
            // it does, with no fade.
            sShown = keep;
            sCur = b;
            setArt(b, keep);
            applyAlpha(b, 1f);
            redraw(b);
        }
        Xp.log(TAG + "slot in the lock screen window");
        root.invalidate();
    }

    private static SurfaceView newLayer(View root, final boolean upper) {
        SurfaceView sv = new SurfaceView(root.getContext());
        sv.getHolder().setFormat(PixelFormat.TRANSLUCENT);
        // Attached, the surface stays while the view is hidden; the cover comes and goes with
        // cover mode, and a new surface per entry is a SurfaceFlinger relayout each time.
        try {
            sv.setSurfaceLifecycle(SurfaceView.SURFACE_LIFECYCLE_FOLLOWS_ATTACHMENT);
        } catch (Throwable ignored) {
        }
        sv.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
                SurfaceView self = upper ? sB : sA;
                if (holder != null && self != null) onSurfaceChanged(self, holder, w, h);
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
            }
        });
        return sv;
    }

    /** A black sheet stretched from 8x8; only its alpha ever changes. */
    private static SurfaceView newVeil(View root) {
        SurfaceView sv = new SurfaceView(root.getContext());
        sv.getHolder().setFormat(PixelFormat.TRANSLUCENT);
        try {
            sv.setSurfaceLifecycle(SurfaceView.SURFACE_LIFECYCLE_FOLLOWS_ATTACHMENT);
        } catch (Throwable ignored) {
        }
        sv.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
                if (w <= 0 || h <= 0) return;
                if (w != 8 || h != 8) {
                    holder.setFixedSize(8, 8);
                    return;
                }
                Canvas cv;
                try {
                    cv = holder.lockCanvas();
                } catch (Throwable t) {
                    return;
                }
                if (cv == null) return;
                try {
                    cv.drawColor(Color.BLACK);
                } finally {
                    try {
                        holder.unlockCanvasAndPost(cv);
                    } catch (Throwable ignored) {
                    }
                }
                // A new surface is opaque until told otherwise; the veil is usually invisible.
                applyAlpha(sv, sVeilAlpha);
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
            }
        });
        return sv;
    }

    /** The AOD's dim, and the wake's reveal, as one black sheet. Main thread. */
    static void setVeilAlpha(float a) {
        float v = Math.max(0f, Math.min(1f, a));
        if (Math.abs(v - sVeilAlpha) < 0.002f) return;
        sVeilAlpha = v;
        applyAlpha(sVeil, v);
    }

    /**
     * The OEM's shrink of the keyguard for the full-screen AOD, set on the SurfaceViews
     * themselves exactly as KeyguardPanelViewController sets it on every view in
     * animationViews - scale about (0.5w, 0.4h). The frame is the wallpaper's f (0.95), not the
     * views' f - 0.05: this layer stands where the wallpaper window is. A SurfaceView carries
     * its own scale onto its surface, so no SurfaceControl matrix and no layer position is
     * written from here. Main thread.
     */
    static void setScale(float s) {
        float v = Math.max(0.1f, Math.min(2f, s));
        if (Math.abs(v - sScale) < 0.001f) return;
        sScale = v;
        applyViewScale();
        CoverSurfaceVideo.setScale(v);
    }

    private static void applyViewScale() {
        for (SurfaceView sv : new SurfaceView[] {sA, sB}) {
            if (sv == null) continue;
            int w = sv.getWidth();
            int h = sv.getHeight();
            if (w > 0 && h > 0) {
                sv.setPivotX(w * 0.5f);
                sv.setPivotY(h * 0.4f);
            }
            sv.setScaleX(sScale);
            sv.setScaleY(sScale);
        }
    }

    private static void detach() {
        cancelFade(false);
        CoverSurfaceVideo.detach();
        FrameLayout slot = sSlot;
        sSlot = null;
        sA = null;
        sB = null;
        sVeil = null;
        sCur = null;
        sTarget = null;
        sHiding = false;
        sShown = null;
        sArtA = null;
        sArtB = null;
        // A layer built again starts at rest; the AOD and the unlock push these while up.
        sScale = 1f;
        sVeilAlpha = 0f;
        if (slot == null) return;
        ViewParent parent = slot.getParent();
        if (parent instanceof ViewGroup) ((ViewGroup) parent).removeView(slot);
        Xp.log(TAG + "removed");
    }

    /**
     * The first callback is the window's own size; setting a smaller fixed size brings another
     * with the buffer's, and that is the one drawn. A view that changes size (unfolded, rotated)
     * comes back here with the new window size and starts the same way.
     */
    private static void onSurfaceChanged(SurfaceView sv, SurfaceHolder holder, int w, int h) {
        if (w <= 0 || h <= 0) return;
        if (w > MAX_DIM || h > MAX_DIM) {
            int bw = Math.max(1, w / 2);
            int bh = Math.max(1, h / 2);
            Xp.d(TAG + "buffer " + w + "x" + h + " -> " + bw + "x" + bh);
            holder.setFixedSize(bw, bh);
            return;
        }
        draw(sv, holder);
        // The new surface's layer starts opaque; put back what this layer is meant to be.
        applyAlpha(sv, sv == sA ? sAlphaA : sAlphaB);
        // And its scale and pivot: a rebuilt or relaid-out layer starts at 1.
        applyViewScale();
    }

    private static void redraw(SurfaceView sv) {
        if (sv == null) return;
        android.view.Surface surface = sv.getHolder().getSurface();
        if (surface == null || !surface.isValid()) return;
        draw(sv, sv.getHolder());
    }

    private static void draw(SurfaceView sv, SurfaceHolder holder) {
        Canvas cv;
        try {
            cv = holder.lockCanvas();
        } catch (Throwable t) {
            Xp.log(TAG + "lockCanvas failed: " + t);
            return;
        }
        if (cv == null) return;
        int cw = cv.getWidth();
        int ch = cv.getHeight();
        try {
            Bitmap b = sv == sA ? sArtA : sArtB;
            String mode = sv == sA ? sDebugMode : null;
            if ("art".equals(mode)) {
                drawArt(cv, cw, ch);
            } else if ("dim".equals(mode)) {
                cv.drawColor(0x66000000);
            } else if (b != null && !b.isRecycled()) {
                drawCover(cv, b, cw, ch);
                if (sMark) drawMark(cv, cw, ch);
            } else {
                // Nothing to draw on this layer: transparent, not black. It is one layer of a
                // TRANSLUCENT window - the other layer is what should show. A rebuilt surface
                // whose picture has already been recycled used to paint black here at alpha 1,
                // the black cover seen after changing tracks while unlocked (2026-12-09).
                cv.drawColor(Color.TRANSPARENT);
            }
        } catch (Throwable t) {
            Xp.log(TAG + "draw failed: " + t);
        } finally {
            try {
                holder.unlockCanvasAndPost(cv);
            } catch (Throwable ignored) {
            }
        }
        Xp.log(TAG + "drawn " + (sv == sA ? "A " : "B ") + cw + "x" + ch);
    }

    /** Centre-crop; the composition is already the screen's aspect, so nothing is cut. */
    private static void drawCover(Canvas cv, Bitmap b, int w, int h) {
        float scale = Math.max(w / (float) b.getWidth(), h / (float) b.getHeight());
        float sw = w / scale;
        float sh = h / scale;
        float left = (b.getWidth() - sw) / 2f;
        float top = (b.getHeight() - sh) / 2f;
        Rect src = new Rect(Math.round(left), Math.round(top),
                Math.round(left + sw), Math.round(top + sh));
        Rect dst = new Rect(0, 0, w, h);
        cv.drawBitmap(b, src, dst, PAINT);
    }

    private static void setArt(SurfaceView sv, Bitmap b) {
        if (sv == sA) sArtA = b;
        else if (sv == sB) sArtB = b;
    }

    private static void clearArt(SurfaceView sv) {
        setArt(sv, null);
    }

    // ------------------------------------------------------------------ the fade

    private static void cancelFade(boolean settle) {
        ValueAnimator a = sFade;
        sFade = null;
        if (a != null) {
            a.removeAllListeners();
            a.cancel();
        }
        if (settle && sTarget != null) {
            SurfaceView v = sTarget;
            SurfaceView other = v == sA ? sB : sA;
            applyAlpha(v, 1f);
            applyAlpha(other, 0f);
            clearArt(other);
            sCur = v;
            sTarget = null;
        }
    }

    /**
     * One interpolator for every fade: the wallpaper's cubic ease-out, which the 370ms shipped
     * with the clock's 0.38 response was solved against. See Main.fadeMsFor.
     */
    private static void animateAlpha(final SurfaceView va, final float a0, final float a1,
                                     final SurfaceView vb, final float b0, final float b1,
                                     long ms, final Runnable end) {
        cancelFade(false);
        applyAlpha(va, a0);
        if (vb != null) applyAlpha(vb, b0);
        ValueAnimator an = ValueAnimator.ofFloat(0f, 1f);
        an.setDuration(Math.max(1L, ms));
        an.setInterpolator(new DecelerateInterpolator(3f));
        an.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator v) {
                float t = (Float) v.getAnimatedValue();
                applyAlpha(va, a0 + (a1 - a0) * t);
                if (vb != null) applyAlpha(vb, b0 + (b1 - b0) * t);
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

    private static void applyAlpha(SurfaceView sv, float a) {
        if (sv == null) return;
        float v = Math.max(0f, Math.min(1f, a));
        if (sv == sA) sAlphaA = v;
        else if (sv == sB) sAlphaB = v;
        else if (sv == sVeil) sVeilAlpha = v;
        sv.setAlpha(v);
        try {
            SurfaceControl sc = sv.getSurfaceControl();
            if (sc != null && sc.isValid()) commit(sv, TX.setAlpha(sc, v));
        } catch (Throwable ignored) {
        }
    }

    /** LiveAlertScene's: the frame this is called in carries it, whether the view updates or not. */
    private static void commit(SurfaceView sv, SurfaceControl.Transaction t) {
        android.view.AttachedSurfaceControl root = sv.getRootSurfaceControl();
        if (root != null && Main.screenOnCached()) {
            try {
                if (root.applyTransactionOnDraw(t)) {
                    sv.invalidate();
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        t.apply();
    }

    /** Which renderer drew this, in the corner, while the route is being judged. */
    private static void drawMark(Canvas cv, int w, int h) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xCCFFFFFF);
        p.setTextSize(Math.max(24f, h * 0.022f));
        p.setTextAlign(Paint.Align.RIGHT);
        cv.drawText("SURFACE " + w + "x" + h, w - w * 0.03f, h - h * 0.03f, p);
    }

    /**
     * Phase 0's test picture: bands at the very edges and a grid, so the phone can answer
     * whether the glass carries its colour and whether the OEM's sleep/wake animation moves
     * this surface at all. Kept for the debug op.
     */
    private static void drawArt(Canvas cv, int w, int h) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, h, 0xFF14324E, 0xFFE08A3C, Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, w, h, p);
        p.setShader(null);

        float band = h * 0.04f;
        p.setColor(0xFF00E676);
        cv.drawRect(0, 0, w, band, p);
        p.setColor(0xFFFF1744);
        cv.drawRect(0, h - band, w, h, p);

        p.setColor(0x55FFFFFF);
        p.setStrokeWidth(2f);
        for (int i = 1; i < 8; i++) {
            float x = w * i / 8f;
            cv.drawLine(x, 0, x, h, p);
            float y = h * i / 8f;
            cv.drawLine(0, y, w, y, p);
        }

        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(10f);
        p.setColor(0xFFFF00FF);
        cv.drawRect(5, 5, w - 5, h - 5, p);
        p.setStyle(Paint.Style.FILL);

        p.setColor(Color.WHITE);
        p.setTextSize(h * 0.045f);
        p.setTextAlign(Paint.Align.CENTER);
        cv.drawText("SURFACE PROBE", w / 2f, h * 0.46f, p);
        p.setTextSize(h * 0.028f);
        cv.drawText("cover route / phase 0", w / 2f, h * 0.52f, p);
        cv.drawText("top: green   bottom: red   border: magenta", w / 2f, h * 0.57f, p);
    }
}
