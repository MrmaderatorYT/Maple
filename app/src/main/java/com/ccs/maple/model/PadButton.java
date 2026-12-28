package com.ccs.maple.model;

import org.json.JSONException;
import org.json.JSONObject;

/** A button drawn over the guest's screen. */
public final class PadButton {
    public static final int MIN_SIZE = 40;
    public static final int MAX_SIZE = 120;
    private static final int FAR = 10000;

    /** Text on the button; "" shows the name of the action. */
    public String label;
    /** See {@link InputAction}. */
    public String action;
    /**
     * Centre of the button in dp, measured from the left or top edge, or, when negative, from the
     * right or bottom one. Groups of buttons so keep their shape when the phone is turned.
     */
    public int x;
    public int y;
    /** Diameter in dp. */
    public int size;

    public PadButton(String label, String action, int x, int y, int size) {
        this.label = label;
        this.action = action;
        this.x = Math.max(-FAR, Math.min(FAR, x));
        this.y = Math.max(-FAR, Math.min(FAR, y));
        this.size = Math.max(MIN_SIZE, Math.min(MAX_SIZE, size));
    }

    /** Where a stored coordinate is on a screen {@code extent} dp long, fully visible. */
    public static int place(int stored, int extent, int size) {
        int c = stored < 0 ? extent + stored : stored;
        return Math.max(size / 2, Math.min(extent - size / 2, c));
    }

    /** The coordinate to store for a centre at {@code at}: relative to the nearer edge. */
    public static int store(int at, int extent) {
        return at < extent / 2 ? Math.max(0, at) : Math.min(-1, at - extent);
    }

    JSONObject toJson() throws JSONException {
        return new JSONObject().put("label", label).put("action", action).put("x", x).put("y", y)
                .put("size", size);
    }

    /** Returns null for an entry without a usable action. */
    static PadButton fromJson(JSONObject o) {
        if (o == null || InputAction.parse(o.optString("action")) == null) return null;
        return new PadButton(o.optString("label", ""), o.optString("action"), o.optInt("x", 60),
                o.optInt("y", 60), o.optInt("size", 56));
    }
}
