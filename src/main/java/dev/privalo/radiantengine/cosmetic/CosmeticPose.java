package dev.privalo.radiantengine.cosmetic;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.entity.Pose;

import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Posture of the player and how a cosmetic is adjusted for it.
 *
 * <p>The tilt is applied around a pivot height (e.g. the neck for back cosmetics while sneaking), so the model keeps
 * touching the body instead of swinging around the feet. {@code tilt} grows forward; for horizontal poses the look
 * pitch is added when {@code follow-pitch} is enabled.</p>
 */
public enum CosmeticPose {
    STANDING,
    SNEAKING,
    SWIMMING,
    GLIDING,
    RIDING,
    SLEEPING;

    public static CosmeticPose of(Player player) {
        if (player.isSleeping()) {
            return SLEEPING;
        }
        if (player.isGliding()) {
            return GLIDING;
        }
        if (player.isSwimming() || player.getPose() == Pose.SWIMMING) {
            return SWIMMING;
        }
        if (player.isInsideVehicle()) {
            return RIDING;
        }
        if (player.isSneaking() && !player.isFlying()) {
            return SNEAKING;
        }
        return STANDING;
    }

    public boolean isHorizontal() {
        return this == SWIMMING || this == GLIDING;
    }

    static CosmeticPose parse(String s) {
        if (s == null) {
            return null;
        }
        String key = s.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        if (key.equals("FALL_FLYING") || key.equals("ELYTRA")) {
            return GLIDING;
        }
        if (key.equals("CROUCHING")) {
            return SNEAKING;
        }
        try {
            return valueOf(key);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Adjustment of a cosmetic for one pose.
     *
     * @param tilt        forward tilt in degrees
     * @param pivot       height (blocks above the cosmetic origin) the tilt rotates around
     * @param drop        vertical offset of the whole cosmetic (e.g. the body is lower while sneaking)
     * @param right       extra offset to the right
     * @param up          extra offset up
     * @param forward     extra offset forward
     * @param followPitch add the look pitch to the tilt (horizontal poses)
     * @param hide        hide the cosmetic in this pose
     * @param hideOwner   hide it only from its owner in this pose (first person camera)
     */
    public record Adjust(double tilt, double pivot, double drop, double right, double up, double forward,
                         boolean followPitch, boolean hide, boolean hideOwner) {

        public static final Adjust NONE = new Adjust(0, 0, 0, 0, 0, 0, false, false, false);

        Adjust override(ConfigurationSection s) {
            if (s == null) {
                return this;
            }
            List<Double> offset = s.getDoubleList("offset");
            return new Adjust(
                    s.getDouble("tilt", tilt),
                    s.getDouble("pivot", pivot),
                    s.getDouble("drop", drop),
                    offset.size() > 0 ? offset.get(0) : right,
                    offset.size() > 1 ? offset.get(1) : up,
                    offset.size() > 2 ? offset.get(2) : forward,
                    s.getBoolean("follow-pitch", followPitch),
                    s.getBoolean("hide", hide),
                    s.getBoolean("hide-owner", hideOwner));
        }
    }

    /** Built-in adjustments matching the vanilla player model postures. */
    public static Map<CosmeticPose, Adjust> defaults(CosmeticDefinition.Anchor anchor) {
        Map<CosmeticPose, Adjust> map = new EnumMap<>(CosmeticPose.class);
        for (CosmeticPose pose : values()) {
            map.put(pose, Adjust.NONE);
        }
        switch (anchor) {
            case BACK -> {
                // vanilla sneaking: body leans ~28.6 degrees around the neck and the model drops 0.2 blocks
                map.put(SNEAKING, new Adjust(28.6, 1.2, -0.2, 0, 0, 0, false, false, false));
                // swimming / elytra: the body lies down, the back faces up; hidden from the owner (camera)
                map.put(SWIMMING, new Adjust(90, 1.0, -0.7, 0, 0, 0, true, false, true));
                map.put(GLIDING, new Adjust(90, 1.0, -0.7, 0, 0, 0, true, false, true));
                map.put(SLEEPING, new Adjust(0, 0, 0, 0, 0, 0, false, true, true));
            }
            case HEAD -> {
                // the origin is at eye level, which already follows every pose; lying poses rotate the hat forward
                map.put(SWIMMING, new Adjust(90, 0, 0, 0, 0, 0, true, false, true));
                map.put(GLIDING, new Adjust(90, 0, 0, 0, 0, 0, true, false, true));
                map.put(SLEEPING, new Adjust(0, 0, 0, 0, 0, 0, false, true, true));
            }
            case ORBIT -> {
                map.put(SWIMMING, new Adjust(0, 0, -0.6, 0, 0, 0, false, false, false));
                map.put(GLIDING, new Adjust(0, 0, -0.6, 0, 0, 0, false, false, false));
                map.put(SLEEPING, new Adjust(0, 0, 0, 0, 0, 0, false, true, true));
            }
        }
        return map;
    }

    /** Defaults for the anchor, overridden by the {@code poses:} section of the cosmetic (may be null). */
    public static Map<CosmeticPose, Adjust> load(CosmeticDefinition.Anchor anchor, ConfigurationSection poses) {
        Map<CosmeticPose, Adjust> map = defaults(anchor);
        if (poses != null) {
            for (String key : poses.getKeys(false)) {
                CosmeticPose pose = parse(key);
                if (pose != null) {
                    map.put(pose, map.get(pose).override(poses.getConfigurationSection(key)));
                }
            }
        }
        return map;
    }
}
