package etcodehome.freeterraforged.client.voxy;

import etcodehome.freeterraforged.FTFCommon;
import java.lang.reflect.Field;
import me.cortex.voxy.client.config.VoxyConfig;
import me.cortex.voxy.common.world.WorldEngine;
import net.minecraft.client.Minecraft;
import org.jetbrains.annotations.Nullable;

/**
 * Computes how far out each Voxy LOD level should be synthesized based on Voxy's subdivision rule,
 * window height, FOV, and {@link FTFVoxyConfig}.
 */
public record FTFVoxyDetailRule(int[] reach) {
	private static final double SPLIT = Math.sqrt(2.8);
	private static final double DEFAULT_SECTION_RENDER_DISTANCE = 16.0;
	private static final double DEFAULT_SUBDIVISION_SIZE = 64.0;
	/** Minimum reach floor (blocks) per LOD level at detail=1.0 so nearby terrain always gets fine LODs. */
	private static final int[] MIN_NEAR_REACH = {512, 1024, 2048, 4096, 4096};

	private static volatile boolean fieldsResolved;
	private static volatile @Nullable Field sectionRenderDistanceField;
	private static volatile @Nullable Field subDivisionSizeField;

	public static FTFVoxyDetailRule current(Minecraft mc, FTFVoxyConfig config) {
		VoxyConfig voxyCfg = VoxyConfig.CONFIG;
		double sectionRenderDistance = Math.max(1.0, readNumericField(voxyCfg, true, DEFAULT_SECTION_RENDER_DISTANCE));
		double subDivisionSize = Math.max(1.0, readNumericField(voxyCfg, false, DEFAULT_SUBDIVISION_SIZE));
		int windowHeight = Math.max(1, mc.getWindow().getHeight());
		int fov = Math.max(10, mc.options.fov().get());
		return compute(sectionRenderDistance, subDivisionSize, windowHeight, fov, config.finestLevel, config.detail);
	}

	private static double readNumericField(@Nullable VoxyConfig cfg, boolean renderDistance, double fallback) {
		if (cfg == null) {
			return fallback;
		}
		if (!fieldsResolved) {
			resolveFields(cfg.getClass());
		}
		Field field = renderDistance ? sectionRenderDistanceField : subDivisionSizeField;
		if (field == null) {
			return fallback;
		}
		try {
			Object value = field.get(cfg);
			if (value instanceof Number num) {
				double d = num.doubleValue();
				if (Double.isFinite(d) && d > 0.0) {
					return d;
				}
			}
		} catch (IllegalAccessException | RuntimeException e) {
			FTFCommon.LOGGER.warn("[FTF-Voxy] Failed reading VoxyConfig.{}: {}", field.getName(), e.toString());
		}
		return fallback;
	}

	private static synchronized void resolveFields(Class<?> configClass) {
		if (fieldsResolved) {
			return;
		}
		sectionRenderDistanceField = findField(configClass, "sectionRenderDistance");
		subDivisionSizeField = findField(configClass, "subDivisionSize");
		fieldsResolved = true;
	}

	private static @Nullable Field findField(Class<?> cls, String name) {
		try {
			Field field = cls.getField(name);
			field.setAccessible(true);
			return field;
		} catch (NoSuchFieldException e) {
			try {
				Field field = cls.getDeclaredField(name);
				field.setAccessible(true);
				return field;
			} catch (NoSuchFieldException ignored) {
				FTFCommon.LOGGER.warn("[FTF-Voxy] VoxyConfig field '{}' not found; using default.", name);
				return null;
			}
		}
	}

	public static FTFVoxyDetailRule compute(
			double sectionRenderDistance,
			double subDivisionSize,
			int windowHeight,
			int fovDegrees,
			int finestLevel,
			float detail
	) {
		int maxLvl = WorldEngine.MAX_LOD_LAYER;
		int renderReach = (int) Math.max(32.0, sectionRenderDistance * (32 << maxLvl));
		double focal = windowHeight / 2.0 / Math.tan(Math.toRadians(fovDegrees) / 2.0);
		int[] reach = new int[maxLvl + 1];
		reach[maxLvl] = renderReach;
		int clampedFinest = Math.max(0, Math.min(finestLevel, maxLvl));
		for (int lvl = maxLvl - 1; lvl >= clampedFinest; lvl--) {
			int parentSide = 32 << (lvl + 1);
			double split = SPLIT * parentSide * focal / Math.max(1.0, subDivisionSize) * detail;
			int floorReach = Math.min(renderReach, (int) Math.round(MIN_NEAR_REACH[lvl] * detail));
			reach[lvl] = Math.min(renderReach, Math.max(floorReach, (int) split));
		}
		return new FTFVoxyDetailRule(reach);
	}
}
