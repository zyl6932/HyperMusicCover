package com.os4.musiccover;

/**
 * Split-screen lock screen geometry for tablets (Pad) held in landscape: lyrics (or square cover)
 * in the left half and the full-size big clock centred in the right half.
 *
 * Pure pixel/dp maths with no Android or Xposed dependencies so every consumer (clock, lyrics,
 * square cover) and JVM unit tests share one source of truth.
 */
public final class PadLayout {
    private PadLayout() {}

    /** Standard Android tablet smallest-width threshold (sw600dp). */
    public static final float MIN_TABLET_SW_DP = 600f;

    /** Setting values for which half displays pure lyrics on landscape tablets. */
    public static final int LYRICS_LEFT = 0;
    public static final int LYRICS_RIGHT = 1;

    /**
     * Minimum landscape aspect ratio (width / height) to enter split mode.
     * Excludes nearly-square unfolded foldables while matching 4:3, 3:2, 16:10 and 16:9 tablets.
     */
    public static final float MIN_LANDSCAPE_ASPECT = 1.2f;

    /** Minimum outer bezel margin for each half, in dp. */
    static final float OUTER_MARGIN_DP = 32f;

    /** Minimum inner gutter from the centre split line, in dp. */
    static final float INNER_GUTTER_DP = 24f;

    /** Minimum vertical safe margin for the left-half content band, in dp. */
    static final float VERTICAL_MARGIN_DP = 20f;

    /** Minimum vertical margin for the right-half big clock, in dp. */
    static final float CLOCK_VERTICAL_MARGIN_DP = 24f;

    /** Vertical margin above a right-half obstruction (media card / island), in dp. */
    static final float CLOCK_FLOOR_GAP_DP = 16f;

    /** Share of screen height kept clear at top and bottom when insets are smaller. */
    static final float EDGE_HEIGHT_SHARE = 0.08f;

    /** Comfortable breathing room from screen top/bottom when Pad expanded lyrics band is on. */
    static final float EXPANDED_TOP_MARGIN_DP = 8f;
    static final float EXPANDED_BOTTOM_MARGIN_DP = 10f;
    static final float EXPANDED_TOP_HEIGHT_SHARE = 0.032f;
    static final float EXPANDED_BOTTOM_HEIGHT_SHARE = 0.035f;

    /** Maximum share of available right-half height the big clock block may fill. */
    static final float CLOCK_MAX_HEIGHT_FILL = 0.84f;

    /** Optical vertical centre share for the right-half big clock (slightly above geometric mid). */
    static final float CLOCK_VERTICAL_BIAS = 0.46f;

    /** Whether the current display dimensions represent a tablet in landscape orientation. */
    public static boolean isPadLandscape(int screenW, int screenH, float density) {
        if (screenW <= 0 || screenH <= 0 || !Float.isFinite(density) || density <= 0f) {
            return false;
        }
        if (screenW <= screenH) return false;
        if ((float) screenW / (float) screenH < MIN_LANDSCAPE_ASPECT) return false;
        float shortSideDp = Math.min(screenW, screenH) / density;
        return shortSideDp >= MIN_TABLET_SW_DP;
    }

    /** Horizontal centre of the right half, in pixels. */
    public static float rightCenterX(int screenW) {
        return clockCenterX(screenW, false);
    }

    /** Horizontal centre of the clock/notifications half, in pixels. */
    public static float clockCenterX(int screenW, boolean lyricsOnRight) {
        if (screenW <= 0) return Float.NaN;
        return lyricsOnRight ? screenW * 0.25f : screenW * 0.75f;
    }

    /** Clipping bounds [left, right] for the lyrics half in split mode. */
    public static float halfClipLeft(int viewWidth, boolean lyricsOnRight) {
        return lyricsOnRight ? viewWidth * 0.5f : 0f;
    }

    public static float halfClipRight(int viewWidth, boolean lyricsOnRight) {
        return lyricsOnRight ? viewWidth : viewWidth * 0.5f;
    }

    /** Maximum width allowed for the right-half big clock so it clears both divider and bezel. */
    public static float rightMaxWidth(int screenW, float density) {
        if (screenW <= 0 || !Float.isFinite(density) || density <= 0f) return 1f;
        float halfW = screenW * 0.5f;
        float margins = (INNER_GUTTER_DP + OUTER_MARGIN_DP) * density;
        return Math.max(1f, halfW - margins);
    }

    /**
     * Left-half lyric column horizontal geometry: writes {@code out[0] = leftPx},
     * {@code out[1] = widthPx}.
     */
    public static boolean leftColumn(int viewWidth, float sideDp, float density, float textPx,
                                     float[] out) {
        return lyricsColumn(viewWidth, sideDp, density, textPx, false, out);
    }

    /**
     * Split-screen lyric column horizontal geometry: writes {@code out[0] = leftPx},
     * {@code out[1] = widthPx}, placing lyrics strictly on the left or right half.
     */
    public static boolean lyricsColumn(int viewWidth, float sideDp, float density, float textPx,
                                       boolean lyricsOnRight, float[] out) {
        if (out == null || out.length < 2 || viewWidth <= 0
                || !Float.isFinite(density) || density <= 0f
                || !Float.isFinite(textPx) || textPx <= 0f) {
            return false;
        }
        float halfW = viewWidth * 0.5f;
        float minColW = Math.min(halfW, Math.max(120f * density, 4f * textPx));
        float wantOuter = Math.max(Float.isFinite(sideDp) ? sideDp : 0f, OUTER_MARGIN_DP) * density;
        float outer = Math.min(wantOuter, Math.max(0f, (halfW - minColW) * 0.6f));
        float inner = Math.min(INNER_GUTTER_DP * density, Math.max(0f, halfW - outer - minColW));
        float colW = Math.max(1f, halfW - outer - inner);
        out[0] = lyricsOnRight ? halfW + inner : outer;
        out[1] = colW;
        return true;
    }

    /**
     * Horizontal translationX needed to centre lock screen notifications on the clock half
     * without crossing into the pure-lyrics half or clipping past the outer edge.
     */
    public static float notificationShiftX(int screenW, float density, float contentLeft0,
                                           float contentWidth, boolean lyricsOnRight) {
        if (screenW <= 0 || !Float.isFinite(density) || density <= 0f
                || !Float.isFinite(contentLeft0) || !Float.isFinite(contentWidth)
                || contentWidth <= 0f) {
            return 0f;
        }
        float targetCx = clockCenterX(screenW, lyricsOnRight);
        float wantLeft = targetCx - contentWidth * 0.5f;
        float screenPad = 16f * density;
        float minLeft = screenPad;
        float maxLeft = Math.max(minLeft, screenW - screenPad - contentWidth);

        float halfW = screenW * 0.5f;
        if (contentWidth <= halfW - 24f * density) {
            float halfStart = lyricsOnRight ? 0f : halfW;
            float halfEnd = lyricsOnRight ? halfW : screenW;
            float innerPad = 8f * density;
            float halfMin = lyricsOnRight ? halfStart + screenPad : halfStart + innerPad;
            float halfMax = lyricsOnRight ? halfEnd - innerPad - contentWidth
                    : halfEnd - screenPad - contentWidth;
            if (halfMax >= halfMin) {
                minLeft = halfMin;
                maxLeft = halfMax;
            }
        }
        wantLeft = Math.max(minLeft, Math.min(maxLeft, wantLeft));
        return wantLeft - contentLeft0;
    }

    /**
     * Vertical screen-space bounds for the left-half content band (lyrics or square cover):
     * writes {@code out[0] = topPx}, {@code out[1] = bottomPx}.
     *
     * @param leftFloorY top of any card/island overlapping the left half, or NaN if unobstructed
     */
    public static boolean leftBandBounds(int screenH, float density, float safeTop,
                                         float safeBottom, float leftFloorY, float[] out) {
        if (out == null || out.length < 2 || screenH <= 0
                || !Float.isFinite(density) || density <= 0f) {
            return false;
        }
        float sTop = Float.isFinite(safeTop) ? Math.max(0f, safeTop) : 0f;
        float sBot = Float.isFinite(safeBottom) ? Math.max(0f, safeBottom) : 0f;
        float top = Math.max(sTop + VERTICAL_MARGIN_DP * density, screenH * EDGE_HEIGHT_SHARE);
        float defaultBottom = screenH
                - Math.max(sBot + VERTICAL_MARGIN_DP * density, screenH * EDGE_HEIGHT_SHARE);
        float bottom = defaultBottom;
        if (Float.isFinite(leftFloorY) && leftFloorY > top + 96f * density) {
            bottom = Math.min(defaultBottom, leftFloorY);
        }
        if (bottom <= top) return false;
        out[0] = top;
        out[1] = bottom;
        return true;
    }

    /**
     * Expanded vertical screen-space bounds for Pad landscape lyrics, independent of clock and
     * notification boundaries, keeping comfortable breathing room from top/bottom display edges
     * (paired with LyricView's soft 26dp edge fade). Writes {@code out[0] = topPx},
     * {@code out[1] = bottomPx}.
     */
    public static boolean expandedLyricsBandBounds(int screenH, float density, float safeTop,
                                                   float safeBottom, float[] out) {
        if (out == null || out.length < 2 || screenH <= 0
                || !Float.isFinite(density) || density <= 0f) {
            return false;
        }
        float sTop = Float.isFinite(safeTop) ? Math.max(0f, safeTop) : 0f;
        float sBot = Float.isFinite(safeBottom) ? Math.max(0f, safeBottom) : 0f;
        float top = Math.max(sTop + EXPANDED_TOP_MARGIN_DP * density,
                screenH * EXPANDED_TOP_HEIGHT_SHARE);
        float bottom = screenH - Math.max(sBot + EXPANDED_BOTTOM_MARGIN_DP * density,
                screenH * EXPANDED_BOTTOM_HEIGHT_SHARE);
        if (bottom <= top) return false;
        out[0] = top;
        out[1] = bottom;
        return true;
    }

    /**
     * Places the big clock in the right half, keeping its full OEM size whenever it fits and
     * scaling down only if needed to clear the half-screen width or vertical bounds.
     *
     * Writes {@code out[0] = clockTop}, {@code out[1] = clockUnit}, {@code out[2] = blockTop}.
     */
    public static boolean placeRightClock(int screenW, int screenH, float density,
                                          float safeTop, float safeBottom, float rightFloorY,
                                          float oemUnit, float boxW, float boxH, float fullUnit,
                                          float headerH, float footerH, float[] out) {
        if (out == null || out.length < 3 || screenW <= 0 || screenH <= 0
                || !Float.isFinite(density) || density <= 0f
                || !Float.isFinite(oemUnit) || oemUnit <= 0f
                || !Float.isFinite(boxW) || boxW <= 0f
                || !Float.isFinite(boxH) || boxH <= 0f) {
            return false;
        }
        float sTop = Float.isFinite(safeTop) ? Math.max(0f, safeTop) : 0f;
        float sBot = Float.isFinite(safeBottom) ? Math.max(0f, safeBottom) : 0f;
        float topBound = Math.max(sTop + CLOCK_VERTICAL_MARGIN_DP * density,
                screenH * EDGE_HEIGHT_SHARE);
        float defaultBottom = screenH
                - Math.max(sBot + CLOCK_VERTICAL_MARGIN_DP * density, screenH * EDGE_HEIGHT_SHARE);
        float bottomBound = defaultBottom;
        if (Float.isFinite(rightFloorY) && rightFloorY > topBound + 96f * density) {
            bottomBound = Math.min(defaultBottom, rightFloorY - CLOCK_FLOOR_GAP_DP * density);
        }
        float availH = bottomBound - topBound;
        if (availH <= 1f) return false;

        float hHead = Float.isFinite(headerH) ? Math.max(0f, headerH) : 0f;
        float hFoot = Float.isFinite(footerH) ? Math.max(0f, footerH) : 0f;
        float hRatio = boxH / oemUnit;
        float wRatio = boxW / oemUnit;

        // Start from the full big-clock unit so the right half displays a true big clock rather
        // than the phone's collapsed small clock.
        float unit = Float.isFinite(fullUnit) && fullUnit > oemUnit ? fullUnit : oemUnit;

        float maxW = rightMaxWidth(screenW, density);
        if (wRatio > 0f && unit * wRatio > maxW) {
            unit = maxW / wRatio;
        }

        float maxInkH = Math.max(48f * density, availH * CLOCK_MAX_HEIGHT_FILL - hHead - hFoot);
        if (hRatio > 0f && unit * hRatio > maxInkH) {
            unit = maxInkH / hRatio;
        }

        float minUnit = Math.min(oemUnit, 36f * density);
        if (unit < minUnit) unit = minUnit;

        float totalH = hHead + unit * hRatio + hFoot;
        float blockTop = topBound + Math.max(0f, (availH - totalH) * CLOCK_VERTICAL_BIAS);
        float clockTop = blockTop + hHead;

        out[0] = clockTop;
        out[1] = unit;
        out[2] = blockTop;
        return true;
    }

    /** Whether a horizontal span [left, right] intersects the left half [0, screenW / 2). */
    public static boolean overlapsLeftHalf(int left, int right, int screenW) {
        return screenW > 0 && right > left && left < screenW * 0.5f;
    }

    /** Whether a horizontal span [left, right] intersects the right half (screenW / 2, screenW]. */
    public static boolean overlapsRightHalf(int left, int right, int screenW) {
        return screenW > 0 && right > left && right > screenW * 0.5f;
    }

    /**
     * Computes [left, top, width, height] in canvas pixels for the sharp cover inside a
     * (canvasW x canvasH) wallpaper texture that Android CENTER_CROP-displays on (viewportW x viewportH).
     */
    public static boolean coverBandRect(int srcW, int srcH, int canvasW, int canvasH,
                                        int viewportW, int viewportH, float bias, float[] out) {
        if (out == null || out.length < 4 || srcW <= 0 || srcH <= 0
                || canvasW <= 0 || canvasH <= 0 || viewportW <= 0 || viewportH <= 0) {
            return false;
        }
        float b = Float.isFinite(bias) ? Math.max(0f, Math.min(1f, bias)) : 0.5f;
        float k = Math.max(viewportW / (float) canvasW, viewportH / (float) canvasH);
        float visW = Math.min((float) canvasW, viewportW / k);
        float visH = Math.min((float) canvasH, viewportH / k);
        float fit = Math.min(visW / (float) srcW, visH / (float) srcH);
        float bandW = Math.max(1f, srcW * fit);
        float bandH = Math.max(1f, srcH * fit);
        out[0] = (canvasW - visW) * 0.5f + (visW - bandW) * 0.5f;
        out[1] = (canvasH - visH) * 0.5f + (visH - bandH) * b;
        out[2] = bandW;
        out[3] = bandH;
        return true;
    }
}
