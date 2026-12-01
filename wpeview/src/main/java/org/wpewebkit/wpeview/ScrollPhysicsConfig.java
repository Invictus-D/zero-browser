package org.wpewebkit.wpeview;

/**
 * Centralized scroll physics and touch prediction constants for 120Hz displays.
 */
public final class ScrollPhysicsConfig {
    private ScrollPhysicsConfig() {}

    /** Disable Android's default EdgeEffect stretch/glow in favor of compositor overscroll. */
    public static final boolean DISABLE_ANDROID_EDGE_EFFECT = true;

    /**
     * Subtle forward touch prediction window (ms) for 120Hz single-finger panning (0 = disabled).
     */
    public static final float TOUCH_PREDICTION_MS = 3.5f;

    /** Maximum prediction clamp in logical pixels per frame to avoid overshoot on sudden direction reversals. */
    public static final float MAX_PREDICTION_OFFSET_DP = 6.0f;
}
