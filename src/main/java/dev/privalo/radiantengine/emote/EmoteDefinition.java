package dev.privalo.radiantengine.emote;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Emote from emotes.yml: keyframed poses of the humanoid rig plus the animation used when the player wears a model.
 *
 * @param id             emote id (permission radiantengine.emote.&lt;id&gt;)
 * @param displayName    MiniMessage name shown in messages and in /radiant emotes
 * @param duration       length in ticks (last keyframe when not set)
 * @param loop           repeat until cancelled
 * @param loopStart      tick where every repetition restarts (lets an emote enter a pose once and then loop it)
 * @param headLook       the head follows where the player looks (on top of the keyframes)
 * @param modelAnimation Blockbench animation played instead when the player is disguised
 * @param sound          sound played when the emote starts (may be null)
 * @param cancel         actions that stop the emote
 * @param tracks         keyframes per part (sorted by time)
 */
public record EmoteDefinition(String id, String displayName, int duration, boolean loop, int loopStart, boolean headLook,
                              String modelAnimation, String sound, Cancel cancel,
                              Map<EmotePart, List<Keyframe>> tracks) {

    /** What stops the emote. Death, quit, world change and teleports always stop it. */
    public record Cancel(boolean move, boolean jump, boolean sneak, boolean damage, boolean itemChange) {

        public static Cancel from(ConfigurationSection s, Cancel def) {
            if (s == null) {
                return def;
            }
            return new Cancel(s.getBoolean("move", def.move()), s.getBoolean("jump", def.jump()),
                    s.getBoolean("sneak", def.sneak()), s.getBoolean("damage", def.damage()),
                    s.getBoolean("item-change", def.itemChange()));
        }
    }

    public enum Ease {
        LINEAR,
        SMOOTH,
        STEP;

        static Ease parse(Object o, Ease def) {
            if (o == null) {
                return def;
            }
            try {
                return valueOf(String.valueOf(o).trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return def;
            }
        }

        double apply(double a) {
            return switch (this) {
                case LINEAR -> a;
                case SMOOTH -> a * a * (3 - 2 * a);
                case STEP -> a < 1 ? 0 : 1;
            };
        }
    }

    /** Pose of one part at one moment. Rotations in degrees, positions in blocks. */
    public record Keyframe(double time, double rx, double ry, double rz, double px, double py, double pz, Ease ease) {
    }

    /** Sampled pose (rotation in degrees, offset in blocks). */
    public record Pose(double rx, double ry, double rz, double px, double py, double pz) {
        public static final Pose ZERO = new Pose(0, 0, 0, 0, 0, 0);
    }

    /** Maps an elapsed time to the animation time (wrapping loops from {@code loopStart}). */
    public double timeAt(double elapsed) {
        if (!loop || elapsed < duration) {
            return Math.min(elapsed, duration);
        }
        double span = Math.max(1, duration - loopStart);
        return loopStart + (elapsed - loopStart) % span;
    }

    public Pose sample(EmotePart part, double time) {
        List<Keyframe> frames = tracks.get(part);
        if (frames == null || frames.isEmpty()) {
            return Pose.ZERO;
        }
        Keyframe first = frames.get(0);
        if (time <= first.time()) {
            return pose(first);
        }
        for (int i = 1; i < frames.size(); i++) {
            Keyframe b = frames.get(i);
            if (time <= b.time()) {
                Keyframe a = frames.get(i - 1);
                double span = b.time() - a.time();
                double t = span <= 0 ? 1 : b.ease().apply((time - a.time()) / span);
                return new Pose(lerp(a.rx(), b.rx(), t), lerp(a.ry(), b.ry(), t), lerp(a.rz(), b.rz(), t),
                        lerp(a.px(), b.px(), t), lerp(a.py(), b.py(), t), lerp(a.pz(), b.pz(), t));
            }
        }
        return pose(frames.get(frames.size() - 1));
    }

    private static Pose pose(Keyframe k) {
        return new Pose(k.rx(), k.ry(), k.rz(), k.px(), k.py(), k.pz());
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    /** True when some keyframe moves the head (then head-look is applied on top with less weight). */
    public boolean animatesHead() {
        List<Keyframe> frames = tracks.get(EmotePart.HEAD);
        return frames != null && !frames.isEmpty();
    }

    /**
     * Parses one emote section. Invalid keyframes are skipped and reported in {@code warnings}.
     */
    public static EmoteDefinition fromSection(String id, ConfigurationSection s, Cancel defaultCancel, List<String> warnings) {
        String key = id.toLowerCase(Locale.ROOT);
        Map<EmotePart, List<Keyframe>> tracks = new EnumMap<>(EmotePart.class);
        ConfigurationSection kf = s.getConfigurationSection("keyframes");
        double last = 0;
        if (kf != null) {
            for (String partName : kf.getKeys(false)) {
                EmotePart part = EmotePart.parse(partName);
                if (part == null) {
                    warnings.add("[" + key + "] parte desconocida '" + partName + "' (usa root, body, head, right_arm, left_arm, right_leg, left_leg)");
                    continue;
                }
                List<Keyframe> frames = new ArrayList<>();
                for (Map<?, ?> map : kf.getMapList(partName)) {
                    Keyframe frame = keyframe(map, warnings, key, partName);
                    if (frame != null) {
                        frames.add(frame);
                        last = Math.max(last, frame.time());
                    }
                }
                frames.sort((a, b) -> Double.compare(a.time(), b.time()));
                if (!frames.isEmpty()) {
                    tracks.put(part, Collections.unmodifiableList(frames));
                }
            }
        }
        int duration = s.getInt("duration", (int) Math.ceil(last));
        if (duration <= 0) {
            duration = 20;
            if (tracks.isEmpty()) {
                warnings.add("[" + key + "] no tiene keyframes; solo funcionara con modelos (model-animation)");
            }
        }
        return new EmoteDefinition(key,
                s.getString("display-name", key),
                Math.min(duration, 20 * 60 * 10),
                s.getBoolean("loop", false),
                Math.max(0, Math.min(s.getInt("loop-start", 0), Math.min(duration, 20 * 60 * 10) - 1)),
                s.getBoolean("head-look", true),
                s.getString("model-animation", key),
                s.getString("sound"),
                Cancel.from(s.getConfigurationSection("cancel-on"), defaultCancel),
                Collections.unmodifiableMap(tracks));
    }

    private static Keyframe keyframe(Map<?, ?> map, List<String> warnings, String id, String part) {
        Object t = map.get("t");
        if (t == null) {
            t = map.get("time");
        }
        double time;
        try {
            time = t == null ? Double.NaN : Double.parseDouble(String.valueOf(t));
        } catch (NumberFormatException e) {
            time = Double.NaN;
        }
        if (Double.isNaN(time) || time < 0) {
            warnings.add("[" + id + "." + part + "] keyframe sin 't' valido: " + map);
            return null;
        }
        double[] rot = vector(map.get("rot"));
        double[] pos = vector(map.get("pos"));
        if (rot == null && pos == null && map.get("rot") != null) {
            warnings.add("[" + id + "." + part + "] 'rot' debe ser una lista de 3 numeros: " + map);
            return null;
        }
        rot = rot == null ? new double[3] : rot;
        pos = pos == null ? new double[3] : pos;
        return new Keyframe(time, rot[0], rot[1], rot[2], pos[0], pos[1], pos[2], Ease.parse(map.get("ease"), Ease.SMOOTH));
    }

    private static double[] vector(Object o) {
        if (!(o instanceof List<?> list) || list.size() != 3) {
            return null;
        }
        double[] out = new double[3];
        for (int i = 0; i < 3; i++) {
            try {
                out[i] = Double.parseDouble(String.valueOf(list.get(i)));
            } catch (NumberFormatException e) {
                return null;
            }
            if (!Double.isFinite(out[i])) {
                return null;
            }
        }
        return out;
    }
}
