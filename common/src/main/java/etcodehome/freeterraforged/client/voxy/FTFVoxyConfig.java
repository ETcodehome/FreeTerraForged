package etcodehome.freeterraforged.client.voxy;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.platform.ConfigUtil;
import etcodehome.freeterraforged.world.worldgen.lod.FTFLodTileGenerator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.util.Mth;

/**
 * Configuration for FreeTerraForged's native Voxy Overworld seedgen integration.
 * Stored under {@code config/freeterraforged/voxy_seedgen.json}.
 */
public final class FTFVoxyConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	public static final String FILE_NAME = "voxy_seedgen.json";
	public static final String DEFAULT_DECORATION = "trees=true";

	public boolean enabled = true;
	/** Worker thread count; 0 selects automatically based on CPU cores and heap size. */
	public int threads = 0;
	/** Scales how far finer Voxy LOD layers reach (0.1 to 1.0). */
	public float detail = 1.0F;
	/** Finest LOD level to synthesize (0 = 1 block/voxel, 1 = 2 blocks/voxel, up to 4). */
	public int finestLevel = 0;
	/** Biome border dither radius in blocks (0 to 32). */
	public int biomeBlend = FTFLodTileGenerator.DEFAULT_BIOME_BLEND;
	/** Whether to populate distant terrain with biome trees (real at LOD 0-2, canopy at LOD 3-4). */
	public boolean trees = true;

	public int resolvedThreadCount() {
		if (this.threads > 0) {
			return Mth.clamp(this.threads, 1, 16);
		}
		int cores = Runtime.getRuntime().availableProcessors();
		int byCores = Math.max(1, cores / 2 - 1);
		long maxHeapMiB = Math.max(512L, Runtime.getRuntime().maxMemory() / (1024L * 1024L));
		int byHeap = (int) Math.max(1L, maxHeapMiB / 2048L);
		return Mth.clamp(Math.min(byCores, byHeap), 1, 8);
	}

	public String decorationKey() {
		return "trees=" + this.trees;
	}

	public FTFVoxyConfig sanitized() {
		this.threads = Mth.clamp(this.threads, 0, 16);
		this.detail = Mth.clamp(this.detail, 0.1F, 1.0F);
		this.finestLevel = Mth.clamp(this.finestLevel, 0, FTFLodTileGenerator.LEVELS - 1);
		this.biomeBlend = Mth.clamp(this.biomeBlend, 0, FTFLodTileGenerator.MAX_BIOME_BLEND);
		return this;
	}

	public static FTFVoxyConfig load() {
		Path path = ConfigUtil.ftf(FILE_NAME);
		if (!Files.exists(path)) {
			FTFVoxyConfig defaults = new FTFVoxyConfig().sanitized();
			defaults.save();
			return defaults;
		}
		try {
			FTFVoxyConfig loaded = GSON.fromJson(Files.readString(path), FTFVoxyConfig.class);
			return (loaded == null ? new FTFVoxyConfig() : loaded).sanitized();
		} catch (Exception e) {
			FTFCommon.LOGGER.warn("[FTF-Voxy] Failed to read {}, using defaults: {}", path, e.getMessage());
			return new FTFVoxyConfig().sanitized();
		}
	}

	public void save() {
		Path path = ConfigUtil.ftf(FILE_NAME);
		try {
			Files.createDirectories(path.getParent());
			Files.writeString(path, GSON.toJson(this));
		} catch (IOException e) {
			FTFCommon.LOGGER.warn("[FTF-Voxy] Failed to write {}: {}", path, e.getMessage());
		}
	}
}
