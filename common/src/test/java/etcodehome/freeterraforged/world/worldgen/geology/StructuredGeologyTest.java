package etcodehome.freeterraforged.world.worldgen.geology;

import static org.junit.jupiter.api.Assertions.*;
import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings;
import etcodehome.freeterraforged.world.worldgen.geology.StructuredGeology.Formation;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class StructuredGeologyTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }
    private static final GeologySampler OLD = (x, y, z) -> new RockSample(RockType.STONE,
        Math.floor((y - 0.37) / 7) * 7 + 0.37);
    private static final GeologySampler YOUNG = (x, y, z) -> new RockSample(RockType.CALCITE,
        Math.floor((y - 0.125) / 11) * 11 + 0.125);

    @Test
    void disabledStructuresPreserveTheUnderlyingSampler() {
        var g = geology(GeologySettings.DISABLED);
        for (int x = -100; x < 100; x += 9) for (double y = -100.25; y < 200; y += 13.1) {
            assertEquals(OLD.sample(x, y, 47), g.sample(x, y, 47));
        }
    }

    @Test
    void faultThrowOffsetsBedsOnEitherSideOfTheFault() {
        var g = geology(GeologySettings.DISABLED.withFaultThrow(32));
        boolean up = false, down = false;
        for (int x = -2048; x < 2048; x += 17) {
            double y = 123.45;
            double observed = g.sample(x, y, 71).lowerBoundaryY();
            double raised = OLD.sample(x, y - 16, 71).lowerBoundaryY() + 16;
            double lowered = OLD.sample(x, y + 16, 71).lowerBoundaryY() - 16;
            assertTrue(Math.abs(observed - raised) < 1e-10 || Math.abs(observed - lowered) < 1e-10);
            up |= Math.abs(observed - raised) < 1e-10;
            down |= Math.abs(observed - lowered) < 1e-10;
        }
        assertTrue(up && down);
    }

    @Test
    void youngerBedsTerminateAtTheErosionSurfaceAndDikesCutBothSequences() {
        var cover = geology(GeologySettings.DISABLED.withUnconformities(true));
        int basinX = Integer.MIN_VALUE;
        int basementColumns = 0;
        for (int x = -4096; x <= 4096; x += 16) {
            if (cover.sample(x, 139, 0).type() == RockType.CALCITE) basinX = x;
            if (cover.sample(x, 300, 0).type() == RockType.STONE) basementColumns++;
        }
        assertNotEquals(Integer.MIN_VALUE, basinX, "Young cover must still exist in basins");
        assertTrue(basementColumns > 0, "Elevated terrain must also expose folded basement");
        assertEquals(RockType.STONE, cover.sample(basinX, -100, 0).type());
        double y = 300;
        while (cover.sample(basinX, y, 0).type() == RockType.CALCITE) {
            double boundary = cover.sample(basinX, y, 0).lowerBoundaryY();
            assertEquals(RockType.CALCITE, cover.sample(basinX, boundary, 0).type());
            y = Math.nextDown(boundary);
        }
        assertTrue(y > 64 && y < 140);
        var dikes = geology(GeologySettings.DISABLED.withUnconformities(true).withIntrusions(true));
        var hosts = geology(GeologySettings.DISABLED.withUnconformities(true));
        boolean cutsContact = false;
        for (int z = -1024; z <= 1024 && !cutsContact; z += 19) {
            for (int x = -1024; x <= 1024; x += 3) {
                if (dikes.formationAt(x, 40, z) == Formation.DIKE && dikes.formationAt(x, 155, z) == Formation.DIKE
                    && hosts.sample(x, 40, z).type() == RockType.STONE && hosts.sample(x, 155, z).type() == RockType.CALCITE) {
                    assertEquals(dikes.sample(x, 40, z).type(), dikes.sample(x, 155, z).type());
                    cutsContact = true;
                    break;
                }
            }
        }
        assertTrue(cutsContact, "A dike should cut both older and younger rock");
    }

    @Test
    void realBedsTraverseFractionalContactsAndIntrusionsWithoutSkippingOrStalling() {
        var settings = GeologySettings.DEFAULT.withFaultThrow(23.7F)
            .withIgneous(new GeologySettings.Igneous(true, true, true, false));
        var g = StructuredGeology.create(42, 256, 64, 0.06F, 1, settings);
        for (int x = -257; x < 300; x += 19) for (int z = -129; z < 200; z += 31) {
            double y = 350.125;
            int count = 0;
            while (y > -200) {
                RockSample rock = g.sample(x, y, z);
                double boundary = rock.lowerBoundaryY();
                assertTrue(Double.isFinite(boundary) && boundary <= y);
                RockSample at = g.sample(x, boundary, z);
                assertEquals(rock, at, "A boundary belongs to the material above it");
                RockSample below = g.sample(x, Math.nextDown(boundary), z);
                assertTrue(below.lowerBoundaryY() < boundary, "Every boundary must advance downward");
                y = Math.nextDown(boundary);
                assertTrue(++count < 1000);
            }
        }
    }

    @Test
    void centeredPreviewSectionsIntersectEachEnabledFormation() {
        var settings = GeologySettings.DEFAULT.withIgneous(new GeologySettings.Igneous(true, true, true, false));
        for (long seed : new long[]{0, 42, 58, -4182, Long.MAX_VALUE}) {
            var g = StructuredGeology.create(seed, 889, 64, 0.06F, 1, settings);
            int lowest = Integer.MAX_VALUE;
            int highest = Integer.MIN_VALUE;
            for (Formation formation : new Formation[]{Formation.PLUTON, Formation.DIAPIR, Formation.SILL}) {
                var center = g.formationCenterNearOrigin(formation, -64, 319);
                assertNotNull(center, formation + " at seed " + seed);
                assertEquals(formation, g.formationAt(center.x(), center.y(), center.z()));
                lowest = Math.min(lowest, center.y());
                highest = Math.max(highest, center.y());
                int bottom = Math.clamp(center.y() - 96, -64, 128);
                int pixels = 0;
                for (int column = 0; column < 384; column++) {
                    int x = center.x() + column - 192;
                    for (int y = bottom; y < bottom + 192; y++) {
                        if (g.formationAt(x, y, center.z()) == formation) pixels++;
                    }
                }
                assertTrue(pixels >= 80, formation + " should be visible in the cross-section for seed " + seed + ": " + pixels);
            }
            assertTrue(highest - lowest >= 36, "The formation views should cover different elevations for seed " + seed);
        }
    }

    @Test
    void diapirCrossSectionHasABroadHeadAndLeaningFeeder() {
        var settings = GeologySettings.DISABLED.withIgneous(GeologySettings.Igneous.NONE.withDiapirs(true));
        var g = geology(settings);
        var center = g.formationCenterNearOrigin(Formation.DIAPIR, -64, 319);
        assertNotNull(center);
        int headWidth = 0;
        int feederWidth = 0;
        int headX = 0;
        int feederX = 0;
        for (int x = center.x() - 180; x <= center.x() + 180; x++) {
            if (g.formationAt(x, center.y() + 56, center.z()) == Formation.DIAPIR) {
                headWidth++;
                headX += x;
            }
            if (g.formationAt(x, center.y() - 44, center.z()) == Formation.DIAPIR) {
                feederWidth++;
                feederX += x;
            }
        }
        assertTrue(feederWidth > 40);
        assertTrue(headWidth > feederWidth * 1.4);
        assertTrue(Math.abs((double) headX / headWidth - (double) feederX / feederWidth) > 16);
    }

    @Test
    void magmaAltersItsCountryRock() {
        GeologySampler limestone = (x, y, z) -> new RockSample(RockType.LIMESTONE, Double.NEGATIVE_INFINITY);
        var settings = GeologySettings.DISABLED.withIgneous(GeologySettings.Igneous.NONE.withPlutons(true));
        var geology = new StructuredGeology(limestone, limestone, 42, 889, 64, settings);
        var center = geology.formationCenterNearOrigin(Formation.PLUTON, -64, 384);
        assertNotNull(center);
        int aureoles = 0;
        for (int x = center.x() - 240; x <= center.x() + 240; x += 2) {
            for (int y = center.y() - 140; y <= center.y() + 140; y += 2) {
                var formation = geology.formationAt(x, y, center.z());
                var rock = geology.sample(x, y, center.z()).type();
                if (formation == Formation.AUREOLE) {
                    assertEquals(RockType.MARBLE, rock);
                    aureoles++;
                } else if (formation == null) {
                    assertEquals(RockType.LIMESTONE, rock);
                }
            }
        }
        assertTrue(aureoles > 50);
    }

    @Test
    void dikesMeetSillsAtSharedMagmaSites() {
        var sills = GeologySettings.DISABLED.withIgneous(GeologySettings.Igneous.NONE.withSills(true));
        var sheets = StructuredGeology.create(42, 889, 64, 0.06F, 1, sills);
        var combined = StructuredGeology.create(42, 889, 64, 0.06F, 1, sills.withIntrusions(true));
        var center = sheets.formationCenterNearOrigin(Formation.SILL, -64, 384);
        assertNotNull(center);
        int connections = 0;
        for (int x = center.x() - 160; x <= center.x() + 160; x++) {
            for (int y = center.y() - 48; y <= center.y() + 48; y++) {
                if (sheets.formationAt(x, y, center.z()) == Formation.SILL
                    && combined.formationAt(x, y, center.z()) == Formation.DIKE) connections++;
            }
        }
        assertTrue(connections > 10, "Dike and sill should intersect in the same section");
    }

    @Test
    void magmatismHasQuietRegionsAndUpliftExposesHighPlutons() {
        var settings = GeologySettings.DEFAULT.withIgneous(new GeologySettings.Igneous(true, true, true, false));
        var geology = StructuredGeology.create(42, 889, 64, 0.06F, 1, settings);
        var magma = new IgneousFormations(42, 64, 889, settings.igneous());
        int spacing = magma.spacingFor(Formation.PLUTON);
        int lowPlutons = 0, highPlutons = 0, quietSites = 0;
        for (int x = -12_000; x <= 12_000; x += spacing) {
            for (int z = -12_000; z <= 12_000; z += spacing) {
                var site = magma.siteAt(Formation.PLUTON, x, z);
                if (!magma.active(site)) {
                    quietSites++;
                    assertNotEquals(Formation.PLUTON, geology.formationAt(site.x(), 128, site.z()));
                    continue;
                }
                if (geology.formationAt(site.x(), 96, site.z()) == Formation.PLUTON) lowPlutons++;
                if (geology.formationAt(site.x(), 320, site.z()) == Formation.PLUTON) highPlutons++;
            }
        }
        assertTrue(quietSites > 100 && lowPlutons > 100 && highPlutons > 10,
            "quiet=" + quietSites + ", low=" + lowPlutons + ", high=" + highPlutons);
    }

    @Test
    void laccolithLiftsTheSameMarkerBedAndTapersBackIntoTheHost() {
        var settings = GeologySettings.DISABLED;
        var options = settings.igneous().withSills(true);
        var host = StructuredGeology.create(42, 256, 64, 0.06F, 1, settings);
        var intruded = StructuredGeology.create(42, 256, 64, 0.06F, 1, settings.withIgneous(options));
        var magma = new IgneousFormations(42, 64, 256, options);
        int spacing = magma.spacingFor(Formation.SILL);
        for (int gridX = -6; gridX <= 6; gridX++) {
            var site = magma.siteAt(Formation.SILL, gridX * spacing, 0);
            if (!magma.active(site)) continue;
            var marker = host.bedding(site.x(), 290, site.z());
            var uplifted = intruded.matchingBedding(site.x(), site.z(), marker);
            assertNotNull(uplifted);
            assertTrue(uplifted.lowerY() - marker.lowerY() > 20);
            assertEquals(marker.upperY() - marker.lowerY(), uplifted.upperY() - uplifted.lowerY(), 1e-9);
            int outside = spacing / 2 - 8;
            for (int dx : new int[]{-outside, outside}) {
                var original = host.matchingBedding(site.x() + dx, site.z(), marker);
                assertEquals(original, intruded.matchingBedding(site.x() + dx, site.z(), uplifted));
            }
            assertEquals(uplifted, intruded.bedding(site.x(), (uplifted.lowerY() + uplifted.upperY()) * 0.5, site.z()));
            return;
        }
        fail("Expected an active sill site along the sample line");
    }

    @Test
    void faultConnectorJoinsSillSegmentsOnDifferentBeds() {
        var options = GeologySettings.DISABLED.igneous().withSills(true);
        var magma = new IgneousFormations(42, 64, 256, options);
        int spacing = magma.spacingFor(Formation.SILL);
        var bedrock = StructuredGeology.create(42, 256, 64, 0, 0, GeologySettings.DISABLED);
        for (int gridX = -8; gridX <= 8; gridX++) {
            var site = magma.siteAt(Formation.SILL, gridX * spacing, 0);
            if (!magma.active(site) || site.value(23) <= -0.25) continue;
            IgneousFormations.FaultField fault = (x, z) -> (x - site.x()) * 0.01;
            var left = magma.column(bedrock, site.x() - 5, site.z(), -12,
                Double.POSITIVE_INFINITY, fault, false);
            var right = magma.column(bedrock, site.x() + 5, site.z(), 12,
                Double.POSITIVE_INFINITY, fault, false);
            var atFault = magma.column(bedrock, site.x(), site.z(), 12,
                Double.POSITIVE_INFINITY, fault, false);
            assertTrue(right.dome().floor() - left.dome().floor() > 24);
            assertTrue(atFault.intervals().stream().anyMatch(interval -> interval.formation() == Formation.SILL
                && interval.contains((left.dome().floor() + right.dome().floor()) * 0.5)));
            return;
        }
        fail("Expected an active sill with a fault connector");
    }

    @Test
    void regionalEventsOffsetOldDikesAndClipTheirBakedMarginsBelowTheCover() {
        var options = GeologySettings.DISABLED.igneous().withRegionalHistory(true);
        var magma = new IgneousFormations(42, 64, 256, options);
        int spacing = magma.spacingFor(Formation.DIKE);
        var seen = java.util.EnumSet.noneOf(IgneousFormations.Age.class);
        for (int gridX = -24; gridX <= 24; gridX++) {
            var site = magma.siteAt(Formation.DIKE, gridX * spacing, 0);
            var age = magma.age(site, 701);
            if (!magma.active(site) || !seen.add(age)) continue;
            var neutral = magma.column(OLD, site.x(), site.z(), 0, Double.POSITIVE_INFINITY, (x, z) -> 0, true);
            var shifted = magma.column(OLD, site.x(), site.z(), 16, Double.POSITIVE_INFINITY, (x, z) -> 0, true);
            for (int index = 0; index < neutral.intervals().size(); index++) {
                double throwAmount = age == IgneousFormations.Age.AFTER_FAULT ? 0 : 16;
                assertEquals(neutral.intervals().get(index).top() + throwAmount, shifted.intervals().get(index).top());
            }
            var erosionSurface = magma.column(OLD, site.x(), site.z(), 0, 60, (x, z) -> 0, true);
            assertEquals(age == IgneousFormations.Age.BEFORE_COVER,
                erosionSurface.intervals().stream().noneMatch(interval -> interval.top() > 60));
        }
        assertEquals(java.util.EnumSet.allOf(IgneousFormations.Age.class), seen);
    }

    @Test
    void volcanoFieldInterleavesVolcanicStrataAndCutsRadialDikesWithBakedMargins() {
        var volcano = VolcanoField.of(java.util.List.of(new VolcanoField.Volcano(0, 0, 1200, 777L)));
        var settings = GeologySettings.DISABLED.withIntrusions(true)
            .withIgneous(GeologySettings.Igneous.NONE.withSills(true));
        // Force carbonate shelf outside the volcano so the sedimentary -> volcanic transition is unambiguous.
        for (var seq : RegionalSequence.values()) {
            if (seq == RegionalSequence.CARBONATE_SHELF || seq.isVolcanic() || seq.isBiomeDriven()) continue;
            settings = settings.withRegionalPalette(seq,
                etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette.DEFAULT.withWeight(0));
        }
        var g = StructuredGeology.create(42, 889, 64, 0.06F, 1, settings, volcano);

        // Far outside the volcano: pure carbonate shelf.
        assertSame(RegionalSequence.CARBONATE_SHELF, g.bedding(2400, 100, 0).sequence());
        // Deep inside the volcano cone: host rock strata are volcanic.
        int coreVolcanicBeds = 0;
        for (int y = 60; y <= 220; y += 8) {
            var bed = g.bedding(180, y, 0);
            if (bed == null) continue;
            assertTrue(bed.sequence().isVolcanic(), "Core volcano bed should be volcanic: " + bed.sequence());
            coreVolcanicBeds++;
        }
        assertTrue(coreVolcanicBeds > 5, "Expected volcanic host beds inside cone: " + coreVolcanicBeds);
        // In the transition ring (r ~= 0.78 * coneRadius): sedimentary and volcanic beds interleave.
        int volcanicBeds = 0, sedBeds = 0;
        for (int y = 0; y < 320; y += 4) {
            var bed = g.bedding(920, y, 0);
            if (bed == null || bed.sequence() == null) continue;
            if (bed.sequence().isVolcanic()) volcanicBeds++;
            else if (bed.sequence() == RegionalSequence.CARBONATE_SHELF) sedBeds++;
        }
        assertTrue(volcanicBeds > 5 && sedBeds > 5,
            "Volcano apron should interleave sedimentary and volcanic beds: volcanic=" + volcanicBeds + ", sed=" + sedBeds);

        // Radial dikes and baked aureoles should cut around a ring at r = 700 (~3 block arc step).
        int dikeHits = 0, aureoleHits = 0;
        for (int step = 0; step < 1440; step++) {
            double rad = Math.toRadians(step * 0.25);
            int x = (int) Math.round(Math.cos(rad) * 700);
            int z = (int) Math.round(Math.sin(rad) * 700);
            var f = g.formationAt(x, 80, z);
            if (f == Formation.DIKE) dikeHits++;
            else if (f == Formation.AUREOLE) aureoleHits++;
        }
        assertTrue(dikeHits > 15 && aureoleHits > 20,
            "Volcano ring should be cut by radial dikes and baked aureoles: dikes=" + dikeHits + ", aureoles=" + aureoleHits);
    }

    @Test
    void queryOrderAndWorkerCachesCannotChangeStructures() {
        var g = geology(GeologySettings.DEFAULT);
        var task = (java.util.function.Supplier<RockSample[]>) () -> {
            RockSample[] samples = new RockSample[256];
            for (int i = 255; i >= 0; i--) samples[i] = g.sample(i * 7 - 800, i - 100.125, -i * 3);
            return samples;
        };
        var worker = java.util.concurrent.CompletableFuture.supplyAsync(task);
        RockSample[] a = task.get(), b = worker.join();
        assertArrayEquals(a, b);
        for (int i = 0; i < 256; i++) assertEquals(a[i], g.sample(i * 7 - 800, i - 100.125, -i * 3));
    }

    @Test
    void defaultOutcropsRetainVisibleDipInBothBasementAndYoungerCover() {
        var g = StructuredGeology.create(42, 1000, 64, 0.06F, 1,
            GeologySettings.DISABLED.withUnconformities(true));
        int comparable = 0, inclined = 0;
        for (int x = -2048; x <= 2048; x += 64) for (int z = -2048; z <= 2048; z += 64) {
            double y = g.sample(x, 200, z).lowerBoundaryY();
            double dx = g.sample(x + 1, 200, z).lowerBoundaryY() - y;
            double dz = g.sample(x, 200, z + 1).lowerBoundaryY() - y;
            // Skip changes of exposed bed and accent pinch-outs; measure continuous contacts.
            if (Math.abs(dx) > 1 || Math.abs(dz) > 1) continue;
            comparable++;
            if (Math.hypot(dx, dz) > 0.025) inclined++;
        }
        assertTrue(comparable > 2000);
        assertTrue(inclined > comparable * 0.7,
            "Default outcrops should rise more than one block per 40 blocks over most continuous contacts: "
                + inclined + "/" + comparable);
    }

    private static StructuredGeology geology(GeologySettings settings) {
        return new StructuredGeology(OLD, YOUNG, 42, 256, 64, settings);
    }
}
