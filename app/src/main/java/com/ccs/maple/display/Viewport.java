package com.ccs.maple.display;

import com.ccs.maple.model.VmConfig;

/**
 * Where the guest screen sits inside the view: the scaling mode gives a base fit, and the user
 * can zoom into it and move around. A view point is {@code guest * scale + offset}.
 *
 * <p>Kept free of Android classes so that the arithmetic can be tested on its own. Methods are
 * synchronized because gestures arrive on the UI thread while frames are drawn on another.
 */
final class Viewport {
    static final float MAX_ZOOM = 8f;
    /** How close to the edge (as a share of the view) the pointer may get before panning. */
    private static final float FOLLOW_MARGIN = 0.12f;

    private int gw = 1;
    private int gh = 1;
    private int vw = 1;
    private int vh = 1;
    private String scaling = VmConfig.SCALE_FIT;
    private float zoom = 1f;
    private float panX;
    private float panY;

    private float scaleX = 1f;
    private float scaleY = 1f;
    private float offX;
    private float offY;
    private boolean smooth = true;

    synchronized float scaleX() {
        return scaleX;
    }

    synchronized float scaleY() {
        return scaleY;
    }

    synchronized float offX() {
        return offX;
    }

    synchronized float offY() {
        return offY;
    }

    /** Whether the picture should be filtered (off for pixel-exact integer scaling). */
    synchronized boolean smooth() {
        return smooth;
    }

    synchronized float zoom() {
        return zoom;
    }

    synchronized boolean zoomed() {
        return zoom > 1.001f;
    }

    /** Tells the viewport the current guest and view sizes and scaling mode. */
    synchronized void update(int guestW, int guestH, int viewW, int viewH, String mode) {
        gw = Math.max(1, guestW);
        gh = Math.max(1, guestH);
        vw = Math.max(1, viewW);
        vh = Math.max(1, viewH);
        scaling = mode;
        recompute();
    }

    synchronized void reset() {
        zoom = 1f;
        panX = 0;
        panY = 0;
        recompute();
    }

    /** Sets the zoom so that the guest point under view point (fx, fy) stays where it is. */
    synchronized void zoomAt(float newZoom, float fx, float fy) {
        float gx = (fx - offX) / scaleX;
        float gy = (fy - offY) / scaleY;
        zoom = Math.max(1f, Math.min(MAX_ZOOM, newZoom));
        if (zoom < 1.02f) zoom = 1f; // snap back to the plain fit
        recompute();
        // After the rescale the anchor has moved; shift the picture to put it back.
        panX += fx - (gx * scaleX + offX);
        panY += fy - (gy * scaleY + offY);
        recompute();
    }

    synchronized void panBy(float dx, float dy) {
        panX += dx;
        panY += dy;
        recompute();
    }

    /** Pans just enough to keep guest point (gx, gy) away from the edges of the view. */
    synchronized void reveal(float gx, float gy) {
        if (zoom <= 1.001f) return;
        float x = gx * scaleX + offX;
        float y = gy * scaleY + offY;
        float mx = vw * FOLLOW_MARGIN;
        float my = vh * FOLLOW_MARGIN;
        if (x < mx) panX += mx - x;
        else if (x > vw - mx) panX -= x - (vw - mx);
        if (y < my) panY += my - y;
        else if (y > vh - my) panY -= y - (vh - my);
        recompute();
    }

    private void recompute() {
        float sx;
        float sy;
        smooth = true;
        if (VmConfig.SCALE_STRETCH.equals(scaling)) {
            sx = vw / (float) gw;
            sy = vh / (float) gh;
        } else {
            float fit = Math.min(vw / (float) gw, vh / (float) gh);
            if (VmConfig.SCALE_INTEGER.equals(scaling) && fit >= 1f) {
                fit = (float) Math.floor(fit);
                smooth = false;
            }
            sx = fit;
            sy = fit;
        }
        scaleX = sx * zoom;
        scaleY = sy * zoom;
        // The picture may only be moved as far as it overflows the view; a picture smaller
        // than the view stays centred.
        float overX = Math.max(0, gw * scaleX - vw) / 2f;
        float overY = Math.max(0, gh * scaleY - vh) / 2f;
        panX = Math.max(-overX, Math.min(overX, panX));
        panY = Math.max(-overY, Math.min(overY, panY));
        offX = (vw - gw * scaleX) / 2f + panX;
        offY = (vh - gh * scaleY) / 2f + panY;
    }

    // ------------------------------------------------------------------ two-finger gestures

    static final int GESTURE_UNDECIDED = 0;
    static final int GESTURE_PINCH = 1;
    static final int GESTURE_DRAG = 2;

    /**
     * Decides what two fingers are doing: moving apart or together is a pinch, moving side by
     * side is a drag. Small wobbles of either kind stay undecided.
     *
     * @param startSpan distance between the fingers when the second one came down
     * @param span      distance now
     * @param travel    how far the midpoint has moved
     * @param slop      the platform's touch slop in pixels
     */
    static int classify(float startSpan, float span, float travel, float slop) {
        float change = Math.abs(span - startSpan);
        // A drag always changes the span a little; require clearly more than that.
        if (change > Math.max(slop * 2f, startSpan * 0.12f) && change > travel) {
            return GESTURE_PINCH;
        }
        if (travel > slop * 1.5f) return GESTURE_DRAG;
        return GESTURE_UNDECIDED;
    }
}
