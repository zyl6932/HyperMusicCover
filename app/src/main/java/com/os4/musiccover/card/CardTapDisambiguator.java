package com.os4.musiccover.card;

/**
 * Pure tap-vs-drag disambiguator for lockscreen media-card overlays (page button, title play/pause,
 * artwork toggle).
 *
 * Unlike window-root ACTION_DOWN swallowing, this lets ACTION_DOWN and sub-slop ACTION_MOVE flow
 * through untouched so horizontal swipes (such as media carousels) and vertical scrolls starting on
 * the artwork, title, or page button remain draggable. Only a stationary quick ACTION_UP claims the
 * gesture (and slow release over the hidden PAGE slot cancels the invisible underlying OEM button).
 */
public final class CardTapDisambiguator {

    public enum Target {
        NONE,
        PAGE,
        TITLE,
        ART
    }

    public enum Outcome {
        PASS,
        CONSUME_ACTION,
        CANCEL_NATIVE_ONLY
    }

    public static final class Result {
        public final Outcome outcome;
        public final Target target;

        Result(Outcome outcome, Target target) {
            this.outcome = outcome;
            this.target = target;
        }
    }

    private static final Result PASS_RESULT = new Result(Outcome.PASS, Target.NONE);

    private Target armed = Target.NONE;
    private float downX;
    private float downY;
    private long downAt;

    public void onDown(Target target, float x, float y, long uptimeMs) {
        if (target == null || target == Target.NONE) {
            armed = Target.NONE;
            return;
        }
        armed = target;
        downX = x;
        downY = y;
        downAt = uptimeMs;
    }

    public void onMove(float x, float y, int pointerCount, float touchSlop) {
        if (armed == Target.NONE) return;
        if (pointerCount > 1) {
            armed = Target.NONE;
            return;
        }
        double dist = Math.hypot(x - downX, y - downY);
        if (dist > touchSlop) {
            armed = Target.NONE;
        }
    }

    public void onPointerDown() {
        armed = Target.NONE;
    }

    public void disarm() {
        armed = Target.NONE;
    }

    public Target armedTarget() {
        return armed;
    }

    public Result onUp(float x, float y, float touchSlop, boolean stillInside,
                       long uptimeMs, long tapTimeoutMs) {
        Target t = armed;
        armed = Target.NONE;
        if (t == Target.NONE) return PASS_RESULT;
        if (Math.hypot(x - downX, y - downY) > touchSlop) return PASS_RESULT;
        if (stillInside && uptimeMs >= downAt && (uptimeMs - downAt) < tapTimeoutMs) {
            return new Result(Outcome.CONSUME_ACTION, t);
        }
        if (t == Target.PAGE && stillInside) {
            return new Result(Outcome.CANCEL_NATIVE_ONLY, t);
        }
        return PASS_RESULT;
    }
}
