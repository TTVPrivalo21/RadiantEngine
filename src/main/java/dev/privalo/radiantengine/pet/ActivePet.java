package dev.privalo.radiantengine.pet;

import dev.privalo.radiantengine.animation.runtime.LoopAnimator;
import dev.privalo.radiantengine.model.ActiveRig;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.TextDisplay;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;

/**
 * A summoned pet: its rig, anchor and movement state.
 */
public final class ActivePet {

    private final UUID owner;
    private final PetDefinition definition;
    final ActiveRig rig;
    final Entity anchor;
    final LoopAnimator animator = new LoopAnimator(0.2);
    /** Recent owner positions; the pet walks along them so it goes around corners instead of through walls. */
    final Deque<double[]> trail = new ArrayDeque<>();
    final float scale;
    double x;
    double y;
    double z;
    float yaw;
    /** Current horizontal speed (blocks / tick), eased towards the desired speed to avoid jerky starts and stops. */
    double speed;
    double verticalSpeed;
    long ticks;
    int ownerJumpTicks;
    int climbTicks;
    int stuckTicks;
    double lastOwnerY = Double.NaN;
    boolean moving;
    boolean running;
    boolean stay;
    Location stayLocation;
    TextDisplay nameDisplay;
    String nameText;

    ActivePet(UUID owner, PetDefinition definition, ActiveRig rig, Entity anchor, float scale) {
        this.owner = owner;
        this.definition = definition;
        this.rig = rig;
        this.anchor = anchor;
        this.scale = scale;
        this.x = anchor.getLocation().getX();
        this.y = anchor.getLocation().getY();
        this.z = anchor.getLocation().getZ();
        this.yaw = anchor.getLocation().getYaw();
    }

    public UUID getOwner() {
        return owner;
    }

    public PetDefinition getDefinition() {
        return definition;
    }

    public ActiveRig getRig() {
        return rig;
    }

    public Entity getAnchor() {
        return anchor;
    }

    /** Current looping animation (idle, walk, run, jump, fly...). */
    public String getCurrentAnimation() {
        return animator.getCurrent();
    }

    /** True while the pet stays in place instead of following its owner. */
    public boolean isStaying() {
        return stay;
    }

    public float getScale() {
        return scale;
    }

    public boolean isValid() {
        return anchor.isValid() && rig != null;
    }
}
