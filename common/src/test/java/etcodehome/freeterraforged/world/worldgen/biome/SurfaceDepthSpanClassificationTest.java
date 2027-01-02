package etcodehome.freeterraforged.world.worldgen.biome;

import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import com.mojang.datafixers.util.Pair;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import net.minecraft.world.level.biome.Climate;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SurfaceDepthSpanClassificationTest {

	private static final Climate.Parameter FULL = Climate.Parameter.span(-1.0F, 1.0F);

	private static Climate.ParameterPoint box(
		float tMin, float tMax,
		float cMin, float cMax,
		float dMin, float dMax,
		float wMin, float wMax
	) {
		return new Climate.ParameterPoint(
			Climate.Parameter.span(tMin, tMax),
			FULL,
			Climate.Parameter.span(cMin, cMax),
			FULL,
			Climate.Parameter.span(dMin, dMax),
			Climate.Parameter.span(wMin, wMax),
			0L
		);
	}

	private static List<Pair<Climate.ParameterPoint, String>> cliffTreeStyleEntries() {
		return List.of(
			// Surface-only marine biomes with single [0, 0.29] depth span
			Pair.of(box(-1.0F, 1.0F, -1.20F, -1.05F, 0.0F, 0.29F, -1.0F, 1.0F), "minecraft:mushroom_fields"),
			Pair.of(box(-1.0F, 1.0F, -1.05F, -0.90F, 0.0F, 0.29F, -1.0F, 1.0F), "clifftree:stone_ocean"),

			// Split ocean biomes: surface [0, 0.05] + subsurface [0.05, 0.20] leaving weirdness gap for cave rivers
			Pair.of(box(-0.15F, 0.20F, -0.90F, -0.455F, 0.0F, 0.05F, -1.0F, 1.0F), "minecraft:deep_ocean"),
			Pair.of(box(-0.15F, 0.20F, -0.90F, -0.455F, 0.05F, 0.20F, -1.0F, -0.05F), "minecraft:deep_ocean"),
			Pair.of(box(-0.15F, 0.20F, -0.90F, -0.455F, 0.05F, 0.20F, 0.05F, 1.0F), "minecraft:deep_ocean"),

			Pair.of(box(-0.45F, -0.15F, -0.90F, -0.455F, 0.0F, 0.05F, -1.0F, 1.0F), "minecraft:deep_cold_ocean"),
			Pair.of(box(-0.45F, -0.15F, -0.90F, -0.455F, 0.05F, 0.20F, -1.0F, -0.05F), "minecraft:deep_cold_ocean"),
			Pair.of(box(-0.45F, -0.15F, -0.90F, -0.455F, 0.05F, 0.20F, 0.05F, 1.0F), "minecraft:deep_cold_ocean"),

			Pair.of(box(-0.15F, 0.20F, -0.455F, -0.20F, 0.0F, 0.05F, -1.0F, 1.0F), "minecraft:ocean"),
			Pair.of(box(-0.15F, 0.20F, -0.455F, -0.20F, 0.05F, 0.20F, -1.0F, -0.05F), "minecraft:ocean"),
			Pair.of(box(-0.15F, 0.20F, -0.455F, -0.20F, 0.05F, 0.20F, 0.05F, 1.0F), "minecraft:ocean"),

			// Split land biome
			Pair.of(box(-0.15F, 0.20F, -0.20F, 1.0F, 0.0F, 0.05F, -1.0F, 1.0F), "minecraft:plains"),
			Pair.of(box(-0.15F, 0.20F, -0.20F, 1.0F, 0.05F, 0.20F, -1.0F, -0.05F), "minecraft:plains"),
			Pair.of(box(-0.15F, 0.20F, -0.20F, 1.0F, 0.05F, 0.20F, 0.05F, 1.0F), "minecraft:plains"),

			// Genuine cave biomes (depth.min() > 0)
			Pair.of(box(-1.0F, 1.0F, -0.90F, 1.0F, 0.05F, 1.0F, -0.05F, 0.05F), "clifftree:caves"),
			Pair.of(box(-1.0F, 1.0F, -1.05F, -0.90F, 0.29F, 1.1F, -1.0F, 1.0F), "clifftree:dirt_caves"),
			Pair.of(box(-1.0F, 1.0F, -0.90F, 1.0F, 1.0F, 1.1F, -1.0F, 1.0F), "clifftree:inferno"),
			Pair.of(box(-1.0F, 1.0F, -0.90F, 1.0F, 1.0F, 1.1F, -1.0F, 1.0F), "minecraft:deep_dark")
		);
	}

	@Test
	@DisplayName("classify() treats non-cave depth spans covering depth=0 as SURFACE while keeping cave-tagged spans underground")
	void testClassifySurfaceDepthSpans() {
		assertEquals(
			UndergroundBiomeBanding.CandidateRole.SURFACE,
			UndergroundBiomeBanding.classify(box(-1.0F, 1.0F, -0.9F, -0.455F, 0.0F, 0.05F, -1.0F, 1.0F), false)
		);
		assertEquals(
			UndergroundBiomeBanding.CandidateRole.SURFACE,
			UndergroundBiomeBanding.classify(box(-1.0F, 1.0F, -1.05F, -0.9F, 0.0F, 0.29F, -1.0F, 1.0F), false)
		);
		assertEquals(
			UndergroundBiomeBanding.CandidateRole.SURFACE,
			UndergroundBiomeBanding.classify(box(-1.0F, 1.0F, -1.0F, 1.0F, -0.5F, 0.25F, -1.0F, 1.0F), false)
		);
		// Full post-1.18 6D Climate.Parameter depth range [-2.0, +2.0] must never truncate or drop to UNKNOWN
		assertEquals(
			UndergroundBiomeBanding.CandidateRole.SURFACE,
			UndergroundBiomeBanding.classify(box(-1.0F, 1.0F, -1.2F, 1.0F, -2.0F, 0.0F, -1.0F, 1.0F), false)
		);
		assertEquals(
			UndergroundBiomeBanding.CandidateRole.SURFACE,
			UndergroundBiomeBanding.classify(box(-1.0F, 1.0F, -1.2F, 1.0F, -2.0F, 2.0F, -1.0F, 1.0F), false)
		);
		assertEquals(
			UndergroundBiomeBanding.CandidateRole.SHALLOW_CAVE,
			UndergroundBiomeBanding.classify(box(-1.0F, 1.0F, -1.0F, 1.0F, 0.0F, 0.9F, -1.0F, 1.0F), true)
		);
		assertEquals(
			UndergroundBiomeBanding.CandidateRole.SHALLOW_CAVE,
			UndergroundBiomeBanding.classify(box(-1.0F, 1.0F, -1.2F, 1.0F, -2.0F, 2.0F, -1.0F, 1.0F), true)
		);
		assertEquals(
			UndergroundBiomeBanding.CandidateRole.SHALLOW_CAVE,
			UndergroundBiomeBanding.classify(box(-1.0F, 1.0F, -0.9F, -0.455F, 0.05F, 0.20F, -1.0F, -0.05F), false)
		);
		assertEquals(
			UndergroundBiomeBanding.CandidateRole.DEEP_CAVE,
			UndergroundBiomeBanding.classify(box(-1.0F, 1.0F, -0.9F, 1.0F, 1.0F, 1.1F, -1.0F, 1.0F), false)
		);
		assertEquals(
			UndergroundBiomeBanding.CandidateRole.DEEP_CAVE,
			UndergroundBiomeBanding.classify(box(-1.0F, 1.0F, -1.2F, 1.0F, 1.1F, 2.0F, -1.0F, 1.0F), false)
		);
	}

	@Test
	@DisplayName("UndergroundBiomeBanding retains split-depth surface oceans in background instead of collapsing them into stone_ocean")
	void testCliffTreeSplitDepthOceansNotMisclassifiedAsCaves() {
		Preset preset = Presets.makeFTFDefault();
		Set<String> caveTagged = Set.of("minecraft:deep_dark");
		Predicate<String> isCaveTag = caveTagged::contains;

		List<Pair<Climate.ParameterPoint, String>> entries = cliffTreeStyleEntries();
		UndergroundBiomeBanding.Layout<String> layout = UndergroundBiomeBanding.apply(
			preset,
			entries,
			42L,
			(point, value) -> UndergroundBiomeBanding.classify(point, isCaveTag.test(value)),
			isCaveTag
		);

		assertEquals(0, layout.unknownEntryCount(), "All valid depth-spanning entries must classify cleanly");

		// Surface oceans & land must NOT be marked as cave candidates
		assertFalse(layout.isCaveCandidate("minecraft:deep_ocean"));
		assertFalse(layout.isCaveCandidate("minecraft:deep_cold_ocean"));
		assertFalse(layout.isCaveCandidate("minecraft:ocean"));
		assertFalse(layout.isCaveCandidate("minecraft:plains"));
		assertFalse(layout.isCaveCandidate("clifftree:stone_ocean"));
		assertFalse(layout.isCaveCandidate("minecraft:mushroom_fields"));

		// Genuine cave biomes MUST remain cave candidates
		assertTrue(layout.isCaveCandidate("clifftree:caves"));
		assertTrue(layout.isCaveCandidate("clifftree:dirt_caves"));
		assertTrue(layout.isCaveCandidate("clifftree:inferno"));
		assertTrue(layout.isCaveCandidate("minecraft:deep_dark"));

		// Background lookup at surface depth=0 must preserve normal ocean biomes instead of collapsing to stone_ocean
		assertEquals("minecraft:deep_ocean",
			layout.backgroundValue(Climate.target(0.0F, 0.0F, -0.70F, 0.0F, 0.0F, 0.3F)));
		assertEquals("minecraft:deep_cold_ocean",
			layout.backgroundValue(Climate.target(-0.30F, 0.0F, -0.70F, 0.0F, 0.0F, 0.3F)));
		assertEquals("minecraft:ocean",
			layout.backgroundValue(Climate.target(0.0F, 0.0F, -0.30F, 0.0F, 0.0F, 0.3F)));
		assertEquals("clifftree:stone_ocean",
			layout.backgroundValue(Climate.target(0.0F, 0.0F, -0.98F, 0.0F, 0.0F, 0.3F)));
		assertEquals("minecraft:plains",
			layout.backgroundValue(Climate.target(0.0F, 0.0F, 0.10F, 0.0F, 0.0F, 0.3F)));
	}

	@Test
	@DisplayName("BiomeCandidateRoles and SurfaceBiomeFilter keep split-depth surface oceans out of undergroundOnly")
	void testSurfaceBiomeFilterRetainsSplitDepthOceans() {
		Set<String> caveTagged = Set.of("minecraft:deep_dark");
		Predicate<String> isCaveTag = caveTagged::contains;
		List<Pair<Climate.ParameterPoint, String>> entries = cliffTreeStyleEntries();

		BiomeCandidateRoles<String> roles = BiomeCandidateRoles.compile(
			new Climate.ParameterList<>(entries),
			(point, value) -> UndergroundBiomeBanding.classify(point, isCaveTag.test(value)),
			isCaveTag,
			List.of()
		);

		assertTrue(roles.candidate("minecraft:deep_ocean").surface());
		assertFalse(roles.candidate("minecraft:deep_ocean").undergroundOnly());
		assertTrue(roles.candidate("minecraft:ocean").surface());
		assertFalse(roles.candidate("minecraft:ocean").undergroundOnly());
		assertTrue(roles.candidate("clifftree:caves").undergroundOnly());
		assertTrue(roles.candidate("clifftree:inferno").undergroundOnly());

		SurfaceBiomeFilter<String> filter = SurfaceBiomeFilter.create(
			entries,
			(point, value) -> UndergroundBiomeBanding.classify(point, isCaveTag.test(value)),
			isCaveTag,
			List.of(),
			"minecraft:plains"
		);

		assertFalse(filter.isUnderground("minecraft:deep_ocean"));
		assertFalse(filter.isUnderground("minecraft:ocean"));
		assertTrue(filter.isUnderground("clifftree:caves"));

		Climate.TargetPoint deepOceanTarget = Climate.target(0.0F, 0.0F, -0.70F, 0.0F, 0.0F, 0.0F);
		assertEquals("minecraft:deep_ocean", filter.resolve(deepOceanTarget, "minecraft:deep_ocean"));
		assertEquals("minecraft:deep_ocean", filter.resolve(deepOceanTarget, "clifftree:caves"),
			"Underground cave fallback at deep ocean surface must resolve to deep_ocean, not stone_ocean");
	}
}
