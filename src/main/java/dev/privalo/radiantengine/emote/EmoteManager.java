package dev.privalo.radiantengine.emote;

import dev.privalo.radiantengine.RadiantEngine;
import dev.privalo.radiantengine.animation.runtime.AnimationProperty;
import dev.privalo.radiantengine.blueprint.animation.BlueprintAnimation;
import dev.privalo.radiantengine.blueprint.animation.LoopMode;
import dev.privalo.radiantengine.generator.ResourcePackGenerator;
import dev.privalo.radiantengine.model.ActiveRig;
import dev.privalo.radiantengine.model.RiggedEntity;
import dev.privalo.radiantengine.util.EntityCompat;
import dev.privalo.radiantengine.util.MathUtil;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Statistic;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerStatisticIncrementEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.profile.PlayerProfile;
import org.bukkit.profile.PlayerTextures;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Emotes for every player, with or without a model.
 *
 * <ul>
 *   <li>Disguised players play the emote's Blockbench animation on their model.</li>
 *   <li>Everybody else gets a temporary articulated humanoid rig: the head is a player head with the real skin and the
 *       torso, arms and legs are boxes colored with the colors of the player's skin. The real body is hidden from the
 *       other players with {@code hideEntity} (inventory, armor, effects and state are never touched) and shown again
 *       as soon as the emote ends, is cancelled, the player dies, changes world or disconnects.</li>
 * </ul>
 *
 * <p>Rig entities are non-persistent ItemDisplays, so nothing is saved with the chunk even after a crash.</p>
 */
public final class EmoteManager implements Listener {

    /** Why an emote ended. */
    public enum EndReason {
        FINISHED,
        STOPPED,
        CANCELLED,
        INTERRUPTED,
        REPLACED
    }

    public enum Result {
        STARTED,
        UNKNOWN,
        NO_PERMISSION,
        NOT_NOW,
        NO_ANIMATION,
        DISABLED
    }

    public enum HideMode {
        HIDE,
        INVISIBILITY,
        BOTH;

        static HideMode parse(String s) {
            try {
                return s == null ? HIDE : valueOf(s.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return HIDE;
            }
        }
    }

    /** A running emote. */
    public static final class Session {
        private final UUID player;
        private final EmoteDefinition definition;
        private final ActiveRig modelRig;
        private final String modelAnimation;
        /** Rig pieces except the head: body parts (articulated mode) or colored segments. */
        private final Map<String, ItemDisplay> pieces = new LinkedHashMap<>();
        private final Set<UUID> hiddenFrom = new HashSet<>();
        private final Set<UUID> bedrockViewers = new HashSet<>();
        private boolean articulated;
        private boolean selfHidden;
        private ItemDisplay head;
        private SkinPalette palette;
        private String skinUrl;
        private Location anchor;
        private Location lastPosition;
        private float yaw;
        private long elapsed;
        private PotionEffect previousInvisibility;
        private boolean invisibilityApplied;

        private Session(UUID player, EmoteDefinition definition, ActiveRig modelRig, String modelAnimation) {
            this.player = player;
            this.definition = definition;
            this.modelRig = modelRig;
            this.modelAnimation = modelAnimation;
        }

        public UUID getPlayer() {
            return player;
        }

        public EmoteDefinition getDefinition() {
            return definition;
        }

        /** True when the emote plays on the player's model instead of the humanoid rig. */
        public boolean isModelEmote() {
            return modelRig != null;
        }

        public long getElapsedTicks() {
            return elapsed;
        }

        /** Rig entities of a humanoid emote (empty for model emotes). */
        public List<Entity> getEntities() {
            List<Entity> out = new ArrayList<>(pieces.values());
            if (head != null) {
                out.add(head);
            }
            return out;
        }
    }

    private static final int SKIN_CACHE_SIZE = 256;

    private final RadiantEngine plugin;
    private final File file;
    private final Map<String, EmoteDefinition> emotes = new LinkedHashMap<>();
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Map<String, SkinPalette> skinCache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, SkinPalette> eldest) {
            return size() > SKIN_CACHE_SIZE;
        }
    };
    private final Set<String> pendingSkins = new HashSet<>();
    private HttpClient http;

    private boolean enabled;
    private HideMode hideMode;
    private boolean selfView;
    private boolean selfHideBody;
    private boolean fetchSkins;
    private boolean allowWhileDisguised;
    private int updateInterval;
    private int interpolationTicks;
    private double moveTolerance;
    private float viewRange;
    private float rigScale;
    private float headScale;
    private float headYOffset;
    private float headYawOffset;
    private Color shirt;
    private Color skin;
    private Color pants;
    private Color shoes;
    private EmoteDefinition.Cancel defaultCancel;

    public EmoteManager(RadiantEngine plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "emotes.yml");
    }

    // ------------------------------------------------------------------ lifecycle

    public void enable() {
        if (!file.isFile()) {
            plugin.saveResource("emotes.yml", false);
        }
        reload();
        plugin.getRigManager().addPreTickHook(this::tick);
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    /** Re-reads config.yml (emotes section) and emotes.yml. Running emotes are stopped first. */
    public void reload() {
        stopAll(EndReason.INTERRUPTED);
        FileConfiguration c = plugin.getConfig();
        enabled = c.getBoolean("emotes.enabled", true);
        hideMode = HideMode.parse(c.getString("emotes.hide-mode", "HIDE"));
        selfView = c.getBoolean("emotes.self-view", true);
        selfHideBody = c.getBoolean("emotes.self-hide-body", true);
        fetchSkins = c.getBoolean("emotes.fetch-skin-colors", true);
        allowWhileDisguised = c.getBoolean("emotes.allow-while-disguised", true);
        updateInterval = Math.max(1, Math.min(5, c.getInt("emotes.update-interval", 2)));
        interpolationTicks = Math.max(0, Math.min(10, c.getInt("emotes.interpolation-ticks", updateInterval)));
        moveTolerance = Math.max(0.05, c.getDouble("emotes.move-tolerance", 0.25));
        viewRange = (float) Math.max(0.1, c.getDouble("emotes.view-range", 1.0));
        rigScale = (float) Math.max(0.2, Math.min(4, c.getDouble("emotes.humanoid.scale", 1.0)));
        headScale = (float) Math.max(0.2, Math.min(4, c.getDouble("emotes.humanoid.head-scale", 1.0)));
        headYOffset = (float) c.getDouble("emotes.humanoid.head-y-offset", 0.25);
        headYawOffset = (float) c.getDouble("emotes.humanoid.head-yaw-offset", 0);
        shirt = color(c.getString("emotes.humanoid.fallback-colors.shirt"), 0x00AFAF);
        skin = color(c.getString("emotes.humanoid.fallback-colors.skin"), 0xC98E6B);
        pants = color(c.getString("emotes.humanoid.fallback-colors.pants"), 0x3C3CA8);
        shoes = color(c.getString("emotes.humanoid.fallback-colors.shoes"), 0x4B4B4B);
        defaultCancel = EmoteDefinition.Cancel.from(c.getConfigurationSection("emotes.default-cancel"),
                new EmoteDefinition.Cancel(true, true, true, true, false));

        emotes.clear();
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection defs = yaml.getConfigurationSection("emotes");
        List<String> warnings = new ArrayList<>();
        if (defs != null) {
            for (String id : defs.getKeys(false)) {
                ConfigurationSection s = defs.getConfigurationSection(id);
                if (s == null) {
                    warnings.add("[" + id + "] no es una seccion valida");
                    continue;
                }
                EmoteDefinition def = EmoteDefinition.fromSection(id, s, defaultCancel, warnings);
                emotes.put(def.id(), def);
            }
        }
        for (String w : warnings) {
            plugin.getLogger().warning("emotes.yml " + w);
        }
    }

    public void shutdown() {
        stopAll(EndReason.INTERRUPTED);
        HttpClient client = http;
        http = null;
        if (client != null) {
            try {
                client.shutdownNow();
            } catch (Throwable ignored) {
                // nothing else to release
            }
        }
    }

    public void stopAll(EndReason reason) {
        for (Session s : new ArrayList<>(sessions.values())) {
            end(s, reason, false);
        }
    }

    private static Color color(String hex, int def) {
        if (hex == null) {
            return Color.fromRGB(def);
        }
        String h = hex.trim().replace("#", "");
        try {
            return Color.fromRGB(Integer.parseInt(h, 16) & 0xFFFFFF);
        } catch (NumberFormatException e) {
            return Color.fromRGB(def);
        }
    }

    // ------------------------------------------------------------------ queries

    public Collection<EmoteDefinition> all() {
        return Collections.unmodifiableCollection(emotes.values());
    }

    public EmoteDefinition get(String id) {
        return id == null ? null : emotes.get(id.toLowerCase(Locale.ROOT));
    }

    public boolean canUse(Player player, EmoteDefinition def) {
        return player.hasPermission("radiantengine.emote." + def.id()) || player.hasPermission("radiantengine.emote.*");
    }

    /** Emotes the player may use, in file order. */
    public List<EmoteDefinition> available(Player player) {
        List<EmoteDefinition> out = new ArrayList<>();
        for (EmoteDefinition def : emotes.values()) {
            if (canUse(player, def)) {
                out.add(def);
            }
        }
        return out;
    }

    public boolean isEmoting(Player player) {
        return sessions.containsKey(player.getUniqueId());
    }

    /** True while the player's real body is replaced by the humanoid emote rig. */
    public boolean isHumanoidEmote(Player player) {
        Session s = sessions.get(player.getUniqueId());
        return s != null && !s.isModelEmote();
    }

    public Session getSession(Player player) {
        return sessions.get(player.getUniqueId());
    }

    public boolean isEnabled() {
        return enabled;
    }

    // ------------------------------------------------------------------ play / stop

    /**
     * Starts an emote.
     *
     * @param checkPermission false when an admin forces the emote on another player
     */
    public Result play(Player player, String id, boolean checkPermission) {
        if (!enabled) {
            return Result.DISABLED;
        }
        EmoteDefinition def = get(id);
        if (def == null) {
            return Result.UNKNOWN;
        }
        if (checkPermission && !canUse(player, def)) {
            return Result.NO_PERMISSION;
        }
        if (player.isDead() || player.getGameMode() == GameMode.SPECTATOR || player.isSleeping()) {
            return Result.NOT_NOW;
        }
        Session current = sessions.get(player.getUniqueId());
        if (current != null) {
            end(current, EndReason.REPLACED, false);
        }
        RiggedEntity disguise = plugin.getRigManager().get(player);
        if (disguise != null && disguise.isDisguise() && !disguise.isEmpty()) {
            if (!allowWhileDisguised) {
                return Result.NOT_NOW;
            }
            return playOnModel(player, def, disguise);
        }
        if (def.tracks().isEmpty()) {
            return Result.NO_ANIMATION;
        }
        if (player.isInsideVehicle() || player.isGliding() || player.isSwimming() || player.isRiptiding()
                || plugin.getMountManager().getRiddenEntity(player) != null) {
            return Result.NOT_NOW;
        }
        startHumanoid(player, def);
        return Result.STARTED;
    }

    private Result playOnModel(Player player, EmoteDefinition def, RiggedEntity disguise) {
        for (ActiveRig rig : disguise.models()) {
            BlueprintAnimation animation = rig.getBlueprint().getAnimations().get(def.modelAnimation());
            if (animation == null) {
                continue;
            }
            AnimationProperty property = new AnimationProperty(animation, 0.1, 0.2, 1.0);
            property.setForceLoopMode(def.loop() ? LoopMode.LOOP : LoopMode.ONCE);
            property.setForceOverride(true);
            if (!rig.getAnimationHandler().playAnimation(property, true)) {
                continue;
            }
            Session s = new Session(player.getUniqueId(), def, rig, def.modelAnimation());
            s.anchor = player.getLocation();
            sessions.put(player.getUniqueId(), s);
            playSound(player, def);
            return Result.STARTED;
        }
        return Result.NO_ANIMATION;
    }

    /** Stops the player's emote. @return true if there was one */
    public boolean stop(Player player) {
        Session s = sessions.get(player.getUniqueId());
        if (s == null) {
            return false;
        }
        end(s, EndReason.STOPPED, false);
        return true;
    }

    private void end(Session s, EndReason reason, boolean notify) {
        if (sessions.get(s.player) != s) {
            return;
        }
        sessions.remove(s.player);
        Player player = Bukkit.getPlayer(s.player);
        if (s.isModelEmote()) {
            try {
                s.modelRig.stopAnimation(s.modelAnimation);
            } catch (Throwable ignored) {
                // the model was removed (undisguise / reload)
            }
        } else {
            for (Entity e : s.getEntities()) {
                if (e.isValid()) {
                    e.remove();
                }
            }
            s.pieces.clear();
            s.head = null;
            if (player != null) {
                showBody(player, s);
            }
        }
        if (notify && player != null && player.isOnline() && reason == EndReason.CANCELLED) {
            plugin.getLang().sendText(player, plugin.getLang().format("emote-cancelled").replace("{emote}", s.definition.displayName()));
        }
    }

    private void playSound(Player player, EmoteDefinition def) {
        if (def.sound() == null || def.sound().isBlank()) {
            return;
        }
        try {
            player.getWorld().playSound(player.getLocation(), def.sound().trim().toLowerCase(Locale.ROOT), 1f, 1f);
        } catch (Throwable ignored) {
            // invalid sound key in emotes.yml
        }
    }

    // ------------------------------------------------------------------ humanoid rig

    /** Rig piece names in articulated mode (one display per body part, pivoting on its joint). */
    private static final EmotePart[] LIMB_PARTS = {EmotePart.BODY, EmotePart.RIGHT_ARM, EmotePart.LEFT_ARM,
            EmotePart.RIGHT_LEG, EmotePart.LEFT_LEG};

    private void startHumanoid(Player player, EmoteDefinition def) {
        Session s = new Session(player.getUniqueId(), def, null, null);
        s.anchor = player.getLocation();
        s.lastPosition = player.getLocation();
        s.yaw = EntityCompat.bodyYaw(player);
        PlayerProfile profile = profile(player);
        boolean slim = false;
        URL skinUrl = null;
        if (profile != null) {
            try {
                PlayerTextures textures = profile.getTextures();
                skinUrl = textures.getSkin();
                slim = textures.getSkinModel() == PlayerTextures.SkinModel.SLIM;
            } catch (Throwable ignored) {
                // profile without textures (offline mode)
            }
        }
        s.skinUrl = skinUrl == null ? null : skinUrl.toString();
        SkinPalette cached = s.skinUrl == null ? null : skinCache.get(s.skinUrl);
        s.palette = cached != null ? cached : SkinPalette.fallback(slim, shirt, skin, pants, shoes);
        s.articulated = plugin.getItemResolver().hasEmoteLimbs();

        Location at = flat(player.getLocation());
        Map<String, Transformation> pose = pose(s, player, 0);
        for (Map.Entry<String, ItemStack> piece : items(s).entrySet()) {
            s.pieces.put(piece.getKey(), spawnDisplay(at, piece.getValue(), pose.get(piece.getKey())));
        }
        s.head = spawnDisplay(at, headItem(player, profile), pose.get(HEAD));
        sessions.put(player.getUniqueId(), s);
        hideBody(player, s);
        playSound(player, def);
        if (cached == null && s.skinUrl != null && fetchSkins) {
            fetchSkin(s.skinUrl, slim);
        }
    }

    private static final String HEAD = "head";

    /** Items of every piece (except the head) for the session mode and palette. */
    private Map<String, ItemStack> items(Session s) {
        Map<String, ItemStack> out = new LinkedHashMap<>();
        SkinPalette p = s.palette;
        if (s.articulated) {
            for (EmotePart part : LIMB_PARTS) {
                List<Color> colors = new ArrayList<>();
                for (SkinPalette.Segment segment : SkinPalette.Segment.values()) {
                    if (segment.part() == part) {
                        colors.add(p.color(segment));
                    }
                }
                String model = switch (part) {
                    case BODY -> ResourcePackGenerator.EMOTE_BODY;
                    case RIGHT_ARM, LEFT_ARM -> p.isSlim() ? ResourcePackGenerator.EMOTE_ARM_SLIM : ResourcePackGenerator.EMOTE_ARM;
                    default -> ResourcePackGenerator.EMOTE_LEG;
                };
                ItemStack item = plugin.getItemResolver().emoteLimb(model, colors);
                if (item == null) {
                    // the server refused the component: fall back to colored segments for this session
                    s.articulated = false;
                    return items(s);
                }
                out.put(part.name(), item);
            }
        } else {
            for (SkinPalette.Segment segment : SkinPalette.Segment.values()) {
                out.put(segment.name(), segmentItem(p.color(segment)));
            }
        }
        return out;
    }

    private ItemDisplay spawnDisplay(Location at, ItemStack item, Transformation transformation) {
        return at.getWorld().spawn(at, ItemDisplay.class, d -> {
            d.setPersistent(false);
            d.setSilent(true);
            d.setInvulnerable(true);
            d.setItemStack(item);
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setBillboard(Display.Billboard.FIXED);
            d.setShadowRadius(0f);
            d.setShadowStrength(0f);
            d.setViewRange(viewRange);
            d.setDisplayWidth(2.5f * rigScale);
            d.setDisplayHeight(2.5f * rigScale);
            d.setTeleportDuration(Math.min(59, Math.max(0, interpolationTicks)));
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(0);
            if (transformation != null) {
                d.setTransformation(transformation);
            }
        });
    }

    private ItemStack segmentItem(Color color) {
        ItemStack cube = plugin.getItemResolver().skinCube(color);
        return cube != null ? cube : new ItemStack(SkinPalette.closestBlock(color));
    }

    private ItemStack headItem(Player player, PlayerProfile profile) {
        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        if (head.getItemMeta() instanceof SkullMeta meta) {
            try {
                if (profile != null) {
                    meta.setOwnerProfile(profile);
                } else {
                    meta.setOwningPlayer(player);
                }
            } catch (Throwable ignored) {
                meta.setOwningPlayer(player);
            }
            head.setItemMeta(meta);
        }
        return head;
    }

    /** Player profile through reflection (Paper and Spigot declare different return types). */
    private static PlayerProfile profile(Player player) {
        try {
            Object profile = player.getClass().getMethod("getPlayerProfile").invoke(player);
            return profile instanceof PlayerProfile p ? p : null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ hiding the real body

    /**
     * Hides the real player while the rig is shown.
     * <ul>
     *   <li>Java viewers: the player entity is hidden ({@code hideEntity}): body, armor, held items and name.</li>
     *   <li>Bedrock viewers (Geyser cannot render item displays correctly): the rig is hidden from them and they keep
     *       seeing the normal player, so nothing floats or appears rotated.</li>
     *   <li>The player himself (third person camera): a short, constantly refreshed invisibility effect plus empty
     *       equipment sent only to his own client. Nothing changes on the server: inventory, armor and effects stay
     *       untouched and are re-sent when the emote ends. The effect lasts 2 seconds, so even a crash cannot leave
     *       the player invisible.</li>
     * </ul>
     */
    private void hideBody(Player player, Session s) {
        boolean bedrockOwner = plugin.getBedrock().isBedrock(player);
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            hideFrom(viewer, player, s);
        }
        // the camera is inside the head: the owner never sees it; the rest only with self-view (Java)
        if (s.head != null) {
            player.hideEntity(plugin, s.head);
        }
        if (!selfView || bedrockOwner) {
            for (ItemDisplay d : s.pieces.values()) {
                player.hideEntity(plugin, d);
            }
        }
        boolean selfHide = selfView && selfHideBody && !bedrockOwner;
        if (selfHide || hideMode != HideMode.HIDE) {
            s.previousInvisibility = player.getPotionEffect(PotionEffectType.INVISIBILITY);
            s.invisibilityApplied = true;
            refreshInvisibility(player);
        }
        if (selfHide) {
            s.selfHidden = true;
            Map<EquipmentSlot, ItemStack> empty = new EnumMap<>(EquipmentSlot.class);
            for (EquipmentSlot slot : BODY_SLOTS) {
                empty.put(slot, new ItemStack(Material.AIR));
            }
            try {
                player.sendEquipmentChange(player, empty);
            } catch (Throwable ignored) {
                // very old API: the armor stays visible in third person for the owner only
            }
        }
    }

    private static final EquipmentSlot[] BODY_SLOTS = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS,
            EquipmentSlot.FEET, EquipmentSlot.HAND, EquipmentSlot.OFF_HAND};

    private static final int INVISIBILITY_TICKS = 40;

    private static void refreshInvisibility(Player player) {
        player.addPotionEffect(new PotionEffect(PotionEffectType.INVISIBILITY, INVISIBILITY_TICKS, 0, true, false, false));
    }

    /** True for the invisibility effect applied by the emote (short, ambient, no particles, no icon). */
    private static boolean isEmoteInvisibility(PotionEffect effect) {
        return effect != null && !effect.isInfinite() && effect.getDuration() <= INVISIBILITY_TICKS && effect.isAmbient()
                && !effect.hasParticles() && !effect.hasIcon() && effect.getAmplifier() == 0;
    }

    private void hideFrom(Player viewer, Player player, Session s) {
        if (viewer.equals(player)) {
            return;
        }
        if (plugin.getBedrock().isBedrock(viewer)) {
            for (Entity e : s.getEntities()) {
                viewer.hideEntity(plugin, e);
            }
            s.bedrockViewers.add(viewer.getUniqueId());
            return;
        }
        if (hideMode != HideMode.INVISIBILITY) {
            viewer.hideEntity(plugin, player);
            s.hiddenFrom.add(viewer.getUniqueId());
        }
    }

    private void showBody(Player player, Session s) {
        for (UUID id : s.hiddenFrom) {
            Player viewer = Bukkit.getPlayer(id);
            if (viewer != null && !viewer.equals(player) && !plugin.getDisguiseManager().isHiddenByDisguise(player)) {
                viewer.showEntity(plugin, player);
            }
        }
        s.hiddenFrom.clear();
        s.bedrockViewers.clear();
        if (s.invisibilityApplied) {
            s.invisibilityApplied = false;
            PotionEffect now = player.getPotionEffect(PotionEffectType.INVISIBILITY);
            if (isEmoteInvisibility(now)) {
                player.removePotionEffect(PotionEffectType.INVISIBILITY);
                PotionEffect previous = s.previousInvisibility;
                if (previous != null) {
                    if (previous.isInfinite()) {
                        player.addPotionEffect(previous);
                    } else {
                        int left = (int) (previous.getDuration() - s.elapsed);
                        if (left > 0) {
                            player.addPotionEffect(new PotionEffect(previous.getType(), left, previous.getAmplifier(),
                                    previous.isAmbient(), previous.hasParticles(), previous.hasIcon()));
                        }
                    }
                }
            }
            s.previousInvisibility = null;
        }
        if (s.selfHidden) {
            s.selfHidden = false;
            Map<EquipmentSlot, ItemStack> real = new EnumMap<>(EquipmentSlot.class);
            EntityEquipment equipment = player.getEquipment();
            if (equipment != null) {
                for (EquipmentSlot slot : BODY_SLOTS) {
                    ItemStack item = equipment.getItem(slot);
                    real.put(slot, item == null ? new ItemStack(Material.AIR) : item);
                }
                try {
                    player.sendEquipmentChange(player, real);
                } catch (Throwable ignored) {
                    // updateInventory below re-sends the inventory anyway
                }
            }
            player.updateInventory();
        }
    }

    private static Location flat(Location loc) {
        Location l = loc.clone();
        l.setYaw(0f);
        l.setPitch(0f);
        return l;
    }

    // ------------------------------------------------------------------ skin colors

    private void fetchSkin(String url, boolean slim) {
        if (!url.startsWith("http://textures.minecraft.net/") && !url.startsWith("https://textures.minecraft.net/")) {
            return;
        }
        if (!pendingSkins.add(url)) {
            return;
        }
        try {
            HttpClient client = http;
            if (client == null) {
                client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                        .followRedirects(HttpClient.Redirect.NORMAL).build();
                http = client;
            }
            HttpRequest request = HttpRequest.newBuilder(URI.create(url.replace("http://", "https://")))
                    .timeout(Duration.ofSeconds(5))
                    .header("User-Agent", "RadiantEngine/" + plugin.getDescription().getVersion())
                    .GET().build();
            client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray())
                    .thenApply(response -> {
                        if (response.statusCode() != 200 || response.body().length > 1024 * 1024) {
                            return null;
                        }
                        try {
                            BufferedImage image = ImageIO.read(new ByteArrayInputStream(response.body()));
                            return image == null || image.getWidth() != 64 ? null : SkinPalette.fromImage(image, slim);
                        } catch (Exception e) {
                            return null;
                        }
                    })
                    .exceptionally(error -> null)
                    .thenAccept(palette -> {
                        if (!plugin.isEnabled()) {
                            return;
                        }
                        Bukkit.getScheduler().runTask(plugin, () -> applySkin(url, palette));
                    });
        } catch (Throwable error) {
            pendingSkins.remove(url);
        }
    }

    private void applySkin(String url, SkinPalette palette) {
        pendingSkins.remove(url);
        if (palette == null) {
            return;
        }
        skinCache.put(url, palette);
        for (Session s : new ArrayList<>(sessions.values())) {
            if (s.isModelEmote() || !url.equals(s.skinUrl)) {
                continue;
            }
            boolean wasArticulated = s.articulated;
            s.palette = palette;
            Map<String, ItemStack> items = items(s);
            if (wasArticulated != s.articulated) {
                // the mode changed (component refused): rebuild the pieces
                Player player = Bukkit.getPlayer(s.player);
                if (player != null) {
                    end(s, EndReason.INTERRUPTED, false);
                }
                continue;
            }
            for (Map.Entry<String, ItemStack> e : items.entrySet()) {
                ItemDisplay d = s.pieces.get(e.getKey());
                if (d != null && d.isValid()) {
                    d.setItemStack(e.getValue());
                }
            }
        }
    }

    // ------------------------------------------------------------------ tick

    private void tick() {
        if (sessions.isEmpty()) {
            return;
        }
        for (Session s : new ArrayList<>(sessions.values())) {
            Player player = Bukkit.getPlayer(s.player);
            if (player == null || !player.isOnline()) {
                end(s, EndReason.INTERRUPTED, false);
                continue;
            }
            try {
                tick(player, s);
            } catch (Throwable error) {
                plugin.getLogger().warning("Error en el emote de " + player.getName() + ": " + error);
                end(s, EndReason.INTERRUPTED, false);
            }
        }
    }

    private void tick(Player player, Session s) {
        Location loc = player.getLocation();
        if (player.isDead() || player.getGameMode() == GameMode.SPECTATOR || loc.getWorld() != s.anchor.getWorld()) {
            end(s, EndReason.INTERRUPTED, false);
            return;
        }
        double dx = loc.getX() - s.anchor.getX();
        double dz = loc.getZ() - s.anchor.getZ();
        if (s.definition.cancel().move() && dx * dx + dz * dz > moveTolerance * moveTolerance) {
            end(s, EndReason.CANCELLED, true);
            return;
        }
        s.elapsed++;
        if (s.isModelEmote()) {
            if (!s.modelRig.getOwner().getModels().containsValue(s.modelRig)
                    || !s.modelRig.getAnimationHandler().isPlaying(s.modelAnimation)) {
                end(s, EndReason.FINISHED, false);
            }
            return;
        }
        if (player.isInsideVehicle() || player.isGliding() || player.isSwimming() || player.isSleeping()) {
            end(s, EndReason.INTERRUPTED, false);
            return;
        }
        if (!s.definition.loop() && s.elapsed > s.definition.duration()) {
            end(s, EndReason.FINISHED, false);
            return;
        }
        for (Entity e : s.getEntities()) {
            if (!e.isValid()) {
                end(s, EndReason.INTERRUPTED, false);
                return;
            }
        }
        if (s.invisibilityApplied && s.elapsed % 20 == 0) {
            PotionEffect now = player.getPotionEffect(PotionEffectType.INVISIBILITY);
            if (now == null || isEmoteInvisibility(now)) {
                refreshInvisibility(player);
            }
        }
        if (!s.definition.cancel().move()) {
            s.anchor = loc;
        }
        // the rig turns with the body (smoothly), or when the head turns too far from it
        float bodyYaw = EntityCompat.bodyYaw(player);
        float diff = MathUtil.wrapDegrees(bodyYaw - s.yaw);
        boolean moving = dx * dx + dz * dz > 1.0E-4 && !s.definition.cancel().move();
        if (moving || Math.abs(diff) > 70f) {
            s.yaw = MathUtil.approachDegrees(s.yaw, bodyYaw, 18f);
        }
        boolean moved = s.lastPosition == null || s.lastPosition.distanceSquared(loc) > 1.0E-5;
        if (moved) {
            Location at = flat(loc);
            for (Entity e : s.getEntities()) {
                e.teleport(at);
            }
            s.lastPosition = loc;
        }
        if (s.elapsed % updateInterval != 0) {
            return;
        }
        Map<String, Transformation> pose = pose(s, player, s.definition.timeAt(s.elapsed + interpolationTicks));
        for (Map.Entry<String, ItemDisplay> e : s.pieces.entrySet()) {
            apply(e.getValue(), pose.get(e.getKey()));
        }
        apply(s.head, pose.get(HEAD));
    }

    private void apply(ItemDisplay display, Transformation transformation) {
        if (display == null || transformation == null) {
            return;
        }
        display.setInterpolationDelay(0);
        display.setInterpolationDuration(interpolationTicks);
        display.setTransformation(transformation);
    }

    // ------------------------------------------------------------------ kinematics

    /**
     * Transformation of every piece at an animation time. Articulated pieces get the joint as translation (their model
     * origin is the articulation, so the client rotates them exactly around the shoulder / hip); segment pieces and
     * the head get the center of their box.
     */
    private Map<String, Transformation> pose(Session s, Player player, double time) {
        EmoteDefinition def = s.definition;
        float lookYaw = 0f;
        float lookPitch = 0f;
        if (def.headLook()) {
            float weight = def.animatesHead() ? 0.5f : 1f;
            lookYaw = MathUtil.clamp(MathUtil.wrapDegrees(player.getLocation().getYaw() - s.yaw), -70f, 70f) * weight;
            lookPitch = MathUtil.clamp(player.getLocation().getPitch(), -60f, 60f) * weight;
        }
        Map<EmotePart, HumanoidPose.Joint> joints = HumanoidPose.compute(def, time, s.yaw, rigScale, s.palette.isSlim(), lookYaw, lookPitch);
        Map<String, Transformation> out = new HashMap<>();
        Quaternionf none = new Quaternionf();
        if (s.articulated) {
            for (EmotePart part : LIMB_PARTS) {
                HumanoidPose.Joint j = joints.get(part);
                out.put(part.name(), new Transformation(new Vector3f(j.position()), new Quaternionf(j.rotation()),
                        new Vector3f(rigScale, rigScale, rigScale), none));
            }
        } else {
            float armWidth = s.palette.isSlim() ? 0.1875f : 0.25f;
            for (SkinPalette.Segment segment : SkinPalette.Segment.values()) {
                EmotePart part = segment.part();
                float h = (segment.rowTo() - segment.rowFrom()) / 16f;
                float fromTop = (segment.rowFrom() + segment.rowTo()) / 32f;
                float cy;
                float w;
                if (part == EmotePart.BODY) {
                    cy = 0.75f - fromTop;
                    w = 0.5f;
                } else if (part.isArm()) {
                    cy = 0.125f - fromTop;
                    w = armWidth;
                } else {
                    cy = -fromTop;
                    w = 0.25f;
                }
                HumanoidPose.Joint j = joints.get(part);
                out.put(segment.name(), new Transformation(j.point(0, cy, 0, rigScale), new Quaternionf(j.rotation()),
                        new Vector3f(w, h, 0.25f).mul(rigScale), none));
            }
        }
        // player head: the skull is drawn 0.25 * size below the display origin, so the origin is moved up to center it
        HumanoidPose.Joint neck = joints.get(EmotePart.HEAD);
        Quaternionf headRotation = new Quaternionf(neck.rotation()).rotateY((float) Math.toRadians(headYawOffset));
        out.put(HEAD, new Transformation(neck.point(0, 0.25f + headYOffset * headScale, 0, rigScale), headRotation,
                new Vector3f(headScale * rigScale), none));
        return out;
    }

    // ------------------------------------------------------------------ events

    private void cancelIf(Player player, boolean condition) {
        Session s = sessions.get(player.getUniqueId());
        if (s != null && condition) {
            end(s, EndReason.CANCELLED, true);
        }
    }

    private EmoteDefinition.Cancel cancelOf(Player player) {
        Session s = sessions.get(player.getUniqueId());
        return s == null ? null : s.definition.cancel();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSneak(PlayerToggleSneakEvent event) {
        EmoteDefinition.Cancel c = cancelOf(event.getPlayer());
        if (c != null) {
            cancelIf(event.getPlayer(), event.isSneaking() && c.sneak());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJump(PlayerStatisticIncrementEvent event) {
        if (event.getStatistic() != Statistic.JUMP) {
            return;
        }
        EmoteDefinition.Cancel c = cancelOf(event.getPlayer());
        if (c != null) {
            cancelIf(event.getPlayer(), c.jump());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player) {
            EmoteDefinition.Cancel c = cancelOf(player);
            if (c != null) {
                cancelIf(player, c.damage());
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHeld(PlayerItemHeldEvent event) {
        EmoteDefinition.Cancel c = cancelOf(event.getPlayer());
        if (c != null) {
            cancelIf(event.getPlayer(), c.itemChange());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        EmoteDefinition.Cancel c = cancelOf(event.getPlayer());
        if (c != null) {
            cancelIf(event.getPlayer(), c.itemChange());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        EmoteDefinition.Cancel c = cancelOf(event.getPlayer());
        if (c != null) {
            cancelIf(event.getPlayer(), c.itemChange());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Session s = sessions.get(event.getPlayer().getUniqueId());
        if (s == null || event.getTo() == null) {
            return;
        }
        if (event.getFrom().getWorld() != event.getTo().getWorld() || event.getFrom().distanceSquared(event.getTo()) > 1.0) {
            end(s, EndReason.INTERRUPTED, false);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGameMode(PlayerGameModeChangeEvent event) {
        Session s = sessions.get(event.getPlayer().getUniqueId());
        if (s != null && event.getNewGameMode() == GameMode.SPECTATOR) {
            end(s, EndReason.INTERRUPTED, false);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        Session s = sessions.get(event.getPlayer().getUniqueId());
        if (s != null) {
            end(s, EndReason.INTERRUPTED, false);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        Session s = sessions.get(event.getEntity().getUniqueId());
        if (s != null) {
            end(s, EndReason.INTERRUPTED, false);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(PlayerQuitEvent event) {
        Session s = sessions.get(event.getPlayer().getUniqueId());
        if (s != null) {
            end(s, EndReason.INTERRUPTED, false);
        }
        // forget the viewer in every other session
        for (Session other : sessions.values()) {
            other.hiddenFrom.remove(event.getPlayer().getUniqueId());
            other.bedrockViewers.remove(event.getPlayer().getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player viewer = event.getPlayer();
        for (Session s : sessions.values()) {
            Player emoting = Bukkit.getPlayer(s.player);
            if (!s.isModelEmote() && emoting != null) {
                hideFrom(viewer, emoting, s);
            }
        }
    }
}
