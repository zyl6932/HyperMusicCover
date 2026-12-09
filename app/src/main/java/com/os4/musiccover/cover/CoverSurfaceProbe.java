package com.os4.musiccover.cover;

import com.os4.musiccover.Gen;
import com.os4.musiccover.Main;
import com.os4.musiccover.Xp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Shader;
import android.os.Looper;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;

/**
 * Phase 0 probe for the "draw the cover in SystemUI" route: a full-screen, TRANSLUCENT
 * SurfaceView at the bottom of the lock screen window, under every keyguard view. This is the
 * arrangement LiveAlertScene already proves works on this phone: the compositor puts the
 * surface's layer below the window, and the official glass samples what is under the window.
 *
 * Two modes, one question each:
 *   dim  a half-transparent black sheet. Do the clock's glass and the media card's blur darken
 *        with it? If they do, "keep wallpaper" can be a sheet here instead of a shader injected
 *        into the wallpaper process (uKeepDim).
 *   art  a still test picture. Is it visible on the lock screen over the wallpaper? Does the
 *        glass sample it? Does it survive the doze? Does the OEM's wallpaper animation (the 0.95
 *        squeeze going to sleep, the wake reveal, the unlock zoom) move it?
 *
 * Probe only. {@code op cvprobe [--ez on false] [--es mode dim|art]}. Nothing here is on any
 * feature switch: it exists so the route can be judged on a phone before any of it is built.
 */
public final class CoverSurfaceProbe {

    private static final String TAG = "[MCCoverProbe] ";
    /** The slot's Z in the lock screen window root, the same place ImmersiveHost puts its slot. */
    private static final float SLOT_Z = -2f;
    /**
     * The dim sheet's ink: darker than 保留壁纸's real 0.25, so the glass either follows it or
     * plainly does not. What is being judged is the mechanism, not the look.
     */
    private static final int DIM = 0x66000000;

    private static FrameLayout sSlot;
    private static SurfaceView sView;
    private static String sMode = "dim";

    private CoverSurfaceProbe() {
    }

    /** Called on the receiver's thread; everything view-shaped is put on the main thread. */
    public static void apply(Context c, boolean on, String mode) {
        if (mode != null && !mode.isEmpty()) sMode = mode;
        final View anchor = Main.sContainer != null ? Main.sContainer : Main.sCover;
        Runnable r = new Runnable() {
            @Override
            public void run() {
                if (on) show(anchor, sMode);
                else hide();
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) r.run();
        else if (anchor != null) anchor.post(r);
        else Gen.handler().post(r);
    }

    private static void show(View anchor, String mode) {
        if (anchor == null) {
            Xp.log(TAG + "no lock screen view yet");
            return;
        }
        View root = anchor.getRootView();
        if (!(root instanceof ViewGroup)) {
            Xp.log(TAG + "no lock screen window yet");
            return;
        }
        if (sSlot != null && sSlot.getParent() == root && sSlot.isAttachedToWindow()) {
            redraw();
            Xp.log(TAG + "mode " + mode + " on the slot already up");
            return;
        }
        hide();
        FrameLayout slot = new FrameLayout(root.getContext());
        // A view without an id in a ConstraintLayout crashes SystemUI when the keyguard swaps
        // its blueprint; the same rule ImmersiveHost's slot follows.
        slot.setId(View.generateViewId());
        slot.setTranslationZ(SLOT_Z);

        SurfaceView sv = new SurfaceView(root.getContext());
        sv.getHolder().setFormat(PixelFormat.TRANSLUCENT);
        // Attached, the surface stays while the view is hidden; a probe that redraws does not
        // want a new surface for every mode change.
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
                draw(holder, w, h);
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
            }
        });
        slot.addView(sv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        ((ViewGroup) root).addView(slot, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        sSlot = slot;
        sView = sv;
        Xp.log(TAG + "slot in the lock screen window, mode=" + mode);
        root.invalidate();
    }

    private static void hide() {
        FrameLayout slot = sSlot;
        sSlot = null;
        sView = null;
        if (slot == null) return;
        ViewParent parent = slot.getParent();
        if (parent instanceof ViewGroup) ((ViewGroup) parent).removeView(slot);
        Xp.log(TAG + "removed");
    }

    private static void redraw() {
        SurfaceView sv = sView;
        if (sv == null) return;
        Surface surface = sv.getHolder().getSurface();
        if (surface == null || !surface.isValid()) {
            Xp.log(TAG + "no valid surface to redraw");
            return;
        }
        draw(sv.getHolder(), -1, -1);
    }

    private static void draw(SurfaceHolder holder, int w, int h) {
        Canvas cv;
        try {
            cv = holder.lockCanvas();
        } catch (Throwable t) {
            Xp.log(TAG + "lockCanvas failed: " + t);
            return;
        }
        if (cv == null) return;
        String mode = sMode;
        try {
            int cw = cv.getWidth();
            int ch = cv.getHeight();
            if ("art".equals(mode)) drawArt(cv, cw, ch);
            else cv.drawColor(DIM);
        } catch (Throwable t) {
            Xp.log(TAG + "draw failed: " + t);
        } finally {
            try {
                holder.unlockCanvasAndPost(cv);
            } catch (Throwable ignored) {
            }
        }
        Xp.log(TAG + "drawn " + (w > 0 ? w + "x" + h : "the surface") + " mode=" + mode);
    }

    /**
     * A picture with edges in it, so the phone can answer the two questions the cover alone
     * would hide: whether the glass carries its colour, and whether the OEM's sleeping/waking
     * animation moves this surface at all. Bright bands at the very top and bottom, a grid, a
     * magenta border and a label.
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
