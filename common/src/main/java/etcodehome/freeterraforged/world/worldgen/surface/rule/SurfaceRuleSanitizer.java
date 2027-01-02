package etcodehome.freeterraforged.world.worldgen.surface.rule;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.placement.CaveSurface;
import org.jetbrains.annotations.Nullable;

/**
 * Strips sea-level height-carving {@code minecraft:air} surface rules (such as Expanded
 * Ecosphere's {@code y >= 63 -> minecraft:air} beach/river/ocean trimmer) that assume a
 * datapack's custom {@code overworld/offset} density function keeps coastal terrain flat at
 * sea level.
 *
 * <p>Only removes {@code BlockRuleSource} leaves emitting air when enclosed by an absolute
 * {@code y_above} condition at or near sea level ({@code anchor <= max(63, seaLevel) + 4},
 * {@code add_stone_depth == false}) with no {@code stone_depth}, {@code hole},
 * {@code noise_threshold}, or unknown third-party condition along the path. Legitimate
 * localized air rules (frozen ocean ice holes, volcanic crater pits) and high-altitude
 * plateau/ceiling trimmers are left untouched.
 *
 * <p>Uses instance-derived vanilla classes and unique-type {@link RecordComponent} accessors
 * (zero hardcoded Mojang class/method names or field ordinals) so reflection remains safe across
 * Fabric intermediary and NeoForge Mojang-mapped runtimes.
 */
public final class SurfaceRuleSanitizer {
	public static final int DEFAULT_SEA_LEVEL = 63;
	private static final int SEA_LEVEL_ANCHOR_MARGIN = 4;

	private static final SurfaceRules.SurfaceRule NULL_SURFACE_RULE = (x, y, z) -> null;
	static final SurfaceRules.RuleSource EMPTY_RULE = new SurfaceRules.RuleSource() {
		@Override
		public net.minecraft.util.KeyDispatchDataCodec<? extends SurfaceRules.RuleSource> codec() {
			throw new UnsupportedOperationException("Sanitized empty surface rule is runtime-only");
		}

		@Override
		public SurfaceRules.SurfaceRule apply(SurfaceRules.Context context) {
			return NULL_SURFACE_RULE;
		}
	};

	private static final SurfaceRules.ConditionSource HOLE_INSTANCE = SurfaceRules.hole();
	private static final SurfaceRules.ConditionSource STEEP_INSTANCE = SurfaceRules.steep();
	private static final SurfaceRules.ConditionSource ABOVE_PRELIM_INSTANCE = SurfaceRules.abovePreliminarySurface();
	private static final SurfaceRules.ConditionSource TEMP_INSTANCE = SurfaceRules.temperature();
	private static final SurfaceRules.RuleSource PROBE_STONE = SurfaceRules.state(Blocks.STONE.defaultBlockState());

	private static final Class<?> TEST_RULE_CLASS = SurfaceRules.ifTrue(HOLE_INSTANCE, PROBE_STONE).getClass();
	private static final Class<?> SEQ_RULE_CLASS = SurfaceRules.sequence(PROBE_STONE, PROBE_STONE).getClass();
	private static final Class<?> BLOCK_RULE_CLASS = PROBE_STONE.getClass();

	private static final Class<?> NOT_COND_CLASS = SurfaceRules.not(HOLE_INSTANCE).getClass();
	private static final Class<?> Y_COND_CLASS = SurfaceRules.yBlockCheck(VerticalAnchor.absolute(0), 0).getClass();
	private static final Class<?> STONE_DEPTH_CLASS =
		SurfaceRules.stoneDepthCheck(0, false, 0, CaveSurface.FLOOR).getClass();
	private static final Class<?> VERTICAL_GRADIENT_CLASS = SurfaceRules.verticalGradient(
		"ftf_probe", VerticalAnchor.absolute(0), VerticalAnchor.absolute(1)
	).getClass();
	private static final Class<?> NOISE_THRESHOLD_CLASS =
		SurfaceRules.noiseCondition(Noises.SURFACE, 0.0D, 1.0D).getClass();
	private static final Class<?> WATER_COND_CLASS = SurfaceRules.waterBlockCheck(0, 0).getClass();
	private static final Class<?> BIOME_COND_CLASS = SurfaceRules.isBiome(Biomes.PLAINS).getClass();

	// Every component looked up here has a unique type in its owning vanilla record.
	private static final @Nullable Method TEST_IF_TRUE = findUniqueRecordAccessor(TEST_RULE_CLASS, SurfaceRules.ConditionSource.class);
	private static final @Nullable Method TEST_THEN_RUN = findUniqueRecordAccessor(TEST_RULE_CLASS, SurfaceRules.RuleSource.class);
	private static final @Nullable Method SEQ_LIST = findUniqueRecordAccessor(SEQ_RULE_CLASS, List.class);
	private static final @Nullable Method BLOCK_STATE = findUniqueRecordAccessor(BLOCK_RULE_CLASS, BlockState.class);
	private static final @Nullable Method NOT_TARGET = findUniqueRecordAccessor(NOT_COND_CLASS, SurfaceRules.ConditionSource.class);
	private static final @Nullable Method Y_ANCHOR = findUniqueRecordAccessor(Y_COND_CLASS, VerticalAnchor.class);
	private static final @Nullable Method Y_ADD_STONE_DEPTH = findUniqueRecordAccessor(Y_COND_CLASS, boolean.class);

	private static final @Nullable Class<?> TB_NAMESPACED_CLASS = findClass("terrablender.worldgen.surface.NamespacedSurfaceRuleSource");
	private static final @Nullable Method TB_BASE_METHOD = findMethodNoArgs(TB_NAMESPACED_CLASS, "base");
	private static final @Nullable Method TB_SOURCES_METHOD = findMethodNoArgs(TB_NAMESPACED_CLASS, "sources");
	private static final @Nullable Constructor<?> TB_CTOR = findConstructor(TB_NAMESPACED_CLASS, SurfaceRules.RuleSource.class, Map.class);

	private SurfaceRuleSanitizer() {}

	public static @Nullable SurfaceRules.RuleSource stripSeaLevelAirCarvers(@Nullable SurfaceRules.RuleSource rule) {
		return stripSeaLevelAirCarvers(rule, DEFAULT_SEA_LEVEL);
	}

	/**
	 * Returns a copy of {@code rule} with unbounded sea-level {@code y_above -> air} branches
	 * removed, or the original {@code rule} instance unchanged when no such branch exists.
	 */
	public static @Nullable SurfaceRules.RuleSource stripSeaLevelAirCarvers(
		@Nullable SurfaceRules.RuleSource rule,
		int seaLevel
	) {
		if (rule == null) {
			return null;
		}
		int maxSeaLevelAnchorY = Math.max(DEFAULT_SEA_LEVEL, seaLevel) + SEA_LEVEL_ANCHOR_MARGIN;
		return sanitizeNode(rule, PathContext.ROOT, maxSeaLevelAnchorY);
	}

	private record PathContext(
		boolean hasSeaLevelYAbove,
		boolean hasStoneDepth,
		boolean hasHoleOrNoise,
		boolean hasUnknownCondition
	) {
		static final PathContext ROOT = new PathContext(false, false, false, false);

		PathContext withCondition(SurfaceRules.ConditionSource cond, int maxSeaLevelAnchorY) {
			if (cond == null) {
				return new PathContext(this.hasSeaLevelYAbove, this.hasStoneDepth, this.hasHoleOrNoise, true);
			}
			Class<?> cls = cond.getClass();
			if (cls == Y_COND_CLASS && Y_ANCHOR != null && Y_ADD_STONE_DEPTH != null) {
				try {
					VerticalAnchor anchor = (VerticalAnchor) Y_ANCHOR.invoke(cond);
					boolean addStoneDepth = (Boolean) Y_ADD_STONE_DEPTH.invoke(cond);
					if (!addStoneDepth && anchor instanceof VerticalAnchor.Absolute abs && abs.y() <= maxSeaLevelAnchorY) {
						return new PathContext(true, this.hasStoneDepth, this.hasHoleOrNoise, this.hasUnknownCondition);
					}
					return this;
				} catch (ReflectiveOperationException | RuntimeException ignored) {
					return new PathContext(this.hasSeaLevelYAbove, this.hasStoneDepth, this.hasHoleOrNoise, true);
				}
			}
			if (cls == STONE_DEPTH_CLASS) {
				return new PathContext(this.hasSeaLevelYAbove, true, this.hasHoleOrNoise, this.hasUnknownCondition);
			}
			if (cond == HOLE_INSTANCE || cls == NOISE_THRESHOLD_CLASS) {
				return new PathContext(this.hasSeaLevelYAbove, this.hasStoneDepth, true, this.hasUnknownCondition);
			}
			if (cond == ABOVE_PRELIM_INSTANCE || cond == STEEP_INSTANCE || cond == TEMP_INSTANCE
					|| cond == ChunkBoundarySafeSteepCondition.INSTANCE
					|| cls == BIOME_COND_CLASS || cls == WATER_COND_CLASS || cls == VERTICAL_GRADIENT_CLASS) {
				return this;
			}
			if (cls == NOT_COND_CLASS && NOT_TARGET != null) {
				try {
					SurfaceRules.ConditionSource inner = (SurfaceRules.ConditionSource) NOT_TARGET.invoke(cond);
					if (inner != null && isKnownVanillaCondition(inner)) {
						return this;
					}
				} catch (ReflectiveOperationException | RuntimeException ignored) {
					// Fall through to unknown
				}
			}
			return new PathContext(this.hasSeaLevelYAbove, this.hasStoneDepth, this.hasHoleOrNoise, true);
		}

		boolean shouldStripAirLeaf() {
			return this.hasSeaLevelYAbove
				&& !this.hasStoneDepth
				&& !this.hasHoleOrNoise
				&& !this.hasUnknownCondition;
		}
	}

	@SuppressWarnings("unchecked")
	private static @Nullable SurfaceRules.RuleSource sanitizeNode(
		@Nullable SurfaceRules.RuleSource rule,
		PathContext ctx,
		int maxSeaLevelAnchorY
	) {
		if (rule == null) {
			return null;
		}
		if (rule instanceof AcquiredSurfaceRule acquired) {
			if (!acquired.failures().isEmpty()) {
				return rule;
			}
			SurfaceRules.RuleSource inner = sanitizeNode(acquired.root(), ctx, maxSeaLevelAnchorY);
			return inner == acquired.root()
				? rule
				: (inner != null ? new AcquiredSurfaceRule(inner, acquired.sources(), acquired.failures()) : null);
		}

		Class<?> cls = rule.getClass();
		if (cls == TB_NAMESPACED_CLASS && TB_BASE_METHOD != null && TB_SOURCES_METHOD != null && TB_CTOR != null) {
			try {
				SurfaceRules.RuleSource base = (SurfaceRules.RuleSource) TB_BASE_METHOD.invoke(rule);
				Map<String, SurfaceRules.RuleSource> sources =
					(Map<String, SurfaceRules.RuleSource>) TB_SOURCES_METHOD.invoke(rule);
				SurfaceRules.RuleSource updatedBase = sanitizeNode(base, ctx, maxSeaLevelAnchorY);
				boolean changed = updatedBase != base;
				Map<String, SurfaceRules.RuleSource> updatedSources = null;
				if (sources != null) {
					updatedSources = new LinkedHashMap<>(sources.size());
					for (Map.Entry<String, SurfaceRules.RuleSource> entry : sources.entrySet()) {
						SurfaceRules.RuleSource updated = sanitizeNode(entry.getValue(), ctx, maxSeaLevelAnchorY);
						if (updated != entry.getValue()) {
							changed = true;
						}
						if (updated != null) {
							updatedSources.put(entry.getKey(), updated);
						}
					}
				}
				if (!changed) {
					return rule;
				}
				SurfaceRules.RuleSource safeBase = updatedBase != null ? updatedBase : EMPTY_RULE;
				return (SurfaceRules.RuleSource) TB_CTOR.newInstance(
					safeBase,
					updatedSources != null ? updatedSources : Map.of()
				);
			} catch (ReflectiveOperationException | RuntimeException ignored) {
				return rule;
			}
		}

		if (cls == BLOCK_RULE_CLASS && BLOCK_STATE != null) {
			if (!ctx.shouldStripAirLeaf()) {
				return rule;
			}
			try {
				BlockState state = (BlockState) BLOCK_STATE.invoke(rule);
				return (state != null && state.isAir()) ? null : rule;
			} catch (ReflectiveOperationException | RuntimeException ignored) {
				return rule;
			}
		}

		if (cls == TEST_RULE_CLASS && TEST_IF_TRUE != null && TEST_THEN_RUN != null) {
			try {
				SurfaceRules.ConditionSource ifTrue = (SurfaceRules.ConditionSource) TEST_IF_TRUE.invoke(rule);
				SurfaceRules.RuleSource thenRun = (SurfaceRules.RuleSource) TEST_THEN_RUN.invoke(rule);
				SurfaceRules.RuleSource updatedBody = sanitizeNode(
					thenRun, ctx.withCondition(ifTrue, maxSeaLevelAnchorY), maxSeaLevelAnchorY
				);
				if (updatedBody == null) {
					return null;
				}
				return updatedBody == thenRun ? rule : SurfaceRules.ifTrue(ifTrue, updatedBody);
			} catch (ReflectiveOperationException | RuntimeException ignored) {
				return rule;
			}
		}

		if (cls == SEQ_RULE_CLASS && SEQ_LIST != null) {
			try {
				List<SurfaceRules.RuleSource> children = (List<SurfaceRules.RuleSource>) SEQ_LIST.invoke(rule);
				if (children == null || children.isEmpty()) {
					return null;
				}
				List<SurfaceRules.RuleSource> out = new ArrayList<>(children.size());
				boolean changed = false;
				for (SurfaceRules.RuleSource child : children) {
					SurfaceRules.RuleSource updated = sanitizeNode(child, ctx, maxSeaLevelAnchorY);
					if (updated != child) {
						changed = true;
					}
					if (updated != null) {
						out.add(updated);
					}
				}
				if (!changed) {
					return rule;
				}
				if (out.isEmpty()) {
					return null;
				}
				if (out.size() == 1) {
					return out.get(0);
				}
				return SurfaceRules.sequence(out.toArray(new SurfaceRules.RuleSource[0]));
			} catch (ReflectiveOperationException | RuntimeException ignored) {
				return rule;
			}
		}

		return rule;
	}

	private static boolean isKnownVanillaCondition(SurfaceRules.ConditionSource cond) {
		Class<?> cls = cond.getClass();
		return cond == HOLE_INSTANCE
			|| cond == STEEP_INSTANCE
			|| cond == ABOVE_PRELIM_INSTANCE
			|| cond == TEMP_INSTANCE
			|| cond == ChunkBoundarySafeSteepCondition.INSTANCE
			|| cls == Y_COND_CLASS
			|| cls == STONE_DEPTH_CLASS
			|| cls == VERTICAL_GRADIENT_CLASS
			|| cls == NOISE_THRESHOLD_CLASS
			|| cls == WATER_COND_CLASS
			|| cls == BIOME_COND_CLASS
			|| cls == NOT_COND_CLASS;
	}

	private static @Nullable Method findUniqueRecordAccessor(Class<?> recordClass, Class<?> type) {
		if (!recordClass.isRecord()) {
			return null;
		}
		Method match = null;
		for (RecordComponent component : recordClass.getRecordComponents()) {
			if (type.isAssignableFrom(component.getType())) {
				if (match != null) {
					return null;
				}
				match = component.getAccessor();
			}
		}
		if (match != null) {
			match.setAccessible(true);
		}
		return match;
	}

	private static @Nullable Class<?> findClass(String name) {
		try {
			return Class.forName(name, false, SurfaceRuleSanitizer.class.getClassLoader());
		} catch (ClassNotFoundException | LinkageError ignored) {
			return null;
		}
	}

	private static @Nullable Method findMethodNoArgs(@Nullable Class<?> cls, String name) {
		if (cls == null) {
			return null;
		}
		try {
			Method m = cls.getDeclaredMethod(name);
			m.setAccessible(true);
			return m;
		} catch (NoSuchMethodException | RuntimeException ignored) {
			return null;
		}
	}

	private static @Nullable Constructor<?> findConstructor(@Nullable Class<?> cls, Class<?>... params) {
		if (cls == null) {
			return null;
		}
		try {
			Constructor<?> ctor = cls.getDeclaredConstructor(params);
			ctor.setAccessible(true);
			return ctor;
		} catch (NoSuchMethodException | RuntimeException ignored) {
			return null;
		}
	}
}
