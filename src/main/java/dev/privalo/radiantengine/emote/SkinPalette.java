package dev.privalo.radiantengine.emote;

import org.bukkit.Color;
import org.bukkit.Material;

import java.awt.image.BufferedImage;
import java.util.EnumMap;
import java.util.Map;

/**
 * Colors of every body segment of the humanoid emote rig, sampled from the player's real skin (base layer combined
 * with the outer layer: jacket, sleeves, pants). Each limb is split in three horizontal bands (e.g. sleeve, forearm,
 * hand / thigh, shin, shoe) and the torso in two, so the figure keeps the look of the skin.
 */
public final class SkinPalette {

    /** A colored box of the rig. Rows are 0-11 inside the 12 px high limb / torso texture. */
    public enum Segment {
        BODY_UPPER(EmotePart.BODY, 0, 6),
        BODY_LOWER(EmotePart.BODY, 6, 12),
        RIGHT_ARM_UPPER(EmotePart.RIGHT_ARM, 0, 4),
        RIGHT_ARM_MIDDLE(EmotePart.RIGHT_ARM, 4, 8),
        RIGHT_ARM_HAND(EmotePart.RIGHT_ARM, 8, 12),
        LEFT_ARM_UPPER(EmotePart.LEFT_ARM, 0, 4),
        LEFT_ARM_MIDDLE(EmotePart.LEFT_ARM, 4, 8),
        LEFT_ARM_HAND(EmotePart.LEFT_ARM, 8, 12),
        RIGHT_LEG_UPPER(EmotePart.RIGHT_LEG, 0, 4),
        RIGHT_LEG_MIDDLE(EmotePart.RIGHT_LEG, 4, 8),
        RIGHT_LEG_FOOT(EmotePart.RIGHT_LEG, 8, 12),
        LEFT_LEG_UPPER(EmotePart.LEFT_LEG, 0, 4),
        LEFT_LEG_MIDDLE(EmotePart.LEFT_LEG, 4, 8),
        LEFT_LEG_FOOT(EmotePart.LEFT_LEG, 8, 12);

        private final EmotePart part;
        private final int rowFrom;
        private final int rowTo;

        Segment(EmotePart part, int rowFrom, int rowTo) {
            this.part = part;
            this.rowFrom = rowFrom;
            this.rowTo = rowTo;
        }

        public EmotePart part() {
            return part;
        }

        public int rowFrom() {
            return rowFrom;
        }

        public int rowTo() {
            return rowTo;
        }
    }

    private final Map<Segment, Color> colors;
    private final boolean slim;
    private final boolean fromSkin;

    private SkinPalette(Map<Segment, Color> colors, boolean slim, boolean fromSkin) {
        this.colors = colors;
        this.slim = slim;
        this.fromSkin = fromSkin;
    }

    public Color color(Segment segment) {
        return colors.get(segment);
    }

    public boolean isSlim() {
        return slim;
    }

    /** False for the default palette (no skin downloaded yet, offline mode or download disabled). */
    public boolean isFromSkin() {
        return fromSkin;
    }

    /** Classic default look (teal shirt, skin-colored hands, blue pants, dark shoes). */
    public static SkinPalette fallback(boolean slim, Color shirt, Color skin, Color pants, Color shoes) {
        Map<Segment, Color> map = new EnumMap<>(Segment.class);
        for (Segment s : Segment.values()) {
            Color c;
            if (s.part() == EmotePart.BODY) {
                c = shirt;
            } else if (s.part().isArm()) {
                c = s.rowFrom() >= 8 ? skin : shirt;
            } else {
                c = s.rowFrom() >= 8 ? shoes : pants;
            }
            map.put(s, c);
        }
        return new SkinPalette(map, slim, false);
    }

    /** Samples a 64x64 (or legacy 64x32) skin texture. */
    public static SkinPalette fromImage(BufferedImage image, boolean slim) {
        boolean legacy = image.getHeight() < 64;
        int armWidth = slim ? 3 : 4;
        Map<Segment, Color> map = new EnumMap<>(Segment.class);
        for (Segment s : Segment.values()) {
            int[] base;
            int[] overlay;
            switch (s.part()) {
                case BODY -> {
                    base = new int[]{20, 20, 8};
                    overlay = legacy ? null : new int[]{20, 36, 8};
                }
                case RIGHT_ARM -> {
                    base = new int[]{44, 20, armWidth};
                    overlay = legacy ? null : new int[]{44, 36, armWidth};
                }
                case LEFT_ARM -> {
                    base = legacy ? new int[]{44, 20, 4} : new int[]{36, 52, armWidth};
                    overlay = legacy ? null : new int[]{52, 52, armWidth};
                }
                case RIGHT_LEG -> {
                    base = new int[]{4, 20, 4};
                    overlay = legacy ? null : new int[]{4, 36, 4};
                }
                default -> {
                    base = legacy ? new int[]{4, 20, 4} : new int[]{20, 52, 4};
                    overlay = legacy ? null : new int[]{4, 52, 4};
                }
            }
            map.put(s, average(image, base, overlay, s.rowFrom(), s.rowTo()));
        }
        return new SkinPalette(map, slim, true);
    }

    /** Average color of the front face rows, outer layer pixels replacing the base ones when they are opaque. */
    private static Color average(BufferedImage image, int[] base, int[] overlay, int rowFrom, int rowTo) {
        long r = 0;
        long g = 0;
        long b = 0;
        int n = 0;
        for (int row = rowFrom; row < rowTo; row++) {
            for (int col = 0; col < base[2]; col++) {
                int argb = pixel(image, base[0] + col, base[1] + row);
                if (overlay != null) {
                    int over = pixel(image, overlay[0] + col, overlay[1] + row);
                    if ((over >>> 24) >= 128) {
                        argb = over;
                    }
                }
                if ((argb >>> 24) == 0) {
                    continue;
                }
                r += (argb >> 16) & 0xFF;
                g += (argb >> 8) & 0xFF;
                b += argb & 0xFF;
                n++;
            }
        }
        if (n == 0) {
            return Color.fromRGB(0x7F7F7F);
        }
        return Color.fromRGB((int) (r / n), (int) (g / n), (int) (b / n));
    }

    private static int pixel(BufferedImage image, int x, int y) {
        if (x < 0 || y < 0 || x >= image.getWidth() || y >= image.getHeight()) {
            return 0;
        }
        return image.getRGB(x, y);
    }

    // ------------------------------------------------------------------ fallback blocks (no resource pack)

    private static final Object[][] BLOCKS = {
            {Material.WHITE_CONCRETE, 0xCFD5D6}, {Material.LIGHT_GRAY_CONCRETE, 0x7D7D73}, {Material.GRAY_CONCRETE, 0x36393D},
            {Material.BLACK_CONCRETE, 0x080A0F}, {Material.BROWN_CONCRETE, 0x603C20}, {Material.RED_CONCRETE, 0x8E2121},
            {Material.ORANGE_CONCRETE, 0xE06101}, {Material.YELLOW_CONCRETE, 0xF1AF15}, {Material.LIME_CONCRETE, 0x5EA918},
            {Material.GREEN_CONCRETE, 0x495B24}, {Material.CYAN_CONCRETE, 0x157788}, {Material.LIGHT_BLUE_CONCRETE, 0x2489C7},
            {Material.BLUE_CONCRETE, 0x2C2E8F}, {Material.PURPLE_CONCRETE, 0x64209C}, {Material.MAGENTA_CONCRETE, 0xA9309F},
            {Material.PINK_CONCRETE, 0xD5658F}, {Material.WHITE_TERRACOTTA, 0xD1B2A1}, {Material.TERRACOTTA, 0x985E43},
            {Material.LIGHT_GRAY_TERRACOTTA, 0x876B62}, {Material.BROWN_TERRACOTTA, 0x4D3324}, {Material.ORANGE_TERRACOTTA, 0xA05325},
            {Material.YELLOW_TERRACOTTA, 0xBA8523}, {Material.RED_TERRACOTTA, 0x8F3D2E}, {Material.PINK_TERRACOTTA, 0xA14E4E},
            {Material.CYAN_TERRACOTTA, 0x575B5B}, {Material.BLUE_TERRACOTTA, 0x4A3B5B}, {Material.GRAY_TERRACOTTA, 0x392A23},
            {Material.BLACK_TERRACOTTA, 0x251610}, {Material.GREEN_TERRACOTTA, 0x4C532A}, {Material.SMOOTH_SANDSTONE, 0xE0D6AA},
            {Material.BIRCH_PLANKS, 0xC0AF79}, {Material.OAK_PLANKS, 0xA2834F}, {Material.SPRUCE_PLANKS, 0x735531},
            {Material.DARK_OAK_PLANKS, 0x432B14}, {Material.MUSHROOM_STEM, 0xCBC4B9}, {Material.LIGHT_BLUE_WOOL, 0x3AAFD9},
            {Material.CYAN_WOOL, 0x158991}, {Material.BLUE_WOOL, 0x35399D}, {Material.LIME_WOOL, 0x70B919}, {Material.PINK_WOOL, 0xED8DAC}
    };

    /** Closest vanilla block to a color, used when the resource pack has no tintable skin cube. */
    public static Material closestBlock(Color color) {
        Material best = Material.WHITE_CONCRETE;
        double bestDistance = Double.MAX_VALUE;
        for (Object[] entry : BLOCKS) {
            int rgb = (int) entry[1];
            double dr = ((rgb >> 16) & 0xFF) - color.getRed();
            double dg = ((rgb >> 8) & 0xFF) - color.getGreen();
            double db = (rgb & 0xFF) - color.getBlue();
            // weighted euclidean distance (perceived brightness)
            double d = 0.3 * dr * dr + 0.59 * dg * dg + 0.11 * db * db;
            if (d < bestDistance) {
                bestDistance = d;
                best = (Material) entry[0];
            }
        }
        return best;
    }
}
