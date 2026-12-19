package com.ccs.maple.display;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.ccs.maple.model.VmConfig;

import org.junit.Test;

public class ViewportTest {
    private static final float EPS = 0.01f;

    /** A 1024x768 guest in a 1080x2000 portrait view. */
    private static Viewport portrait(String mode) {
        Viewport v = new Viewport();
        v.update(1024, 768, 1080, 2000, mode);
        return v;
    }

    private static float viewX(Viewport v, float gx) {
        return gx * v.scaleX() + v.offX();
    }

    private static float viewY(Viewport v, float gy) {
        return gy * v.scaleY() + v.offY();
    }

    @Test
    public void fitCentresThePictureAndKeepsItsShape() {
        Viewport v = portrait(VmConfig.SCALE_FIT);
        assertEquals(1080f / 1024f, v.scaleX(), EPS);
        assertEquals(v.scaleX(), v.scaleY(), EPS);
        assertEquals(0f, v.offX(), EPS);
        assertEquals((2000 - 768 * v.scaleY()) / 2f, v.offY(), EPS);
        assertFalse(v.zoomed());
    }

    @Test
    public void stretchFillsTheView() {
        Viewport v = portrait(VmConfig.SCALE_STRETCH);
        assertEquals(0f, viewX(v, 0), EPS);
        assertEquals(1080f, viewX(v, 1024), EPS);
        assertEquals(0f, viewY(v, 0), EPS);
        assertEquals(2000f, viewY(v, 768), EPS);
    }

    @Test
    public void integerModeUsesWholeMultiplesWithoutFiltering() {
        Viewport v = new Viewport();
        v.update(640, 480, 2000, 1080, VmConfig.SCALE_INTEGER);
        assertEquals(2f, v.scaleX(), EPS);
        assertFalse(v.smooth());
        // A picture larger than the view cannot use a whole multiple; it falls back to fit.
        v.update(1024, 768, 800, 600, VmConfig.SCALE_INTEGER);
        assertEquals(800f / 1024f, v.scaleX(), EPS);
    }

    @Test
    public void zoomKeepsThePointUnderTheFingersInPlace() {
        Viewport v = portrait(VmConfig.SCALE_FIT);
        float fx = 700;
        float fy = 1100;
        float gx = (fx - v.offX()) / v.scaleX();
        float gy = (fy - v.offY()) / v.scaleY();

        v.zoomAt(3f, fx, fy);

        assertTrue(v.zoomed());
        assertEquals(3f * 1080f / 1024f, v.scaleX(), EPS);
        assertEquals(fx, viewX(v, gx), 0.5f);
        assertEquals(fy, viewY(v, gy), 0.5f);
    }

    @Test
    public void zoomIsLimitedAndSnapsBackToTheFit() {
        Viewport v = portrait(VmConfig.SCALE_FIT);
        v.zoomAt(100f, 540, 1000);
        assertEquals(Viewport.MAX_ZOOM, v.zoom(), EPS);
        v.zoomAt(0.2f, 540, 1000);
        assertEquals(1f, v.zoom(), EPS);
        assertFalse(v.zoomed());
        assertEquals("back to the centred fit", 0f, v.offX(), EPS);
        v.zoomAt(1.01f, 540, 1000);
        assertEquals("a hair above 1 counts as not zoomed", 1f, v.zoom(), EPS);
    }

    @Test
    public void panningStopsAtTheEdgesOfThePicture() {
        Viewport v = portrait(VmConfig.SCALE_FIT);
        v.zoomAt(2f, 540, 1000);

        v.panBy(100000, 0);
        assertEquals("left edge of the guest at the left edge of the view", 0f, viewX(v, 0), EPS);
        v.panBy(-200000, 0);
        assertEquals("right edge at the right edge", 1080f, viewX(v, 1024), EPS);

        // Vertically the zoomed picture (1620 px) is still shorter than the view (2000 px):
        // it stays centred however hard it is pushed.
        float before = v.offY();
        v.panBy(0, 5000);
        assertEquals(before, v.offY(), EPS);
    }

    @Test
    public void unzoomedPictureCannotBeMoved() {
        Viewport v = portrait(VmConfig.SCALE_FIT);
        float x = v.offX();
        float y = v.offY();
        v.panBy(300, -400);
        assertEquals(x, v.offX(), EPS);
        assertEquals(y, v.offY(), EPS);
    }

    @Test
    public void revealBringsThePointerBackIntoView() {
        Viewport v = portrait(VmConfig.SCALE_FIT);
        v.zoomAt(4f, 0, 1000); // zoomed into the left part of the guest screen
        assertTrue("right edge is off screen", viewX(v, 1000) > 1080);

        v.reveal(1000, 384);

        float x = viewX(v, 1000);
        assertTrue("pointer inside the view with a margin: " + x, x > 100 && x < 1080 - 100);
        // A pointer that is comfortably visible does not move the picture.
        float off = v.offX();
        v.reveal((540 - v.offX()) / v.scaleX(), 384);
        assertEquals(off, v.offX(), EPS);
    }

    @Test
    public void rotationKeepsZoomButReclampsThePan() {
        Viewport v = portrait(VmConfig.SCALE_FIT);
        v.zoomAt(2f, 540, 1000);
        v.panBy(-100000, 0);
        v.update(1024, 768, 2000, 1080, VmConfig.SCALE_FIT);
        assertEquals(2f, v.zoom(), EPS);
        assertTrue("picture still covers the view horizontally",
                viewX(v, 0) <= EPS && viewX(v, 1024) >= 2000 - EPS);
    }

    @Test
    public void resetReturnsToThePlainFit() {
        Viewport v = portrait(VmConfig.SCALE_FIT);
        v.zoomAt(5f, 100, 100);
        v.reset();
        assertFalse(v.zoomed());
        assertEquals(1080f / 1024f, v.scaleX(), EPS);
        assertEquals(0f, v.offX(), EPS);
    }

    @Test
    public void twoFingersApartIsAPinchSideBySideIsADrag() {
        float slop = 24;
        // Fingers 300 px apart that spread to 420 px while the midpoint barely moves.
        assertEquals(Viewport.GESTURE_PINCH, Viewport.classify(300, 420, 10, slop));
        assertEquals(Viewport.GESTURE_PINCH, Viewport.classify(300, 180, 5, slop));
        // Both fingers slide 80 px; the distance between them wobbles a little.
        assertEquals(Viewport.GESTURE_DRAG, Viewport.classify(300, 310, 80, slop));
        // A long drag whose span drifts stays a drag: the travel dominates.
        assertEquals(Viewport.GESTURE_DRAG, Viewport.classify(300, 360, 200, slop));
        // Too little of anything yet.
        assertEquals(Viewport.GESTURE_UNDECIDED, Viewport.classify(300, 310, 12, slop));
        assertEquals(Viewport.GESTURE_UNDECIDED, Viewport.classify(300, 330, 30, slop));
    }
}
