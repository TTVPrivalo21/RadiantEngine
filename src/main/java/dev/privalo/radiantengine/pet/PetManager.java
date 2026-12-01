package dev.privalo.radiantengine.pet;

import dev.privalo.radiantengine.RadiantEngine;
import dev.privalo.radiantengine.access.AccessList;
import dev.privalo.radiantengine.blueprint.Hitbox;
import dev.privalo.radiantengine.blueprint.RigBlueprint;
import dev.privalo.radiantengine.gui.CollectionMenu;
import dev.privalo.radiantengine.model.ActiveRig;
import dev.privalo.radiantengine.model.SpawnPattern;
import dev.privalo.radiantengine.mount.MountProfile;
import dev.privalo.radiantengine.text.Lang;
import dev.privalo.radiantengine.util.EntityCompat;
import dev.privalo.radiantengine.util.MathUtil;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 3D pets. Definitions, direct per-user assignments, the equipped pet and the per-player preferences (custom name and
 * scale) live in pets.yml. Access: permission {@code radiantengine.pet.<id>} / {@code radiantengine.pet.*} or a
 * direct assignment.
 *
 * <p>Movement: pets walk along the trail of their owner (so they go around corners instead of through walls) with an
 * eased speed, adapt smoothly to the terrain (steps, slabs, ledges, low ceilings), fly or hover, and teleport next to
 * the owner when they get stuck or too far away. The anchor is teleported every tick and the display parts use the
 * native teleport / transformation interpolation, so the movement is smooth for every viewer.</p>
 */
public final class PetManager implements Listener, CollectionMenu.Source {

    /** Per-player settings stored in pets.yml. */
    private static final class Preferences {
        String name;
        double scale = 1.0;

        boolean isEmpty() {
            return name == null && Math.abs(scale - 1.0) < 1.0E-6;
        }
    }

    private static final int TRAIL_SIZE = 48;
    private static final double TRAIL_STEP = 0.35;

    private final RadiantEngine plugin;
    private final File file;
    private final Map<String, PetDefinition> definitions = new LinkedHashMap<>();
    private final AccessList access = new AccessList();
    private final Map<UUID, String> equipped = new LinkedHashMap<>();
    private final Map<UUID, Preferences> preferences = new LinkedHashMap<>();
    private final Map<UUID, ActivePet> active = new HashMap<>();
    private final Map<UUID, UUID> anchors = new HashMap<>();
    private final Map<UUID, Long> combatUntil = new HashMap<>();
    private long now;

    private PetDefinition.Defaults defaults;
    private boolean onlyDefined;
    private boolean persist;
    private double teleportDistance;
    private double stopDistance;
    private double stayMaxDistance;
    private double acceleration;
    private boolean followTrail;
    private boolean hideWhileDisguised;
    private boolean hideInCombat;
    private int combatTicks;
    private boolean showName;
    private double nameOffset;
    private int nameMaxLength;
    private double minPlayerScale;
    private double maxPlayerScale;
    private boolean rideInteract;
    private boolean allowPassengers;
    private int teleportTicks;
    private String animIdle;
    private String animWalk;
    private String animRun;
    private String animSprint;
    private String animJump;
    private String animFly;
    private String animOwnerAttack;
    private String animOwnerHurt;

    public PetManager(RadiantEngine plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "pets.yml");
    }

    // ------------------------------------------------------------------ lifecycle

    public void enable() {
        if (!file.isFile()) {
            plugin.saveResource("pets.yml", false);
        }
        reload();
        plugin.getRigManager().addPreTickHook(this::tick);
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    /** Re-reads config.yml pet settings and pets.yml, then respawns every pet. */
    public void reload() {
        FileConfiguration c = plugin.getConfig();
        defaults = new PetDefinition.Defaults(
                PetDefinition.Movement.parse(c.getString("pets.default-movement"), PetDefinition.Movement.WALK),
                c.getDouble("pets.speed", 0.24),
                c.getDouble("pets.sprint-speed", 0.42),
                c.getDouble("pets.follow-distance", 2.2),
                c.getDouble("pets.fly-height", 1.5),
                c.getDouble("pets.hover-height", 0.5),
                c.getBoolean("pets.ride.default-rideable", false));
        rideInteract = c.getBoolean("pets.ride.interact", true);
        allowPassengers = c.getBoolean("pets.ride.allow-passengers", true);
        onlyDefined = c.getBoolean("pets.only-defined", false);
        persist = c.getBoolean("pets.persist", true);
        teleportDistance = Math.max(4, c.getDouble("pets.teleport-distance", 24));
        stopDistance = Math.max(0.3, c.getDouble("pets.stop-distance", 1.2));
        stayMaxDistance = Math.max(8, c.getDouble("pets.stay-max-distance", 64));
        acceleration = Math.max(0.05, Math.min(1, c.getDouble("pets.acceleration", 0.25)));
        followTrail = c.getBoolean("pets.follow-trail", true);
        hideWhileDisguised = c.getBoolean("pets.hide-while-disguised", false);
        hideInCombat = c.getBoolean("pets.hide-in-combat", false);
        combatTicks = (int) Math.max(1, c.getDouble("pets.combat-seconds", 6) * 20);
        showName = c.getBoolean("pets.name-tag.enabled", true);
        nameOffset = c.getDouble("pets.name-tag.offset", 0.35);
        nameMaxLength = Math.max(1, c.getInt("pets.name-tag.max-length", 24));
        minPlayerScale = Math.max(0.1, c.getDouble("pets.player-scale.min", 0.5));
        maxPlayerScale = Math.max(minPlayerScale, c.getDouble("pets.player-scale.max", 2.0));
        teleportTicks = Math.max(1, Math.min(59, plugin.getSettings().teleportTicks));
        animIdle = c.getString("pets.animations.idle", "idle");
        animWalk = c.getString("pets.animations.walk", "walk");
        animRun = c.getString("pets.animations.run", "run");
        animSprint = c.getString("pets.animations.sprint", "sprint");
        animJump = c.getString("pets.animations.jump", "jump");
        animFly = c.getString("pets.animations.fly", "fly");
        animOwnerAttack = c.getString("pets.animations.owner-attack", "owner_attack");
        animOwnerHurt = c.getString("pets.animations.owner-hurt", "owner_hurt");

        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        definitions.clear();
        ConfigurationSection defs = yaml.getConfigurationSection("pets");
        if (defs != null) {
            for (String id : defs.getKeys(false)) {
                ConfigurationSection s = defs.getConfigurationSection(id);
                if (s != null) {
                    PetDefinition d = PetDefinition.fromSection(id, s, defaults);
                    definitions.put(d.id(), d);
                }
            }
        }
        access.load(yaml.getConfigurationSection("assignments"));
        equipped.clear();
        ConfigurationSection eq = yaml.getConfigurationSection("equipped");
        if (eq != null) {
            for (String key : eq.getKeys(false)) {
                UUID uuid = uuid(key);
                if (uuid != null) {
                    equipped.put(uuid, eq.getString(key, "").toLowerCase(Locale.ROOT));
                }
            }
        }
        preferences.clear();
        ConfigurationSection prefs = yaml.getConfigurationSection("preferences");
        if (prefs != null) {
            for (String key : prefs.getKeys(false)) {
                UUID uuid = uuid(key);
                ConfigurationSection s = prefs.getConfigurationSection(key);
                if (uuid != null && s != null) {
                    Preferences p = new Preferences();
                    p.name = s.getString("name");
                    p.scale = s.getDouble("scale", 1.0);
                    if (!p.isEmpty()) {
                        preferences.put(uuid, p);
                    }
                }
            }
        }
        respawnAll();
    }

    private static UUID uuid(String key) {
        try {
            return UUID.fromString(key);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public void respawnAll() {
        for (UUID owner : new ArrayList<>(active.keySet())) {
            despawn(owner);
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            restore(p);
        }
    }

    public void shutdown() {
        for (UUID owner : new ArrayList<>(active.keySet())) {
            despawn(owner);
        }
        combatUntil.clear();
    }

    private void save() {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        yaml.set("assignments", null);
        access.save(yaml.createSection("assignments"));
        yaml.set("equipped", null);
        ConfigurationSection eq = yaml.createSection("equipped");
        if (persist) {
            equipped.forEach((k, v) -> eq.set(k.toString(), v));
        }
        yaml.set("preferences", null);
        ConfigurationSection prefs = yaml.createSection("preferences");
        preferences.forEach((k, v) -> {
            if (!v.isEmpty()) {
                ConfigurationSection s = prefs.createSection(k.toString());
                s.set("name", v.name);
                if (Math.abs(v.scale - 1.0) > 1.0E-6) {
                    s.set("scale", v.scale);
                }
            }
        });
        try {
            yaml.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("No se pudo guardar pets.yml: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ access

    /** Pet definition for an id (defined in pets.yml, or implicit from a model when allowed). */
    public PetDefinition definition(String id) {
        if (id == null) {
            return null;
        }
        String key = id.toLowerCase(Locale.ROOT);
        PetDefinition d = definitions.get(key);
        if (d != null) {
            return d;
        }
        if (!onlyDefined && plugin.getRegistry().contains(key)) {
            return PetDefinition.implicit(key, defaults);
        }
        return null;
    }

    public boolean hasAccess(Player player, String id) {
        String key = id.toLowerCase(Locale.ROOT);
        return player.hasPermission("radiantengine.pet." + key) || player.hasPermission("radiantengine.pet.*")
                || access.has(player, key);
    }

    /** Pets the player can summon (defined pets first, then other models). */
    public List<String> available(Player player) {
        Set<String> ids = new LinkedHashSet<>(definitions.keySet());
        ids.addAll(access.grantedTo(player));
        if (!onlyDefined) {
            ids.addAll(plugin.getRegistry().all().keySet());
        }
        List<String> out = new ArrayList<>();
        for (String id : ids) {
            PetDefinition d = definition(id);
            if (d != null && plugin.getRegistry().contains(d.model()) && hasAccess(player, id)) {
                out.add(id);
            }
        }
        return out;
    }

    public Collection<String> definedIds() {
        return Collections.unmodifiableCollection(definitions.keySet());
    }

    public int assign(Collection<String> targets, String id) {
        int n = access.grant(targets, id);
        save();
        return n;
    }

    public int unassign(Collection<String> targets, String id) {
        int n = access.revoke(targets, id);
        save();
        for (Player p : Bukkit.getOnlinePlayers()) {
            String eq = equipped.get(p.getUniqueId());
            if (eq != null && eq.equals(id.toLowerCase(Locale.ROOT)) && !hasAccess(p, eq)) {
                dismiss(p);
            }
        }
        return n;
    }

    public Map<String, Set<String>> assignments() {
        return access.view();
    }

    // ------------------------------------------------------------------ summon / dismiss

    public enum Result {
        SUCCESS,
        UNKNOWN,
        NO_ACCESS,
        FAILED
    }

    public Result summon(Player player, String id) {
        PetDefinition def = definition(id);
        if (def == null || !plugin.getRegistry().contains(def.model())) {
            return Result.UNKNOWN;
        }
        if (!hasAccess(player, def.id())) {
            return Result.NO_ACCESS;
        }
        despawn(player.getUniqueId());
        equipped.put(player.getUniqueId(), def.id());
        save();
        return spawn(player, def) ? Result.SUCCESS : Result.FAILED;
    }

    public boolean dismiss(Player player) {
        boolean had = equipped.remove(player.getUniqueId()) != null;
        despawn(player.getUniqueId());
        if (had) {
            save();
        }
        return had;
    }

    public ActivePet getPet(Player player) {
        return active.get(player.getUniqueId());
    }

    public String getEquipped(Player player) {
        return equipped.get(player.getUniqueId());
    }

    // ------------------------------------------------------------------ preferences

    /**
     * Sets (or clears with null) the name shown over the player's pet.
     *
     * @param formatted allow MiniMessage tags (otherwise the text is shown literally)
     * @return the stored MiniMessage name, or null when cleared
     */
    public String setCustomName(Player player, String name, boolean formatted) {
        Preferences p = preferences.computeIfAbsent(player.getUniqueId(), k -> new Preferences());
        if (name == null || name.isBlank()) {
            p.name = null;
        } else {
            String text = name.trim();
            if (!formatted) {
                text = Lang.escape(text.length() > nameMaxLength ? text.substring(0, nameMaxLength) : text);
            } else if (plainLength(text) > nameMaxLength * 3) {
                text = text.substring(0, nameMaxLength * 3);
            }
            p.name = text;
        }
        cleanPreferences(player.getUniqueId());
        save();
        ActivePet pet = active.get(player.getUniqueId());
        if (pet != null) {
            updateName(pet, player);
        }
        return p.name;
    }

    private static int plainLength(String mini) {
        return mini.replaceAll("<[^>]*>", "").length();
    }

    public String getCustomName(Player player) {
        Preferences p = preferences.get(player.getUniqueId());
        return p == null ? null : p.name;
    }

    /** Sets the player's pet scale multiplier (clamped to pets.player-scale); respawns the pet. @return applied value */
    public double setPlayerScale(Player player, double scale) {
        double value = Math.max(minPlayerScale, Math.min(maxPlayerScale, scale));
        Preferences p = preferences.computeIfAbsent(player.getUniqueId(), k -> new Preferences());
        p.scale = value;
        cleanPreferences(player.getUniqueId());
        save();
        ActivePet pet = active.get(player.getUniqueId());
        if (pet != null) {
            boolean stay = pet.stay;
            Location stayAt = pet.stayLocation;
            despawn(player.getUniqueId());
            restore(player);
            ActivePet fresh = active.get(player.getUniqueId());
            if (fresh != null && stay) {
                fresh.stay = true;
                fresh.stayLocation = stayAt;
            }
        }
        return value;
    }

    public double getPlayerScale(Player player) {
        Preferences p = preferences.get(player.getUniqueId());
        return p == null ? 1.0 : p.scale;
    }

    public double getMinPlayerScale() {
        return minPlayerScale;
    }

    public double getMaxPlayerScale() {
        return maxPlayerScale;
    }

    private void cleanPreferences(UUID owner) {
        Preferences p = preferences.get(owner);
        if (p != null && p.isEmpty()) {
            preferences.remove(owner);
        }
    }

    /**
     * Makes the pet stay where it is (true) or follow its owner again (false).
     *
     * @return false when the player has no active pet
     */
    public boolean setStay(Player player, boolean stay) {
        ActivePet pet = active.get(player.getUniqueId());
        if (pet == null || !pet.isValid()) {
            return false;
        }
        pet.stay = stay;
        pet.stayLocation = stay ? new Location(pet.anchor.getWorld(), pet.x, pet.y, pet.z, pet.yaw, 0f) : null;
        pet.trail.clear();
        pet.speed = 0;
        return true;
    }

    // ------------------------------------------------------------------ riding

    public enum RideResult {
        SUCCESS,
        NO_PET,
        NOT_RIDEABLE,
        NO_ACCESS,
        NO_SEAT
    }

    private boolean isRidden(ActivePet pet) {
        return plugin.getMountManager().getDriver(pet.rig) != null;
    }

    /** mounts.yml profile used when this pet anchor is driven (null if the entity is not a pet). */
    public String mountProfileFor(Entity base) {
        UUID owner = base == null ? null : anchors.get(base.getUniqueId());
        ActivePet pet = owner == null ? null : active.get(owner);
        if (pet == null) {
            return null;
        }
        PetDefinition def = pet.getDefinition();
        return def.mountProfile() != null ? def.mountProfile() : def.model();
    }

    /** Mounts the owner on their summoned pet (it switches to vehicle mode until they get off). */
    public RideResult ride(Player player) {
        ActivePet pet = active.get(player.getUniqueId());
        if (pet == null || !pet.isValid()) {
            return RideResult.NO_PET;
        }
        PetDefinition def = pet.getDefinition();
        if (!def.rideable()) {
            return RideResult.NOT_RIDEABLE;
        }
        if (!hasAccess(player, def.id()) || !player.hasPermission("radiantengine.pet.ride")) {
            return RideResult.NO_ACCESS;
        }
        if (plugin.getMountManager().getRiddenEntity(player) == pet.rig.getOwner()) {
            return RideResult.SUCCESS;
        }
        pet.stay = false;
        pet.stayLocation = null;
        return plugin.getMountManager().mount(player, pet.rig, null, true) ? RideResult.SUCCESS : RideResult.NO_SEAT;
    }

    /** Summons the pet if needed and mounts the owner on it. */
    public RideResult ride(Player player, String id) {
        if (id != null && !id.equalsIgnoreCase(equipped.get(player.getUniqueId()))) {
            Result r = summon(player, id);
            if (r == Result.NO_ACCESS) {
                return RideResult.NO_ACCESS;
            }
            if (r != Result.SUCCESS) {
                return RideResult.NO_PET;
            }
        } else if (active.get(player.getUniqueId()) == null) {
            restore(player);
        }
        return ride(player);
    }

    /** Sends the localized result of a ride attempt. */
    public void sendRideResult(Player player, RideResult result) {
        String id = equipped.get(player.getUniqueId());
        switch (result) {
            case SUCCESS -> plugin.getLang().send(player, "pet-riding", "pet", id == null ? "-" : id);
            case NO_PET -> plugin.getLang().send(player, "pet-none");
            case NOT_RIDEABLE -> plugin.getLang().send(player, "pet-not-rideable", "pet", id == null ? "-" : id);
            case NO_ACCESS -> plugin.getLang().send(player, "pet-no-access", "pet", id == null ? "-" : id);
            case NO_SEAT -> plugin.getLang().send(player, "pet-no-seat", "pet", id == null ? "-" : id);
        }
    }

    private void animateRidden(ActivePet pet) {
        MountProfile.Mode mode = plugin.getMountManager().getMode(pet.rig.getOwner());
        boolean moving = plugin.getMountManager().isMoving(pet.rig.getOwner());
        ActiveRig rig = pet.rig;
        if (mode == MountProfile.Mode.FLYING) {
            pet.animator.setLoop(rig, animFly, moving ? animWalk : animIdle, animIdle);
        } else if (mode == MountProfile.Mode.SWIMMING) {
            pet.animator.setLoop(rig, "swim", animFly, moving ? animWalk : animIdle, animIdle);
        } else if (moving) {
            pet.animator.setLoop(rig, animWalk, animIdle);
        } else {
            pet.animator.setLoop(rig, animIdle);
        }
    }

    /** Right click on a pet: the owner rides it, other players take a passenger seat. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPetInteract(org.bukkit.event.player.PlayerInteractEntityEvent event) {
        if (event.getHand() != org.bukkit.inventory.EquipmentSlot.HAND) {
            return;
        }
        dev.privalo.radiantengine.model.RiggedEntity rigged = plugin.getRigManager().resolve(event.getRightClicked());
        if (rigged == null || !isPetBase(rigged.getBase())) {
            return;
        }
        event.setCancelled(true);
        Player player = event.getPlayer();
        UUID owner = anchors.get(rigged.getBase().getUniqueId());
        ActivePet pet = owner == null ? null : active.get(owner);
        if (pet == null) {
            return;
        }
        if (player.getUniqueId().equals(owner)) {
            if (rideInteract && pet.getDefinition().rideable()) {
                sendRideResult(player, ride(player));
            }
        } else if (allowPassengers && pet.getDefinition().rideable() && isRidden(pet)) {
            if (plugin.getMountManager().mount(player, pet.rig, null, false)) {
                plugin.getLang().send(player, "pet-passenger", "pet", pet.getDefinition().id());
            }
        }
    }

    public boolean isPetBase(Entity entity) {
        return entity != null && anchors.containsKey(entity.getUniqueId());
    }

    private void restore(Player player) {
        String id = equipped.get(player.getUniqueId());
        if (id == null || active.containsKey(player.getUniqueId()) || player.isDead()) {
            return;
        }
        PetDefinition def = definition(id);
        if (def == null || !plugin.getRegistry().contains(def.model())) {
            return;
        }
        if (!hasAccess(player, def.id())) {
            equipped.remove(player.getUniqueId());
            save();
            return;
        }
        spawn(player, def);
    }

    private Location behind(Player owner, PetDefinition def) {
        Location loc = owner.getLocation();
        Vector back = loc.getDirection().setY(0);
        if (back.lengthSquared() < 1.0E-4) {
            back = new Vector(0, 0, 1);
        }
        back.normalize().multiply(-def.followDistance());
        Location target = loc.clone().add(back);
        if (def.movement() == PetDefinition.Movement.FLY) {
            target.add(0, def.flyHeight(), 0);
        } else {
            target = SpawnPattern.ground(target);
            if (def.movement() == PetDefinition.Movement.HOVER) {
                target.add(0, def.hoverHeight(), 0);
            }
        }
        target.setPitch(0f);
        target.setYaw(loc.getYaw());
        return target;
    }

    private boolean spawn(Player owner, PetDefinition def) {
        Location loc = behind(owner, def);
        ActiveRig rig = plugin.getRigManager().summonProp(loc, def.model(), false);
        if (rig == null) {
            return false;
        }
        Entity anchor = rig.getOwner().getBase();
        anchor.setInvulnerable(true);
        anchor.setGravity(false);
        float scale = (float) (def.scale() * getPlayerScale(owner)) * plugin.getBedrock().petScale(owner);
        if (anchor instanceof Interaction interaction) {
            interaction.setInteractionWidth(interaction.getInteractionWidth() * scale);
            interaction.setInteractionHeight(interaction.getInteractionHeight() * scale);
            interaction.setResponsive(false);
        }
        rig.setScale(scale);
        rig.getStateController().setEnabled(false);
        ActivePet pet = new ActivePet(owner.getUniqueId(), def, rig, anchor, scale);
        pet.animator.setLoop(rig, animIdle);
        active.put(owner.getUniqueId(), pet);
        anchors.put(anchor.getUniqueId(), owner.getUniqueId());
        updateName(pet, owner);
        return true;
    }

    private void despawn(UUID owner) {
        ActivePet pet = active.remove(owner);
        if (pet == null) {
            return;
        }
        anchors.remove(pet.anchor.getUniqueId());
        removeNameDisplay(pet);
        if (pet.anchor.isValid()) {
            plugin.getRigManager().removeRig(pet.anchor, true);
        }
    }

    // ------------------------------------------------------------------ name tag

    /** Name shown over the pet: the player's custom name, else the name from pets.yml ({player} placeholder). */
    private String nameOf(ActivePet pet, Player owner) {
        Preferences p = preferences.get(owner.getUniqueId());
        if (p != null && p.name != null) {
            return p.name;
        }
        String def = pet.getDefinition().name();
        return def == null ? null : Lang.apply(def, "player", owner.getName());
    }

    private void updateName(ActivePet pet, Player owner) {
        String name = nameOf(pet, owner);
        pet.nameText = name;
        if (name == null) {
            pet.anchor.setCustomName(null);
            removeNameDisplay(pet);
            return;
        }
        // tag_ bones of the model read the anchor name
        pet.anchor.setCustomName(Lang.legacy(name));
        pet.anchor.setCustomNameVisible(false);
        if (!showName || pet.rig.hasNametagBone()) {
            removeNameDisplay(pet);
            return;
        }
        if (pet.nameDisplay == null || !pet.nameDisplay.isValid()) {
            Location at = namePosition(pet);
            pet.nameDisplay = at.getWorld().spawn(at, TextDisplay.class, d -> {
                d.setPersistent(false);
                d.setBillboard(Display.Billboard.CENTER);
                d.setShadowed(true);
                d.setSeeThrough(false);
                d.setTeleportDuration(teleportTicks);
                d.setViewRange(0.5f);
                plugin.getKeys().setFlag(d, plugin.getKeys().owned, true);
            });
        }
        Lang.setDisplayText(pet.nameDisplay, name);
    }

    private Location namePosition(ActivePet pet) {
        RigBlueprint bp = pet.rig.getBlueprint();
        Hitbox h = bp.getMainHitbox();
        double height = (h == null ? 1.0 : h.height()) * pet.scale;
        return new Location(pet.anchor.getWorld(), pet.x, pet.y + height + nameOffset, pet.z);
    }

    private void removeNameDisplay(ActivePet pet) {
        if (pet.nameDisplay != null) {
            if (pet.nameDisplay.isValid()) {
                pet.nameDisplay.remove();
            }
            pet.nameDisplay = null;
        }
    }

    // ------------------------------------------------------------------ movement / animation

    private void tick() {
        now++;
        if (!combatUntil.isEmpty()) {
            combatUntil.values().removeIf(until -> until < now);
        }
        if (active.isEmpty()) {
            return;
        }
        for (ActivePet pet : new ArrayList<>(active.values())) {
            Player owner = Bukkit.getPlayer(pet.getOwner());
            if (owner == null || !owner.isOnline()) {
                despawn(pet.getOwner());
                continue;
            }
            if (!pet.anchor.isValid()) {
                active.remove(pet.getOwner());
                anchors.remove(pet.anchor.getUniqueId());
                removeNameDisplay(pet);
                restore(owner);
                continue;
            }
            if (owner.isDead()) {
                continue;
            }
            pet.ticks++;
            boolean hidden = owner.getGameMode() == GameMode.SPECTATOR
                    || (hideWhileDisguised && plugin.getDisguiseManager().isDisguised(owner))
                    || (hideInCombat && combatUntil.containsKey(owner.getUniqueId()));
            pet.rig.setHidden(hidden);
            if (isRidden(pet)) {
                Location at = pet.anchor.getLocation();
                pet.x = at.getX();
                pet.y = at.getY();
                pet.z = at.getZ();
                pet.yaw = at.getYaw();
                pet.trail.clear();
                pet.speed = 0;
                animateRidden(pet);
                moveName(pet, hidden);
                continue;
            }
            move(pet, owner);
            animate(pet, owner);
            moveName(pet, hidden);
        }
    }

    private void moveName(ActivePet pet, boolean hidden) {
        TextDisplay d = pet.nameDisplay;
        if (d == null) {
            return;
        }
        if (!d.isValid()) {
            pet.nameDisplay = null;
            Player owner = Bukkit.getPlayer(pet.getOwner());
            if (owner != null) {
                updateName(pet, owner);
            }
            return;
        }
        Location at = namePosition(pet);
        if (d.getWorld() != at.getWorld()) {
            removeNameDisplay(pet);
            return;
        }
        if (d.getLocation().distanceSquared(at) > 1.0E-4) {
            d.teleport(at);
        }
        float range = hidden ? 0f : 0.5f;
        if (d.getViewRange() != range) {
            d.setViewRange(range);
        }
    }

    private void recordTrail(ActivePet pet, Location ownerLoc) {
        double[] last = pet.trail.peekLast();
        if (last == null || Math.pow(last[0] - ownerLoc.getX(), 2) + Math.pow(last[2] - ownerLoc.getZ(), 2)
                + Math.pow(last[1] - ownerLoc.getY(), 2) > TRAIL_STEP * TRAIL_STEP) {
            pet.trail.addLast(new double[]{ownerLoc.getX(), ownerLoc.getY(), ownerLoc.getZ()});
            while (pet.trail.size() > TRAIL_SIZE) {
                pet.trail.pollFirst();
            }
        }
    }

    /**
     * Point of the owner's trail that is {@code distance} blocks behind the owner, measured along the path. Points the
     * pet has already passed are dropped. Returns null when the trail is shorter than that.
     */
    private double[] trailTarget(ActivePet pet, Location ownerLoc, double distance) {
        // drop points the pet already reached
        while (pet.trail.size() > 1) {
            double[] first = pet.trail.peekFirst();
            if (Math.pow(first[0] - pet.x, 2) + Math.pow(first[2] - pet.z, 2) < 0.36) {
                pet.trail.pollFirst();
            } else {
                break;
            }
        }
        double walked = 0;
        double px = ownerLoc.getX();
        double py = ownerLoc.getY();
        double pz = ownerLoc.getZ();
        Iterator<double[]> it = pet.trail.descendingIterator();
        while (it.hasNext()) {
            double[] p = it.next();
            walked += Math.sqrt(Math.pow(p[0] - px, 2) + Math.pow(p[2] - pz, 2));
            if (walked >= distance) {
                return p;
            }
            px = p[0];
            py = p[1];
            pz = p[2];
        }
        return null;
    }

    private void teleportNear(ActivePet pet, Player owner) {
        Location target = behind(owner, pet.getDefinition());
        pet.x = target.getX();
        pet.y = target.getY();
        pet.z = target.getZ();
        pet.yaw = owner.getLocation().getYaw();
        pet.speed = 0;
        pet.verticalSpeed = 0;
        pet.stuckTicks = 0;
        pet.trail.clear();
        EntityCompat.teleportWithPassengers(pet.anchor, new Location(target.getWorld(), pet.x, pet.y, pet.z, pet.yaw, 0f));
        pet.moving = false;
    }

    private void move(ActivePet pet, Player owner) {
        PetDefinition def = pet.getDefinition();
        Location ownerLoc = owner.getLocation();
        World world = ownerLoc.getWorld();
        if (!pet.anchor.getWorld().equals(world)) {
            // changing worlds is handled by the world change event; never drag entities across worlds
            return;
        }
        double ownerDistance = Math.sqrt(Math.pow(ownerLoc.getX() - pet.x, 2) + Math.pow(ownerLoc.getY() - pet.y, 2)
                + Math.pow(ownerLoc.getZ() - pet.z, 2));

        if (pet.stay) {
            if (ownerDistance > stayMaxDistance) {
                pet.stay = false;
                pet.stayLocation = null;
            } else {
                stayStill(pet, owner, world);
                return;
            }
        }
        if (ownerDistance > teleportDistance || pet.stuckTicks > 60) {
            teleportNear(pet, owner);
            return;
        }
        recordTrail(pet, ownerLoc);

        double[] trailPoint = followTrail ? trailTarget(pet, ownerLoc, def.followDistance()) : null;
        double tx;
        double tz;
        if (trailPoint != null) {
            tx = trailPoint[0];
            tz = trailPoint[2];
        } else {
            Location b = behind(owner, def);
            tx = b.getX();
            tz = b.getZ();
        }
        double dx = tx - pet.x;
        double dz = tz - pet.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);

        boolean wantsToMove = horizontal > 0.15 && ownerDistance > stopDistance;
        double desired = 0;
        if (wantsToMove) {
            boolean ownerRunning = owner.isSprinting() || owner.isFlying() || owner.isGliding();
            desired = ownerRunning ? def.sprintSpeed() : def.speed();
            // catch up when far behind (never more than 2.5x)
            double lag = ownerDistance - def.followDistance();
            if (lag > 2) {
                desired = Math.min(def.sprintSpeed() * 2.5, desired * (1 + (lag - 2) * 0.15));
            }
            desired = Math.min(desired, horizontal);
        }
        pet.speed += (desired - pet.speed) * acceleration;
        if (pet.speed < 0.005 && !wantsToMove) {
            pet.speed = 0;
        }
        double startX = pet.x;
        double startZ = pet.z;
        if (pet.speed > 0 && horizontal > 1.0E-3) {
            double step = Math.min(pet.speed, horizontal);
            double nx = pet.x + dx / horizontal * step;
            double nz = pet.z + dz / horizontal * step;
            if (def.movement() == PetDefinition.Movement.FLY || canEnter(world, nx, pet.y, nz, pet.scale)) {
                pet.x = nx;
                pet.z = nz;
            }
        }
        double progress = Math.sqrt(Math.pow(pet.x - startX, 2) + Math.pow(pet.z - startZ, 2));
        pet.moving = progress > 0.02;
        pet.running = pet.moving && pet.speed > (def.speed() + def.sprintSpeed()) / 2;
        pet.stuckTicks = wantsToMove && progress < 0.01 && horizontal > 1.0 ? pet.stuckTicks + 1 : 0;

        verticalMove(pet, def, world, ownerLoc);
        turn(pet, world, ownerLoc, dx, dz);
        EntityCompat.teleportWithPassengers(pet.anchor, new Location(world, pet.x, pet.y, pet.z, pet.yaw, 0f));
    }

    private void stayStill(ActivePet pet, Player owner, World world) {
        Location at = pet.stayLocation;
        if (at == null || at.getWorld() != world) {
            pet.stay = false;
            return;
        }
        pet.moving = false;
        pet.running = false;
        pet.speed = 0;
        pet.x = at.getX();
        pet.z = at.getZ();
        verticalMove(pet, pet.getDefinition(), world, owner.getLocation());
        double dx = owner.getLocation().getX() - pet.x;
        double dz = owner.getLocation().getZ() - pet.z;
        turn(pet, world, owner.getLocation(), dx, dz);
        EntityCompat.teleportWithPassengers(pet.anchor, new Location(world, pet.x, pet.y, pet.z, pet.yaw, 0f));
    }

    private void verticalMove(ActivePet pet, PetDefinition def, World world, Location ownerLoc) {
        switch (def.movement()) {
            case FLY -> {
                double hover = Math.sin(pet.ticks / 12.0) * 0.12;
                double targetY = ownerLoc.getY() + def.flyHeight() + hover;
                pet.y += Math.max(-0.35, Math.min(0.35, (targetY - pet.y) * 0.18));
                pet.climbTicks = 0;
            }
            case HOVER -> {
                double ground = groundY(world, pet.x, pet.y - def.hoverHeight(), pet.z);
                double base = Double.isNaN(ground) ? ownerLoc.getY() : ground;
                double targetY = base + def.hoverHeight() + Math.sin(pet.ticks / 10.0) * 0.06;
                pet.y += Math.max(-0.4, Math.min(0.4, (targetY - pet.y) * 0.25));
                pet.climbTicks = 0;
            }
            default -> {
                double ground = groundY(world, pet.x, pet.y, pet.z);
                if (Double.isNaN(ground)) {
                    // falling: accelerate like gravity, snap back when the owner is far above
                    pet.verticalSpeed = Math.max(-0.8, pet.verticalSpeed - 0.08);
                    pet.y += pet.verticalSpeed;
                    if (ownerLoc.getY() - pet.y > 8) {
                        pet.y = ownerLoc.getY();
                        pet.verticalSpeed = 0;
                    }
                    return;
                }
                pet.verticalSpeed = 0;
                double diff = ground - pet.y;
                if (diff > 0.05) {
                    // steps and slabs are climbed smoothly; higher blocks with a short jump
                    pet.y += Math.min(diff, diff > 0.6 ? 0.42 : 0.25);
                    if (diff > 0.6) {
                        pet.climbTicks = 8;
                    }
                } else if (diff < -0.05) {
                    pet.y += Math.max(diff, diff < -1 ? -0.6 : -0.3);
                } else {
                    pet.y = ground;
                }
                if (pet.climbTicks > 0) {
                    pet.climbTicks--;
                }
            }
        }
    }

    private void turn(ActivePet pet, World world, Location ownerLoc, double dx, double dz) {
        double fx = pet.moving ? dx : ownerLoc.getX() - pet.x;
        double fz = pet.moving ? dz : ownerLoc.getZ() - pet.z;
        if (fx * fx + fz * fz < 1.0E-4) {
            return;
        }
        float desiredYaw = (float) Math.toDegrees(Math.atan2(-fx, fz));
        float delta = MathUtil.wrapDegrees(desiredYaw - pet.yaw);
        // proportional turn with a cap: fast for big changes, never snapping, no jitter for tiny ones
        float step = Math.abs(delta) < 1.5f ? 0f : delta * (pet.moving ? 0.35f : 0.2f);
        float max = pet.moving ? 22f : 9f;
        pet.yaw = MathUtil.wrapDegrees(pet.yaw + Math.max(-max, Math.min(max, step)));
    }

    /** False when a WALK / HOVER pet would walk into a wall (one block high steps are allowed). */
    private static boolean canEnter(World world, double x, double y, double z, float scale) {
        int bx = (int) Math.floor(x);
        int bz = (int) Math.floor(z);
        if (!world.getBlockAt(bx, (int) Math.floor(y + 1.2), bz).isPassable()) {
            return false;
        }
        return scale <= 1.2f || world.getBlockAt(bx, (int) Math.floor(y + 2.2), bz).isPassable();
    }

    /**
     * Ground height below (x, z). The downward ray starts above a possible step (up to 1.3 blocks) but just under any
     * ceiling above the pet, so pets inside tunnels never climb onto the roof. NaN when there is nothing within 4 blocks.
     */
    private static double groundY(World world, double x, double y, double z) {
        int bx = (int) Math.floor(x);
        int bz = (int) Math.floor(z);
        double startY = y + 1.3;
        boolean body = world.getBlockAt(bx, (int) Math.floor(y + 0.5), bz).isPassable();
        if (body) {
            int ceiling = (int) Math.floor(y + 1.3);
            if (!world.getBlockAt(bx, ceiling, bz).isPassable()) {
                startY = Math.max(y + 0.05, ceiling - 0.01);
            }
        }
        Location start = new Location(world, x, startY, z);
        RayTraceResult hit = world.rayTraceBlocks(start, new Vector(0, -1, 0), startY - y + 4.0, FluidCollisionMode.NEVER, true);
        return hit == null ? Double.NaN : hit.getHitPosition().getY();
    }

    private void animate(ActivePet pet, Player owner) {
        double oy = owner.getLocation().getY();
        if (!Double.isNaN(pet.lastOwnerY) && oy - pet.lastOwnerY > 0.08 && !owner.isOnGround() && !owner.isFlying()) {
            pet.ownerJumpTicks = 10;
        } else if (pet.ownerJumpTicks > 0) {
            pet.ownerJumpTicks--;
        }
        pet.lastOwnerY = oy;
        ActiveRig rig = pet.rig;
        PetDefinition.Movement movement = pet.getDefinition().movement();
        boolean airborne = movement == PetDefinition.Movement.WALK && pet.verticalSpeed < -0.1;
        if (movement == PetDefinition.Movement.WALK && (pet.climbTicks > 0 || pet.ownerJumpTicks > 0 || airborne)) {
            pet.animator.setLoop(rig, animJump, pet.moving ? animWalk : animIdle, animIdle);
        } else if (movement != PetDefinition.Movement.WALK) {
            pet.animator.setLoop(rig, animFly, pet.running ? animRun : animWalk, animSprint, animWalk, animIdle);
        } else if (pet.running) {
            pet.animator.setLoop(rig, animRun, animSprint, animWalk, animIdle);
        } else if (pet.moving) {
            pet.animator.setLoop(rig, animWalk, animIdle);
        } else {
            pet.animator.setLoop(rig, animIdle);
        }
    }

    // ------------------------------------------------------------------ events

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (player.isOnline()) {
                restore(player);
            }
        }, 20L);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        despawn(id);
        combatUntil.remove(id);
        if (!persist && equipped.remove(id) != null) {
            save();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        despawn(event.getEntity().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (player.isOnline()) {
                restore(player);
            }
        }, 5L);
    }

    /** The pet is removed in the old world and summoned again next to the owner in the new one. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        if (!active.containsKey(player.getUniqueId())) {
            return;
        }
        despawn(player.getUniqueId());
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (player.isOnline()) {
                restore(player);
            }
        }, 10L);
    }

    /** Long teleports in the same world bring the pet along (stay mode is cancelled). */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        ActivePet pet = active.get(event.getPlayer().getUniqueId());
        if (pet == null || event.getTo() == null || event.getFrom().getWorld() != event.getTo().getWorld()) {
            return;
        }
        if (event.getFrom().distanceSquared(event.getTo()) > 16 * 16) {
            pet.stay = false;
            pet.stayLocation = null;
            pet.trail.clear();
            Player player = event.getPlayer();
            Bukkit.getScheduler().runTask(plugin, () -> {
                ActivePet current = active.get(player.getUniqueId());
                if (current == pet && player.isOnline() && current.isValid() && !isRidden(current)) {
                    teleportNear(current, player);
                }
            });
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOwnerAttack(EntityDamageByEntityEvent event) {
        Entity damager = event.getDamager();
        if (damager instanceof Projectile projectile && projectile.getShooter() instanceof Player shooter) {
            damager = shooter;
        }
        if (damager instanceof Player player && !isPetBase(event.getEntity())) {
            ActivePet pet = active.get(player.getUniqueId());
            if (event.getEntity() instanceof LivingEntity) {
                markCombat(player);
            }
            if (pet != null && pet.isValid()) {
                pet.animator.oneShot(pet.rig, animOwnerAttack, "attack");
            }
        }
        if (event.getEntity() instanceof Player victim && !(event.getDamager() instanceof Interaction)) {
            markCombat(victim);
        }
    }

    private void markCombat(Player player) {
        if (hideInCombat && active.containsKey(player.getUniqueId())) {
            combatUntil.put(player.getUniqueId(), now + combatTicks);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOwnerHurt(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player) {
            ActivePet pet = active.get(player.getUniqueId());
            if (pet != null && pet.isValid()) {
                pet.animator.oneShot(pet.rig, animOwnerHurt, "hurt");
            }
        }
    }

    /** Pets are invulnerable; clicks on them do nothing. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onPetDamaged(EntityDamageEvent event) {
        if (isPetBase(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    // ------------------------------------------------------------------ GUI source

    @Override
    public String title(boolean textured) {
        return plugin.getLang().raw(textured ? "pet-gui-title-textured" : "pet-gui-title");
    }

    @Override
    public List<String> entries(Player player) {
        return available(player);
    }

    @Override
    public ItemStack icon(Player player, String id) {
        PetDefinition def = definition(id);
        RigBlueprint bp = def == null ? null : plugin.getRegistry().get(def.model());
        ItemStack item = bp == null ? null : plugin.getItemResolver().iconItem(bp);
        if (item == null) {
            item = new ItemStack(Material.BONE);
        }
        boolean current = id.equals(equipped.get(player.getUniqueId()));
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(Lang.legacy((current ? "<green>✔ " : "<aqua>") + "<bold>" + Lang.escape(id)));
            List<String> lore = new ArrayList<>();
            lore.add(Lang.legacy("<gray>Modelo: <white>" + Lang.escape(def == null ? id : def.model())));
            if (def != null) {
                String movement = switch (def.movement()) {
                    case FLY -> "vuela";
                    case HOVER -> "flota";
                    case WALK -> "camina";
                };
                lore.add(Lang.legacy("<gray>Movimiento: <white>" + movement));
            }
            lore.add("");
            lore.add(Lang.legacy(current ? "<red>Click izquierdo: guardar mascota" : "<green>Click izquierdo: invocar mascota"));
            if (def != null && def.rideable()) {
                lore.add(Lang.legacy("<aqua>Click derecho: montar"));
            }
            meta.setLore(lore);
            meta.addItemFlags(ItemFlag.values());
            item.setItemMeta(meta);
        }
        return item;
    }

    @Override
    public void select(Player player, String id, ClickType click) {
        PetDefinition rideDef = definition(id);
        if (click.isRightClick() && rideDef != null && rideDef.rideable()) {
            player.closeInventory();
            sendRideResult(player, ride(player, id));
            return;
        }
        if (id.equals(equipped.get(player.getUniqueId()))) {
            dismiss(player);
            plugin.getLang().send(player, "pet-dismissed");
            return;
        }
        if (!plugin.getProtection().checkSpawn(player, player.getLocation())) {
            return;
        }
        Result r = summon(player, id);
        switch (r) {
            case SUCCESS -> plugin.getLang().send(player, "pet-summoned", "pet", id);
            case NO_ACCESS -> plugin.getLang().send(player, "pet-no-access", "pet", id);
            case UNKNOWN -> plugin.getLang().send(player, "pet-unknown", "pet", id);
            case FAILED -> plugin.getLang().send(player, "pet-failed", "pet", id);
        }
    }

    @Override
    public ItemStack clearButton(Player player) {
        return CollectionMenu.button(Material.BARRIER, Lang.legacy("<red>Guardar mascota"),
                Lang.legacy("<gray>Retira tu mascota actual."));
    }

    @Override
    public void clear(Player player) {
        plugin.getLang().send(player, dismiss(player) ? "pet-dismissed" : "pet-none");
    }

    @Override
    public ItemStack infoButton(Player player, int count) {
        String current = equipped.get(player.getUniqueId());
        return CollectionMenu.button(Material.KNOWLEDGE_BOOK, Lang.legacy("<gold><bold>Mascotas"),
                Lang.legacy("<gray>Disponibles: <white>" + count),
                Lang.legacy("<gray>Equipada: <white>" + (current == null ? "-" : Lang.escape(current))));
    }

    public void openMenu(Player player) {
        CollectionMenu.open(plugin, player, this, 0);
    }
}
