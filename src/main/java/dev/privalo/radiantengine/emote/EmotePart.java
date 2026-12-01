package dev.privalo.radiantengine.emote;

import java.util.Locale;

/**
 * Animatable parts of the humanoid emote rig. Coordinates are in blocks in the rig frame: +X is the player's left,
 * +Y is up and +Z is forward; the origin is between the feet.
 *
 * <p>Rotation convention used in emotes.yml ({@code rot: [x, y, z]} in degrees):</p>
 * <ul>
 *   <li>{@code x}: forward / backward. Arms and legs: negative raises the limb forward (-90 = horizontal, -180 = up).
 *       Body and head: positive leans forward / looks down.</li>
 *   <li>{@code y}: horizontal turn. Arms and legs: positive turns the limb towards the center of the body.
 *       Body and head: positive turns to the player's left.</li>
 *   <li>{@code z}: side tilt. Arms and legs: positive opens the limb outwards. Body and head: positive leans to the
 *       player's right.</li>
 * </ul>
 */
public enum EmotePart {
    ROOT(null, 0, 0, 0, 0),
    BODY(ROOT, 0, 0.75, 0, 0),
    HEAD(BODY, 0, 0.75, 0, 0),
    RIGHT_ARM(BODY, -1, 0.625, 0, -1),
    LEFT_ARM(BODY, 1, 0.625, 0, 1),
    RIGHT_LEG(ROOT, -0.125, 0.75, 0, -1),
    LEFT_LEG(ROOT, 0.125, 0.75, 0, 1);

    private final EmotePart parent;
    private final double pivotX;
    private final double pivotY;
    private final double pivotZ;
    private final int side;

    /**
     * @param pivotX x of the pivot relative to the parent pivot; for arms {@code -1 / 1} means "arm offset" (depends on
     *               classic / slim arms)
     * @param side   -1 right limb, 1 left limb, 0 center part (used to mirror y / z)
     */
    EmotePart(EmotePart parent, double pivotX, double pivotY, double pivotZ, int side) {
        this.parent = parent;
        this.pivotX = pivotX;
        this.pivotY = pivotY;
        this.pivotZ = pivotZ;
        this.side = side;
    }

    public EmotePart parent() {
        return parent;
    }

    public double pivotX(double armOffset) {
        return isArm() ? pivotX * armOffset : pivotX;
    }

    public double pivotY() {
        return pivotY;
    }

    public double pivotZ() {
        return pivotZ;
    }

    /** -1 right limb, 1 left limb, 0 center. */
    public int side() {
        return side;
    }

    public boolean isArm() {
        return this == RIGHT_ARM || this == LEFT_ARM;
    }

    public boolean isLimb() {
        return side != 0;
    }

    /** Accepts names such as {@code right_arm}, {@code right-arm}, {@code rightarm}. */
    public static EmotePart parse(String name) {
        if (name == null) {
            return null;
        }
        String key = name.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        for (EmotePart part : values()) {
            if (part.name().equals(key) || part.name().replace("_", "").equals(key.replace("_", ""))) {
                return part;
            }
        }
        return null;
    }
}
