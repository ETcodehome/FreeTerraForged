package etcodehome.freeterraforged.world.worldgen.lod;

import etcodehome.freeterraforged.world.worldgen.surface.rule.AcquiredSurfaceRule;
import etcodehome.freeterraforged.world.worldgen.surface.rule.FastStrataSequenceRule;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import org.jetbrains.annotations.Nullable;

/**
 * Specializes and prunes a dimension's {@link SurfaceRules.RuleSource} tree per {@link Biome} for
 * background LOD generation.
 *
 * <p>In heavily modded packs (TerraBlender, Biolith, Terralith, Expanded Ecosphere, BOP, BWG, etc.),
 * the shared root surface rule tree can contain thousands of nodes and hundreds of biome branches.
 * Since each LOD column has a single known surface biome, evaluating biome/namespace tests once per
 * unique biome collapses a ~3,500-node tree down to the handful of active rules for that biome with
 * bit-identical output.
 */
public final class LodBiomeSurfaceRules {
	private static final SurfaceRules.SurfaceRule NULL_SURFACE_RULE = (x, y, z) -> null;
	private static final SurfaceRules.RuleSource EMPTY_RULE = new SurfaceRules.RuleSource() {
		@Override
		public net.minecraft.util.KeyDispatchDataCodec<? extends SurfaceRules.RuleSource> codec() {
			throw new UnsupportedOperationException("LOD pruned empty rule is runtime-only");
		}

		@Override
		public SurfaceRules.SurfaceRule apply(SurfaceRules.Context context) {
			return NULL_SURFACE_RULE;
		}
	};

	// Cached reflection handles for package-private vanilla SurfaceRules records/classes
	private static final @Nullable Class<?> BIOME_COND_CLASS = findClass("net.minecraft.world.level.levelgen.SurfaceRules$BiomeConditionSource");
	private static final @Nullable Field BIOME_TEST_FIELD = findField(BIOME_COND_CLASS, "biomeNameTest");
	private static final @Nullable Class<?> NOT_COND_CLASS = findClass("net.minecraft.world.level.levelgen.SurfaceRules$NotConditionSource");
	private static final @Nullable Method NOT_TARGET_METHOD = findMethod(NOT_COND_CLASS, "target");
	private static final @Nullable Class<?> TEST_RULE_CLASS = findClass("net.minecraft.world.level.levelgen.SurfaceRules$TestRuleSource");
	private static final @Nullable Method TEST_IF_TRUE_METHOD = findMethod(TEST_RULE_CLASS, "ifTrue");
	private static final @Nullable Method TEST_THEN_RUN_METHOD = findMethod(TEST_RULE_CLASS, "thenRun");
	private static final @Nullable Class<?> SEQ_RULE_CLASS = findClass("net.minecraft.world.level.levelgen.SurfaceRules$SequenceRuleSource");
	private static final @Nullable Method SEQ_LIST_METHOD = findMethod(SEQ_RULE_CLASS, "sequence");
	private static final @Nullable Class<?> BLOCK_RULE_CLASS = findClass("net.minecraft.world.level.levelgen.SurfaceRules$BlockRuleSource");

	// Optional TerraBlender NamespacedSurfaceRuleSource reflection handles
	private static final @Nullable Class<?> TB_NAMESPACED_CLASS = findClass("terrablender.worldgen.surface.NamespacedSurfaceRuleSource");
	private static final @Nullable Method TB_BASE_METHOD = findMethod(TB_NAMESPACED_CLASS, "base");
	private static final @Nullable Method TB_SOURCES_METHOD = findMethod(TB_NAMESPACED_CLASS, "sources");

	private final SurfaceRules.RuleSource root;
	private final Map<Holder<Biome>, SurfaceRules.RuleSource> cache = new ConcurrentHashMap<>();

	public LodBiomeSurfaceRules(SurfaceRules.RuleSource root) {
		this.root = root;
	}

	/**
	 * Returns a pruned {@link SurfaceRules.RuleSource} equivalent to {@code root} when evaluated
	 * strictly in {@code biome}. Shared safely across all LOD worker threads.
	 */
	public SurfaceRules.RuleSource forBiome(@Nullable Holder<Biome> biome) {
		if (biome == null) {
			return this.root;
		}
		return this.cache.computeIfAbsent(biome, b -> pruneForBiome(this.root, b));
	}

	public static SurfaceRules.RuleSource pruneForBiome(SurfaceRules.RuleSource root, @Nullable Holder<Biome> biome) {
		if (root == null || biome == null) {
			return root != null ? root : EMPTY_RULE;
		}
		ResourceKey<Biome> biomeKey = biome.unwrapKey().orElse(null);
		Pruned pruned = pruneRule(root, biome, biomeKey);
		return pruned.rule != null ? pruned.rule : EMPTY_RULE;
	}

	private enum CondKind {
		ALWAYS_TRUE,
		ALWAYS_FALSE,
		DYNAMIC
	}

	private record CondEval(CondKind kind, @Nullable SurfaceRules.ConditionSource source) {
		static final CondEval TRUE = new CondEval(CondKind.ALWAYS_TRUE, null);
		static final CondEval FALSE = new CondEval(CondKind.ALWAYS_FALSE, null);

		static CondEval dynamic(SurfaceRules.ConditionSource source) {
			return new CondEval(CondKind.DYNAMIC, source);
		}
	}

	private record Pruned(@Nullable SurfaceRules.RuleSource rule, boolean alwaysNonNull) {
		static final Pruned EMPTY = new Pruned(null, false);
	}

	@SuppressWarnings("unchecked")
	private static CondEval evalCondition(
			SurfaceRules.ConditionSource cond,
			Holder<Biome> biome,
			@Nullable ResourceKey<Biome> biomeKey
	) {
		if (cond == null) {
			return CondEval.FALSE;
		}
		Class<?> cls = cond.getClass();
		if (cls == BIOME_COND_CLASS && BIOME_TEST_FIELD != null) {
			if (biomeKey == null) {
				return CondEval.dynamic(cond);
			}
			try {
				Predicate<ResourceKey<Biome>> test = (Predicate<ResourceKey<Biome>>) BIOME_TEST_FIELD.get(cond);
				return test != null && test.test(biomeKey) ? CondEval.TRUE : CondEval.FALSE;
			} catch (IllegalAccessException | RuntimeException ignored) {
				return CondEval.dynamic(cond);
			}
		}
		if (cls == NOT_COND_CLASS && NOT_TARGET_METHOD != null) {
			try {
				SurfaceRules.ConditionSource target = (SurfaceRules.ConditionSource) NOT_TARGET_METHOD.invoke(cond);
				CondEval inner = evalCondition(target, biome, biomeKey);
				return switch (inner.kind) {
					case ALWAYS_TRUE -> CondEval.FALSE;
					case ALWAYS_FALSE -> CondEval.TRUE;
					case DYNAMIC -> inner.source == target ? CondEval.dynamic(cond) : CondEval.dynamic(SurfaceRules.not(inner.source));
				};
			} catch (ReflectiveOperationException | RuntimeException ignored) {
				return CondEval.dynamic(cond);
			}
		}
		// Safe optional handling for modded composite boolean conditions (AllOf / And / AnyOf) and BiomeTag conditions.
		String simple = cls.getSimpleName();
		if (simple.contains("BiomeTag")) {
			TagKey<Biome> tag = findBiomeTagField(cond);
			if (tag != null) {
				return biome.is(tag) ? CondEval.TRUE : CondEval.FALSE;
			}
		} else if (simple.equals("AllOfCondition") || simple.equals("AndConditionSource")) {
			List<SurfaceRules.ConditionSource> children = findConditionList(cond);
			if (children != null) {
				boolean allTrue = true;
				for (SurfaceRules.ConditionSource child : children) {
					CondEval ev = evalCondition(child, biome, biomeKey);
					if (ev.kind == CondKind.ALWAYS_FALSE) {
						return CondEval.FALSE;
					}
					if (ev.kind != CondKind.ALWAYS_TRUE) {
						allTrue = false;
					}
				}
				return allTrue ? CondEval.TRUE : CondEval.dynamic(cond);
			}
		} else if (simple.equals("AnyOfCondition") || simple.equals("OrConditionSource")) {
			List<SurfaceRules.ConditionSource> children = findConditionList(cond);
			if (children != null) {
				boolean allFalse = true;
				for (SurfaceRules.ConditionSource child : children) {
					CondEval ev = evalCondition(child, biome, biomeKey);
					if (ev.kind == CondKind.ALWAYS_TRUE) {
						return CondEval.TRUE;
					}
					if (ev.kind != CondKind.ALWAYS_FALSE) {
						allFalse = false;
					}
				}
				return allFalse ? CondEval.FALSE : CondEval.dynamic(cond);
			}
		}
		return CondEval.dynamic(cond);
	}

	@SuppressWarnings("unchecked")
	private static Pruned pruneRule(
			@Nullable SurfaceRules.RuleSource rule,
			Holder<Biome> biome,
			@Nullable ResourceKey<Biome> biomeKey
	) {
		if (rule == null) {
			return Pruned.EMPTY;
		}
		if (rule instanceof AcquiredSurfaceRule acquired) {
			if (!acquired.failures().isEmpty()) {
				return new Pruned(rule, false);
			}
			return pruneRule(acquired.root(), biome, biomeKey);
		}
		if (rule instanceof FastStrataSequenceRule.Source fastStrata) {
			Pruned base = pruneRule(fastStrata.base(), biome, biomeKey);
			if (base.rule == null) {
				return fastStrata.strata() != null ? new Pruned(fastStrata.strata(), false) : Pruned.EMPTY;
			}
			if (base.alwaysNonNull) {
				// Base rule unconditionally returns a block; strata fallback can never be reached.
				return base;
			}
			return new Pruned(new FastStrataSequenceRule.Source(base.rule, fastStrata.strata()), false);
		}

		Class<?> cls = rule.getClass();
		if (cls == BLOCK_RULE_CLASS) {
			return new Pruned(rule, true);
		}
		if (cls == TEST_RULE_CLASS && TEST_IF_TRUE_METHOD != null && TEST_THEN_RUN_METHOD != null) {
			try {
				SurfaceRules.ConditionSource ifTrue = (SurfaceRules.ConditionSource) TEST_IF_TRUE_METHOD.invoke(rule);
				SurfaceRules.RuleSource thenRun = (SurfaceRules.RuleSource) TEST_THEN_RUN_METHOD.invoke(rule);
				CondEval cond = evalCondition(ifTrue, biome, biomeKey);
				if (cond.kind == CondKind.ALWAYS_FALSE) {
					return Pruned.EMPTY;
				}
				Pruned body = pruneRule(thenRun, biome, biomeKey);
				if (body.rule == null) {
					return Pruned.EMPTY;
				}
				if (cond.kind == CondKind.ALWAYS_TRUE) {
					return body;
				}
				if (cond.source == ifTrue && body.rule == thenRun) {
					return new Pruned(rule, false);
				}
				return new Pruned(SurfaceRules.ifTrue(cond.source, body.rule), false);
			} catch (ReflectiveOperationException | RuntimeException ignored) {
				return new Pruned(rule, false);
			}
		}
		if (cls == SEQ_RULE_CLASS && SEQ_LIST_METHOD != null) {
			try {
				List<SurfaceRules.RuleSource> seq = (List<SurfaceRules.RuleSource>) SEQ_LIST_METHOD.invoke(rule);
				return pruneSequence(seq, biome, biomeKey);
			} catch (ReflectiveOperationException | RuntimeException ignored) {
				return new Pruned(rule, false);
			}
		}
		if (cls == TB_NAMESPACED_CLASS && TB_BASE_METHOD != null && TB_SOURCES_METHOD != null && biomeKey != null) {
			try {
				SurfaceRules.RuleSource base = (SurfaceRules.RuleSource) TB_BASE_METHOD.invoke(rule);
				Map<String, SurfaceRules.RuleSource> sources = (Map<String, SurfaceRules.RuleSource>) TB_SOURCES_METHOD.invoke(rule);
				String ns = biomeKey.location().getNamespace();
				SurfaceRules.RuleSource nsRule = sources != null ? sources.get(ns) : null;
				if (nsRule != null) {
					// TerraBlender's NamespacedRule evaluates sources.get(namespace) first, falling back to base if null.
					return pruneSequence(List.of(nsRule, base), biome, biomeKey);
				}
				return pruneRule(base, biome, biomeKey);
			} catch (ReflectiveOperationException | RuntimeException ignored) {
				return new Pruned(rule, false);
			}
		}
		// Unwrap sequence-like merged wrappers (e.g., Biolith's TransientMergedRule) safely.
		if (cls.getSimpleName().equals("TransientMergedRule")) {
			List<SurfaceRules.RuleSource> children = FastStrataSequenceRule.getChildren(rule);
			if (children != null) {
				return pruneSequence(children, biome, biomeKey);
			}
		}
		return new Pruned(rule, false);
	}

	@SuppressWarnings("unchecked")
	private static Pruned pruneSequence(
			List<SurfaceRules.RuleSource> sequence,
			Holder<Biome> biome,
			@Nullable ResourceKey<Biome> biomeKey
	) {
		if (sequence == null || sequence.isEmpty()) {
			return Pruned.EMPTY;
		}
		List<SurfaceRules.RuleSource> out = new ArrayList<>(Math.min(sequence.size(), 16));
		boolean alwaysNonNull = false;
		for (SurfaceRules.RuleSource child : sequence) {
			Pruned pruned = pruneRule(child, biome, biomeKey);
			if (pruned.rule == null) {
				continue;
			}
			if (pruned.rule.getClass() == SEQ_RULE_CLASS && SEQ_LIST_METHOD != null) {
				try {
					List<SurfaceRules.RuleSource> nested = (List<SurfaceRules.RuleSource>) SEQ_LIST_METHOD.invoke(pruned.rule);
					if (nested != null) {
						out.addAll(nested);
					} else {
						out.add(pruned.rule);
					}
				} catch (ReflectiveOperationException | RuntimeException ignored) {
					out.add(pruned.rule);
				}
			} else {
				out.add(pruned.rule);
			}
			if (pruned.alwaysNonNull) {
				alwaysNonNull = true;
				break;
			}
		}
		if (out.isEmpty()) {
			return Pruned.EMPTY;
		}
		if (out.size() == 1) {
			return new Pruned(out.get(0), alwaysNonNull);
		}
		return new Pruned(SurfaceRules.sequence(out.toArray(new SurfaceRules.RuleSource[0])), alwaysNonNull);
	}

	/** Counts total {@link SurfaceRules.RuleSource} nodes in a tree (for diagnostics and unit tests). */
	@SuppressWarnings("unchecked")
	public static int countNodes(@Nullable SurfaceRules.RuleSource rule) {
		if (rule == null) {
			return 0;
		}
		if (rule instanceof AcquiredSurfaceRule acquired) {
			return 1 + countNodes(acquired.root());
		}
		if (rule instanceof FastStrataSequenceRule.Source fast) {
			return 1 + countNodes(fast.base()) + countNodes(fast.strata());
		}
		Class<?> cls = rule.getClass();
		if (cls == TEST_RULE_CLASS && TEST_THEN_RUN_METHOD != null) {
			try {
				return 1 + countNodes((SurfaceRules.RuleSource) TEST_THEN_RUN_METHOD.invoke(rule));
			} catch (ReflectiveOperationException | RuntimeException ignored) {
				return 1;
			}
		}
		if (cls == SEQ_RULE_CLASS && SEQ_LIST_METHOD != null) {
			try {
				List<SurfaceRules.RuleSource> seq = (List<SurfaceRules.RuleSource>) SEQ_LIST_METHOD.invoke(rule);
				int sum = 1;
				if (seq != null) {
					for (SurfaceRules.RuleSource child : seq) {
						sum += countNodes(child);
					}
				}
				return sum;
			} catch (ReflectiveOperationException | RuntimeException ignored) {
				return 1;
			}
		}
		if (cls == TB_NAMESPACED_CLASS && TB_BASE_METHOD != null && TB_SOURCES_METHOD != null) {
			try {
				int sum = 1 + countNodes((SurfaceRules.RuleSource) TB_BASE_METHOD.invoke(rule));
				Map<String, SurfaceRules.RuleSource> sources = (Map<String, SurfaceRules.RuleSource>) TB_SOURCES_METHOD.invoke(rule);
				if (sources != null) {
					for (SurfaceRules.RuleSource child : sources.values()) {
						sum += countNodes(child);
					}
				}
				return sum;
			} catch (ReflectiveOperationException | RuntimeException ignored) {
				return 1;
			}
		}
		return 1;
	}

	/** Utility fast-path check: returns a constant {@link BlockState} if this rule is a plain BlockRuleSource. */
	public static @Nullable BlockState constantState(SurfaceRules.RuleSource rule) {
		if (rule != null && rule.getClass() == BLOCK_RULE_CLASS) {
			try {
				Method m = rule.getClass().getDeclaredMethod("resultState");
				m.setAccessible(true);
				return (BlockState) m.invoke(rule);
			} catch (ReflectiveOperationException | RuntimeException ignored) {
				return null;
			}
		}
		return null;
	}

	@SuppressWarnings("unchecked")
	private static @Nullable TagKey<Biome> findBiomeTagField(Object cond) {
		for (Field f : cond.getClass().getDeclaredFields()) {
			if (TagKey.class.isAssignableFrom(f.getType())) {
				try {
					f.setAccessible(true);
					Object val = f.get(cond);
					if (val instanceof TagKey<?> tag) {
						return (TagKey<Biome>) tag;
					}
				} catch (IllegalAccessException | RuntimeException ignored) {
				}
			}
		}
		return null;
	}

	@SuppressWarnings("unchecked")
	private static @Nullable List<SurfaceRules.ConditionSource> findConditionList(Object cond) {
		for (Field f : cond.getClass().getDeclaredFields()) {
			if (List.class.isAssignableFrom(f.getType())) {
				try {
					f.setAccessible(true);
					Object val = f.get(cond);
					if (val instanceof List<?> list) {
						for (Object elem : list) {
							if (!(elem instanceof SurfaceRules.ConditionSource)) {
								return null;
							}
						}
						return (List<SurfaceRules.ConditionSource>) list;
					}
				} catch (IllegalAccessException | RuntimeException ignored) {
				}
			}
		}
		return null;
	}

	private static @Nullable Class<?> findClass(String name) {
		try {
			return Class.forName(name, false, LodBiomeSurfaceRules.class.getClassLoader());
		} catch (ClassNotFoundException | LinkageError ignored) {
			return null;
		}
	}

	private static @Nullable Field findField(@Nullable Class<?> cls, String name) {
		if (cls == null) {
			return null;
		}
		try {
			Field f = cls.getDeclaredField(name);
			f.setAccessible(true);
			return f;
		} catch (NoSuchFieldException | RuntimeException ignored) {
			return null;
		}
	}

	private static @Nullable Method findMethod(@Nullable Class<?> cls, String name) {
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
}
