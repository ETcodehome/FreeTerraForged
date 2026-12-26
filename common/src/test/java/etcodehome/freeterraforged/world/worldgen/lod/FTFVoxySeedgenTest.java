package etcodehome.freeterraforged.world.worldgen.lod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import etcodehome.freeterraforged.client.voxy.FTFVoxyBridge;
import etcodehome.freeterraforged.client.voxy.FTFVoxyConfig;
import etcodehome.freeterraforged.client.voxy.FTFVoxyDetailRule;
import etcodehome.freeterraforged.client.voxy.FTFVoxyLodTree;
import etcodehome.freeterraforged.world.worldgen.surface.rule.BiomeSurfaceRulePruner;
import etcodehome.freeterraforged.client.voxy.FTFVoxySession;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
import net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class FTFVoxySeedgenTest {

	@Test
	@DisplayName("LodTile coordinates, rockTop tracking, and cut recycling preserve voxel invariants")
	void lodTileCutAndRecycle() {
		int lvl = 1;
		int voxelMinY = -32;
		int voxelsY = 64;
		LodTile area = new LodTile(lvl, -2, -2, 68, voxelMinY, voxelsY, null, true);

		assertEquals(0, area.column(-4, -4));
		assertEquals(-1, area.column(-6, -4));
		assertEquals(area.index(2, 10, 2), area.blockIndex(0, (voxelMinY + 10) * 2, 0));

		// Populate column (2, 2) of area -> column (0, 0) of cut tile (0, 0)
		int srcCol = 2 + 2 * area.size;
		Arrays.fill(area.rockTop, 5);
		Arrays.fill(area.colTop, 10);
		area.maxSolidY = 10;
		area.light[area.index(2, 8, 2)] = 7;
		area.recordWrite(srcCol, 12, true);
		assertEquals(12, area.columnTop(srcCol));
		assertEquals(12, area.maxSolidY());
		assertEquals(5, area.columnRockTop(srcCol));

		area.recordWrite(srcCol, 4, true);
		assertEquals(3, area.columnRockTop(srcCol));
		assertEquals(3, area.sharedRockTop());

		LodTile cut = area.cut(0, 0, null);
		assertEquals(LodTile.SIZE, cut.size);
		assertEquals(0, cut.tileX);
		assertEquals(0, cut.tileZ);
		assertEquals(12, cut.columnTop(0));
		assertEquals(3, cut.columnRockTop(0));
		assertEquals(7, cut.light[cut.index(0, 8, 0)]);

		// Recycling cut into a shorter column must clear previous higher light/state cleanly
		area.colTop[srcCol] = 6;
		LodTile recycled = area.cut(0, 0, cut);
		assertEquals(6, recycled.columnTop(0));
		assertNull(recycled.states[recycled.index(0, 8, 0)]);
		assertEquals((byte) 15, recycled.light[recycled.index(0, 8, 0)]);
	}

	@Test
	@DisplayName("Tint offset dithering is deterministic, zero when disabled, and bounded")
	void tintOffsetBounds() {
		assertEquals(0L, FTFLodTileGenerator.tintOffsetPacked(123, -456, 0, 1));
		long a = FTFLodTileGenerator.tintOffsetPacked(512, -1024, 8, 4);
		long b = FTFLodTileGenerator.tintOffsetPacked(512, -1024, 8, 4);
		assertEquals(a, b);

		int blend = 8;
		int step = 4;
		int maxSpread = blend + step;
		for (int z = -20; z <= 20; z++) {
			for (int x = -20; x <= 20; x++) {
				long packed = FTFLodTileGenerator.tintOffsetPacked(x * step, z * step, blend, step);
				int dx = (int) (packed >> 32);
				int dz = (int) packed;
				assertTrue(Math.abs(dx) <= maxSpread, "dx out of range: " + dx);
				assertTrue(Math.abs(dz) <= maxSpread, "dz out of range: " + dz);
			}
		}
	}

	@Test
	@DisplayName("FTFVoxyConfig sanitizes invalid bounds cleanly")
	void configSanitization() {
		FTFVoxyConfig cfg = new FTFVoxyConfig();
		cfg.threads = -5;
		cfg.detail = 5.0F;
		cfg.finestLevel = 99;
		cfg.biomeBlend = 200;
		cfg.sanitized();

		assertEquals(0, cfg.threads);
		assertEquals(1.0F, cfg.detail);
		assertEquals(FTFLodTileGenerator.LEVELS - 1, cfg.finestLevel);
		assertEquals(FTFLodTileGenerator.MAX_BIOME_BLEND, cfg.biomeBlend);
		assertTrue(cfg.resolvedThreadCount() >= 1 && cfg.resolvedThreadCount() <= 8);
		assertEquals("trees=true", cfg.decorationKey());
	}

	@Test
	@DisplayName("FTFVoxyDetailRule computes monotonic LOD reach and honors finestLevel")
	void detailRuleReach() {
		FTFVoxyDetailRule full = FTFVoxyDetailRule.compute(16, 64.0F, 1080, 70, 0, 1.0F);
		int[] reach = full.reach();
		assertEquals(5, reach.length);
		assertEquals(16 * (32 << 4), reach[4]);
		for (int lvl = 0; lvl < 4; lvl++) {
			assertTrue(reach[lvl] > 0, "Expected positive reach at lvl " + lvl);
			assertTrue(reach[lvl] <= reach[lvl + 1], "Expected monotonic reach at lvl " + lvl);
		}

		FTFVoxyDetailRule coarse = FTFVoxyDetailRule.compute(16, 64.0F, 1080, 70, 2, 0.5F);
		assertEquals(0, coarse.reach()[0]);
		assertEquals(0, coarse.reach()[1]);
		assertTrue(coarse.reach()[2] > 0);
		assertTrue(coarse.reach()[2] <= full.reach()[2]);
		assertNotEquals(full.reach()[2], coarse.reach()[2]);

		// Even with an extreme Voxy subdivision size, nearby LOD 0/1 reach keeps a sensible floor
		FTFVoxyDetailRule veryCoarseSubdiv = FTFVoxyDetailRule.compute(16, 512.0F, 1080, 70, 0, 1.0F);
		assertTrue(veryCoarseSubdiv.reach()[0] >= 512, "Expected LOD 0 floor >= 512, got " + veryCoarseSubdiv.reach()[0]);
		assertTrue(veryCoarseSubdiv.reach()[1] >= 1024, "Expected LOD 1 floor >= 1024, got " + veryCoarseSubdiv.reach()[1]);
	}

	@Test
	@DisplayName("FTFVoxyBridge stays cleanly inert when Voxy is absent at runtime")
	void bridgeSafeWithoutVoxy() {
		assertFalse(FTFVoxyBridge.isVoxyPresent());
		assertEquals("Voxy is not installed.", FTFVoxyBridge.status());
		assertEquals("Voxy is not installed.", FTFVoxyBridge.regen());
		assertEquals("Voxy is not installed.", FTFVoxyBridge.toggle());
		FTFVoxyBridge.initializeClient();
		FTFVoxyBridge.onDisconnect();
	}

	@Test
	@DisplayName("FTFVoxySession planner schedules coarse parents strictly before finer children and outward per level")
	void sessionPlanParentBeforeChildAndRadiallyOutward() {
		int px = -16503;
		int pz = -14050;
		FTFVoxyDetailRule rule = FTFVoxyDetailRule.compute(8.0, 64.0, 1080, 70, 0, 1.0F);
		List<FTFVoxySession.Job> jobs = FTFVoxySession.planJobs(
				px, pz, rule, new LongOpenHashSet(), new LongOpenHashSet()
		);
		assertFalse(jobs.isEmpty());

		// First job must be at LOD 4 centered on the player so the entire octree root populates immediately
		FTFVoxySession.Job first = jobs.get(0);
		assertEquals(4, first.lvl());
		int firstSpan = (2 * LodTile.SIZE) << 4;
		double firstDist = Math.hypot(
				first.groupX() * firstSpan + firstSpan / 2.0 - px,
				first.groupZ() * firstSpan + firstSpan / 2.0 - pz
		);
		assertTrue(firstDist <= firstSpan, "First job should be centered near player, dist=" + firstDist);

		Long2IntOpenHashMap order = new Long2IntOpenHashMap(jobs.size());
		order.defaultReturnValue(-1);
		long prevPriority = Long.MIN_VALUE;
		double[] lastDistByLvl = new double[5];
		Arrays.fill(lastDistByLvl, -1.0);
		for (int i = 0; i < jobs.size(); i++) {
			FTFVoxySession.Job job = jobs.get(i);
			assertTrue(job.priority() >= prevPriority, "Planner job order inverted");
			prevPriority = job.priority();

			int span = (2 * LodTile.SIZE) << job.lvl();
			double dist = Math.hypot(
					job.groupX() * span + span / 2.0 - px,
					job.groupZ() * span + span / 2.0 - pz
			);
			assertTrue(
					dist + 1.0 >= lastDistByLvl[job.lvl()],
					"Non-monotonic radial distance at lvl " + job.lvl() + ": " + dist + " < " + lastDistByLvl[job.lvl()]
			);
			lastDistByLvl[job.lvl()] = Math.max(lastDistByLvl[job.lvl()], dist);

			long key = ((long) job.lvl() << 60) | ((job.groupX() & 0x3FFFFFFL) << 30) | (job.groupZ() & 0x3FFFFFFL);
			order.put(key, i);
		}

		// LOD 0 right around the player must begin promptly rather than waiting behind thousands of distant coarse groups
		int firstLod0Idx = -1;
		for (int i = 0; i < jobs.size(); i++) {
			if (jobs.get(i).lvl() == 0) {
				firstLod0Idx = i;
				break;
			}
		}
		assertTrue(firstLod0Idx > 0 && firstLod0Idx <= 64, "Expected LOD 0 to start promptly, firstLod0Idx=" + firstLod0Idx);

		// Every finer group must appear strictly after its parent group at (lvl + 1)
		for (int i = 0; i < jobs.size(); i++) {
			FTFVoxySession.Job job = jobs.get(i);
			if (job.lvl() >= 4) {
				continue;
			}
			long parentKey = ((long) (job.lvl() + 1) << 60)
					| (((job.groupX() >> 1) & 0x3FFFFFFL) << 30)
					| ((job.groupZ() >> 1) & 0x3FFFFFFL);
			int parentIdx = order.get(parentKey);
			assertTrue(parentIdx >= 0, "Missing parent group for " + job);
			assertTrue(
					parentIdx < i,
					"Parent group must be scheduled before child: parentIdx=" + parentIdx + ", childIdx=" + i + ", child=" + job
			);
		}
	}

	@Test
	@DisplayName("FTFVoxySession FOV scheduling prioritizes groups in front of camera while keeping parent-before-child invariant")
	void sessionFovSchedulingPrioritizesFrontAndKeepsParentOrder() {
		FTFVoxyDetailRule rule = FTFVoxyDetailRule.compute(12.0, 64.0, 1080, 70, 0, 1.0F);
		int px = 128;
		int pz = 128;
		// Looking along +X with narrow 35-deg half-cone (worst-case Lipschitz slope)
		double cosHalfCone = Math.cos(Math.toRadians(35.0));
		List<FTFVoxySession.Job> jobs = FTFVoxySession.planJobs(
				px, pz, 1.0, 0.0, cosHalfCone, rule, new LongOpenHashSet(), new LongOpenHashSet()
		);
		assertFalse(jobs.isEmpty());

		Long2IntOpenHashMap order = new Long2IntOpenHashMap(jobs.size());
		order.defaultReturnValue(-1);
		for (int i = 0; i < jobs.size(); i++) {
			FTFVoxySession.Job job = jobs.get(i);
			long key = ((long) job.lvl() << 60) | ((job.groupX() & 0x3FFFFFFL) << 30) | (job.groupZ() & 0x3FFFFFFL);
			order.put(key, i);
		}

		// Verify strict parent-before-child at EVERY angle and distance even under directional weighting
		for (int i = 0; i < jobs.size(); i++) {
			FTFVoxySession.Job job = jobs.get(i);
			if (job.lvl() >= 4) {
				continue;
			}
			long parentKey = ((long) (job.lvl() + 1) << 60)
					| (((job.groupX() >> 1) & 0x3FFFFFFL) << 30)
					| ((job.groupZ() >> 1) & 0x3FFFFFFL);
			int parentIdx = order.get(parentKey);
			assertTrue(parentIdx >= 0 && parentIdx < i, "Parent must precede child under FOV scheduling: " + job);
		}

		// A LOD 0 group ~640 blocks ahead (+X) must run much earlier than an equidistant LOD 0 group behind (-X)
		int frontGx = Math.floorDiv(px + 640, 64);
		int backGx = Math.floorDiv(px - 640, 64);
		int sameGz = Math.floorDiv(pz, 64);
		long frontKey = ((frontGx & 0x3FFFFFFL) << 30) | (sameGz & 0x3FFFFFFL);
		long backKey = ((backGx & 0x3FFFFFFL) << 30) | (sameGz & 0x3FFFFFFL);
		int frontIdx = order.get(frontKey);
		int backIdx = order.get(backKey);
		assertTrue(frontIdx >= 0 && backIdx >= 0, "Expected both front and back LOD 0 groups in plan");
		assertTrue(
				frontIdx * 2 < backIdx,
				"Expected front FOV group to be scheduled far earlier than behind group: front=" + frontIdx + ", back=" + backIdx
		);
	}

	@Test
	@DisplayName("LodBiomeTrees handles modded TreeConfigurations with null trunkPlacer/foliagePlacer safely")
	void biomeTreesHandlesNullPlacersSafely() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();

		TreeConfiguration nullPlacers = new TreeConfiguration(
				BlockStateProvider.simple(Blocks.OAK_LOG),
				null,
				BlockStateProvider.simple(Blocks.OAK_LEAVES),
				null,
				Optional.empty(),
				BlockStateProvider.simple(Blocks.DIRT),
				null,
				List.of(),
				false,
				false
		) {
		};
		LodBiomeTrees.Kind kind = LodBiomeTrees.describe(nullPlacers, 2.5F);
		assertNotNull(kind, "Modded tree with null placers and valid leaves should produce a fallback canopy kind");
		assertEquals(Blocks.OAK_LEAVES.defaultBlockState(), kind.leaves());
		assertTrue(kind.height() > 0.0F && kind.crownRadius() > 0.0F && kind.crownHeight() > 0.0F);

		TreeConfiguration nullLeaves = new TreeConfiguration(
				BlockStateProvider.simple(Blocks.OAK_LOG),
				null,
				null,
				null,
				Optional.empty(),
				BlockStateProvider.simple(Blocks.DIRT),
				null,
				List.of(),
				false,
				false
		) {
		};
		assertNull(LodBiomeTrees.describe(nullLeaves, 2.5F));
	}

	@Test
	@DisplayName("3D RealChunks masks protect ingested sections without blocking un-ingested surface sections")
	void realChunks3DSectionMasks() {
		FTFVoxyLodTree.RealChunks real = new FTFVoxyLodTree.RealChunks();
		long[] masks = new long[1024];

		// Empty real map takes zero-mask fast path
		assertTrue(real.fillColumnMasks(0, -10, -8, masks));

		// Ingest ONLY an underground cave section (sectionY = -2, blocks y = -32..-17) in chunk (-20, -16)
		real.addSection(-20, -2, -16);
		assertFalse(real.fillColumnMasks(0, -10, -8, masks));

		// Column (0, 0) in LOD 0 section (-10, sy, -8) maps to chunk (-20, -16)
		long colMask = masks[0];
		assertNotEquals(0L, colMask);
		// Underground world section sy = -1 (y = -32..-1), localY = 0 (y = -32 -> secY = -2) IS protected
		assertNotEquals(0L, colMask & FTFVoxyLodTree.RealChunks.voxelSectionMask(0, -1, 0));
		// Surface world section sy = 2 (y = 64..95), localY = 0 (y = 64 -> secY = 4) is FREE so FTF fills it!
		assertEquals(0L, colMask & FTFVoxyLodTree.RealChunks.voxelSectionMask(0, 2, 0));
		// Neighboring chunk (-19, -16) at col (16, 0) is completely free
		assertEquals(0L, masks[16]);

		// Once real surface sectionY = 4 is ingested, surface voxel at sy = 2, ly = 0 is protected at LOD 0 and LOD 2
		real.addSection(-20, 4, -16);
		real.fillColumnMasks(0, -10, -8, masks);
		assertNotEquals(0L, masks[0] & FTFVoxyLodTree.RealChunks.voxelSectionMask(0, 2, 0));
		assertNotEquals(0L, masks[0] & FTFVoxyLodTree.RealChunks.voxelSectionMask(2, 0, 16)); // y = 64..67 at LOD 2

		// Out-of-range levels must clamp safely without hanging
		real.fillColumnMasks(-1, -10, -8, masks);
		real.fillColumnMasks(99, -10, -8, masks);
	}

	@Test
	@DisplayName("Compiled Voxy writer and LOD tree emit real getfield reads for WorldSection coordinates")
	void compiledVoxyClassesReadWorldSectionFieldsDynamically() throws Exception {
		for (String classResource : List.of(
				"etcodehome/freeterraforged/client/voxy/FTFVoxyWriter.class",
				"etcodehome/freeterraforged/client/voxy/FTFVoxyLodTree.class"
		)) {
			byte[] bytes;
			try (var in = FTFVoxySeedgenTest.class.getClassLoader().getResourceAsStream(classResource)) {
				assertNotNull(in, "Missing compiled class resource: " + classResource);
				bytes = in.readAllBytes();
			}
			java.util.Set<String> worldSectionFields = readWorldSectionFieldRefs(bytes);
			assertTrue(worldSectionFields.contains("lvl:I"), classResource + " must read WorldSection.lvl via getfield (not inline a stub constant)");
			assertTrue(worldSectionFields.contains("x:I"), classResource + " must read WorldSection.x via getfield (not inline a stub constant)");
			assertTrue(worldSectionFields.contains("y:I"), classResource + " must read WorldSection.y via getfield (not inline a stub constant)");
			assertTrue(worldSectionFields.contains("z:I"), classResource + " must read WorldSection.z via getfield (not inline a stub constant)");
		}
	}

	private static java.util.Set<String> readWorldSectionFieldRefs(byte[] classBytes) throws Exception {
		var in = new java.io.DataInputStream(new java.io.ByteArrayInputStream(classBytes));
		assertEquals(0xCAFEBABE, in.readInt());
		in.readUnsignedShort(); // minor
		in.readUnsignedShort(); // major
		int cpCount = in.readUnsignedShort();
		String[] utf8 = new String[cpCount];
		int[] classNameIdx = new int[cpCount];
		int[] ntNameIdx = new int[cpCount];
		int[] ntDescIdx = new int[cpCount];
		int[] fieldClassIdx = new int[cpCount];
		int[] fieldNtIdx = new int[cpCount];
		for (int i = 1; i < cpCount; i++) {
			int tag = in.readUnsignedByte();
			switch (tag) {
				case 1 -> utf8[i] = in.readUTF();
				case 3, 4 -> in.readInt();
				case 5, 6 -> {
					in.readLong();
					i++;
				}
				case 7 -> classNameIdx[i] = in.readUnsignedShort();
				case 8, 16, 19, 20 -> in.readUnsignedShort();
				case 9 -> {
					fieldClassIdx[i] = in.readUnsignedShort();
					fieldNtIdx[i] = in.readUnsignedShort();
				}
				case 10, 11, 17, 18 -> {
					in.readUnsignedShort();
					in.readUnsignedShort();
				}
				case 12 -> {
					ntNameIdx[i] = in.readUnsignedShort();
					ntDescIdx[i] = in.readUnsignedShort();
				}
				case 15 -> {
					in.readUnsignedByte();
					in.readUnsignedShort();
				}
				default -> throw new IllegalStateException("Unexpected constant pool tag: " + tag);
			}
		}
		java.util.Set<String> fields = new java.util.HashSet<>();
		for (int i = 1; i < cpCount; i++) {
			if (fieldClassIdx[i] != 0) {
				String owner = utf8[classNameIdx[fieldClassIdx[i]]];
				if ("me/cortex/voxy/common/world/WorldSection".equals(owner)) {
					int nt = fieldNtIdx[i];
					fields.add(utf8[ntNameIdx[nt]] + ":" + utf8[ntDescIdx[nt]]);
				}
			}
		}
		return fields;
	}

	@Test
	@DisplayName("BiomeSurfaceRulePruner prunes 300-biome TerraBlender rule trees with bit-identical results and big speedup")
	void biomeSurfaceRulePruningIsBitIdenticalAndFast() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();

		// Build 300 synthetic biome keys across vanilla + 3 modded namespaces
		String[] namespaces = {"minecraft", "biomesoplenty", "biomeswevegone", "regions_unexplored"};
		List<net.minecraft.resources.ResourceKey<net.minecraft.world.level.biome.Biome>> keys = new java.util.ArrayList<>(300);
		List<SurfaceRules.RuleSource> allBiomeBranches = new java.util.ArrayList<>(300);
		BlockState[] palette = {
				Blocks.GRASS_BLOCK.defaultBlockState(),
				Blocks.SAND.defaultBlockState(),
				Blocks.PODZOL.defaultBlockState(),
				Blocks.RED_SAND.defaultBlockState(),
				Blocks.SNOW_BLOCK.defaultBlockState(),
				Blocks.GRAVEL.defaultBlockState(),
				Blocks.COARSE_DIRT.defaultBlockState(),
				Blocks.MUD.defaultBlockState()
		};
		for (int i = 0; i < 300; i++) {
			String ns = namespaces[i % namespaces.length];
			var key = net.minecraft.resources.ResourceKey.create(
					net.minecraft.core.registries.Registries.BIOME,
					net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(ns, "test_biome_" + i)
			);
			keys.add(key);
			BlockState top = palette[i % palette.length];
			BlockState sub = palette[(i + 3) % palette.length];
			SurfaceRules.RuleSource branch = SurfaceRules.ifTrue(
					SurfaceRules.isBiome(key),
					SurfaceRules.sequence(
							SurfaceRules.ifTrue(SurfaceRules.ON_FLOOR, SurfaceRules.state(top)),
							SurfaceRules.ifTrue(SurfaceRules.UNDER_FLOOR, SurfaceRules.state(sub))
					)
			);
			allBiomeBranches.add(branch);
		}
		// Unconditional fallback + dead rule after unconditional state
		allBiomeBranches.add(SurfaceRules.ifTrue(SurfaceRules.not(SurfaceRules.isBiome(keys.get(0))), SurfaceRules.state(Blocks.DIRT.defaultBlockState())));
		allBiomeBranches.add(SurfaceRules.state(Blocks.STONE.defaultBlockState()));
		allBiomeBranches.add(SurfaceRules.state(Blocks.COBBLESTONE.defaultBlockState())); // unreachable dead code

		SurfaceRules.RuleSource baseSeq = SurfaceRules.sequence(allBiomeBranches.toArray(new SurfaceRules.RuleSource[0]));

		// Wrap inside TerraBlender NamespacedSurfaceRuleSource with namespace-specific override + null fallthrough case
		var modOverrideKey = keys.get(1); // biomesoplenty:test_biome_1
		var modFallthroughKey = keys.get(5); // biomesoplenty:test_biome_5 (ns matches, rule returns null on UNDER_FLOOR)
		SurfaceRules.RuleSource bopRule = SurfaceRules.ifTrue(
				SurfaceRules.isBiome(modOverrideKey),
				SurfaceRules.ifTrue(SurfaceRules.ON_FLOOR, SurfaceRules.state(Blocks.MYCELIUM.defaultBlockState()))
		);
		SurfaceRules.RuleSource tbRoot = new terrablender.worldgen.surface.NamespacedSurfaceRuleSource(
				baseSeq,
				java.util.Map.of("biomesoplenty", bopRule)
		);

		int fullNodeCount = BiomeSurfaceRulePruner.countNodes(tbRoot);
		assertTrue(fullNodeCount > 900, "Expected large unpruned tree, got " + fullNodeCount);

		BiomeSurfaceRulePruner pruner = new BiomeSurfaceRulePruner(tbRoot);

		@SuppressWarnings("unchecked")
		net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome>[] testHolders = new net.minecraft.core.Holder[]{
				net.minecraft.core.Holder.Reference.createStandAlone(null, keys.get(0)),
				net.minecraft.core.Holder.Reference.createStandAlone(null, modOverrideKey),
				net.minecraft.core.Holder.Reference.createStandAlone(null, modFallthroughKey),
				net.minecraft.core.Holder.Reference.createStandAlone(null, keys.get(299))
		};

		net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome>[] activeBiome = new net.minecraft.core.Holder[1];
		SurfaceRules.Context ctx = new SurfaceRules.Context(
				null, null, null, null, pos -> activeBiome[0], null, null
		);
		SurfaceRules.SurfaceRule fullCompiled = tbRoot.apply(ctx);

		for (var holder : testHolders) {
			activeBiome[0] = holder;
			SurfaceRules.RuleSource prunedSource = pruner.forBiome(holder);
			int prunedNodeCount = BiomeSurfaceRulePruner.countNodes(prunedSource);
			assertTrue(
					prunedNodeCount <= 16,
					"Expected pruned tree for " + holder.unwrapKey() + " to collapse dramatically, got " + prunedNodeCount + " (from " + fullNodeCount + ")"
			);
			SurfaceRules.SurfaceRule prunedCompiled = prunedSource.apply(ctx);

			// Verify 100% bit-identical output across stoneDepthAbove = 1..5 and multiple positions
			for (int depth = 1; depth <= 5; depth++) {
				for (int x = 0; x < 16; x += 5) {
					ctx.lastUpdateXZ++;
					ctx.surfaceDepth = 2;
					ctx.updateY(depth, 10, Integer.MIN_VALUE, x, 70 - depth, x * 3);
					BlockState expected = fullCompiled.tryApply(x, 70 - depth, x * 3);
					BlockState actual = prunedCompiled.tryApply(x, 70 - depth, x * 3);
					assertEquals(
							expected,
							actual,
							"Mismatch for biome " + holder.unwrapKey() + " at depth=" + depth + ", x=" + x
					);
				}
			}
		}

		// Quick micro-benchmark comparing full vs pruned evaluation on a late-tree biome (keys[299])
		activeBiome[0] = testHolders[3];
		SurfaceRules.SurfaceRule prunedLast = pruner.forBiome(testHolders[3]).apply(ctx);
		int iters = 20_000;
		for (int i = 0; i < 2_000; i++) {
			ctx.updateY((i & 3) + 1, 10, Integer.MIN_VALUE, i, 70, i);
			fullCompiled.tryApply(i, 70, i);
			prunedLast.tryApply(i, 70, i);
		}
		long tFull0 = System.nanoTime();
		int fullHits = 0;
		for (int i = 0; i < iters; i++) {
			ctx.updateY((i & 3) + 1, 10, Integer.MIN_VALUE, i, 70, i);
			if (fullCompiled.tryApply(i, 70, i) != null) fullHits++;
		}
		long fullNs = System.nanoTime() - tFull0;

		long tPruned0 = System.nanoTime();
		int prunedHits = 0;
		for (int i = 0; i < iters; i++) {
			ctx.updateY((i & 3) + 1, 10, Integer.MIN_VALUE, i, 70, i);
			if (prunedLast.tryApply(i, 70, i) != null) prunedHits++;
		}
		long prunedNs = System.nanoTime() - tPruned0;

		assertEquals(fullHits, prunedHits);
		assertTrue(
				prunedNs < fullNs,
				"Expected pruned rules to beat full 300-biome tree: pruned=" + (prunedNs / 1e6) + "ms, full=" + (fullNs / 1e6) + "ms"
		);
		System.out.printf(
				"[FTF-Voxy Bench] 300-biome SurfaceRule pruning: nodes %d -> %d, %d evals: full=%.2f ms, pruned=%.2f ms (%.1fx faster)%n",
				fullNodeCount,
				BiomeSurfaceRulePruner.countNodes(pruner.forBiome(testHolders[3])),
				iters,
				fullNs / 1e6,
				prunedNs / 1e6,
				(double) fullNs / Math.max(1L, prunedNs)
		);
	}

	@Test
	@DisplayName("FTFVoxyLodTree RealChunks gates coarse-leaf work to macro-columns that actually received coarse tiles")
	void coarseMacroColumnGating() {
		FTFVoxyLodTree.RealChunks rc = new FTFVoxyLodTree.RealChunks();
		assertFalse(rc.hasCoarseMacro(0, 0));
		assertFalse(rc.hasCoarseMacro(-3, 7));

		rc.markCoarseMacro(-3, 7);
		assertTrue(rc.hasCoarseMacro(-3, 7));
		assertFalse(rc.hasCoarseMacro(-3, 8));
		assertFalse(rc.hasCoarseMacro(0, 0));
	}
}
