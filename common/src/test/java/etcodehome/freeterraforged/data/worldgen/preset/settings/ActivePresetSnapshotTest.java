package etcodehome.freeterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;

import etcodehome.freeterraforged.client.network.ActivePresetSnapshotHandlers;
import etcodehome.freeterraforged.network.ActivePresetSnapshotPayload;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

public class ActivePresetSnapshotTest {

	@Test
	public void testEffectivePresetSnapshotRoundTripAllBuiltins() {
		List<Preset> presets = List.of(
			Presets.makeFTFDefault(),
			Presets.modernDefaultWithRivers(),
			Presets.makeSingleContinent(),
			Presets.makeTallMountains()
		);

		for (Preset original : presets) {
			JsonObject snapshotJson = EffectivePresetSnapshot.create(original);
			assertNotNull(snapshotJson);
			JsonObject continentJson = snapshotJson.getAsJsonObject("world").getAsJsonObject("continent");
			assertFalse(continentJson.has("continentType"), "Snapshot must not expose removed continentType setting");
			assertFalse(continentJson.has("continentShape"), "Snapshot must not expose removed continentShape setting");
			JsonObject climateJson = snapshotJson.getAsJsonObject("climate");
			assertFalse(climateJson.has("biomeEdgeShape"), "Snapshot must not expose removed biomeEdgeShape setting");
			assertFalse(climateJson.getAsJsonObject("biomeShape").has("macroNoiseSize"), "Snapshot must not expose removed macroNoiseSize setting");

			Preset parsed = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, snapshotJson)
				.resultOrPartial(err -> fail("Failed to parse snapshot: " + err))
				.orElseThrow();

			assertNotNull(parsed);
			assertEquals(original.world().continent.continentScale, parsed.world().continent.continentScale);
			assertEquals(original.world().continent.upliftVerticalScale, parsed.world().continent.upliftVerticalScale, 1e-6F);
			assertEquals(original.world().continent.continentSpawnRadius, parsed.world().continent.continentSpawnRadius, 1e-6F);
			assertEquals(original.world().properties.worldHeight, parsed.world().properties.worldHeight);
			assertEquals(original.caves().cheeseCaveProbability, parsed.caves().cheeseCaveProbability);
			assertEquals(original.climate().temperature.scale, parsed.climate().temperature.scale);
			assertEquals(original.terrain().general.terrainRegionSize, parsed.terrain().general.terrainRegionSize);
			assertEquals(original.terrain().general.mountainChainScale, parsed.terrain().general.mountainChainScale, 1e-6F);
			assertEquals(original.rivers().drainageDensity, parsed.rivers().drainageDensity);
			assertEquals(original.rivers().maxBreachDistance, parsed.rivers().maxBreachDistance);
			assertEquals(original.rivers().channels.meanderStrength, parsed.rivers().channels.meanderStrength);
			assertEquals(original.rivers().lakes.basinDepthThreshold, parsed.rivers().lakes.basinDepthThreshold);
			assertEquals(original.rivers().lakes.islandChance, parsed.rivers().lakes.islandChance);
			assertEquals(original.rivers().deltas.chance, parsed.rivers().deltas.chance);
			assertEquals(original.rivers().deltas.fanStrength, parsed.rivers().deltas.fanStrength);
			assertEquals(original.rivers().deltas.abyssalFan, parsed.rivers().deltas.abyssalFan);
			assertEquals(original.rivers().floodplains.chance, parsed.rivers().floodplains.chance);
			assertEquals(original.rivers().floodplains.width, parsed.rivers().floodplains.width);
			assertEquals(original.rivers().floodplains.bifurcationChance, parsed.rivers().floodplains.bifurcationChance);
			assertEquals(original.flow().flowParticles, parsed.flow().flowParticles);
			assertEquals(original.island().density, parsed.island().density);
			assertEquals(original.erosionFilters().scale, parsed.erosionFilters().scale);
			assertEquals(original.miscellaneous().smoothLayerDecorator, parsed.miscellaneous().smoothLayerDecorator);
			assertEquals(original.miscellaneous().snowCoversSmallPlants, parsed.miscellaneous().snowCoversSmallPlants);
			assertEquals(original.miscellaneous().snowUnderLeaves, parsed.miscellaneous().snowUnderLeaves);
		}
	}

	@Test
	public void testTallMountainsTemplateValues() {
		Preset tall = Presets.makeTallMountains();
		assertEquals("Tall Mountains", tall.presentation().presetName);
		assertEquals(1024, tall.world().properties.worldHeight);
		assertEquals(64, tall.world().properties.worldDepth);
		assertEquals(63, tall.world().properties.seaLevel);
		assertEquals(-53, tall.world().properties.lavaLevel);
		assertEquals(117, tall.world().properties.oceanDepth);
		assertEquals(SpawnType.CONTINENT_CENTER, tall.world().properties.spawnType);
		assertEquals(0, tall.world().properties.spawnX);
		assertEquals(0, tall.world().properties.spawnZ);
		assertEquals(2445, tall.world().continent.continentScale);
		assertEquals(0.9531935F, tall.world().continent.continentJitter, 1e-6F);
		assertEquals(0.60489154F, tall.world().continent.continentSkipping, 1e-6F);
		assertEquals(10.0F, tall.terrain().mountains.weight, 1e-6F);
		assertEquals(1.6927084F, tall.terrain().mountains.verticalScale, 1e-6F);
		assertEquals(1.6927084F, tall.terrain().general.mountainChainScale, 1e-6F);
		assertEquals(1280, tall.climate().biomeShape.biomeSize);
		assertEquals(0.20054477F, tall.erosionFilters().scale, 1e-6F);
		assertEquals(9.093523F, tall.erosionFilters().strengthMultiplier, 1e-6F);
		assertEquals(850, tall.miscellaneous().strataRegionSize);
		assertEquals(552, tall.surface().scree().rockMin);
		assertEquals(311, tall.surface().scree().dirtMin);
	}

	@Test
	public void testPayloadCodecRoundTrip() {
		ActivePresetSnapshot snapshot = new ActivePresetSnapshot(
			"{\"test\": 123}",
			"minecraft:overworld",
			123456789L,
			100,
			200,
			0,
			0,
			"replacements: test"
		);
		ResourceLocation purpose = ResourceLocation.fromNamespaceAndPath("freeterraforged", "test_purpose");
		ActivePresetSnapshotPayload payload = new ActivePresetSnapshotPayload(purpose, snapshot);

		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
		ActivePresetSnapshotPayload.CODEC.encode(buf, payload);

		ActivePresetSnapshotPayload decoded = ActivePresetSnapshotPayload.CODEC.decode(buf);
		assertEquals(purpose, decoded.purpose());
		assertEquals("{\"test\": 123}", decoded.snapshot().presetJson());
		assertEquals("minecraft:overworld", decoded.snapshot().dimension());
		assertEquals(123456789L, decoded.snapshot().seed());
		assertEquals(100, decoded.snapshot().playerX());
		assertEquals(200, decoded.snapshot().playerZ());
		assertEquals(0, decoded.snapshot().spawnX());
		assertEquals(0, decoded.snapshot().spawnZ());
		assertEquals("replacements: test", decoded.snapshot().biomeReplacements());
	}

	@Test
	public void testPayloadCodecRoundTripWithEmptyReplacements() {
		ActivePresetSnapshot snapshot = new ActivePresetSnapshot(
			"{\"test\": 123}",
			"minecraft:overworld",
			987654321L,
			-50,
			75,
			10,
			20,
			""
		);
		ResourceLocation purpose = ResourceLocation.fromNamespaceAndPath("freeterraforged", "test_empty");
		ActivePresetSnapshotPayload payload = new ActivePresetSnapshotPayload(purpose, snapshot);

		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
		ActivePresetSnapshotPayload.CODEC.encode(buf, payload);

		ActivePresetSnapshotPayload decoded = ActivePresetSnapshotPayload.CODEC.decode(buf);
		assertEquals("", decoded.snapshot().biomeReplacements());
	}

	@Test
	public void testPayloadLongDimension() {
		String longDimension = "custom_datapack_long_name:very/deeply/nested/custom_dimension_name_test";
		ActivePresetSnapshot snapshot = new ActivePresetSnapshot(
			"{}",
			longDimension,
			0L,
			0,
			0,
			0,
			0,
			""
		);
		ResourceLocation purpose = ResourceLocation.fromNamespaceAndPath("freeterraforged", "test_dim");
		ActivePresetSnapshotPayload payload = new ActivePresetSnapshotPayload(purpose, snapshot);

		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
		ActivePresetSnapshotPayload.CODEC.encode(buf, payload);

		ActivePresetSnapshotPayload decoded = ActivePresetSnapshotPayload.CODEC.decode(buf);
		assertEquals(longDimension, decoded.snapshot().dimension());
	}

	@Test
	public void testHandlersRegistrationAndDispatch() {
		ResourceLocation purpose = ResourceLocation.fromNamespaceAndPath("freeterraforged", "unit_test_dispatch");
		AtomicReference<ActivePresetSnapshot> received = new AtomicReference<>();

		ActivePresetSnapshotHandlers.register(purpose, received::set);

		// Duplicate registration must throw IllegalStateException
		assertThrows(IllegalStateException.class, () ->
			ActivePresetSnapshotHandlers.register(purpose, received::set)
		);

		ActivePresetSnapshot snapshot = new ActivePresetSnapshot(
			"{\"key\": \"val\"}",
			"minecraft:the_nether",
			42L,
			1,
			2,
			3,
			4,
			"biome: test"
		);

		// Dispatch known purpose
		ActivePresetSnapshotHandlers.handle(new ActivePresetSnapshotPayload(purpose, snapshot));
		assertNotNull(received.get());
		assertEquals("{\"key\": \"val\"}", received.get().presetJson());
		assertEquals("minecraft:the_nether", received.get().dimension());

		// Dispatch unknown purpose (should log warning and not throw)
		ResourceLocation unknownPurpose = ResourceLocation.fromNamespaceAndPath("freeterraforged", "unknown_purpose");
		assertDoesNotThrow(() ->
			ActivePresetSnapshotHandlers.handle(new ActivePresetSnapshotPayload(unknownPurpose, snapshot))
		);
	}

	@Test
	public void testPayloadCodecRoundTripWithLargeModdedBiomeParameterTable() {
		java.util.ArrayList<ActivePresetSnapshot.BiomeParameterEntry> entries = new java.util.ArrayList<>(10_000);
		for (int i = 0; i < 10_000; i++) {
			String biomeId = "still_life:biome_" + (i % 120);
			long base = -10_000L + (i % 200) * 100L;
			entries.add(new ActivePresetSnapshot.BiomeParameterEntry(
				biomeId,
				base, base + 500L,
				-8000L + (i % 50) * 300L, -7500L + (i % 50) * 300L,
				-11000L, 10000L,
				-10000L, 10000L,
				0L, 0L,
				-10000L, 10000L,
				(i % 7) * 50L
			));
		}
		ActivePresetSnapshot snapshot = new ActivePresetSnapshot(
			"{\"preset\": true}",
			"minecraft:overworld",
			424242L,
			100,
			-200,
			0,
			0,
			"format_version=1\n",
			entries
		);
		ResourceLocation purpose = ResourceLocation.fromNamespaceAndPath("freeterraforged", "test_biomes");
		ActivePresetSnapshotPayload payload = new ActivePresetSnapshotPayload(purpose, snapshot);

		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
		ActivePresetSnapshotPayload.CODEC.encode(buf, payload);
		int encodedBytes = buf.readableBytes();
		assertTrue(encodedBytes < 256_000, "10k biome parameter entries should compress compactly, got " + encodedBytes);

		ActivePresetSnapshotPayload decoded = ActivePresetSnapshotPayload.CODEC.decode(buf);
		assertEquals(entries, decoded.snapshot().biomeParameters());
		assertEquals(ActivePresetSnapshot.LithostitchedPreviewData.EMPTY, decoded.snapshot().lithostitched());
	}

	@Test
	public void testPayloadCodecRoundTripWithLithostitchedPreviewData() {
		ActivePresetSnapshot.BiomeParameterEntry dispatchEntry = new ActivePresetSnapshot.BiomeParameterEntry(
			"regions_unexplored:bayou",
			-1000L, 2000L,
			-10000L, 10000L,
			-1100L, 10000L,
			-10000L, 10000L,
			0L, 0L,
			-10000L, 10000L,
			0L
		);
		ActivePresetSnapshot.LithostitchedPreviewData lithostitched = new ActivePresetSnapshot.LithostitchedPreviewData(
			true,
			List.of(
				new ActivePresetSnapshot.LithostitchedInjectorRule(
					"regions_unexplored:clover_plains",
					0,
					1000,
					ActivePresetSnapshot.LithostitchedInjectorKind.REPLACE_PARTIALLY,
					List.of("minecraft:plains"),
					java.util.Optional.of("regions_unexplored:clover_plains"),
					List.of(),
					List.of(
						new ActivePresetSnapshot.LithostitchedClimateCriterion(
							ActivePresetSnapshot.LithostitchedClimateAxis.TEMPERATURE, -0.1D, 0.2D
						)
					),
					java.util.Optional.of("regions_unexplored:plains")
				),
				new ActivePresetSnapshot.LithostitchedInjectorRule(
					"regions_unexplored:chalk_cliffs",
					1,
					500,
					ActivePresetSnapshot.LithostitchedInjectorKind.FORCE,
					List.of(),
					java.util.Optional.of("regions_unexplored:chalk_cliffs"),
					List.of(),
					List.of(
						new ActivePresetSnapshot.LithostitchedClimateCriterion(
							ActivePresetSnapshot.LithostitchedClimateAxis.CONTINENTALNESS, -0.19D, -0.11D
						),
						new ActivePresetSnapshot.LithostitchedClimateCriterion(
							ActivePresetSnapshot.LithostitchedClimateAxis.EROSION, -Double.MAX_VALUE, -0.6D
						)
					),
					java.util.Optional.empty()
				),
				new ActivePresetSnapshot.LithostitchedInjectorRule(
					"example:dispatch_rule",
					2,
					750,
					ActivePresetSnapshot.LithostitchedInjectorKind.DISPATCH,
					List.of(),
					java.util.Optional.empty(),
					List.of(dispatchEntry),
					List.of(
						new ActivePresetSnapshot.LithostitchedClimateCriterion(
							ActivePresetSnapshot.LithostitchedClimateAxis.HUMIDITY, 0.3D, 1.0D
						)
					),
					java.util.Optional.empty()
				),
				new ActivePresetSnapshot.LithostitchedInjectorRule(
					"example:replace_all",
					3,
					2000,
					ActivePresetSnapshot.LithostitchedInjectorKind.REPLACE_FULLY,
					List.of("minecraft:desert"),
					java.util.Optional.of("regions_unexplored:joshua_desert"),
					List.of(),
					List.of(),
					java.util.Optional.empty()
				)
			),
			List.of(
				new ActivePresetSnapshot.LithostitchedRegionRule(
					"regions_unexplored:plains",
					100,
					List.of("minecraft:plains")
				),
				new ActivePresetSnapshot.LithostitchedRegionRule(
					"lithostitched:overworld",
					100,
					List.of("minecraft:plains", "minecraft:forest")
				)
			)
		);
		ActivePresetSnapshot snapshot = new ActivePresetSnapshot(
			"{\"preset\": true}",
			"minecraft:overworld",
			99887766L,
			0,
			0,
			0,
			0,
			"format_version=1\n",
			List.of(dispatchEntry),
			lithostitched
		);
		ResourceLocation purpose = ResourceLocation.fromNamespaceAndPath("freeterraforged", "test_litho");
		ActivePresetSnapshotPayload payload = new ActivePresetSnapshotPayload(purpose, snapshot);

		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
		ActivePresetSnapshotPayload.CODEC.encode(buf, payload);

		ActivePresetSnapshotPayload decoded = ActivePresetSnapshotPayload.CODEC.decode(buf);
		assertEquals(purpose, decoded.purpose());
		assertEquals(lithostitched, decoded.snapshot().lithostitched());
		assertEquals(List.of(dispatchEntry), decoded.snapshot().biomeParameters());
	}
}
