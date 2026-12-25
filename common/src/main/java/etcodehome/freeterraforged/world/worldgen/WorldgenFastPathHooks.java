package etcodehome.freeterraforged.world.worldgen;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import etcodehome.freeterraforged.mixin.BeardifierAccessor;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.material.MaterialRuleList;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pools.JigsawJunction;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.transformer.meta.MixinMerged;

/**
 * Compatibility hooks and runtime guards for FreeTerraForged's terrain and surface fast loops.
 *
 * <p>Automatically detects extra mod fields added to {@link Beardifier} (e.g. RoadWeaver, YUNG's API,
 * Moog's Structure Lib) and external mixins/rules attached to {@link NoiseChunk#getInterpolatedState()}
 * (e.g. Iron's Spells), while allowing mods or pack authors to register custom per-chunk predicates
 * or disable fast loops via system properties ({@code -Dfreeterraforged.fastTerrain=false},
 * {@code -Dfreeterraforged.fastSurface=false}).</p>
 */
public final class WorldgenFastPathHooks {
	private static volatile boolean fastTerrainEnabled =
		Boolean.parseBoolean(System.getProperty("freeterraforged.fastTerrain", "true"));
	private static volatile boolean fastSurfaceEnabled =
		Boolean.parseBoolean(System.getProperty("freeterraforged.fastSurface", "true"));

	private static final CopyOnWriteArrayList<FullDensityChunkCheck> FULL_DENSITY_CHECKS =
		new CopyOnWriteArrayList<>();

	/** Vanilla Beardifier instance fields (identified once via ObjectListIterator type). */
	private static final Field[] VANILLA_BEARDIFIER_FIELDS = resolveVanillaBeardifierFields();

	/** Per-class cache of any extra non-static fields added to Beardifier by mixins or subclasses. */
	private static final ClassValue<Field[]> EXTRA_BEARDIFIER_FIELDS = new ClassValue<>() {
		@Override
		protected Field[] computeValue(Class<?> type) {
			return findExtraBeardifierFields(type);
		}
	};

	/** Per-class cache detecting non-FTF mixins that target NoiseChunk.getInterpolatedState(). */
	private static final ClassValue<Boolean> HAS_EXTERNAL_INTERPOLATED_STATE_HOOK = new ClassValue<>() {
		@Override
		protected Boolean computeValue(Class<?> type) {
			return detectExternalInterpolatedStateHook(type);
		}
	};

	private WorldgenFastPathHooks() {
	}

	@FunctionalInterface
	public interface FullDensityChunkCheck {
		/**
		 * Returns {@code true} if the chunk requires full vanilla density evaluation
		 * (disabling solid-cell fast fill and direct aquifer bypass for that chunk).
		 */
		boolean requiresFullDensity(int chunkX, int chunkZ, @Nullable DensityFunctions.BeardifierOrMarker beardifier);
	}

	public static boolean isFastTerrainEnabled() {
		return fastTerrainEnabled;
	}

	public static void setFastTerrainEnabled(boolean enabled) {
		fastTerrainEnabled = enabled;
	}

	public static boolean isFastSurfaceEnabled() {
		return fastSurfaceEnabled;
	}

	public static void setFastSurfaceEnabled(boolean enabled) {
		fastSurfaceEnabled = enabled;
	}

	public static void registerFullDensityChunkCheck(FullDensityChunkCheck check) {
		FULL_DENSITY_CHECKS.add(Objects.requireNonNull(check, "check"));
	}

	public static boolean unregisterFullDensityChunkCheck(FullDensityChunkCheck check) {
		return FULL_DENSITY_CHECKS.remove(check);
	}

	/** Empty box array sentinel for chunks with zero Beardifier influence. */
	public static final int[] EMPTY_BEARDIFIER_BOXES = new int[0];

	/**
	 * Extracts expanded {@code [minX, minY, minZ, maxX, maxY, maxZ]} influence boxes for every
	 * vanilla {@link Beardifier.Rigid} piece and {@link JigsawJunction} in this chunk.
	 *
	 * <p>Returns {@link #EMPTY_BEARDIFIER_BOXES} when the chunk has zero Beardifier contribution,
	 * a packed 6-int-per-box array when only vanilla pieces/junctions are present (safe for per-cell
	 * overlap gating), or {@code null} when a modded Beardifier field, unknown subclass, or
	 * registered {@link FullDensityChunkCheck} requires failing closed to full vanilla density.</p>
	 */
	@Nullable
	public static int[] extractVanillaBeardifierBoxes(
		int chunkX,
		int chunkZ,
		@Nullable DensityFunctions.BeardifierOrMarker beardifier
	) {
		if (!FULL_DENSITY_CHECKS.isEmpty()) {
			for (FullDensityChunkCheck check : FULL_DENSITY_CHECKS) {
				if (check.requiresFullDensity(chunkX, chunkZ, beardifier)) {
					return null;
				}
			}
		}
		if (beardifier == null || beardifier == DensityFunctions.BeardifierMarker.INSTANCE) {
			return EMPTY_BEARDIFIER_BOXES;
		}
		if (!(beardifier instanceof Beardifier b)) {
			return null;
		}
		// Any non-empty extra modded field on Beardifier must fail closed for the entire chunk.
		Field[] extraFields = EXTRA_BEARDIFIER_FIELDS.get(b.getClass());
		for (Field field : extraFields) {
			try {
				Object value = field.get(b);
				if (!isEmptyExtraFieldValue(value)) {
					return null;
				}
			} catch (IllegalAccessException e) {
				return null;
			}
		}
		ObjectListIterator<Beardifier.Rigid> pieces;
		ObjectListIterator<JigsawJunction> junctions;
		if (((Object) b) instanceof BeardifierAccessor acc) {
			pieces = acc.freeterraforged$getPieceIterator();
			junctions = acc.freeterraforged$getJunctionIterator();
		} else {
			if (VANILLA_BEARDIFIER_FIELDS.length != 2) {
				return null;
			}
			try {
				@SuppressWarnings("unchecked")
				ObjectListIterator<Beardifier.Rigid> p = (ObjectListIterator<Beardifier.Rigid>) VANILLA_BEARDIFIER_FIELDS[0].get(b);
				@SuppressWarnings("unchecked")
				ObjectListIterator<JigsawJunction> j = (ObjectListIterator<JigsawJunction>) VANILLA_BEARDIFIER_FIELDS[1].get(b);
				pieces = p;
				junctions = j;
			} catch (IllegalAccessException | ClassCastException e) {
				return null;
			}
		}
		if (isEmptyIterator(pieces) && isEmptyIterator(junctions)) {
			return EMPTY_BEARDIFIER_BOXES;
		}
		int[] out = new int[24];
		int count = 0;
		if (pieces != null) {
			pieces.back(Integer.MAX_VALUE);
			try {
				while (pieces.hasNext()) {
					Beardifier.Rigid rigid = pieces.next();
					if (rigid == null || rigid.terrainAdjustment() == TerrainAdjustment.NONE) {
						continue;
					}
					BoundingBox box = rigid.box();
					int groundY = box.minY() + rigid.groundLevelDelta();
					int minX = box.minX() - Beardifier.BEARD_KERNEL_RADIUS;
					int maxX = box.maxX() + Beardifier.BEARD_KERNEL_RADIUS;
					int minY = Math.min(box.minY(), groundY) - Beardifier.BEARD_KERNEL_RADIUS;
					int maxY = Math.max(box.maxY(), groundY) + Beardifier.BEARD_KERNEL_RADIUS;
					int minZ = box.minZ() - Beardifier.BEARD_KERNEL_RADIUS;
					int maxZ = box.maxZ() + Beardifier.BEARD_KERNEL_RADIUS;
					if (count + 6 > out.length) {
						out = java.util.Arrays.copyOf(out, out.length << 1);
					}
					out[count++] = minX;
					out[count++] = minY;
					out[count++] = minZ;
					out[count++] = maxX;
					out[count++] = maxY;
					out[count++] = maxZ;
				}
			} finally {
				pieces.back(Integer.MAX_VALUE);
			}
		}
		if (junctions != null) {
			junctions.back(Integer.MAX_VALUE);
			try {
				while (junctions.hasNext()) {
					JigsawJunction j = junctions.next();
					if (j == null) {
						continue;
					}
					int sx = j.getSourceX();
					int sy = j.getSourceGroundY();
					int sz = j.getSourceZ();
					if (count + 6 > out.length) {
						out = java.util.Arrays.copyOf(out, out.length << 1);
					}
					out[count++] = sx - Beardifier.BEARD_KERNEL_RADIUS;
					out[count++] = sy - Beardifier.BEARD_KERNEL_RADIUS;
					out[count++] = sz - Beardifier.BEARD_KERNEL_RADIUS;
					out[count++] = sx + Beardifier.BEARD_KERNEL_RADIUS;
					out[count++] = sy + Beardifier.BEARD_KERNEL_RADIUS;
					out[count++] = sz + Beardifier.BEARD_KERNEL_RADIUS;
				}
			} finally {
				junctions.back(Integer.MAX_VALUE);
			}
		}
		if (count == 0) {
			return EMPTY_BEARDIFIER_BOXES;
		}
		return count == out.length ? out : java.util.Arrays.copyOf(out, count);
	}

	/**
	 * Returns {@code true} only when the chunk's beardifier has no vanilla pieces/junctions,
	 * no non-empty modded fields (via mixin or subclass), and no registered full-density check
	 * claims the chunk.
	 */
	public static boolean isEmptyBeardifier(
		int chunkX,
		int chunkZ,
		@Nullable DensityFunctions.BeardifierOrMarker beardifier
	) {
		if (!FULL_DENSITY_CHECKS.isEmpty()) {
			for (FullDensityChunkCheck check : FULL_DENSITY_CHECKS) {
				if (check.requiresFullDensity(chunkX, chunkZ, beardifier)) {
					return false;
				}
			}
		}
		if (beardifier == null || beardifier == DensityFunctions.BeardifierMarker.INSTANCE) {
			return true;
		}
		if (beardifier instanceof Beardifier b) {
			if (!areVanillaBeardifierIteratorsEmpty(b)) {
				return false;
			}
			Field[] extraFields = EXTRA_BEARDIFIER_FIELDS.get(b.getClass());
			if (extraFields.length == 0) {
				return true;
			}
			for (Field field : extraFields) {
				try {
					Object value = field.get(b);
					if (!isEmptyExtraFieldValue(value)) {
						return false;
					}
				} catch (IllegalAccessException e) {
					return false;
				}
			}
			return true;
		}
		return false;
	}

	/**
	 * Returns {@code true} only when bypassing {@link NoiseChunk#getInterpolatedState()} for
	 * direct aquifer evaluation is provably safe: fast terrain is enabled, no custom
	 * {@link NoiseChunk.BlockStateFiller} was added to {@code blockStateRule}, and no external
	 * mixin targets {@code NoiseChunk.getInterpolatedState()}.
	 */
	public static boolean canBypassGetInterpolatedState(
		Class<?> noiseChunkClass,
		@Nullable NoiseChunk.BlockStateFiller blockStateRule,
		boolean oreVeinsEnabled
	) {
		if (!fastTerrainEnabled) {
			return false;
		}
		if (blockStateRule instanceof MaterialRuleList ruleList) {
			int expectedSize = oreVeinsEnabled ? 2 : 1;
			if (ruleList.materialRuleList().size() != expectedSize) {
				return false;
			}
		} else {
			return false;
		}
		return !HAS_EXTERNAL_INTERPOLATED_STATE_HOOK.get(noiseChunkClass);
	}

	private static boolean areVanillaBeardifierIteratorsEmpty(Beardifier b) {
		if (((Object) b) instanceof BeardifierAccessor acc) {
			var pieces = acc.freeterraforged$getPieceIterator();
			var junctions = acc.freeterraforged$getJunctionIterator();
			return isEmptyIterator(pieces) && isEmptyIterator(junctions);
		}
		// Fallback for non-mixin unit test environments
		if (VANILLA_BEARDIFIER_FIELDS.length != 2) {
			return false;
		}
		try {
			Object pieces = VANILLA_BEARDIFIER_FIELDS[0].get(b);
			Object junctions = VANILLA_BEARDIFIER_FIELDS[1].get(b);
			return isEmptyIterator(pieces) && isEmptyIterator(junctions);
		} catch (IllegalAccessException e) {
			return false;
		}
	}

	private static Field[] resolveVanillaBeardifierFields() {
		List<Field> found = new ArrayList<>(2);
		for (Field field : Beardifier.class.getDeclaredFields()) {
			if (Modifier.isStatic(field.getModifiers())) {
				continue;
			}
			if (ObjectListIterator.class.isAssignableFrom(field.getType()) && found.size() < 2) {
				field.setAccessible(true);
				found.add(field);
			}
		}
		return found.toArray(new Field[0]);
	}

	private static Field[] findExtraBeardifierFields(Class<?> type) {
		List<Field> extras = new ArrayList<>();
		for (Class<?> cur = type; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
			for (Field field : cur.getDeclaredFields()) {
				if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) {
					continue;
				}
				if (cur == Beardifier.class && isVanillaBeardifierField(field)) {
					continue;
				}
				field.setAccessible(true);
				extras.add(field);
			}
		}
		return extras.toArray(new Field[0]);
	}

	private static boolean isVanillaBeardifierField(Field field) {
		for (Field vanilla : VANILLA_BEARDIFIER_FIELDS) {
			if (vanilla.equals(field)) {
				return true;
			}
		}
		return false;
	}

	private static boolean isEmptyExtraFieldValue(@Nullable Object value) {
		if (value == null) {
			return true;
		}
		if (value instanceof Iterator<?> it) {
			return isEmptyIterator(it);
		}
		if (value instanceof Collection<?> col) {
			return col.isEmpty();
		}
		if (value instanceof Map<?, ?> map) {
			return map.isEmpty();
		}
		if (value instanceof Optional<?> opt) {
			return opt.isEmpty();
		}
		if (value.getClass().isArray()) {
			return Array.getLength(value) == 0;
		}
		if (value instanceof Boolean bool) {
			return !bool;
		}
		if (value instanceof Number num) {
			return num.doubleValue() == 0.0D;
		}
		// Unknown non-null modded object: fail closed so full density evaluates it safely.
		return false;
	}

	private static boolean isEmptyIterator(@Nullable Object value) {
		if (value == null) {
			return true;
		}
		if (!(value instanceof Iterator<?> it)) {
			return false;
		}
		if (it.hasNext()) {
			return false;
		}
		return !(it instanceof ListIterator<?> listIt) || !listIt.hasPrevious();
	}

	private static boolean detectExternalInterpolatedStateHook(Class<?> type) {
		for (Class<?> cur = type; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
			for (Method method : cur.getDeclaredMethods()) {
				String name = method.getName();
				if (name.startsWith("freeterraforged$")) {
					continue;
				}
				MixinMerged merged = method.getAnnotation(MixinMerged.class);
				if (merged != null) {
					String mixinName = merged.mixin();
					if (mixinName != null && mixinName.startsWith("etcodehome.freeterraforged.")) {
						continue;
					}
					if (mixinName != null
						&& !"getInterpolatedState".equals(name)
						&& !"method_38361".equals(name)
						&& isPureMixinAccessorInterface(mixinName, cur.getClassLoader())) {
						continue;
					}
					if (method.getReturnType() == BlockState.class) {
						return true;
					}
				}
				// Ignore vanilla NoiseChunk.getInterpolatedState() itself (unless @Overwrite'd above)
				// and vanilla's 2-arg (DensityFunction, FunctionContext) synthetic lambda.
				if ("getInterpolatedState".equals(name) && method.getParameterCount() == 0) {
					continue;
				}
				if (method.isSynthetic() && method.getParameterCount() == 2
					&& method.getReturnType() == BlockState.class
					&& net.minecraft.world.level.levelgen.DensityFunction.class.isAssignableFrom(method.getParameterTypes()[0])) {
					continue;
				}
				if (method.getReturnType() == BlockState.class) {
					return true;
				}
				for (Type paramType : method.getGenericParameterTypes()) {
					if (isBlockStateCallbackInfoReturnable(paramType)) {
						return true;
					}
				}
			}
		}
		return false;
	}

	static boolean isPureMixinAccessorInterface(String mixinName, @Nullable ClassLoader loader) {
		try {
			Class<?> mixinClass = Class.forName(mixinName, false, loader);
			return mixinClass.isInterface();
		} catch (Throwable ignored) {
			return false;
		}
	}

	private static boolean isBlockStateCallbackInfoReturnable(Type type) {
		if (type instanceof ParameterizedType pt
			&& pt.getRawType() instanceof Class<?> raw
			&& CallbackInfoReturnable.class.isAssignableFrom(raw)) {
			Type[] args = pt.getActualTypeArguments();
			return args.length == 1 && args[0] == BlockState.class;
		}
		return false;
	}
}
