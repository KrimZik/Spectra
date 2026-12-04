package com.krimzik.spectra.api;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.*;

class ReceptionCaptureBoundsTest {
    @Test
    void requiresFullRangeAndRejectsUncertainBoundaries() {
        var bounds = ReceptionCaptureBounds.of(List.of(new Vec3(-3, 0, 0), new Vec3(3, 0, 0)));
        assertTrue(bounds.containsWithin(Vec3.ZERO, 4));
        assertFalse(bounds.containsWithin(Vec3.ZERO, 3));
        assertFalse(bounds.containsWithin(new Vec3(2, 0, 0), 4));
        assertFalse(bounds.containsWithin(Vec3.ZERO, 0));
        assertFalse(bounds.containsWithin(Vec3.ZERO, Double.POSITIVE_INFINITY));
        assertFalse(ReceptionCaptureBounds.of(List.of()).containsWithin(Vec3.ZERO, 4));
        assertFalse(ReceptionCaptureBounds.of(List.of(new Vec3(Double.NaN, 0, 0))).containsWithin(Vec3.ZERO, 4));
    }

    @Test
    void provenCoverageRetainsExactSpatialOrderForBothTraversalModes() {
        var random = new SplittableRandom(20261204L);
        for (int count : new int[]{128, 256, 1024}) {
            var index = new FrequencySpatialIndex<Integer>();
            var positions = new ArrayList<Vec3>();
            for (int i = 0; i < count; i++) {
                var p = new Vec3(random.nextDouble(-12, 12), random.nextDouble(-12, 12), random.nextDouble(-12, 12));
                positions.add(p);
                index.update(i, p.x, p.y, p.z);
            }
            var bounds = ReceptionCaptureBounds.of(positions);
            List<Integer> scanOrder = null, cellOrder = null;
            for (int query = 0; query < 100; query++) {
                var receiver = new Vec3(random.nextDouble(-4, 4), random.nextDouble(-4, 4), random.nextDouble(-4, 4));
                double range = query % 2 == 0 ? 28 : 128;
                assertTrue(bounds.containsWithin(receiver, range));
                var found = new ArrayList<Integer>();
                index.forEachWithin(receiver.x, receiver.y, receiver.z, range, found::add);
                assertEquals(count, found.size());
                if (index.scansAll(receiver.x, receiver.y, receiver.z, range)) {
                    if (scanOrder == null) scanOrder = List.copyOf(found);
                    else assertEquals(scanOrder, found);
                } else {
                    if (cellOrder == null) cellOrder = List.copyOf(found);
                    else assertEquals(cellOrder, found);
                }
            }
            assertNotNull(scanOrder);
            assertNotNull(cellOrder);
        }
    }

    @Test
    void conservativeRangeProofNeverAdmitsAnOutOfRangeSource() {
        var random = new SplittableRandom(72341L);
        for (int trial = 0; trial < 2000; trial++) {
            var positions = new ArrayList<Vec3>();
            double base = trial % 2 == 0 ? 30_000_000 : -30_000_000;
            for (int i = 0; i < 16; i++) positions.add(new Vec3(base + random.nextDouble(-8, 8), 64 + random.nextDouble(-8, 8), base + random.nextDouble(-8, 8)));
            var receiver = new Vec3(base + random.nextDouble(-4, 4), 64, base + random.nextDouble(-4, 4));
            double range = random.nextDouble(4, 32);
            if (ReceptionCaptureBounds.of(positions).containsWithin(receiver, range)) {
                for (Vec3 p : positions) assertTrue(p.distanceToSqr(receiver) <= range * range);
            }
        }
    }
}