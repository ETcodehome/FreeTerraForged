package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.Locale;

import etcodehome.freeterraforged.data.worldgen.preset.PresetManager;
import etcodehome.freeterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.cell.heightmap.Levels;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;

public final class PreviewDetails {
    private PreviewDetails() {
    }

    public static Detail forCell(RenderMode mode, Cell cell, Levels levels, String biomeId) {
        return switch (mode) {
            case BIOME -> new Detail(
                    Component.translatable("freeterraforged.gui.label.previewBiome"),
                    biomeId == null ? "" : biomeId
            );
            case TEMPERATURE -> value("temperature", cell.temperature);
            case MOISTURE -> value("moisture", cell.moisture);
            case EROSION -> value("erosion", cell.erosion);
            case GRADIENT -> value("gradient", cell.gradient);
            case SEDIMENT -> value("sediment", cell.sediment);
            case WEIRDNESS -> value("weirdness", cell.weirdness);
            case CONTINENTALNESS -> value("continentalness", cell.continentalness);
            case BIOME_REGION_EDGE -> value("mask", cell.biomeRegionEdge);
            case BIOME_CELLS -> value("biome_cell", cell.biomeRegionId);
            case MACRO_NOISE -> value("macro_noise", cell.macroBiomeId);
            case TERRAIN_REGION -> new Detail(
                    detailLabel("terrain_type"),
                    terrainName(cell.terrain.getName())
            );
            case HYPSOMETRIC, TOPOGRAPHY -> new Detail(
                    detailLabel("elevation"),
                    "Y=" + levels.scale(cell.height) + " H=" + cell.height
            );
            case CONTINENT_UPLIFT -> value("uplift", cell.waterTable);
            case CONTROL_POINT -> new Detail(detailLabel("control_point"), formatControlPoint(cell.controlPoint));
            case RIVER_ZONE -> new Detail(detailLabel("river_zone"), Component.translatable("freeterraforged.river_zone." + cell.riverZone.name()).getString());
        };
    }

    private static String formatControlPoint(float value) {
        ControlPoints cp = PresetManager.PM.worldSettings.controlPoints;
        String bandName;

        // Compare against live user-tuned ControlPoints thresholds
        if (value <= cp.islandInland) {
            bandName = controlPointLabel("island_inland");
        } else if (value <= cp.islandCoast) {
            bandName = controlPointLabel("island_coast");
        } else if (value <= cp.deepOcean) {
            bandName = controlPointLabel("deep_ocean");
        } else if (value <= cp.shallowOcean) {
            bandName = controlPointLabel("shallow_ocean");
        } else if (value <= cp.beach) {
            bandName = controlPointLabel("beach");
        } else if (value <= cp.coast) {
            bandName = controlPointLabel("coast");
        } else if (value <= cp.inland) {
            bandName = controlPointLabel("near_inland");
        } else {
            bandName = controlPointLabel("far_inland");
        }

        return String.format(Locale.ROOT, "%.4f (%s)", value, bandName);
    }

    private static Component detailLabel(String name) {
        return Component.translatable("freeterraforged.gui.preview.detail." + name);
    }

    private static String controlPointLabel(String name) {
        return Component.translatable("freeterraforged.gui.preview.control_point." + name).getString();
    }

    static String terrainName(String id) {
        if (id == null || id.isEmpty()) {
            return "";
        }
        String normalized = id.toLowerCase(Locale.ROOT);
        String key = "freeterraforged.terrain." + normalized;
        if (Language.getInstance().has(key)) {
            return Component.translatable(key).getString();
        }
        if (normalized.indexOf('-') > 0) {
            String[] parts = normalized.split("-");
            StringBuilder combined = new StringBuilder();
            for (int i = 0; i < parts.length; i++) {
                if (i > 0) {
                    combined.append('-');
                }
                String part = parts[i];
                combined.append(Component.translatableWithFallback("freeterraforged.terrain." + part, part).getString());
            }
            return combined.toString();
        }
        return Component.translatableWithFallback(key, id).getString();
    }

    private static Detail value(String label, float value) {
        return new Detail(detailLabel(label), String.format(Locale.ROOT, "%.4f", value));
    }

    public record Detail(Component label, String value) {
    }
}