package etcodehome.freeterraforged.world.worldgen.geology;

import etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette.Role;
import etcodehome.freeterraforged.world.worldgen.surface.rule.GeologicalSurfaceRules;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Selects cliff accents darker than the whole regional sequence, or a custom light-to-dark palette gradient. */
final class CreviceShading {
    private static final List<Role> ROCK_ROLES = List.of(Role.PRIMARY, Role.SECONDARY, Role.CONTRAST);
    // Mean RGB of the vanilla 1.21.1 side textures. Several distinct rocks share a
    // map color, and calcite's map color is darker than diorite's.
    private static final Map<Block, Integer> ROCK_COLORS = Map.ofEntries(
        Map.entry(Blocks.STONE, 0x7E7E7E),
        Map.entry(Blocks.ANDESITE, 0x888889),
        Map.entry(Blocks.DIORITE, 0xBDBCBD),
        Map.entry(Blocks.GRANITE, 0x956756),
        Map.entry(Blocks.CALCITE, 0xDFE0DD),
        Map.entry(Blocks.TUFF, 0x6C6D67),
        Map.entry(Blocks.DRIPSTONE_BLOCK, 0x866C5D),
        Map.entry(Blocks.PACKED_MUD, 0x8E6B50),
        Map.entry(Blocks.DIRT, 0x866043),
        Map.entry(Blocks.COARSE_DIRT, 0x77553B),
        Map.entry(Blocks.ROOTED_DIRT, 0x90674C),
        Map.entry(Blocks.MUD, 0x3C393C),
        Map.entry(Blocks.MOSS_BLOCK, 0x596D2D),
        Map.entry(Blocks.COBBLESTONE, 0x7F7F7F),
        Map.entry(Blocks.COBBLED_DEEPSLATE, 0x4D4D50),
        Map.entry(Blocks.MOSSY_COBBLESTONE, 0x6E765E),
        Map.entry(Blocks.DEEPSLATE, 0x505053),
        Map.entry(Blocks.POLISHED_DEEPSLATE, 0x484949),
        Map.entry(Blocks.BLACKSTONE, 0x2A2429),
        Map.entry(Blocks.COAL_BLOCK, 0x101010),
        Map.entry(Blocks.OBSIDIAN, 0x0F0B19),
        Map.entry(Blocks.BLACK_CONCRETE, 0x080A0F),
        Map.entry(Blocks.BLACK_WOOL, 0x15151A),
        Map.entry(Blocks.BLACK_TERRACOTTA, 0x251710),
        Map.entry(Blocks.POLISHED_BLACKSTONE, 0x353139),
        Map.entry(Blocks.BASALT, 0x49494E),
        Map.entry(Blocks.SMOOTH_BASALT, 0x49484E),
        Map.entry(Blocks.SMOOTH_QUARTZ, 0xEDE6E0),
        Map.entry(Blocks.SANDSTONE, 0xD8CB9C),
        Map.entry(Blocks.RED_SANDSTONE, 0xBB631D),
        Map.entry(Blocks.TERRACOTTA, 0x985E44),
        Map.entry(Blocks.BROWN_TERRACOTTA, 0x4D3324),
        Map.entry(Blocks.WHITE_TERRACOTTA, 0xD2B2A1),
        Map.entry(Blocks.RED_TERRACOTTA, 0x8F3D2F),
        Map.entry(Blocks.ORANGE_TERRACOTTA, 0xA25426),
        Map.entry(Blocks.YELLOW_TERRACOTTA, 0xBA8523),
        Map.entry(Blocks.LIGHT_GRAY_TERRACOTTA, 0x876B62),
        Map.entry(Blocks.GRAY_TERRACOTTA, 0x3A2A24),
        Map.entry(Blocks.CYAN_TERRACOTTA, 0x575B5B),
        Map.entry(Blocks.LIGHT_BLUE_TERRACOTTA, 0x716D8A),
        Map.entry(Blocks.PURPLE_TERRACOTTA, 0x764656),
        Map.entry(Blocks.MAGENTA_TERRACOTTA, 0x96586D),
        Map.entry(Blocks.GREEN_TERRACOTTA, 0x4C532A));

    private static final List<Tone> ACCENTS = List.of(Blocks.DIORITE, Blocks.ANDESITE, Blocks.STONE, Blocks.GRANITE,
        Blocks.TUFF, Blocks.DEEPSLATE, Blocks.BASALT, Blocks.BLACKSTONE, Blocks.COAL_BLOCK).stream()
        .map(block -> Tone.fromRgb(block.defaultBlockState(), ROCK_COLORS.get(block))).toList();
    private static final Map<Block, Tone> ROCK_TONES = buildRockTones();

    private static Map<Block, Tone> buildRockTones() {
        Map<Block, Tone> tones = new IdentityHashMap<>(ROCK_COLORS.size() * 2);
        ROCK_COLORS.forEach((block, rgb) -> tones.put(block, Tone.fromRgb(block.defaultBlockState(), rgb)));
        return tones;
    }

    private final Map<RegionalSequence, Tone> fullPaletteFloors = new EnumMap<>(RegionalSequence.class);
    private final Map<RegionalSequence, Tone> orePaletteFloors = new EnumMap<>(RegionalSequence.class);
    private final Map<RegionalSequence, List<Tone>> customFullShading = new EnumMap<>(RegionalSequence.class);
    private final Map<RegionalSequence, List<Tone>> customOreShading = new EnumMap<>(RegionalSequence.class);
    private final Set<Block> anyCustomFullShading = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Block> anyCustomOreShading = Collections.newSetFromMap(new IdentityHashMap<>());

    CreviceShading(Map<RegionalSequence, RegionalPalette> palettes) {
        for (var sequence : RegionalSequence.values()) {
            var palette = palettes.getOrDefault(sequence, RegionalPalette.DEFAULT);
            this.fullPaletteFloors.put(sequence, darkestTone(sequence, palette, false));
            this.orePaletteFloors.put(sequence, darkestTone(sequence, palette, true));
            List<Tone> fullCustom = customTones(palette, false);
            List<Tone> oreCustom = customTones(palette, true);
            this.customFullShading.put(sequence, fullCustom);
            this.customOreShading.put(sequence, oreCustom);
            for (Tone tone : fullCustom) {
                this.anyCustomFullShading.add(tone.block().getBlock());
            }
            for (Tone tone : oreCustom) {
                this.anyCustomOreShading.add(tone.block().getBlock());
            }
        }
    }

    BlockState shade(BlockState rock, RegionalSequence sequence, double strength, boolean oreCompatibleOnly) {
        List<Tone> custom = (oreCompatibleOnly ? this.customOreShading : this.customFullShading).get(sequence);
        if (custom != null && !custom.isEmpty()) {
            return shadeWithGradient(rock, custom, strength);
        }
        Tone original = Tone.of(rock);
        Tone darkest = (oreCompatibleOnly ? this.orePaletteFloors : this.fullPaletteFloors).get(sequence);
        if (original == null || darkest == null) return rock;
        // Weathering or an intrusion can put an even darker rock on the face.
        Tone reference = original.brightness() < darkest.brightness() ? original : darkest;
        double brightness = reference.brightness();
        double ceiling = brightness - Math.max(5, 0.10 * brightness);
        double dim = 0.80 - 0.15 * strength;
        double r = reference.red() * dim;
        double g = reference.green() * dim;
        double b = reference.blue() * dim;
        double bestDistance = Double.POSITIVE_INFINITY;
        BlockState best = rock;
        for (Tone tone : ACCENTS) {
            if (tone.brightness() > ceiling
                || (oreCompatibleOnly && !tone.block().is(BlockTags.STONE_ORE_REPLACEABLES))) continue;
            double distance = tone.distanceTo(r, g, b);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = tone.block();
            }
        }
        return best;
    }

    static boolean isDarker(BlockState candidate, BlockState current) {
        Tone candidateTone = Tone.of(candidate);
        Tone currentTone = Tone.of(current);
        return candidateTone != null && (currentTone == null || candidateTone.brightness() < currentTone.brightness() - 1.0);
    }

    boolean couldBeCustomShadingBlock(BlockState state, boolean oreCompatibleOnly) {
        return (oreCompatibleOnly ? this.anyCustomOreShading : this.anyCustomFullShading).contains(state.getBlock());
    }

    boolean isCustomShadingBlock(RegionalSequence sequence, BlockState state, boolean oreCompatibleOnly) {
        List<Tone> custom = (oreCompatibleOnly ? this.customOreShading : this.customFullShading).get(sequence);
        if (custom == null || custom.isEmpty()) return false;
        for (int i = 0; i < custom.size(); i++) {
            if (custom.get(i).block().is(state.getBlock())) return true;
        }
        return false;
    }

    private static BlockState shadeWithGradient(BlockState rock, List<Tone> custom, double strength) {
        Tone original = Tone.of(rock);
        int start = 0;
        int size = custom.size();
        if (original != null) {
            double threshold = original.brightness() - 1.0;
            // custom is sorted in descending order of brightness.
            while (start < size && !(custom.get(start).brightness() < threshold)) {
                start++;
            }
        }
        int eligibleCount = size - start;
        if (eligibleCount <= 0) return rock;
        double t = Math.clamp((strength - 0.22) / 0.72, 0, 1);
        int index = Math.min(eligibleCount - 1, (int) Math.floor(t * eligibleCount));
        return custom.get(start + index).block();
    }

    private static List<Tone> customTones(RegionalPalette palette, boolean oreCompatibleOnly) {
        if (palette.shading().isEmpty()) return List.of();
        var states = new LinkedHashSet<BlockState>();
        for (var id : palette.shading()) {
            BlockState state = RegionalPalette.resolve(id, Role.SHADING);
            if (state != null && (!oreCompatibleOnly || state.is(BlockTags.STONE_ORE_REPLACEABLES))) {
                states.add(state);
            }
        }
        if (states.isEmpty()) return List.of();
        List<Tone> tones = new ArrayList<>(states.size());
        for (BlockState state : states) {
            Tone tone = Tone.of(state);
            tones.add(tone != null ? tone : new Tone(state, 0, 0, 0));
        }
        tones.sort(Comparator.comparingDouble(Tone::brightness).reversed());
        return List.copyOf(tones);
    }

    private static @Nullable Tone darkestTone(RegionalSequence sequence, RegionalPalette palette, boolean oreCompatibleOnly) {
        var states = new LinkedHashSet<BlockState>();
        for (Role role : ROCK_ROLES) {
            var overrides = palette.blocks(role).stream().map(RegionalPalette::resolve).filter(Objects::nonNull).toList();
            var eligible = oreCompatibleOnly
                ? overrides.stream().filter(block -> block.is(BlockTags.STONE_ORE_REPLACEABLES)).toList() : overrides;
            states.addAll(eligible);
            // Beds fall back to their native rock when a role has no override or the override cannot host ores.
            if (eligible.isEmpty() || eligible.size() < overrides.size()) {
                for (RockType type : sequence.defaultRocks(role)) {
                    states.add(GeologicalSurfaceRules.materialFor(type, oreCompatibleOnly));
                }
            }
        }
        Tone darkest = null;
        for (BlockState state : states) {
            Tone tone = Tone.of(state);
            if (tone == null) return null;
            if (darkest == null || tone.brightness() < darkest.brightness()) darkest = tone;
        }
        return darkest;
    }

    private record Tone(BlockState block, int red, int green, int blue) {
        private static @Nullable Tone of(BlockState block) {
            Tone cached = ROCK_TONES.get(block.getBlock());
            if (cached != null) return cached;
            MapColor color = block.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            return color == MapColor.NONE ? null : fromRgb(block, color.col);
        }

        private static Tone fromRgb(BlockState block, int rgb) {
            return new Tone(block, rgb >> 16 & 255, rgb >> 8 & 255, rgb & 255);
        }

        private double brightness() {
            return this.red * 0.2126 + this.green * 0.7152 + this.blue * 0.0722;
        }

        private double distanceTo(double red, double green, double blue) {
            double dr = this.red - red;
            double dg = this.green - green;
            double db = this.blue - blue;
            return dr * dr + dg * dg + db * db;
        }
    }
}
