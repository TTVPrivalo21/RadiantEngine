package dev.privalo.radiantengine.emote;

import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.EnumMap;
import java.util.Map;

/**
 * Forward kinematics of the humanoid emote rig.
 *
 * <p>Every part is a joint: a position (the real articulation: hips for the torso and legs, shoulders for the arms,
 * neck for the head) and a world rotation. Children inherit the parent rotation, so an arm follows the torso when it
 * bows. Positions are in blocks relative to the player's feet, in world axes (the player yaw is already applied).</p>
 *
 * <p>The display entities are then given an explicit translation (the joint), left rotation (the joint rotation) and
 * scale, never a raw matrix: a matrix with equal scale on several axes has no unique decomposition, and the client
 * would interpolate a different left / right rotation pair on every update, twisting and detaching the limbs.</p>
 */
public final class HumanoidPose {

    /** Distance from the body center to the arm center: classic (4 px) and slim (3 px) arms. */
    public static final float ARM_OFFSET_CLASSIC = 0.375f;
    public static final float ARM_OFFSET_SLIM = 0.34375f;

    /** Joint of one part: articulation position and world rotation. */
    public record Joint(Vector3f position, Quaternionf rotation) {

        /** Position of a point given in the part's local frame (blocks, before the rig scale). */
        public Vector3f point(float x, float y, float z, float scale) {
            return rotation.transform(new Vector3f(x, y, z).mul(scale), new Vector3f()).add(position);
        }
    }

    private HumanoidPose() {
    }

    /**
     * @param time      animation time in ticks
     * @param yaw       Minecraft yaw of the rig (degrees)
     * @param scale     rig scale
     * @param slim      slim (Alex) arms
     * @param lookYaw   extra head yaw relative to the body (degrees, Minecraft direction: positive = clockwise)
     * @param lookPitch extra head pitch (degrees, positive = down)
     */
    public static Map<EmotePart, Joint> compute(EmoteDefinition def, double time, float yaw, float scale, boolean slim,
                                                float lookYaw, float lookPitch) {
        float armOffset = slim ? ARM_OFFSET_SLIM : ARM_OFFSET_CLASSIC;
        Map<EmotePart, Joint> out = new EnumMap<>(EmotePart.class);
        // EmotePart is declared parents first (root, body, head, arms, legs)
        for (EmotePart part : EmotePart.values()) {
            EmoteDefinition.Pose p = def.sample(part, time);
            Vector3f position;
            Quaternionf rotation;
            if (part.parent() == null) {
                // Minecraft yaw grows clockwise; the rig faces +Z at yaw 0
                rotation = new Quaternionf().rotationY((float) Math.toRadians(-yaw));
                position = rotation.transform(new Vector3f((float) p.px(), (float) p.py(), (float) p.pz()).mul(scale), new Vector3f());
            } else {
                Joint parent = out.get(part.parent());
                position = parent.point((float) (part.pivotX(armOffset) + p.px()), (float) (part.pivotY() + p.py()),
                        (float) (part.pivotZ() + p.pz()), scale);
                rotation = new Quaternionf(parent.rotation());
            }
            if (part == EmotePart.HEAD) {
                rotation.rotateY((float) Math.toRadians(-lookYaw)).rotateX((float) Math.toRadians(lookPitch));
            }
            // limbs mirror y (towards the body) and z (outwards) so both sides use the same numbers
            double ax = p.rx();
            double ay = part.isLimb() ? (part.side() < 0 ? p.ry() : -p.ry()) : p.ry();
            double az = part.isLimb() ? p.rz() * part.side() : p.rz();
            rotation.rotateZ((float) Math.toRadians(az)).rotateY((float) Math.toRadians(ay)).rotateX((float) Math.toRadians(ax));
            out.put(part, new Joint(position, rotation));
        }
        return out;
    }
}
