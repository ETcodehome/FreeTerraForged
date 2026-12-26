package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Presets;
import etcodehome.freeterraforged.registries.FTFRegistries;
import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeBanding;
import etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeSurfaceProtection;
import etcodehome.freeterraforged.world.worldgen.biome.UndergroundBiomeTags;
import etcodehome.freeterraforged.world.worldgen.densityfunction.CellSampler;
import etcodehome.freeterraforged.world.worldgen.densityfunction.ClimateDepthFunction;
import etcodehome.freeterraforged.world.worldgen.noise.module.Noise;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenCompilationPurpose;
import etcodehome.freeterraforged.world.worldgen.runtime.WorldgenFacet;
import etcodehome.freeterraforged.world.worldgen.search.LocateSearchExecutors;
import etcodehome.freeterraforged.world.worldgen.search.MultiBiomeOutwardSweep;
import etcodehome.freeterraforged.world.worldgen.search.ParallelFirstSearch;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.QuartPos;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PresetValidationLocalizationAndSearchTest {
	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	@DisplayName("Validation controls and climate chart have matching, non-blank English, Chinese, and Russian translations")
	void validationTranslationsAreComplete() throws IOException {
		JsonObject english = language("en_us");
		JsonObject chinese = language("zh_cn");
		JsonObject russian = language("ru_ru");
		Set<String> keys = new HashSet<>();
		for (JsonObject lang : List.of(english, chinese, russian)) {
			lang.keySet().stream().filter(key -> key.startsWith("freeterraforged.gui.validation.")).forEach(keys::add);
		}
		for (var filter : PresetValidationPage.FilterMode.values()) {
			keys.add(assertInstanceOf(TranslatableContents.class, filter.displayName().getContents()).getKey());
		}
		for (var stage : PresetValidationSession.PrepStage.values()) {
			keys.add(assertInstanceOf(TranslatableContents.class, stage.label().getContents()).getKey());
		}
		for (var axis : BiomeParameterProfile.Axis.values()) {
			keys.add(axis.shortKey());
			keys.add(axis.fullKey());
		}
		assertTrue(keys.size() >= 50, "Expected at least 50 validation keys, found " + keys.size());
		for (String key : keys) {
			assertTrue(english.has(key) && !english.get(key).getAsString().isBlank(), "Missing English: " + key);
			assertTrue(chinese.has(key) && !chinese.get(key).getAsString().isBlank(), "Missing Chinese: " + key);
			assertTrue(russian.has(key) && !russian.get(key).getAsString().isBlank(), "Missing Russian: " + key);
		}
	}

	private static JsonObject language(String locale) throws IOException {
		String path = "/assets/freeterraforged/lang/" + locale + ".json";
		try (var stream = PresetValidationLocalizationAndSearchTest.class.getResourceAsStream(path)) {
			assertNotNull(stream, path);
			return JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
		}
	}

	@Test
	@DisplayName("Two-pass timeout constants satisfy 1s quick pass and 60s revisit pass")
	void timeoutConstantsMeetSpecification() {
		assertEquals(
			1_000L,
			PresetValidationSession.QUICK_PASS_TIMEOUT_MILLIS,
			"Quick pass timeout should be 1s"
		);
		assertEquals(
			60_000L,
			PresetValidationSession.REVISIT_PASS_TIMEOUT_MILLIS,
			"Revisit pass timeout should be 60s"
		);
	}

	@Test
	@DisplayName("ParallelFirstSearch.findFirstWithTimeoutMillis stops promptly within sub-second budget")
	void parallelFirstSearchSupportsMillisecondTimeout() throws Exception {
		long startNanos = System.nanoTime();
		ParallelFirstSearch.Result<String> result = ParallelFirstSearch.<String>findFirstWithTimeoutMillis(
			0,
			0,
			() -> (tile, control) -> {
				while (!control.stopped()) {
					Thread.onSpinWait();
				}
				return new ParallelFirstSearch.TileResult<>(null, 1L);
			},
			LocateSearchExecutors.parallel(),
			1,
			150L
		).get(5L, TimeUnit.SECONDS);
		long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

		assertTrue(result.timedOut(), "Expected search to time out");
		assertNull(result.match());
		assertTrue(elapsedMillis < 2_000L, "Expected 150ms timeout to finish well under 2s, took " + elapsedMillis + "ms");
	}

	@Test
	@DisplayName("Only passed biomes with a found world position expose a clickable preview-pan checkmark")
	void checkmarkClickableOnlyForPassedBiomesWithPosition() {
		BiomeParameterProfile emptyProfile = BiomeParameterProfile.fromParameterPoints(
			List.of(), 0, java.util.Set.of(), BiomeParameterProfile.ReplacementSummary.NONE
		);
		Holder<Biome> dummyHolder = Holder.direct(null);
		var entry = new BiomeParameterProfile.CatalogEntry(
			dummyHolder,
			ResourceLocation.fromNamespaceAndPath("minecraft", "plains"),
			Component.literal("Plains"),
			0xFF86B14B,
			false,
			new BiomeParameterProfile.DimensionClassification(
				BiomeParameterProfile.DimensionKind.OVERWORLD, null
			),
			BiomeParameterProfile.BiomeSubcategory.OVERWORLD,
			emptyProfile
		);

		var passedWithPos = new PresetValidationSession.BiomeRow(
			entry,
			new PresetValidationSession.RowResult(
				PresetValidationSession.RowStatus.PASSED, 25L, 400L, new BlockPos(300, 64, -264), false
			)
		);
		var passedNoPos = new PresetValidationSession.BiomeRow(
			entry,
			new PresetValidationSession.RowResult(
				PresetValidationSession.RowStatus.PASSED, 25L, 400L, null, false
			)
		);
		var timedOut = new PresetValidationSession.BiomeRow(
			entry,
			new PresetValidationSession.RowResult(
				PresetValidationSession.RowStatus.TIMED_OUT, 30_000L, -1L, null, true
			)
		);
		var nonOverworld = new PresetValidationSession.BiomeRow(
			entry,
			PresetValidationSession.RowResult.NON_OVERWORLD
		);

		assertTrue(BiomeValidationTableWidget.isCheckmarkClickable(passedWithPos));
		assertFalse(BiomeValidationTableWidget.isCheckmarkClickable(passedNoPos));
		assertFalse(BiomeValidationTableWidget.isCheckmarkClickable(timedOut));
		assertFalse(BiomeValidationTableWidget.isCheckmarkClickable(nonOverworld));
		assertFalse(BiomeValidationTableWidget.isCheckmarkClickable(null));

		var impossible = new PresetValidationSession.BiomeRow(
			entry,
			new PresetValidationSession.RowResult(
				PresetValidationSession.RowStatus.IMPOSSIBLE, 0L, -1L, null, false
			)
		);
		var removedStubEntry = new BiomeParameterProfile.CatalogEntry(
			dummyHolder,
			ResourceLocation.fromNamespaceAndPath("biomesoplenty", "alps"),
			Component.literal("Alps (Removed)"),
			0xFF86B14B,
			true,
			new BiomeParameterProfile.DimensionClassification(
				BiomeParameterProfile.DimensionKind.NON_OVERWORLD, null
			),
			BiomeParameterProfile.BiomeSubcategory.OTHER_DIMENSION,
			emptyProfile
		);
		assertTrue(BiomeValidationTableWidget.isLegacyOrDeprecated(entry, impossible.result()));
		assertTrue(BiomeValidationTableWidget.isLegacyOrDeprecated(removedStubEntry, PresetValidationSession.RowResult.NON_OVERWORLD));
		assertFalse(BiomeValidationTableWidget.isLegacyOrDeprecated(entry, passedWithPos.result()));
		assertFalse(BiomeValidationTableWidget.isLegacyOrDeprecated(entry, timedOut.result()));
	}

	@Test
	@DisplayName("BIOME_LOCATE purpose and ClimateDepthFunction resolve shallow and deep underground biomes (lush_caves, dripstone_caves, deep_dark)")
	void previewLocateDepthFunctionResolvesUndergroundBiomes() {
		// 1. Verify BIOME_LOCATE compiles the same 6 lightweight biome facets as BIOME_PREVIEW while staying distinct
		assertEquals(WorldgenCompilationPurpose.BIOME_PREVIEW.facets(), WorldgenCompilationPurpose.BIOME_LOCATE.facets());
		assertNotEquals(WorldgenCompilationPurpose.BIOME_PREVIEW, WorldgenCompilationPurpose.BIOME_LOCATE);
		assertFalse(WorldgenCompilationPurpose.BIOME_LOCATE.includes(WorldgenFacet.STRUCTURES));
		assertFalse(WorldgenCompilationPurpose.BIOME_LOCATE.includes(WorldgenFacet.PLACED_FEATURES));

		// 2. Verify ClimateDepthFunction + UndergroundBiomeBanding resolve all vanilla cave biomes underground
		HolderLookup.Provider vanilla = VanillaRegistries.createLookup();
		HolderLookup.RegistryLookup<Biome> biomeLookup = vanilla.lookupOrThrow(Registries.BIOME);
		MappedRegistry<Biome> biomeRegistry = new MappedRegistry<>(Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
		biomeLookup.listElements().forEach(ref ->
			biomeRegistry.register(ref.key(), ref.value(), RegistrationInfo.BUILT_IN)
		);
		biomeRegistry.freeze();

		var overworldParams = vanilla.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
			.getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD)
			.value()
			.parameters();

		RegistryAccess.Frozen registries = new RegistryAccess.ImmutableRegistryAccess(List.of(biomeRegistry)).freeze();
		Preset preset = Presets.makeFTFDefault();
		HolderLookup.Provider previewLookups = preset.buildPreviewLookups(registries);
		HolderGetter<Noise> noises = previewLookups.lookupOrThrow(FTFRegistries.NOISE);

		try (GeneratorContext genCtx = GeneratorContext.makeUncached(preset, noises, 12345L, IPreviewHandler.FACTOR, 0, 1)) {
			Climate.Sampler locateSampler = new Climate.Sampler(
				new CellSampler(() -> genCtx.lookup, CellSampler.Field.TEMPERATURE),
				new CellSampler(() -> genCtx.lookup, CellSampler.Field.MOISTURE),
				new CellSampler(() -> genCtx.lookup, CellSampler.Field.CONTINENT),
				new CellSampler(() -> genCtx.lookup, CellSampler.Field.EROSION),
				new ClimateDepthFunction(
					() -> genCtx.lookup,
					preset.world().properties.worldDepth,
					preset.world().properties.worldHeight
				),
				new CellSampler(() -> genCtx.lookup, CellSampler.Field.WEIRDNESS),
				List.of()
			);

			var layout = UndergroundBiomeBanding.apply(
				preset,
				overworldParams,
				12345L,
				(point, value) -> UndergroundBiomeBanding.classify(point, UndergroundBiomeTags.isCave(value)),
				UndergroundBiomeTags::isCave
			);

			java.util.Set<ResourceKey<Biome>> foundCaves = new java.util.HashSet<>();
			int minY = -preset.world().properties.worldDepth;
			for (int bx = -2048; bx <= 2048 && foundCaves.size() < 3; bx += 64) {
				for (int bz = -2048; bz <= 2048 && foundCaves.size() < 3; bz += 64) {
					int qx = QuartPos.fromBlock(bx);
					int qz = QuartPos.fromBlock(bz);
					for (int by = minY + 4; by <= 32; by += 12) {
						int qy = QuartPos.fromBlock(by);
						Climate.TargetPoint target = locateSampler.sample(qx, qy, qz);
						if (!layout.appliesAt(target)) {
							continue;
						}
						float cov = UndergroundBiomeSurfaceProtection.coverageFactor(locateSampler, target, qx, qy, qz);
						if (cov <= 0.0F) {
							continue;
						}
						Holder<Biome> resolved = layout.findValue(target, qx, qy, qz, cov, locateSampler::sample);
						resolved.unwrapKey().ifPresent(key -> {
							if (key.equals(Biomes.LUSH_CAVES)
								|| key.equals(Biomes.DRIPSTONE_CAVES)
								|| key.equals(Biomes.DEEP_DARK)) {
								foundCaves.add(key);
							}
						});
					}
				}
			}

			assertTrue(foundCaves.contains(Biomes.LUSH_CAVES), "Expected lush_caves to resolve with ClimateDepthFunction");
			assertTrue(foundCaves.contains(Biomes.DRIPSTONE_CAVES), "Expected dripstone_caves to resolve with ClimateDepthFunction");
			assertTrue(foundCaves.contains(Biomes.DEEP_DARK), "Expected deep_dark to resolve with ClimateDepthFunction");
		}
	}

	@Test
	@DisplayName("MultiBiomeOutwardSweep expands dynamically to world border without gaps with a 120s sweep budget")
	void multiBiomeSweepRingScheduleIsMonotonicAndWide() {
		MultiBiomeOutwardSweep.RingSpec ring = MultiBiomeOutwardSweep.nextRing(0);
		assertNotNull(ring);
		assertEquals(0, ring.innerRadius());
		int prevOuter = 0;
		int count = 0;
		while (ring != null) {
			assertEquals(prevOuter, ring.innerRadius(), "Rings must be contiguous with no gaps");
			assertTrue(ring.outerRadius() > ring.innerRadius());
			assertTrue(ring.step() >= 4 && ring.step() % 4 == 0, "Step must be quart-aligned");
			assertTrue(ring.undergroundStride() >= 1);
			prevOuter = ring.outerRadius();
			count++;
			ring = MultiBiomeOutwardSweep.nextRing(prevOuter);
		}
		assertTrue(count > 20, "Expected progressive multi-ring schedule, got " + count);
		assertEquals(net.minecraft.world.level.Level.MAX_LEVEL_SIZE - 1, prevOuter, "Schedule must expand all the way to world border");
		assertEquals(120_000L, PresetValidationSession.UNIFIED_SWEEP_TIMEOUT_MILLIS);
	}

	@Test
	@DisplayName("Variable-height table layout binary search accurately maps hit-testing and viewport culling")
	void variableHeightTableLayoutBinarySearchIsExact() {
		// Row 0: 20px [0..20), Row 1 (expanded): 160px [20..180), Row 2: 20px [180..200), Row 3 (expanded): 140px [200..340)
		int[] tops = new int[] { 0, 20, 180, 200 };
		int[] heights = new int[] { 20, 160, 20, 140 };

		assertEquals(-1, BiomeValidationTableWidget.findEntryIndexAtY(tops, heights, -1));
		assertEquals(0, BiomeValidationTableWidget.findEntryIndexAtY(tops, heights, 0));
		assertEquals(0, BiomeValidationTableWidget.findEntryIndexAtY(tops, heights, 19));
		assertEquals(1, BiomeValidationTableWidget.findEntryIndexAtY(tops, heights, 20));
		assertEquals(1, BiomeValidationTableWidget.findEntryIndexAtY(tops, heights, 179));
		assertEquals(2, BiomeValidationTableWidget.findEntryIndexAtY(tops, heights, 180));
		assertEquals(3, BiomeValidationTableWidget.findEntryIndexAtY(tops, heights, 250));
		assertEquals(3, BiomeValidationTableWidget.findEntryIndexAtY(tops, heights, 339));
		assertEquals(-1, BiomeValidationTableWidget.findEntryIndexAtY(tops, heights, 340));

		assertEquals(0, BiomeValidationTableWidget.findFirstVisibleIndex(tops, heights, 0));
		assertEquals(1, BiomeValidationTableWidget.findFirstVisibleIndex(tops, heights, 20));
		assertEquals(1, BiomeValidationTableWidget.findFirstVisibleIndex(tops, heights, 179));
		assertEquals(2, BiomeValidationTableWidget.findFirstVisibleIndex(tops, heights, 180));
		assertEquals(3, BiomeValidationTableWidget.findFirstVisibleIndex(tops, heights, 200));
		assertEquals(4, BiomeValidationTableWidget.findFirstVisibleIndex(tops, heights, 340));
	}
}
